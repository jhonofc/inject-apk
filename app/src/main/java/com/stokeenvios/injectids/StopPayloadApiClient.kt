package com.stokeenvios.injectids

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class StopPayload(
    val driverId: String,
    val stop: String,
    val cliente: String,
    val telefone: String,
    val endereco: String,
    val obs: String,
    val ids: List<String>,

) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("driverId", driverId)
        put("stop", stop)
        put("cliente", cliente)
        put("telefone", telefone)
        put("endereco", endereco)
        put("obs", obs)
        put("ids", JSONArray(ids))

    }
}

object StopPayloadApiClient {

    const val DEFAULT_CAPTURE_URL =
        "https://gerplus.vercel.app/api/logistc-router-ids/captura"

    fun sendStopPayload(
        endpointUrl: String,
        driverId: String,
        payload: StopPayload
    ): Result<String> {
        return try {
            val url = URL(endpointUrl.trim().ifEmpty { DEFAULT_CAPTURE_URL })
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 12_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                if (driverId.isNotBlank()) {
                    setRequestProperty("x-driver-id", driverId)
                }
            }

            try {
                val bodyStr = payload.toJson().toString()
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(bodyStr)
                    writer.flush()
                }

                val code = conn.responseCode
                val stream = if (code in 200..299) {
                    conn.inputStream
                } else {
                    conn.errorStream ?: conn.inputStream
                }
                val responseText = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use {
                    it.readText()
                }

                val json = try {
                    JSONObject(responseText)
                } catch (_: Exception) {
                    null
                }

                if (code == 200) {
                    val msg = json?.optString("message")?.takeIf { it.isNotBlank() }
                        ?: "Processamento concluído"
                    Result.success(msg)
                } else {
                    val errMsg = json?.optString("error")?.takeIf { it.isNotBlank() }
                        ?: responseText.take(200).ifBlank { "HTTP $code" }
                    Result.failure(IllegalStateException(errMsg))
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
