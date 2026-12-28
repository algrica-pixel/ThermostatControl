package ru.algrica.thermostatcontrol

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val Navy = Color(0xFF061A35)
private val Panel = Color(0xFF102E55)
private val Green = Color(0xFF35E51B)
private val Blue = Color(0xFF087BFF)
private val White = Color(0xFFF7FAFF)
private val Muted = Color(0xFFB8C9E0)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createChannels()
        startForegroundService(Intent(this, MonitorService::class.java).putExtra("ip", "192.168.4.1"))
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7001)
        }
        setContent { ThermostatScreen() }
    }
    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel("monitor", "Контроль коптильни", NotificationManager.IMPORTANCE_LOW))
            manager.createNotificationChannel(NotificationChannel("chamber", "Тэны: температура достигнута", NotificationManager.IMPORTANCE_HIGH))
            manager.createNotificationChannel(NotificationChannel("steam", "Парогенератор: температура достигнута", NotificationManager.IMPORTANCE_HIGH))
            manager.createNotificationChannel(NotificationChannel("faults", "Аварии и связь", NotificationManager.IMPORTANCE_HIGH))
        }
    }
}

internal fun sendNotice(context: Context, channel: String, id: Int, title: String, body: String) {
    if (Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val builder = Notification.Builder(context, channel)
    manager.notify(id, builder.setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle(title).setContentText(body).setAutoCancel(true).build())
}

@Composable
private fun ThermostatScreen() {
    val context = LocalContext.current
    var ip by remember { mutableStateOf("192.168.4.1") }
    var wifiSsid by remember { mutableStateOf("") }
    var wifiPassword by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<ThermostatStatus?>(null) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Ожидание подключения к контроллеру") }
    var busy by remember { mutableStateOf(false) }
    var pulse by remember { mutableStateOf(false) }
    var pulseWork by remember { mutableStateOf("30") }
    var pulseRest by remember { mutableStateOf("60") }
    var chamberOffset by remember { mutableStateOf("0.0") }
    var steamOffset by remember { mutableStateOf("0.0") }
    var chamberHyst by remember { mutableStateOf("0.5") }
    var steamHyst by remember { mutableStateOf("0.5") }
    var steamLow by remember { mutableStateOf("80.0") }
    var steamHigh by remember { mutableStateOf("80.5") }
    var steamEnabled by remember { mutableStateOf(false) }
    var showStopConfirm by remember { mutableStateOf(false) }
    val selectedProgram = status?.program ?: "Нет"
    val scope = rememberCoroutineScope()
    var settingsLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(status?.apIp) {
        if (!settingsLoaded) status?.let {
            pulse = it.pulseEnabled
            pulseWork = it.pulseWorkSec.toString()
            pulseRest = it.pulseRestSec.toString()
            chamberOffset = it.chamberOffset.toString()
            steamOffset = it.steamOffset.toString()
            chamberHyst = it.chamberHysteresis.toString()
            steamHyst = it.steamHysteresis.toString()
            steamLow = it.steamLow.toString()
            steamHigh = it.steamHigh.toString()
            steamEnabled = it.steamEnabled
            settingsLoaded = true
        }
    }

    fun runCommand(action: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                action()
                message = "Настройки сохранены"
                error = ""
                status = ThermostatApi.getStatus(ip)
            } catch (e: Exception) {
                error = e.message ?: "Ошибка запроса"
            } finally { busy = false }
        }
    }

    LaunchedEffect(ip) {
        context.startForegroundService(Intent(context, MonitorService::class.java).putExtra("ip", ip))
        var wasConnected: Boolean? = null
        var chamberReached = false
        var steamReached = false
        var chamberFaultSent = false
        var steamFaultSent = false
        while (true) {
            try {
                val fresh = ThermostatApi.getStatus(ip)
                status = fresh
                error = ""
                message = "Связь с контроллером установлена"
                if (wasConnected == false) sendNotice(context, "faults", 31, "Связь восстановлена", "Контроллер снова доступен")
                wasConnected = true
                if (!fresh.sensorOk && !chamberFaultSent) {
                    sendNotice(context, "faults", 32, "Ошибка датчика термокамеры", "ТЭНы отключены контроллером")
                    chamberFaultSent = true
                } else if (fresh.sensorOk) chamberFaultSent = false
                if (fresh.steamEnabled && !fresh.steamSensorOk && !steamFaultSent) {
                    sendNotice(context, "faults", 33, "Ошибка датчика парогенератора", "Парогенератор отключён")
                    steamFaultSent = true
                } else if (fresh.steamSensorOk) steamFaultSent = false
                val reached = fresh.temperature != null && fresh.targetHigh > 0 &&
                    fresh.temperature >= fresh.targetHigh && fresh.program != "Выключено"
                if (reached && !chamberReached) sendNotice(context, "chamber", 21, "Температура термокамеры достигнута",
                    fresh.temperature.toString() + " °C, задано до " + fresh.targetHigh + " °C")
                chamberReached = reached
                val steamNowReached = fresh.steamEnabled && fresh.steamTemperature != null &&
                    fresh.steamTemperature >= fresh.steamHigh
                if (steamNowReached && !steamReached) sendNotice(context, "steam", 22, "Температура парогенератора достигнута",
                    fresh.steamTemperature.toString() + " °C")
                steamReached = steamNowReached
            } catch (e: Exception) {
                error = e.message ?: "Нет связи"
                message = "Контроллер недоступен"
                if (wasConnected != false) sendNotice(context, "faults", 34, "Потеряна связь с контроллером", "Проверь Wi-Fi и питание ESP8266")
                wasConnected = false
            }
            delay(2500)
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(background=Navy, surface=Panel, primary=Blue, onPrimary=White, onBackground=White, onSurface=White)) {
        Column(Modifier.fillMaxSize().background(Navy).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp),
                horizontalAlignment=Alignment.CenterHorizontally) {
                Text("Автоматика для коптильни", fontSize=23.sp, fontWeight=FontWeight.Bold, color=White)
                Text("algrica@yandex.ru", fontSize=14.sp, color=White)
            }

            Card(colors=CardDefaults.cardColors(containerColor=Panel)) {
                Column(Modifier.padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("ТЕКУЩАЯ ТЕМПЕРАТУРА", color=Muted, fontSize=12.sp)
                    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.SpaceBetween) {
                        Text(status?.temperature?.let { "%.2f °C".format(it) } ?: "-- °C", color=White, fontSize=40.sp, fontWeight=FontWeight.Bold)
                        Text(if(status?.sensorOk==true) "ДАТЧИК НОРМА" else "ОШИБКА ДАТЧИКА",
                            color=if(status?.sensorOk==true) Green else Color(0xFFFF7777))
                    }
                    Text("Программа: " + selectedProgram + " | " + (status?.targetLow ?: 0.0) + "–" + (status?.targetHigh ?: 0.0) + " °C", color=Muted)
                    Text("ТЭНы: " + if(status?.heaterOutput==true) "ВКЛ" else "ВЫКЛ", color=if(status?.heaterOutput==true) Green else Muted)
                    Text(if(status?.outputsHardwareEnabled==true) "Физические выходы разрешены настройкой прошивки"
                        else "Силовые выходы заблокированы в прошивке", color=Color(0xFFFFD27A))
                }
            }

            Card(colors=CardDefaults.cardColors(containerColor=Panel)) {
                Column(Modifier.padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("Программы", fontSize=21.sp, fontWeight=FontWeight.Bold)
                    ProgramRow("Отепление","45–45.5 °C",selectedProgram=="Отепление",busy) { runCommand { ThermostatApi.setProgram(ip,"heating") } }
                    ProgramRow("Обсушка","60–60.5 °C",selectedProgram=="Обсушка",busy) { runCommand { ThermostatApi.setProgram(ip,"drying") } }
                    ProgramRow("Копчение / Варка","80–80.5 °C",selectedProgram=="Копчение / Варка",busy) { runCommand { ThermostatApi.setProgram(ip,"smoking") } }
                    Text("Выбрана контроллером: " + selectedProgram, color=Green)
                }
            }

            Card(colors=CardDefaults.cardColors(containerColor=Panel)) {
                Column(Modifier.padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("Тэны", fontSize=22.sp, fontWeight=FontWeight.Bold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween, verticalAlignment=Alignment.CenterVertically) {
                        Text("Импульсный режим", color=White); Switch(pulse,{pulse=it})
                    }
                    if(pulse) {
                        NumberField("Время работы, сек",pulseWork,{pulseWork=it})
                        NumberField("Время отдыха, сек",pulseRest,{pulseRest=it})
                    }
                    NumberField("Коррекция датчика термокамеры, °C",chamberOffset,{chamberOffset=it})
                    NumberField("Гистерезис ТЭНов, °C",chamberHyst,{chamberHyst=it})
                }
            }

            Card(colors=CardDefaults.cardColors(containerColor=Panel)) {
                Column(Modifier.padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween, verticalAlignment=Alignment.CenterVertically) {
                        Text("Парогенератор", fontSize=21.sp, fontWeight=FontWeight.Bold); Switch(steamEnabled,{steamEnabled=it})
                    }
                    Text("Датчик: " + when {
                        status?.steamSensorOk==true -> "исправен"
                        status?.steamSensorFound==true -> "найден, нет корректного показания"
                        else -> "не найден"
                    }, color=if(status?.steamSensorOk==true) Green else Color(0xFFFFD27A))
                    Text("Температура: " + (status?.steamTemperature?.let { "%.2f °C".format(it) } ?: "--"), color=White)
                    NumberField("Включение, °C",steamLow,{steamLow=it})
                    NumberField("Отключение, °C",steamHigh,{steamHigh=it})
                    NumberField("Коррекция датчика парогенератора, °C",steamOffset,{steamOffset=it})
                    NumberField("Гистерезис парогенератора, °C",steamHyst,{steamHyst=it})
                    Text("Парогенератор работает независимо от выбранной программы термокамеры.", color=Muted, fontSize=12.sp)
                }
            }

            Button(enabled=!busy, modifier=Modifier.fillMaxWidth(), onClick={
                val params = mapOf(
                    "pulseEnabled" to pulse.toString(),
                    "pulseWorkSec" to (pulseWork.toIntOrNull() ?: 30).toString(),
                    "pulseRestSec" to (pulseRest.toIntOrNull() ?: 60).toString(),
                    "chamberOffset" to (chamberOffset.toFloatOrNull() ?: 0f).toString(),
                    "steamOffset" to (steamOffset.toFloatOrNull() ?: 0f).toString(),
                    "chamberHysteresis" to (chamberHyst.toFloatOrNull() ?: 0.5f).toString(),
                    "steamHysteresis" to (steamHyst.toFloatOrNull() ?: 0.5f).toString(),
                    "steamLow" to (steamLow.toFloatOrNull() ?: 80f).toString(),
                    "steamHigh" to (steamHigh.toFloatOrNull() ?: 80.5f).toString(),
                    "steamEnabled" to steamEnabled.toString())
                runCommand { ThermostatApi.saveSettings(ip,params) }
            }) { Text(if(busy) "СОХРАНЕНИЕ…" else "СОХРАНИТЬ НАСТРОЙКИ") }

            Button(onClick={showStopConfirm=true}, modifier=Modifier.fillMaxWidth().height(56.dp),
                colors=ButtonDefaults.buttonColors(containerColor=Color(0xFFE32636)), shape=RoundedCornerShape(14.dp)) {
                Text("ВЫКЛЮЧИТЬ НАГРЕВ",fontSize=18.sp,fontWeight=FontWeight.Bold)
            }
            if(showStopConfirm) AlertDialog(onDismissRequest={showStopConfirm=false},
                title={Text("Выключить нагрев?")}, text={Text("Контроллер остановит программу и оба выхода.")},
                confirmButton={Button(onClick={runCommand { ThermostatApi.setProgram(ip,"off") };showStopConfirm=false},
                    colors=ButtonDefaults.buttonColors(containerColor=Color(0xFFE32636))) { Text("Да, выключить") }},
                dismissButton={TextButton(onClick={showStopConfirm=false}) { Text("Отмена") }},
                containerColor=Panel,titleContentColor=White,textContentColor=Muted)

            Card(colors=CardDefaults.cardColors(containerColor=Panel)) {
                Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("Уведомления",fontSize=20.sp,fontWeight=FontWeight.Bold)
                    Text("Отдельные каналы для ТЭНов, парогенератора и аварий. Звук каждого канала можно выбрать в настройках уведомлений Android.",color=Muted)
                    Button(onClick={
                        if(Build.VERSION.SDK_INT>=26) context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName).putExtra(Settings.EXTRA_CHANNEL_ID,"chamber"))
                    },modifier=Modifier.fillMaxWidth()) { Text("НАСТРОИТЬ ЗВУК УВЕДОМЛЕНИЙ ТЭНов") }
                    Button(onClick={
                        if(Build.VERSION.SDK_INT>=26) context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName).putExtra(Settings.EXTRA_CHANNEL_ID,"steam"))
                    },modifier=Modifier.fillMaxWidth()) { Text("НАСТРОИТЬ ЗВУК ПАРОГЕНЕРАТОРА") }
                }
            }

            Card(colors=CardDefaults.cardColors(containerColor=Panel)) {
                Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("Wi-Fi",fontSize=20.sp,fontWeight=FontWeight.Bold)
                    OutlinedTextField(ip,{ip=it},label={Text("IP контроллера")},modifier=Modifier.fillMaxWidth(),singleLine=true)
                    OutlinedTextField(wifiSsid,{wifiSsid=it},label={Text("Имя домашней сети")},modifier=Modifier.fillMaxWidth(),singleLine=true)
                    OutlinedTextField(wifiPassword,{wifiPassword=it},label={Text("Пароль домашней сети")},modifier=Modifier.fillMaxWidth(),
                        singleLine=true,visualTransformation=PasswordVisualTransformation())
                    Button(enabled=!busy && wifiSsid.isNotBlank() && (wifiPassword.isEmpty() || wifiPassword.length>=8),
                        onClick={runCommand { ThermostatApi.saveWiFi(ip,wifiSsid,wifiPassword);wifiPassword="" }},
                        modifier=Modifier.fillMaxWidth()) { Text("СОХРАНИТЬ WI-FI") }
                    Text("Точка доступа: " + (status?.ap ?: "Koptilnya") + " (" + (status?.apIp ?: "192.168.4.1") + ")",color=Muted)
                    Text("Домашняя сеть: " + if(status?.staConnected==true) "подключена (" + status?.staIp + ")" else "не подключена",color=Muted)
                    Text(message,color=Muted,fontSize=12.sp)
                    if(error.isNotBlank()) Text(error,color=Color(0xFFFF7777),fontSize=12.sp)
                    Text("Не вводи пароль домашней сети до настройки защищённого доступа к API контроллера.",color=Color(0xFFFFD27A),fontSize=12.sp)
                }
            }
            Text("Версия приложения 1.0. Контроллер сохраняет настройки в EEPROM. При ошибке датчика соответствующий выход отключается.",
                color=Muted,fontSize=12.sp)
        }
    }
}

@Composable
private fun NumberField(label:String,value:String,onChange:(String)->Unit) {
    OutlinedTextField(value,onChange,label={Text(label)},modifier=Modifier.fillMaxWidth(),singleLine=true)
}

@Composable
private fun ProgramRow(name:String,range:String,selected:Boolean,enabled:Boolean,onClick:()->Unit) {
    OutlinedButton(onClick=onClick,enabled=enabled,modifier=Modifier.fillMaxWidth(),
        colors=ButtonDefaults.outlinedButtonColors(containerColor=if(selected) Color(0xFF174B39) else Color.Transparent)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text(name,color=White); Text(range,color=Muted); Text(if(selected) "Выбрано" else "Выбрать",color=Green)
        }
    }
}
