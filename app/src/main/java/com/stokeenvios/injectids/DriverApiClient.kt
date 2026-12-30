package com.stokeenvios.injectids

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class DriverBatch(
    val driver: String,
    val ids: List<String>
)

object DriverApiClient {

    const val DEFAULT_DISTRIBUTION_BASE_URL =
        "https://gerplus.vercel.app/api/logistc-router-ids/distribuicao"

    fun buildDistributionUrl(baseUrl: String, driverId: String): String {
        var cleanBase = baseUrl.trim().ifEmpty { DEFAULT_DISTRIBUTION_BASE_URL }
        if (cleanBase.startsWith("http://", ignoreCase = true)) {
            cleanBase = "https://" + cleanBase.removePrefix("http://")
        }
        val withoutQuery = cleanBase.substringBefore("?")
        return Uri.parse(withoutQuery)
            .buildUpon()
            .appendQueryParameter("driverId", driverId.trim())
            .build()
            .toString()
    }

    fun fetchDriversByDriverId(baseUrl: String, driverId: String): List<DriverBatch> {
        var currentUrl = buildDistributionUrl(baseUrl, driverId)
        var redirects = 0

        while (redirects <= 5) {
            val url = URL(currentUrl)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 12_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json")
            }

            try {
                val code = conn.responseCode
                if (code in listOf(301, 302, 307, 308)) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("HTTP $code sem header Location")
                    currentUrl = URL(url, location).toString()
                    redirects++
                    continue
                }

                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code ao consultar distribuição")
                }

                val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                return parseDriversJson(body, driverId)
            } finally {
                conn.disconnect()
            }
        }

        throw IllegalStateException("Muitos redirecionamentos ao consultar distribuição")
    }

    fun parseDriversJson(rawJson: String, fallbackDriverName: String = "Motorista"): List<DriverBatch> {
        val trimmed = rawJson.trim()
        val array = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val obj = JSONObject(trimmed)
                val nested = obj.optJSONArray("data") ?: obj.optJSONArray("drivers")
                if (nested != null) {
                    nested
                } else {
                    val singleArr = JSONArray()
                    singleArr.put(obj)
                    singleArr
                }
            }
            else -> JSONArray()
        }

        val result = mutableListOf<DriverBatch>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val driverName = item.optString("driver")
                .ifBlank { item.optString("nome") }
                .trim()
                .ifEmpty { fallbackDriverName }

            val idsJson = item.optJSONArray("ids") ?: JSONArray()
            val idsList = mutableListOf<String>()
            for (j in 0 until idsJson.length()) {
                val idVal = idsJson.opt(j)?.toString()?.trim().orEmpty()
                if (idVal.isNotEmpty() && idVal != "null") {
                    idsList.add(idVal)
                }
            }

            result.add(DriverBatch(driver = driverName, ids = idsList))
        }
        return result
    }
}
