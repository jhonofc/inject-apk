package com.stokeenvios.injectids

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private lateinit var store: LoopStateStore
    private val executor = Executors.newSingleThreadExecutor()
    private var driversList: List<DriverBatch> = emptyList()

    private lateinit var spinnerDrivers: Spinner
    private lateinit var tvSelectionInfo: TextView
    private lateinit var tvLog: TextView
    private lateinit var btnCheckUpdate: Button
    private lateinit var tvUpdateStatus: TextView

    private val overlayPermissionRequestCode = 1042

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        store = LoopStateStore(this)
        if (store.loggedInUserId.isBlank()) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_main)

        spinnerDrivers = findViewById(R.id.spinnerDrivers)
        tvSelectionInfo = findViewById(R.id.tvSelectionInfo)
        tvLog = findViewById(R.id.tvLog)
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate)
        tvUpdateStatus = findViewById(R.id.tvUpdateStatus)

        btnCheckUpdate.setOnClickListener {
            btnCheckUpdate.isEnabled = false
            tvUpdateStatus.text = "Verificando atualização..."
            store.appendLog("Clique em Buscar atualização")
            refreshUi()

            AppUpdater.checkAndPromptUpdate(
                activity = this,
                manifestUrl = AppUpdater.DEFAULT_MANIFEST_URL,
                onLog = { logLine ->
                    runOnUiThread {
                        store.appendLog(logLine)
                        refreshUi()
                    }
                },
                onStatus = { status ->
                    runOnUiThread {
                        tvUpdateStatus.text = status
                        Toast.makeText(this, status, Toast.LENGTH_SHORT).show()

                        if (
                            status.startsWith("App já está") ||
                            status.startsWith("Falha ao atualizar") ||
                            status.startsWith("Permita 'Instalar apps desconhecidos'")
                        ) {
                            btnCheckUpdate.isEnabled = true
                        }
                    }
                }
            )
        }

        findViewById<Button>(R.id.btnFetchDrivers).setOnClickListener {
            fetchFromApi()
        }

        findViewById<Button>(R.id.btnLogout).setOnClickListener {
            logoutUser()
        }

        findViewById<Button>(R.id.btnOpenAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnStartLoop).setOnClickListener {
            prepareDriverAndShowFloatingButton()
        }

        findViewById<Button>(R.id.btnStopLoop).setOnClickListener {
            store.isRunning = false
            FloatingControlService.stopOverlay(this)
            store.appendLog("Loop parado e botão flutuante removido.")
            refreshUi()
        }

        findViewById<Button>(R.id.btnClearLog).setOnClickListener {
            store.clearLog()
            refreshUi()
        }

        spinnerDrivers.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long
            ) {
                val chosen = driversList.getOrNull(position) ?: return
                store.isRunning = false
                store.selectedDriver = chosen.driver
                store.setQueue(chosen.ids)
                updateSelectionSummary(chosen)
                refreshUi()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        fetchFromApi()
    }

    override fun onResume() {
        super.onResume()
        if (!::store.isInitialized) return
        if (store.loggedInUserId.isBlank()) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        if (::btnCheckUpdate.isInitialized) {
            btnCheckUpdate.isEnabled = !AppUpdater.isUpdating()
        }
        refreshUi()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == overlayPermissionRequestCode && Settings.canDrawOverlays(this)) {
            startService(Intent(this, FloatingControlService::class.java))
            store.appendLog("Permissão de sobreposição concedida. Botão flutuante ativo.")
            refreshUi()
        }
    }

    private fun fetchFromApi() {
        val url = DriverApiClient.DEFAULT_DISTRIBUTION_BASE_URL
        val driverId = store.loggedInUserId

        if (driverId.isBlank()) {
            Toast.makeText(this, "Sessão expirada. Faça login novamente.", Toast.LENGTH_SHORT).show()
            logoutUser()
            return
        }

        store.apiUrl = url
        tvSelectionInfo.text = "Buscando distribuição do motorista..."

        executor.execute {
            try {
                val parsed = DriverApiClient.fetchDriversByDriverId(url, driverId)
                runOnUiThread {
                    driversList = parsed
                    val labels = parsed.map { "${it.driver} (${it.ids.size} IDs)" }
                    val adapter = ArrayAdapter(
                        this,
                        android.R.layout.simple_spinner_dropdown_item,
                        labels
                    )
                    spinnerDrivers.adapter = adapter

                    if (parsed.isNotEmpty()) {
                        val savedIndex = parsed.indexOfFirst { it.driver == store.selectedDriver }
                        val initialPos = if (savedIndex >= 0) savedIndex else 0
                        spinnerDrivers.setSelection(initialPos)
                        val chosen = parsed[initialPos]
                        store.isRunning = false
                        store.selectedDriver = chosen.driver
                        store.setQueue(chosen.ids)
                        updateSelectionSummary(chosen)
                        store.appendLog("API carregou ${parsed.size} motorista(s) para driverId=$driverId.")
                    } else {
                        tvSelectionInfo.text = "API retornou lista vazia."
                        store.appendLog("API retornou 0 motoristas para driverId=$driverId.")
                    }
                    refreshUi()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    tvSelectionInfo.text = "Erro ao buscar API: ${e.message}"
                    store.appendLog("Erro API: ${e.message}")
                    refreshUi()
                }
            }
        }
    }

    private fun updateSelectionSummary(batch: DriverBatch) {
        val preview = batch.ids.take(3).joinToString(", ")
        val suffix = if (batch.ids.size > 3) "..." else ""
        tvSelectionInfo.text =
            "Driver: ${batch.driver} | Total IDs: ${batch.ids.size}" +
                    if (preview.isNotEmpty()) "\nAmostra: $preview$suffix" else "\nSem IDs na lista."
    }

    private fun prepareDriverAndShowFloatingButton() {
        val pos = spinnerDrivers.selectedItemPosition
        val chosen = driversList.getOrNull(pos)

        if (chosen == null || chosen.ids.isEmpty()) {
            Toast.makeText(this, "Selecione um motorista com IDs", Toast.LENGTH_SHORT).show()
            return
        }

        store.isRunning = false
        store.selectedDriver = chosen.driver
        store.setQueue(chosen.ids)
        store.appendLog("Fila preparada para '${chosen.driver}' (${chosen.ids.size} IDs). Toque no botão flutuante para iniciar.")
        refreshUi()

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "Ative 'Exibir sobre outros apps' para exibir o botão do driver",
                Toast.LENGTH_LONG
            ).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            @Suppress("DEPRECATION")
            startActivityForResult(intent, overlayPermissionRequestCode)
            return
        }

        startService(Intent(this, FloatingControlService::class.java))
        Toast.makeText(
            this,
            "Botão '${chosen.driver}' pronto! Abra o app de logística e toque nele para iniciar.",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun logoutUser() {
        store.isRunning = false
        FloatingControlService.stopOverlay(this)
        store.logout()
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }

    private fun refreshUi() {
        store.ensureDailyLogReset()
        val total = store.getQueue().size
        val idx = store.currentIndex
        val status = if (store.isRunning) "RODANDO" else "PAUSADO/PRONTO"
        val driver = store.selectedDriver.ifBlank { "-" }
        val lastId = store.lastInsertedId.ifBlank { "-" }
        val userId = store.loggedInUserId.ifBlank { "-" }
        tvLog.text =
            "UserID: $userId | Status: $status\n" +
                    "Driver: $driver | Progresso: $idx/$total | Último ID: $lastId\n\n" +
                    store.getLog()
        findViewById<ScrollView>(R.id.scrollLog)?.post {
            findViewById<ScrollView>(R.id.scrollLog)?.scrollTo(0, 0)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }
}
