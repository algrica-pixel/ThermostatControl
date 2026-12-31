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
            // Для парогенератора уведомляем при пересечении нижней уставки сверху вниз.
            // Первый замер только задаёт исходную точку и сам по себе уведомление не вызывает.
            var previousSteamTemperature: Double? = null
            while (isActive) {
                try {
                    val s = ThermostatApi.getStatus(controllerIp)
                    wasConnected = true
                    if (!s.sensorOk && !chamberFault) {
                        sendNotice(this@MonitorService, "chamber_fault", 32, "Ошибка датчика термокамеры", "ТЭНы отключены контроллером")
                        chamberFault = true
                    } else if (s.sensorOk) chamberFault = false
                    if (s.steamEnabled && !s.steamSensorOk && !steamFault) {
                        sendNotice(this@MonitorService, "steam_fault", 33, "Ошибка датчика парогенератора", "Парогенератор отключён")
                        steamFault = true
                    } else if (s.steamSensorOk) steamFault = false
                    val chamberNow = s.temperature != null && s.targetHigh > 0 &&
                        s.temperature >= s.targetHigh && s.program != "Выключено"
                    if (chamberNow && !chamberReached) sendNotice(this@MonitorService, "chamber", 21,
                        "Температура термокамеры достигнута", s.temperature.toString() + " °C")
                    chamberReached = chamberNow
                    val currentSteamTemperature = s.steamTemperature
                    if (!s.steamEnabled || !s.steamSensorOk || currentSteamTemperature == null) {
                        previousSteamTemperature = null
                    } else {
                        val previous = previousSteamTemperature
                        // Срабатывание только при охлаждении: было выше нижней уставки,
                        // стало равно ей или ниже. Рост температуры уведомление не вызывает.
                        if (previous != null && previous > s.steamLow && currentSteamTemperature <= s.steamLow) {
                            sendNotice(this@MonitorService, "steam", 22,
                                "Парогенератор остыл до заданной температуры",
                                currentSteamTemperature.toString() + " °C")
                        }
                        previousSteamTemperature = currentSteamTemperature
                    }
                } catch (_: Exception) {
                    if (wasConnected != false) sendNotice(this@MonitorService, "connection_lost", 34,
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
