package com.stokeenvios.injectids

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.Executors

class IdInjectorService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var store: LoopStateStore
    private lateinit var captureController: StopCaptureController
    private val captureExecutor = Executors.newSingleThreadExecutor()

    private var inFlight = false
    private var lastDumpTime = 0L

    private val allowedLogisticsPackages = setOf(
        "com.mercadoenvios.logistics"
    )

    private val sentSignatures = LinkedHashSet<String>()
    private var captureDebounceRunnable: Runnable? = null
    private var isCapturingStop = false
    private var suppressAutoCaptureUntil = 0L

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (::store.isInitialized && store.isRunning && !inFlight && !isCapturingStop) {
                tryStartCycle()
            }
            handler.postDelayed(this, 600L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        store = LoopStateStore(this)
        store.ensureDailyLogReset()
        store.isRunning = false
        captureController = StopCaptureController(
            service = this,
            store = store,
            handler = handler,
            executor = captureExecutor,
            onPauseAutoCapture = { durationMs ->
                suppressAutoCaptureUntil = System.currentTimeMillis() + durationMs
            }
        )
        store.appendLog("Serviço injectIds conectado.")
        handler.removeCallbacks(pollRunnable)
        handler.postDelayed(pollRunnable, 600L)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !::store.isInitialized) return

        if (System.currentTimeMillis() < suppressAutoCaptureUntil) return

        val activePkg = rootInActiveWindow?.packageName?.toString() ?: event.packageName?.toString()
        if (!isLogisticsPackage(activePkg)) return

        scheduleAutoStopCapture()

        if (store.isRunning && !inFlight && !isCapturingStop) {
            tryStartCycle(activePkg)
        }
    }

    private fun isLogisticsPackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        if (pkg == packageName) return false
        return allowedLogisticsPackages.any { pkg == it || pkg.startsWith("$it.") }
    }

    private fun scheduleAutoStopCapture() {
        if (isCapturingStop || !::captureController.isInitialized) return
        if (System.currentTimeMillis() < suppressAutoCaptureUntil) return

        captureDebounceRunnable?.let { handler.removeCallbacks(it) }
        captureDebounceRunnable = Runnable {
            if (System.currentTimeMillis() < suppressAutoCaptureUntil) return@Runnable

            val root = rootInActiveWindow
            if (root == null) {
                store.appendLog("DEBUG captura: rootInActiveWindow == null")
                return@Runnable
            }

            val activePkg = root.packageName?.toString()
            if (!isLogisticsPackage(activePkg)) {
                store.appendLog("DEBUG captura: pacote ignorado ($activePkg)")
                root.recycle()
                return@Runnable
            }

            val frame = StopScreenParser.parse(root)
            root.recycle()

            store.appendLog(
                "DEBUG tela: stop=${frame.stop ?: "-"} | cliente=${frame.cliente ?: "-"} | ids=${frame.ids.size}"
            )

            val stop = frame.stop
            if (stop.isNullOrBlank()) {
                store.appendLog("DEBUG captura: 'Parada <num>' não encontrado na tela.")
                return@Runnable
            }
            if (frame.ids.isEmpty()) {
                store.appendLog("DEBUG captura: nenhum 'ID <num>' visível ainda.")
                return@Runnable
            }

            val signature = "$stop|${frame.ids.joinToString(",")}"
            if (sentSignatures.contains(signature)) {
                store.appendLog("DEBUG captura: parada $signature já foi enviada nesta sessão.")
                return@Runnable
            }

            isCapturingStop = true
            store.appendLog("DEBUG captura: iniciando rolagem e envio da Parada $stop...")
            captureController.captureCurrentStopWithScroll { payload ->
                val finalSig = "${payload.stop}|${payload.ids.joinToString(",")}"
                if (payload.ids.isNotEmpty()) {
                    sentSignatures.add(finalSig)
                    if (sentSignatures.size > 300) {
                        sentSignatures.remove(sentSignatures.first())
                    }
                }
                isCapturingStop = false
            }
        }
        handler.postDelayed(captureDebounceRunnable!!, 700L)
    }

    private fun tryStartCycle(fallbackPkg: String? = null) {
        if (!store.isRunning || inFlight || isCapturingStop) return
        if (System.currentTimeMillis() < suppressAutoCaptureUntil) return

        val root = rootInActiveWindow
        val activePkg = root?.packageName?.toString()
            ?: fallbackPkg
            ?: return

        if (!isLogisticsPackage(activePkg)) {
            root?.recycle()
            return
        }

        val queue = store.getQueue()
        val index = store.currentIndex
        if (index >= queue.size) {
            store.isRunning = false
            store.appendLog("Loop concluído (${queue.size}/${queue.size}). Último ID: ${store.lastInsertedId}")
            root?.recycle()
            return
        }

        if (root == null) return

        inFlight = true
        val code = queue[index]
        startSingleItemCycle(code, index, queue.size)
    }

    private fun startSingleItemCycle(code: String, index: Int, total: Int) {
        if (!store.isRunning) {
            inFlight = false
            return
        }

        val root = rootInActiveWindow
        if (root == null) {
            inFlight = false
            return
        }

        val existingInput = findInputNode(root)
        if (existingInput != null) {
            fillInputAndClickAdd(code, index, total)
            return
        }

        val topRightBtn = findTopRightButton(root)
        if (topRightBtn == null) {
            dumpThrottled("Sup. direito não encontrado em ${root.packageName}", root)
            inFlight = false
            return
        }

        val r = Rect()
        topRightBtn.getBoundsInScreen(r)
        store.appendLog("Tela 01 (${index + 1}/$total) -> Abrindo entrada manual em (${r.centerX()},${r.centerY()}).")
        clickNodeOrBounds(topRightBtn)

        waitForInputNode(code, index, total, attemptsLeft = 10)
    }

    private fun waitForInputNode(code: String, index: Int, total: Int, attemptsLeft: Int) {
        if (!store.isRunning) {
            inFlight = false
            return
        }

        val root = rootInActiveWindow
        if (root != null && findInputNode(root) != null) {
            fillInputAndClickAdd(code, index, total)
            return
        }

        if (attemptsLeft <= 0) {
            store.addFailed(code, "Input não abriu após clique superior direito")
            store.appendLog("Falha no ID $code: campo de entrada não abriu a tempo.")
            finishItemAndAdvance(index, total)
            return
        }

        handler.postDelayed({ waitForInputNode(code, index, total, attemptsLeft - 1) }, 200L)
    }

    private fun fillInputAndClickAdd(code: String, index: Int, total: Int) {
        if (!store.isRunning) {
            inFlight = false
            return
        }

        val root = rootInActiveWindow
        val inputNode = root?.let { findInputNode(it) }
        if (inputNode == null) {
            store.addFailed(code, "Input ausente")
            finishItemAndAdvance(index, total)
            return
        }

        inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        inputNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, code)
        }
        val setOk = inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        store.appendLog("Input (${index + 1}/$total) <- $code (setText=$setOk). Aguardando Adicionar...")

        handler.postDelayed({
            clickAddButtonAndWaitReopen(code, index, total, attemptsLeft = 8)
        }, 450L)
    }

    private fun clickAddButtonAndWaitReopen(code: String, index: Int, total: Int, attemptsLeft: Int) {
        if (!store.isRunning) {
            inFlight = false
            return
        }

        val root = rootInActiveWindow
        val addBtn = root?.let { findAddButton(it) }
        if (addBtn == null) {
            if (attemptsLeft > 0) {
                handler.postDelayed({
                    clickAddButtonAndWaitReopen(code, index, total, attemptsLeft - 1)
                }, 200L)
                return
            }
            store.addFailed(code, "Botão Adicionar não encontrado")
            root?.let { dumpThrottled("Adicionar não achado p/ $code", it) }
            finishItemAndAdvance(index, total)
            return
        }

        val r = Rect()
        addBtn.getBoundsInScreen(r)
        clickNodeOrBounds(addBtn)
        store.lastInsertedId = code
        store.appendLog("Clicou em Adicionar para ID $code (${r.centerX()},${r.centerY()}). Aguardando botão superior reaparecer...")

        waitForTopRightButtonToReappear(index, total, attemptsLeft = 20)
    }

    private fun waitForTopRightButtonToReappear(index: Int, total: Int, attemptsLeft: Int) {
        if (!store.isRunning) {
            inFlight = false
            return
        }

        val root = rootInActiveWindow
        val inputStillOpen = root?.let { findInputNode(it) != null } ?: false
        val topRightReady = root?.let { !inputStillOpen && findTopRightButton(it) != null } ?: false

        if (topRightReady) {
            finishItemAndAdvance(index, total)
            return
        }

        if (attemptsLeft <= 0) {
            store.appendLog("Aviso: botão superior não reapareceu no tempo esperado; avançando para próximo.")
            finishItemAndAdvance(index, total)
            return
        }

        handler.postDelayed({
            waitForTopRightButtonToReappear(index, total, attemptsLeft - 1)
        }, 200L)
    }

    private fun finishItemAndAdvance(currentIndex: Int, total: Int) {
        store.currentIndex = currentIndex + 1
        val nextIdx = store.currentIndex

        if (nextIdx >= total) {
            store.isRunning = false
            store.appendLog("Loop finalizado ($total/$total). Último ID: ${store.lastInsertedId}")
            inFlight = false
            return
        }

        handler.postDelayed({
            inFlight = false
            if (store.isRunning) {
                tryStartCycle()
            }
        }, 450L)
    }

    private fun findInputNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val all = collectNodes(root)
        all.firstOrNull { it.isEditable }?.let { return it }

        return all.firstOrNull { node ->
            val cls = node.className?.toString().orEmpty()
            val txt = (node.text?.toString().orEmpty() + " " + node.contentDescription?.toString().orEmpty()).lowercase()
            cls.contains("EditText", ignoreCase = true) ||
                    txt.contains("id do pacote") ||
                    txt.contains("código") ||
                    txt.contains("codigo")
        }
    }

    private fun findAddButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val byText = root.findAccessibilityNodeInfosByText("Adicionar")
        val matchByText = byText.firstOrNull { hasClickableAncestorOrSelf(it) }
        if (matchByText != null) return resolveClickable(matchByText)

        val all = collectNodes(root)
        val matchByDesc = all.firstOrNull { node ->
            val t = (node.text?.toString().orEmpty() + " " + node.contentDescription?.toString().orEmpty()).trim()
            t.contains("adicionar", ignoreCase = true) && hasClickableAncestorOrSelf(node)
        }
        return matchByDesc?.let { resolveClickable(it) }
    }

    private fun findTopRightButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val screenWidth = resources.displayMetrics.widthPixels
        val topThreshold = (resources.displayMetrics.heightPixels * 0.18f).toInt()
        val leftThreshold = (screenWidth * 0.60f).toInt()

        val candidates = collectNodes(root).mapNotNull { node ->
            val clickable = resolveClickable(node) ?: return@mapNotNull null
            val rect = Rect()
            clickable.getBoundsInScreen(rect)
            if (rect.isEmpty()) return@mapNotNull null
            if (rect.top < topThreshold && rect.right >= leftThreshold && rect.width() < screenWidth * 0.45f) {
                Pair(clickable, rect)
            } else {
                null
            }
        }

        return candidates
            .minByOrNull { (_, rect) -> rect.top + (screenWidth - rect.right) }
            ?.first
    }

    private fun hasClickableAncestorOrSelf(node: AccessibilityNodeInfo): Boolean {
        return resolveClickable(node) != null
    }

    private fun resolveClickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable) return current
            current = current.parent
            depth++
        }
        return null
    }

    private fun clickNodeOrBounds(node: AccessibilityNodeInfo) {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.isEmpty()) {
            tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
        }
    }

    private fun tapAt(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun collectNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            result.add(node)
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return result
    }

    private fun dumpThrottled(reason: String, customRoot: AccessibilityNodeInfo? = null) {
        val now = System.currentTimeMillis()
        if (now - lastDumpTime < 2500L) return
        lastDumpTime = now

        val root = customRoot ?: rootInActiveWindow
        val summary = if (root == null) {
            "root=null"
        } else {
            collectNodes(root).take(12).joinToString(" | ") { n ->
                val r = Rect()
                n.getBoundsInScreen(r)
                val label = (n.text ?: n.contentDescription ?: n.viewIdResourceName ?: n.className)?.toString().orEmpty()
                "${label.take(18)}[c=${n.isClickable},e=${n.isEditable},(${r.left},${r.top},${r.right},${r.bottom})]"
            }
        }
        store.appendLog("DEBUG ($reason): $summary")
    }

    override fun onInterrupt() {
        handler.removeCallbacks(pollRunnable)
        captureDebounceRunnable?.let { handler.removeCallbacks(it) }
        inFlight = false
        if (::store.isInitialized) {
            store.isRunning = false
            store.appendLog("Serviço interrompido pelo sistema.")
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollRunnable)
        captureDebounceRunnable?.let { handler.removeCallbacks(it) }
        captureExecutor.shutdown()
        inFlight = false
        super.onDestroy()
    }
}
