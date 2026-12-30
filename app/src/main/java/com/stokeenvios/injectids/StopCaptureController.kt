package com.stokeenvios.injectids

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.concurrent.ExecutorService

class StopCaptureController(
    private val service: AccessibilityService,
    private val store: LoopStateStore,
    private val handler: Handler,
    private val executor: ExecutorService,
    private val onPauseAutoCapture: (Long) -> Unit = {}
) {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var capturing = false
    private var stopNumber: String = ""
    private var cliente: String = ""
    private var endereco: String = ""
    private var obs: String = ""
    private val collectedIds = LinkedHashSet<String>()

    private var lastSignature = ""
    private var unchangedScrolls = 0

    private val maxRawTexts = 600

    fun captureCurrentStopWithScroll(onDone: (StopPayload) -> Unit) {
        if (capturing) return
        capturing = true
        stopNumber = ""
        cliente = ""
        endereco = ""
        obs = ""
        collectedIds.clear()
        lastSignature = ""
        unchangedScrolls = 0

        captureFrameOnce()
        stepCapture(remainingScrolls = 8, onDone = onDone)
    }

    private fun captureFrameOnce() {
        val root = service.rootInActiveWindow ?: return
        val frame = StopScreenParser.parse(root)
        root.recycle()
        mergeFrame(frame)
    }

    private fun mergeFrame(frame: ParsedStopFrame) {
        if (!frame.stop.isNullOrBlank() && stopNumber.isBlank()) {
            stopNumber = frame.stop
        }
        if (!frame.cliente.isNullOrBlank() && frame.cliente.length > cliente.length) {
            cliente = frame.cliente
        }
        if (!frame.endereco.isNullOrBlank() && frame.endereco.length > endereco.length) {
            endereco = frame.endereco
        }
        if (!frame.obs.isNullOrBlank() && frame.obs.length > obs.length) {
            obs = frame.obs
        }
        collectedIds.addAll(frame.ids)


    }

    private fun stepCapture(remainingScrolls: Int, onDone: (StopPayload) -> Unit) {
        val root = service.rootInActiveWindow
        if (root == null) {
            finishCapture(onDone)
            return
        }

        val frame = StopScreenParser.parse(root)
        root.recycle()
        mergeFrame(frame)

        val signature = frame.ids.joinToString(",") + "|" + (frame.obs ?: "")
        if (signature == lastSignature) {
            unchangedScrolls++
        } else {
            unchangedScrolls = 0
            lastSignature = signature
        }

        if (remainingScrolls <= 0 || unchangedScrolls >= 2) {
            finishCapture(onDone)
            return
        }

        scrollDownOnce()
        handler.postDelayed({
            stepCapture(remainingScrolls - 1, onDone)
        }, 650L)
    }

    private fun scrollDownOnce() {
        val metrics = service.resources.displayMetrics
        val x = metrics.widthPixels * 0.5f
        val startY = metrics.heightPixels * 0.72f
        val endY = metrics.heightPixels * 0.34f

        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 280L))
            .build()
        service.dispatchGesture(gesture, null, null)
    }

    private fun finishCapture(onDone: (StopPayload) -> Unit) {
        onPauseAutoCapture(2_000L)
        sendFinalPayload(onDone)
    }

    private fun sendFinalPayload(onDone: (StopPayload) -> Unit) {
        val payload = StopPayload(
            driverId = store.loggedInUserId,
            stop = stopNumber,
            cliente = cliente,
            telefone = "",
            endereco = endereco,
            obs = obs,
            ids = collectedIds.toList(),

        )
        capturing = false

        executor.execute {
            val res = StopPayloadApiClient.sendStopPayload(
                endpointUrl = StopPayloadApiClient.DEFAULT_CAPTURE_URL,
                driverId = store.loggedInUserId,
                payload = payload
            )
            mainHandler.post {
                res.onSuccess { message ->
                    val texto = "Parada ${payload.stop}: $message"
                    store.appendLog("Sucesso — $texto")
                    Toast.makeText(service.applicationContext, texto, Toast.LENGTH_LONG).show()
                    CaptureNotifier.showResult(
                        context = service,
                        success = true,
                        title = "Dados enviados com sucesso",
                        message = texto
                    )
                }.onFailure { err ->
                    val reason = err.message ?: "Dados inválidos"
                    val texto = "Parada ${payload.stop}: $reason"
                    store.appendLog("Erro — $texto")
                    Toast.makeText(service.applicationContext, texto, Toast.LENGTH_LONG).show()
                    CaptureNotifier.showResult(
                        context = service,
                        success = false,
                        title = "Erro ao enviar dados",
                        message = texto
                    )
                }
                onDone(payload)
            }
        }
    }
}
