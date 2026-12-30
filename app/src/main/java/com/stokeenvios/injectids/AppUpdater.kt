package com.stokeenvios.injectids

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class RemoteUpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String?,
    val notes: String
)

object AppUpdater {

    private const val TAG = "AppUpdater"

    const val DEFAULT_MANIFEST_URL =
        "https://gerplus.vercel.app/api/app-update/injectids"

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val isRunning = AtomicBoolean(false)

    fun isUpdating(): Boolean = isRunning.get()

    fun checkAndPromptUpdate(
        activity: Activity,
        manifestUrl: String = DEFAULT_MANIFEST_URL,
        onLog: (String) -> Unit = {},
        onStatus: (String) -> Unit = {}
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        if (!isRunning.compareAndSet(false, true)) {
            val msg = "Updater: verificação/download já em andamento."
            Log.d(TAG, msg)
            onLog(msg)
            onStatus("Verificação/download já em andamento...")
            return
        }

        val currentCode = currentVersionCode(activity)
        val cleanUrl = manifestUrl.trim().ifEmpty { DEFAULT_MANIFEST_URL }
        onLog("Updater: iniciando checagem (local=$currentCode) em $cleanUrl")

        ioExecutor.execute {
            try {
                val info = fetchManifest(cleanUrl, onLog)
                onLog(
                    "Updater: manifesto OK (remoto=${info.versionCode}, " +
                            "nome=${info.versionName}, apk=${info.apkUrl})"
                )

                if (info.versionCode <= currentCode) {
                    finishOnUi(
                        activity = activity,
                        onLog = onLog,
                        onStatus = onStatus,
                        logMsg = "Updater: sem atualização (remoto=${info.versionCode} <= local=$currentCode)",
                        statusMsg = "App já está na versão mais recente."
                    )
                    return@execute
                }

                postOnUi(
                    activity = activity,
                    onLog = onLog,
                    onStatus = onStatus,
                    logMsg = "Updater: baixando APK ${info.apkUrl}",
                    statusMsg = "Baixando atualização ${info.versionName}..."
                )

                val apkFile = downloadApk(activity, info) { progressMsg ->
                    postLogOnly(activity, onLog, progressMsg)
                }

                if (activity.isFinishing || activity.isDestroyed) {
                    isRunning.set(false)
                    return@execute
                }

                activity.runOnUiThread {
                    isRunning.set(false)
                    installApk(activity, apkFile, info.versionName, onLog, onStatus)
                }
            } catch (e: Exception) {
                val errDetail = "${e.javaClass.simpleName}: ${e.message ?: "erro desconhecido"}"
                Log.e(TAG, errDetail, e)
                finishOnUi(
                    activity = activity,
                    onLog = onLog,
                    onStatus = onStatus,
                    logMsg = "Updater ERRO: $errDetail",
                    statusMsg = "Falha ao atualizar: ${e.message ?: "erro desconhecido"}"
                )
            }
        }
    }

    private fun postLogOnly(
        activity: Activity,
        onLog: (String) -> Unit,
        message: String
    ) {
        Log.d(TAG, message)
        if (activity.isFinishing || activity.isDestroyed) return
        activity.runOnUiThread { onLog(message) }
    }

    private fun postOnUi(
        activity: Activity,
        onLog: (String) -> Unit,
        onStatus: (String) -> Unit,
        logMsg: String,
        statusMsg: String
    ) {
        Log.d(TAG, logMsg)
        if (activity.isFinishing || activity.isDestroyed) return
        activity.runOnUiThread {
            onLog(logMsg)
            onStatus(statusMsg)
        }
    }

    private fun finishOnUi(
        activity: Activity,
        onLog: (String) -> Unit,
        onStatus: (String) -> Unit,
        logMsg: String,
        statusMsg: String
    ) {
        isRunning.set(false)
        postOnUi(activity, onLog, onStatus, logMsg, statusMsg)
    }

    private fun currentVersionCode(activity: Activity): Int {
        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.packageManager.getPackageInfo(
                activity.packageName,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            activity.packageManager.getPackageInfo(activity.packageName, 0)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.versionCode
        }
    }

