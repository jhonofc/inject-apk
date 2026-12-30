package com.stokeenvios.injectids

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class LoginResult(
    val success: Boolean,
    val userId: String,
    val message: String
)

object AuthApiClient {

    // Ajuste para a rota exata do seu Next.js se necessário
    const val DEFAULT_LOGIN_URL = "https://gerplus.vercel.app/api/login"

    fun login(endpointUrl: String, telefone: String, senha: String): LoginResult {
        val cleanPhone = telefone.replace(Regex("\\D"), "")
        val url = URL(endpointUrl.trim().ifEmpty { DEFAULT_LOGIN_URL })
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = 12_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "application/json")
        }

        return try {
            val payload = JSONObject().apply {
                put("telefone", cleanPhone)
                put("senha", senha)
            }.toString()

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload)
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }

            val json = JSONObject(body)
            val isError = json.optBoolean("error", false)
            val isLogin = json.optBoolean("login", false)
            val userId = json.opt("id")?.toString()?.trim().orEmpty()
            val message = json.optString("response", if (isLogin) "Login feito com sucesso" else "Falha no login")

            if (!isError && isLogin && userId.isNotEmpty() && userId != "null") {
                LoginResult(success = true, userId = userId, message = message)
            } else {
                LoginResult(success = false, userId = "", message = message)
            }
        } finally {
            conn.disconnect()
        }
    }
}
