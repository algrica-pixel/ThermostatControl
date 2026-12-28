package ru.algrica.thermostatcontrol

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitorJob: Job? = null
    @Volatile private var controllerIp = "192.168.4.1"

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        controllerIp = intent?.getStringExtra("ip") ?: controllerIp
        val ongoing = Notification.Builder(this, "monitor")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Автоматика для коптильни")
            .setContentText("Контроль связи и аварий активен")
            .setOngoing(true)
            .build()
        startForeground(100, ongoing)
        if (monitorJob == null) monitorJob = scope.launch {
            var wasConnected: Boolean? = null
            var chamberFault = false
            var steamFault = false
            var chamberReached = false
            var steamReached = false
            while (isActive) {
                try {
                    val s = ThermostatApi.getStatus(controllerIp)
                    if (wasConnected == false) sendNotice(this@MonitorService, "faults", 31,
                        "Связь восстановлена", "Контроллер снова доступен")
                    wasConnected = true
                    if (!s.sensorOk && !chamberFault) {
                        sendNotice(this@MonitorService, "faults", 32, "Ошибка датчика термокамеры", "ТЭНы отключены контроллером")
                        chamberFault = true
                    } else if (s.sensorOk) chamberFault = false
                    if (s.steamEnabled && !s.steamSensorOk && !steamFault) {
                        sendNotice(this@MonitorService, "faults", 33, "Ошибка датчика парогенератора", "Парогенератор отключён")
                        steamFault = true
                    } else if (s.steamSensorOk) steamFault = false
                    val chamberNow = s.temperature != null && s.targetHigh > 0 &&
                        s.temperature >= s.targetHigh && s.program != "Выключено"
                    if (chamberNow && !chamberReached) sendNotice(this@MonitorService, "chamber", 21,
                        "Температура термокамеры достигнута", s.temperature.toString() + " °C")
                    chamberReached = chamberNow
                    val steamNow = s.steamEnabled && s.steamTemperature != null && s.steamTemperature >= s.steamHigh
                    if (steamNow && !steamReached) sendNotice(this@MonitorService, "steam", 22,
                        "Температура парогенератора достигнута", s.steamTemperature.toString() + " °C")
                    steamReached = steamNow
                } catch (_: Exception) {
                    if (wasConnected != false) sendNotice(this@MonitorService, "faults", 34,
                        "Потеряна связь с контроллером", "Проверь Wi-Fi и питание ESP8266")
                    wasConnected = false
                }
                delay(5000)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