    private fun fetchManifest(
        manifestUrl: String,
        onLog: (String) -> Unit
    ): RemoteUpdateInfo {
        val conn = (URL(manifestUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 12_000
            readTimeout = 12_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "StokeInjectIds-Updater/1.0")
        }
        return try {
            val code = conn.responseCode
            onLog("Updater: resposta manifesto HTTP $code")
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code ao buscar manifesto")
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)

            val versionCode = json.optInt("versionCode", -1)
            val apkUrl = json.optString("apkUrl", "").trim()
            if (versionCode <= 0 || apkUrl.isEmpty()) {
                throw IllegalArgumentException("Manifesto inválido (versionCode/apkUrl)")
            }

            RemoteUpdateInfo(
                versionCode = versionCode,
                versionName = json.optString("versionName", versionCode.toString()),
                apkUrl = apkUrl,
                sha256 = json.optString("sha256", "")
                    .trim()
                    .takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) },
                notes = json.optString("notes", "")
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadApk(
        activity: Activity,
        info: RemoteUpdateInfo,
        onProgressLog: (String) -> Unit
    ): File {
        val baseDir = activity.getExternalFilesDir(null) ?: activity.cacheDir
        val dir = File(baseDir, "updates").apply { mkdirs() }
        val outFile = File(dir, "injectids-${info.versionCode}.apk")
        val tempFile = File(dir, "injectids-${info.versionCode}.part")

        val conn = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "StokeInjectIds-Updater/1.0")
            setRequestProperty("Accept", "application/vnd.android.package-archive,application/octet-stream,*/*")
        }

        try {
            val code = conn.responseCode
            val contentLength = conn.contentLengthLong
            onProgressLog("Updater: resposta download HTTP $code (tamanho=${contentLength} bytes)")
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code ao baixar APK")
            }

            var downloaded = 0L
            var lastLoggedBucket = -1

            conn.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read

                        if (contentLength > 0L) {
                            val pct = ((downloaded * 100L) / contentLength).toInt()
                            val bucket = pct / 25
                            if (bucket > lastLoggedBucket && pct in 1..100) {
                                lastLoggedBucket = bucket
                                onProgressLog("Updater: download $pct% (${downloaded / 1024} KB)")
                            }
                        }
                    }
                    output.flush()
                }
            }
        } catch (e: Exception) {
            tempFile.delete()
            throw e
        } finally {
            conn.disconnect()
        }

        if (tempFile.length() < 10_000L) {
            tempFile.delete()
            throw IllegalStateException("APK baixado parece inválido ou incompleto (${tempFile.length()} bytes)")
        }

        info.sha256?.let { expected ->
            onProgressLog("Updater: validando SHA-256...")
            val actual = sha256Hex(tempFile)
            if (!actual.equals(expected, ignoreCase = true)) {
                tempFile.delete()
                throw IllegalStateException("Hash SHA-256 do APK não confere")
            }
            onProgressLog("Updater: SHA-256 OK")
        }

        if (outFile.exists()) outFile.delete()
        if (!tempFile.renameTo(outFile)) {
            tempFile.copyTo(outFile, overwrite = true)
            tempFile.delete()
        }
        onProgressLog("Updater: APK salvo em ${outFile.absolutePath}")
        return outFile
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun installApk(
        activity: Activity,
        apkFile: File,
        versionName: String,
        onLog: (String) -> Unit,
        onStatus: (String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            val msg = "Updater: permissão REQUEST_INSTALL_PACKAGES negada; abrindo Ajustes"
            Log.w(TAG, msg)
            onLog(msg)
            onStatus("Permita 'Instalar apps desconhecidos' e toque em Buscar atualização novamente.")
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(settingsIntent)
            return
        }

        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile
        )

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val logMsg = "Updater: abrindo instalador para ${apkFile.name} (${apkFile.length()} bytes)"
        Log.i(TAG, logMsg)
        onLog(logMsg)
        onStatus("Abrindo instalador da versão $versionName...")
        activity.startActivity(intent)
    }
}
