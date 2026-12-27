package com.example.thermostatcontrol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class ThermostatStatus(
    val temperature: Double?,
    val low: Double,
    val high: Double,
    val correction: Double,
    val sensorOk: Boolean,
    val heater: Boolean,
    val mode: String,
    val wifi: Boolean
)

object ThermostatApi {
    private fun request(
        ip: String,
        path: String,
        method: String = "GET",
        params: Map<String, String> = emptyMap()
    ): String {
        val address = ip.trim().removePrefix("http://").removeSuffix("/")
        require(address.isNotBlank()) { "Укажи IP контроллера" }

        val connection = URL("http://$address$path")
            .openConnection() as HttpURLConnection

        try {
            connection.requestMethod = method
            connection.connectTimeout = 2500
            connection.readTimeout = 2500

            if (method == "POST") {
                connection.doOutput = true
                connection.setRequestProperty(
                    "Content-Type",
                    "application/x-www-form-urlencoded; charset=UTF-8"
                )
                val body = params.entries.joinToString("&") {
                    URLEncoder.encode(it.key, "UTF-8") + "=" +
                        URLEncoder.encode(it.value, "UTF-8")
                }
                connection.outputStream.use {
                    it.write(body.toByteArray(Charsets.UTF_8))
                }
            }

            val code = connection.responseCode
            val stream = if (code in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream ?: throw IOException("HTTP $code")
            }
            val response = stream.bufferedReader().use { it.readText() }
            if (code !in 200..299) throw IOException("HTTP $code: $response")
            return response
        } finally {
            connection.disconnect()
        }
    }

    suspend fun getStatus(ip: String): ThermostatStatus =
        withContext(Dispatchers.IO) {
            val json = JSONObject(request(ip, "/api/status"))
            ThermostatStatus(
                temperature = if (json.isNull("temperature")) null
                    else json.getDouble("temperature"),
                low = json.getDouble("low"),
                high = json.getDouble("high"),
                correction = json.getDouble("correction"),
                sensorOk = json.getBoolean("sensor_ok"),
                heater = json.getBoolean("heater"),
                mode = json.getString("mode"),
                wifi = json.getBoolean("wifi")
            )
        }

    suspend fun saveSettings(
        ip: String, low: String, high: String, correction: String
    ) = withContext(Dispatchers.IO) {
        request(ip, "/api/settings", "POST", mapOf(
            "low" to low, "high" to high, "correction" to correction
        ))
    }

    suspend fun setMode(ip: String, mode: String) =
        withContext(Dispatchers.IO) {
            require(mode == "auto" || mode == "off")
            request(ip, "/api/mode", "POST", mapOf("mode" to mode))
        }
}
