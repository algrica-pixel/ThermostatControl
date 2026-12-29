package ru.algrica.thermostatcontrol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class ThermostatStatus(
    val temperature: Double?, val sensorOk: Boolean, val ap: String, val apIp: String,
    val staConnected: Boolean, val staIp: String, val program: String,
    val targetLow: Double, val targetHigh: Double, val manualTarget: Double,
    val steamTemperature: Double?, val steamSensorOk: Boolean, val steamSensorFound: Boolean,
    val heaterOutput: Boolean, val steamOutput: Boolean, val outputsHardwareEnabled: Boolean,
    val masterStop: Boolean, val pulseEnabled: Boolean, val pulseWorkSec: Int, val pulseRestSec: Int,
    val steamEnabled: Boolean, val chamberOffset: Double, val steamOffset: Double,
    val chamberHysteresis: Double, val steamHysteresis: Double,
    val steamLow: Double, val steamHigh: Double
)

object ThermostatApi {
    private fun request(ip: String, path: String, method: String = "GET",
                        params: Map<String, String> = emptyMap()): String = run {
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
        } finally { connection.disconnect() }
    }

    suspend fun getStatus(ip: String): ThermostatStatus = withContext(Dispatchers.IO) {
        val j = JSONObject(request(ip, "/api/status"))
        ThermostatStatus(
            temperature = if (j.isNull("temperature")) null else j.getDouble("temperature"),
            sensorOk = j.optBoolean("sensorOK"), ap = j.optString("ap", "Koptilnya"),
            apIp = j.optString("apIp", "192.168.4.1"), staConnected = j.optBoolean("staConnected"),
            staIp = j.optString("staIp"), program = j.optString("program", "Выключено"),
            targetLow = j.optDouble("targetLow"), targetHigh = j.optDouble("targetHigh"),
            manualTarget = j.optDouble("manualTarget",70.0),
            steamTemperature = if (j.isNull("steamTemperature")) null else j.optDouble("steamTemperature"),
            steamSensorOk = j.optBoolean("steamSensorOK"), steamSensorFound = j.optBoolean("steamSensorFound"),
            heaterOutput = j.optBoolean("heaterOutput"), steamOutput = j.optBoolean("steamOutput"),
            outputsHardwareEnabled = j.optBoolean("outputsHardwareEnabled"),
            masterStop = j.optBoolean("masterStop"), pulseEnabled = j.optBoolean("pulseEnabled"),
            pulseWorkSec = j.optInt("pulseWorkSec",30), pulseRestSec = j.optInt("pulseRestSec",60),
            steamEnabled = j.optBoolean("steamEnabled"), chamberOffset = j.optDouble("chamberOffset"),
            steamOffset = j.optDouble("steamOffset"), chamberHysteresis = j.optDouble("chamberHysteresis",0.5),
            steamHysteresis = j.optDouble("steamHysteresis",0.5),
            steamLow = j.optDouble("steamLow",80.0), steamHigh = j.optDouble("steamHigh",80.5)
        )
    }

    suspend fun saveSettings(ip: String, params: Map<String,String>) = withContext(Dispatchers.IO) {
        val response = JSONObject(request(ip, "/api/settings", "POST", params))
        if (!response.optBoolean("saved", false)) {
            throw IOException("Контроллер не подтвердил сохранение настроек")
        }
    }
    suspend fun saveWiFi(ip: String, ssid: String, password: String) = withContext(Dispatchers.IO) {
        request(ip, "/api/wifi", "POST", mapOf("ssid" to ssid, "password" to password))
    }
    suspend fun setProgram(ip: String, program: String, target: String? = null) = withContext(Dispatchers.IO) {
        val params = mutableMapOf("program" to program)
        if (target != null) params["target"] = target
        request(ip, "/api/program", "POST", params)
    }
}
