package ru.algrica.thermostatcontrol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class ThermostatStatus(
    val temperature: Double?,
    val sensorOk: Boolean,
    val ap: String,
    val apIp: String,
    val staConnected: Boolean,
    val staIp: String,
    val program: String,
    val targetLow: Double,
    val targetHigh: Double
)

object ThermostatApi {
    private fun request(
        ip: String,
        path: String,
        method: String = "GET",
        params: Map<String, String> = emptyMap()
    ): String = run {
        val address = ip.trim().removePrefix("http://").removeSuffix("/")
        require(address.isNotBlank()) { "Укажи IP-адрес контроллера" }
        val connection = URL("http://$address$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            if (method == "POST") {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                val body = params.entries.joinToString("&") {
                    URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
                }
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream
                else connection.errorStream ?: throw IOException("HTTP $code")
            val response = stream.bufferedReader().use { it.readText() }
            if (code !in 200..299) throw IOException("HTTP $code: $response")
            response
        } finally {
            connection.disconnect()
        }
    }

    suspend fun getStatus(ip: String): ThermostatStatus = withContext(Dispatchers.IO) {
        val json = JSONObject(request(ip, "/api/status"))
        ThermostatStatus(
            temperature = if (json.isNull("temperature")) null else json.getDouble("temperature"),
            sensorOk = json.optBoolean("sensorOK", false),
            ap = json.optString("ap", "Koptilnya"),
            apIp = json.optString("apIp", "192.168.4.1"),
            staConnected = json.optBoolean("staConnected", false),
            staIp = json.optString("staIp", ""),
            program = json.optString("program", "Нет"),
            targetLow = json.optDouble("targetLow", 0.0),
            targetHigh = json.optDouble("targetHigh", 0.0)
        )
    }

    suspend fun saveWiFi(ip: String, ssid: String, password: String) = withContext(Dispatchers.IO) {
        request(ip, "/api/wifi", "POST", mapOf("ssid" to ssid, "password" to password))
    }

    suspend fun setProgram(ip: String, program: String) = withContext(Dispatchers.IO) {
        request(ip, "/api/program", "POST", mapOf("program" to program))
    }
}
