package ru.algrica.thermostatcontrol

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
            manager.createNotificationChannel(NotificationChannel("chamber_fault", "Авария датчика термокамеры", NotificationManager.IMPORTANCE_HIGH))
            manager.createNotificationChannel(NotificationChannel("steam_fault", "Авария датчика парогенератора", NotificationManager.IMPORTANCE_HIGH))
            manager.createNotificationChannel(NotificationChannel("connection_lost", "Потеря связи", NotificationManager.IMPORTANCE_HIGH))
        }
    }
}

internal fun sendNotice(context: Context, channel: String, id: Int, title: String, body: String) {
    if (Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val preferences = context.getSharedPreferences("notification_sounds", Context.MODE_PRIVATE)
    if (channel == "chamber" && !preferences.getBoolean("notify_chamber_enabled", true)) return
    if (channel == "steam" && !preferences.getBoolean("notify_steam_enabled", true)) return
    val selected = preferences.getString(channel, null)
    val soundUri = when {
        selected == null -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        selected.isEmpty() -> null
        else -> Uri.parse(selected)
    }
    val actualChannel = if (Build.VERSION.SDK_INT >= 26 && (channel == "chamber" || channel == "steam" || ((channel == "chamber_fault" || channel == "steam_fault") && selected != null) || (channel == "connection_lost" && selected != null))) {
        val channelId = channel + "_" + (selected ?: "default").hashCode().toUInt().toString(16)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(channelId) == null) {
            val name = when (channel) {
                "chamber" -> "Уведомления термокамеры"
                "steam" -> "Уведомления парогенератора"
                "chamber_fault" -> "Авария датчика термокамеры"
                "steam_fault" -> "Авария датчика парогенератора"
                else -> "Потеря связи"
            }
            val notificationChannel = NotificationChannel(channelId, name, NotificationManager.IMPORTANCE_HIGH)
            notificationChannel.setSound(soundUri, AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            manager.createNotificationChannel(notificationChannel)
        }
        channelId
    } else channel
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    manager.notify(id, Notification.Builder(context, actualChannel)
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle(title).setContentText(body).setAutoCancel(true).build())
}

@Composable
private fun ThermostatScreen() {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val preferences = remember { context.getSharedPreferences("notification_sounds", Context.MODE_PRIVATE) }
    var page by remember { mutableStateOf("main") }
    var ip by remember { mutableStateOf(preferences.getString("controller_ip", "192.168.4.1") ?: "192.168.4.1") }
    var wifiSsid by remember { mutableStateOf("") }
    var wifiPassword by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<ThermostatStatus?>(null) }
    var error by remember { mutableStateOf("") }
    var settingsError by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Ожидание подключения к контроллеру") }
    var busy by remember { mutableStateOf(false) }
    var savingSettings by remember { mutableStateOf(false) }
    var pulse by remember { mutableStateOf(false) }
    var pulseWork by remember { mutableStateOf("30") }
    var pulseRest by remember { mutableStateOf("60") }
    var chamberOffset by remember { mutableStateOf("0.0") }
    var steamOffset by remember { mutableStateOf("0.0") }
    var chamberHyst by remember { mutableStateOf("0.5") }
    var steamLow by remember { mutableStateOf("80.0") }
    var steamHigh by remember { mutableStateOf("80.5") }
    var steamTarget by remember { mutableStateOf("80.0") }
    var steamHysteresis by remember { mutableStateOf("0.5") }
    var steamEnabled by remember { mutableStateOf(false) }
    var manualTarget by remember { mutableStateOf("70.0") }
    var showStopConfirm by remember { mutableStateOf(false) }
    var settingsLoaded by remember { mutableStateOf(false) }
    var chamberSound by remember { mutableStateOf(preferences.getString("chamber", null)) }
    var steamSound by remember { mutableStateOf(preferences.getString("steam", null)) }
    var chamberFaultSound by remember { mutableStateOf(preferences.getString("chamber_fault", null)) }
    var steamFaultSound by remember { mutableStateOf(preferences.getString("steam_fault", null)) }
    var connectionSound by remember { mutableStateOf(preferences.getString("connection_lost", null)) }
    var chamberNotifications by remember { mutableStateOf(preferences.getBoolean("notify_chamber_enabled", true)) }
    var steamNotifications by remember { mutableStateOf(preferences.getBoolean("notify_steam_enabled", true)) }
    var pickingSound by remember { mutableStateOf("chamber") }
    val selectedProgram = status?.program ?: "Нет"
    // Аварийный фон включается при потере связи или ошибке любого датчика.
    val alarmActive = error.isNotBlank() || status?.sensorOk == false || status?.steamSensorOk == false
    val screenBackground = if (alarmActive) Color(0xFFFFDADA) else Navy
    val scope = rememberCoroutineScope()

    val soundPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val uri = if (Build.VERSION.SDK_INT >= 33) {
                result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            }
            val value = uri?.toString() ?: ""
            preferences.edit().putString(pickingSound, value).apply()
            when (pickingSound) {
                "chamber" -> chamberSound = value
                "steam" -> steamSound = value
                "chamber_fault" -> chamberFaultSound = value
                "steam_fault" -> steamFaultSound = value
                "connection_lost" -> connectionSound = value
            }
        }
    }

    val audioFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val uri = result.data?.data
            if (uri != null) {
                try {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) { }
                val value = uri.toString()
                preferences.edit().putString(pickingSound, value).apply()
                when (pickingSound) {
                    "chamber" -> chamberSound = value
                    "steam" -> steamSound = value
                    "chamber_fault" -> chamberFaultSound = value
                    "steam_fault" -> steamFaultSound = value
                    "connection_lost" -> connectionSound = value
                }
            }
        }
    }
    fun chooseAudioFile(key: String) {
        pickingSound = key
        audioFilePicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        })
    }

    fun runCommand(action: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            message = "Выполняется команда контроллера…"
            error = ""
            try {
                action()
                status = ThermostatApi.getStatus(ip)
                message = "Команда выполнена. Связь с контроллером установлена"
            } catch (e: Exception) {
                error = e.message ?: "Ошибка запроса"
                message = "Не удалось выполнить команду"
            } finally { busy = false }
        }
    }

    fun runProgramCommand(program: String, expectedProgram: String) {
        runCommand {
            ThermostatApi.setProgram(ip, program)
            val confirmed = ThermostatApi.getStatus(ip)
            status = confirmed
            if (confirmed.program != expectedProgram) {
                throw IllegalStateException(
                    "Контроллер не подтвердил запуск «" + expectedProgram + "». Сейчас: «" + confirmed.program + "»"
                )
            }
        }
    }

    LaunchedEffect(status?.apIp) {
        if (!settingsLoaded) status?.let {
            pulse = it.pulseEnabled
            pulseWork = it.pulseWorkSec.toString()
            pulseRest = it.pulseRestSec.toString()
            chamberOffset = it.chamberOffset.toString()
            steamOffset = it.steamOffset.toString()
            chamberHyst = it.chamberHysteresis.toString()
            steamLow = it.steamLow.toString()
            steamHigh = it.steamHigh.toString()
            steamTarget = it.steamLow.toString()
            steamHysteresis = it.steamHysteresis.toString()
            steamEnabled = it.steamEnabled
            manualTarget = it.manualTarget.toString()
            settingsLoaded = true
        }
    }

    LaunchedEffect(ip) {
        preferences.edit().putString("controller_ip", ip).apply()
        context.startForegroundService(Intent(context, MonitorService::class.java).putExtra("ip", ip))
        while (true) {
            try {
                status = ThermostatApi.getStatus(ip)
                error = ""
                message = "Связь с контроллером установлена"
            } catch (e: Exception) {
                error = e.message ?: "Нет связи"
                message = "Контроллер недоступен"
            }
            delay(2500)
        }
    }

    LaunchedEffect(status?.staConnected, status?.staIp) {
        val homeIp = status?.staIp.orEmpty()
        if (status?.staConnected == true && homeIp.isNotBlank() && ip != homeIp) {
            ip = homeIp
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(background=screenBackground, surface=Panel, primary=Blue, onPrimary=White, onBackground=White, onSurface=White)) {
        Column(Modifier.fillMaxSize().background(screenBackground).navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp),
                horizontalAlignment=Alignment.CenterHorizontally) {
                Text("Автоматика для коптильни", fontSize=23.sp, fontWeight=FontWeight.Bold, color=White)
                Text("algrica@yandex.ru", fontSize=14.sp, color=White)
            }
            if (page == "main") {
                Button(enabled=!busy, onClick={showStopConfirm=true}, modifier=Modifier.fillMaxWidth().height(56.dp),
                    colors=ButtonDefaults.buttonColors(containerColor=Color(0xFFE32636)), shape=RoundedCornerShape(14.dp)) {
                    Text("ВЫКЛЮЧИТЬ НАГРЕВ",fontSize=18.sp,fontWeight=FontWeight.Bold)
                }
                if(showStopConfirm) AlertDialog(onDismissRequest={showStopConfirm=false},
                    title={Text("Выключить нагрев?")}, text={Text("Контроллер остановит программу ТЭНов. Парогенератор управляется отдельно.")},
                    confirmButton={Button(onClick={runCommand { ThermostatApi.setProgram(ip,"off") };showStopConfirm=false},
                        colors=ButtonDefaults.buttonColors(containerColor=Color(0xFFE32636))) { Text("Да, выключить") }},
                    dismissButton={TextButton(onClick={showStopConfirm=false}) { Text("Отмена") }},
                    containerColor=Panel,titleContentColor=White,textContentColor=Muted)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF12345D)),
                    shape = RoundedCornerShape(22.dp),
                    border = androidx.compose.foundation.BorderStroke(1.5.dp, Color(0xFFB7D7F7))
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text(
                            "ТЕКУЩАЯ ТЕМПЕРАТУРА В ТЕРМОКАМЕРЕ",
                            color = Muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                status?.temperature?.let { "%.2f °C".format(it) } ?: "-- °C",
                                color = White,
                                fontSize = 40.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                            Text(
                                if (status?.sensorOk == true) "ДАТЧИК ИСПРАВЕН" else "ОШИБКА ДАТЧИКА",
                                color = if (status?.sensorOk == true) Green else Color(0xFFFF7777),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.End
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                Modifier.weight(1.15f),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(Modifier.fillMaxWidth().height(54.dp), contentAlignment = Alignment.CenterStart) {
                                    Text("Выбранная программа", color = White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                                Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.CenterStart) {
                                    Text("ТЭНЫ", color = White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                            }
                            Column(
                                Modifier.weight(0.85f),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth().height(54.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color.Transparent,
                                    border = androidx.compose.foundation.BorderStroke(2.dp, Color(0xFFB7D7F7))
                                ) {
                                    Column(
                                        Modifier.fillMaxSize().padding(horizontal = 4.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            selectedProgram,
                                            color = Muted,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1
                                        )
                                        Text(
                                            "%.1f – %.1f °C".format(
                                                status?.targetLow ?: 0.0,
                                                status?.targetHigh ?: 0.0
                                            ),
                                            color = Muted,
                                            fontSize = 12.sp,
                                            maxLines = 1
                                        )
                                    }
                                }
                                OutputStatusBox(status?.heaterOutput == true, busy, "ТЭНЫ")
                            }
                        }
                    }
                }
                Text(message, color=Muted, fontSize=12.sp)
                if (error.isNotBlank()) Text(error, color=Color(0xFFFF7777), fontSize=12.sp)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF6E9BCB))
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("Уведомления", fontSize=20.sp, fontWeight=FontWeight.Bold)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween, verticalAlignment=Alignment.CenterVertically) {
                            Text("Достигнута заданная температура в термокамере", modifier=Modifier.weight(1f), color=White)
                            Switch(checked=chamberNotifications, onCheckedChange={
                                chamberNotifications=it
                                preferences.edit().putBoolean("notify_chamber_enabled",it).apply()
                            })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween, verticalAlignment=Alignment.CenterVertically) {
                            Text("Достигнута заданная температура в парогенераторе", modifier=Modifier.weight(1f), color=White)
                            Switch(checked=steamNotifications, onCheckedChange={
                                steamNotifications=it
                                preferences.edit().putBoolean("notify_steam_enabled",it).apply()
                            })
                        }
                    }
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF6E9BCB))
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("Программы", fontSize=21.sp, fontWeight=FontWeight.Bold)
                        ProgramRow("Отепление",selectedProgram=="Отепление",!busy) {
                            runProgramCommand("heating", "Отепление")
                        }
                        ProgramRow("Обсушка",selectedProgram=="Обсушка",!busy) {
                            runProgramCommand("drying", "Обсушка")
                        }
                        ProgramRow("Копчение / Варка",selectedProgram=="Копчение / Варка",!busy) {
                            runProgramCommand("smoking", "Копчение / Варка")
                        }
                    }
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF6E9BCB))
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("Ручная настройка температуры в термокамере", fontSize=20.sp, fontWeight=FontWeight.Bold)
                        NumberField("Заданная температура, °C (0–125)", manualTarget, { manualTarget=it },
                            modifier=Modifier.fillMaxWidth(0.68f).align(Alignment.CenterHorizontally),
                            valueFontSize = 22.sp, labelFontSize = 11.sp, centerValue = true)
                        Button(enabled=!busy && ((manualTarget.toFloatOrNull() ?: -1f) in 0f..125f),
                            modifier=Modifier.fillMaxWidth(),
                            onClick={ runCommand { ThermostatApi.setProgram(ip,"manual", "%.1f".format(java.util.Locale.US, manualTarget.toFloat())) } }) {
                            Text(if (selectedProgram == "Ручной режим") "ПРИМЕНИТЬ ТЕМПЕРАТУРУ" else "ЗАПУСТИТЬ РУЧНОЙ РЕЖИМ")
                        }
                        Text("Гистерезис ручного режима задаётся в настройках.", color=Muted, fontSize=12.sp)
                    }
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF16445A)),
                    shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(1.5.dp, Color(0xFF55B9B0))
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Парогенератор", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color(0xFFB9F0E8))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(if (steamEnabled) "Парогенератор включён" else "Парогенератор выключен", color = White)
                            Switch(
                                checked = steamEnabled,
                                onCheckedChange = { enabled ->
                                    if (!busy) scope.launch {
                                        busy = true
                                        error = ""
                                        message = "Изменение состояния парогенератора…"
                                        try {
                                            ThermostatApi.saveSettings(ip, mapOf("steamEnabled" to enabled.toString()))
                                            val confirmed = ThermostatApi.getStatus(ip)
                                            steamEnabled = confirmed.steamEnabled
                                            status = confirmed
                                            message = if (confirmed.steamEnabled) "Парогенератор включён" else "Парогенератор выключен"
                                        } catch (e: Exception) {
                                            error = e.message ?: "Не удалось изменить состояние парогенератора"
                                            message = "Ошибка управления парогенератором"
                                        } finally {
                                            busy = false
                                        }
                                    }
                                },
                                enabled = !busy
                            )
                        }
                        NumberField(
                            "Заданная температура парогенератора, °C",
                            steamTarget,
                            { steamTarget = it },
                            modifier = Modifier.fillMaxWidth(0.72f).align(Alignment.CenterHorizontally),
                            valueFontSize = 22.sp,
                            labelFontSize = 11.sp,
                            centerValue = true
                        )
                        Button(
                            enabled = !busy && (steamTarget.trim().replace(',', '.').toFloatOrNull() ?: -1f) in 0f..120f,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                val target = steamTarget.trim().replace(',', '.').toFloatOrNull()
                                val hysteresis = steamHysteresis.trim().replace(',', '.').toFloatOrNull()
                                if (target == null || hysteresis == null || hysteresis !in 0.1f..125.0f ||
                                    target !in 0f..120f || target + hysteresis > 125f) {
                                    error = "Задай температуру от 0 до 120 °C и гистерезис от 0,1 до 125 °C. Температура отключения не должна превышать 125 °C."
                                } else {
                                    runCommand {
                                        val low = target
                                        val high = target + hysteresis
                                        ThermostatApi.saveSettings(ip, mapOf(
                                            "steamLow" to low.toString(),
                                            "steamHigh" to high.toString(),
                                            "steamHysteresis" to hysteresis.toString()
                                        ))
                                        val confirmed = ThermostatApi.getStatus(ip)
                                        if (kotlin.math.abs(confirmed.steamLow - low) > 0.05 ||
                                            kotlin.math.abs(confirmed.steamHigh - high) > 0.05) {
                                            throw IllegalStateException("Контроллер не подтвердил заданную температуру парогенератора.")
                                        }
                                        steamTarget = low.toString()
                                        status = confirmed
                                    }
                                }
                            }
                        ) { Text("ЗАДАТЬ ТЕМПЕРАТУРУ") }
                        Text("Датчик: " + when {
                            status?.steamSensorOk == true -> "исправен"
                            status?.steamSensorFound == true -> "найден, нет корректного показания"
                            else -> "не найден"
                        }, color = if (status?.steamSensorOk == true) Green else Color(0xFFFFD27A))
                        Text("Текущая температура: " + (status?.steamTemperature?.let { "%.2f °C".format(it) } ?: "-- °C"),
                            color = White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text("Выход: " + if (status?.steamOutput == true) "ВКЛ" else "ВЫКЛ",
                            color = if (status?.steamOutput == true) Green else Muted)
                    }
                }
                Button(enabled=!busy, onClick={page="settings"}, modifier=Modifier.fillMaxWidth().height(56.dp),
                    colors=ButtonDefaults.buttonColors(containerColor=Blue), shape=RoundedCornerShape(14.dp)) {
                    Text("НАСТРОЙКИ",fontSize=18.sp,fontWeight=FontWeight.Bold)
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween, verticalAlignment=Alignment.CenterVertically) {
                    Text("Настройки", fontSize=22.sp, fontWeight=FontWeight.Bold)
                    Spacer(Modifier.width(1.dp))
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF6E9BCB))
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("Настройка импульсного режима нагрева термокамеры и коррекция показаний датчика температуры термокамеры", fontSize=16.sp, fontWeight=FontWeight.Bold)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween, verticalAlignment=Alignment.CenterVertically) {
                            Text("Импульсный режим"); Switch(pulse,{pulse=it})
                        }
                        if(pulse) {
                            NumberField("Время работы, сек (5–600)",pulseWork,{pulseWork=it})
                            NumberField("Время отдыха, сек (5–600)",pulseRest,{pulseRest=it})
                        }
                        NumberField("Коррекция датчика термокамеры, °C",chamberOffset,{chamberOffset=it})
                        NumberField("Гистерезис ТЭНов, °C",chamberHyst,{chamberHyst=it})
                    }
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF6E9BCB))
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween, verticalAlignment=Alignment.CenterVertically) {
                            Text("Парогенератор", fontSize=21.sp, fontWeight=FontWeight.Bold)
                        }
                        NumberField("Коррекция датчика парогенератора, °C",steamOffset,{steamOffset=it})
                        NumberField("Гистерезис парогенератора, °C",steamHysteresis,{steamHysteresis=it})
                        Text("Гистерезис задаёт разницу между температурой включения и отключения. Допустимо 0,1–125 °C. Температура отключения не должна превышать 125 °C.", color=Muted, fontSize=12.sp)
                    }
                }
                Card(Modifier.fillMaxWidth(), colors=CardDefaults.cardColors(containerColor=Panel)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("Звуки уведомлений",fontSize=20.sp,fontWeight=FontWeight.Bold)
                        SoundPickerRow("Тэны", chamberSound, {
                            pickingSound="chamber"
                            soundPicker.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE,RingtoneManager.TYPE_NOTIFICATION)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE,"Звук уведомления ТЭНов")
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT,true)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT,true))
                        }, context, { chooseAudioFile("chamber") })
                        SoundPickerRow("Парогенератор", steamSound, {
                            pickingSound="steam"
                            soundPicker.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE,RingtoneManager.TYPE_NOTIFICATION)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE,"Звук уведомления парогенератора")
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT,true)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT,true))
                        }, context, { chooseAudioFile("steam") })
                        SoundPickerRow("Авария датчика термокамеры", chamberFaultSound, {
                            pickingSound="chamber_fault"
                            soundPicker.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE,RingtoneManager.TYPE_NOTIFICATION)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE,"Звук аварии датчика термокамеры")
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT,true)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT,true))
                        }, context, { chooseAudioFile("chamber_fault") })
                        SoundPickerRow("Авария датчика парогенератора", steamFaultSound, {
                            pickingSound="steam_fault"
                            soundPicker.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE,RingtoneManager.TYPE_NOTIFICATION)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE,"Звук аварии датчика парогенератора")
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT,true)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT,true))
                        }, context, { chooseAudioFile("steam_fault") })
                        SoundPickerRow("Потеря связи с контроллером", connectionSound, {
                            pickingSound="connection_lost"
                            soundPicker.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE,RingtoneManager.TYPE_NOTIFICATION)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE,"Звук потери связи")
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT,true)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT,true))
                        }, context, { chooseAudioFile("connection_lost") })
                    }
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF6E9BCB))
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("Wi-Fi контроллера",fontSize=20.sp,fontWeight=FontWeight.Bold)
                        OutlinedTextField(wifiSsid,{wifiSsid=it},label={Text("Имя домашней сети")},modifier=Modifier.fillMaxWidth(),singleLine=true)
                        OutlinedTextField(wifiPassword,{wifiPassword=it},label={Text("Пароль домашней сети")},modifier=Modifier.fillMaxWidth(),
                            singleLine=true,visualTransformation=PasswordVisualTransformation())
                        Button(enabled=!busy && wifiSsid.isNotBlank() && (wifiPassword.isEmpty() || wifiPassword.length>=8),
                            onClick={runCommand { ThermostatApi.saveWiFi(ip,wifiSsid,wifiPassword);wifiPassword="" }},
                            modifier=Modifier.fillMaxWidth()) { Text("СОХРАНИТЬ WI-FI") }
                        Text("Точка доступа: " + (status?.ap ?: "Koptilnya") + " (" + (status?.apIp ?: "192.168.4.1") + ")",color=Muted)
                        Text("Домашняя сеть: " + if(status?.staConnected==true) "подключена (" + status?.staIp + ")" else "не подключена",color=Muted)
                        Text("После подключения контроллера к домашней сети приложение автоматически переключится на его домашний IP. Подключи телефон к той же сети Wi-Fi.",color=Muted,fontSize=12.sp)
                        Text("Важно: API контроллера не защищён паролем. Не открывай доступ к нему из интернета и не настраивай проброс портов на роутере.",color=Color(0xFFFFD27A),fontSize=12.sp)
                    }
                }
                Button(
                    enabled = !savingSettings,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    onClick = {
                        // Immediately acknowledge the tap before validation or network work.
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        savingSettings = true
                        error = ""
                        settingsError = ""
                        message = "Нажатие зарегистрировано. Проверка настроек…"
                        val target = steamTarget.trim().replace(',', '.').toFloatOrNull()
                        val hysteresis = steamHysteresis.trim().replace(',', '.').toFloatOrNull()
                        scope.launch {
                            try {
                                when {
                                    target == null || target !in 0f..120f ->
                                        throw IllegalArgumentException("Заданная температура парогенератора должна быть от 0 до 120 °C.")
                                    hysteresis == null || hysteresis !in 0.1f..125.0f ->
                                        throw IllegalArgumentException("Гистерезис парогенератора должен быть от 0,1 до 125 °C.")
                                    target + hysteresis > 125f ->
                                        throw IllegalArgumentException("Температура отключения не должна превышать 125 °C.")
                                }
                                message = "Сохранение настроек на контроллере…"
                                val params = mapOf(
                                    "pulseEnabled" to pulse.toString(),
                                    "pulseWorkSec" to (pulseWork.toIntOrNull() ?: 30).toString(),
                                    "pulseRestSec" to (pulseRest.toIntOrNull() ?: 60).toString(),
                                    "chamberOffset" to (chamberOffset.replace(',', '.').toFloatOrNull() ?: 0f).toString(),
                                    "steamOffset" to (steamOffset.replace(',', '.').toFloatOrNull() ?: 0f).toString(),
                                    "chamberHysteresis" to (chamberHyst.replace(',', '.').toFloatOrNull() ?: 0.5f).toString(),
                                    "steamLow" to target!!.toString(),
                                    "steamHigh" to (target!! + hysteresis!!).toString(),
                                    "steamHysteresis" to hysteresis!!.toString(),
                                    "steamEnabled" to steamEnabled.toString()
                                )
                                ThermostatApi.saveSettings(ip, params)
                                val saved = ThermostatApi.getStatus(ip)
                                if (kotlin.math.abs(saved.steamLow - target!!) > 0.05 ||
                                    kotlin.math.abs(saved.steamHigh - (target!! + hysteresis!!)) > 0.05) {
                                    throw IllegalStateException("Контроллер не подтвердил сохранение настроек парогенератора. Проверь связь и повтори попытку.")
                                }
                                status = saved
                                message = "Настройки сохранены"
                                page = "main"
                            } catch (e: Exception) {
                                val detail = e.message?.takeIf { it.isNotBlank() }
                                    ?: "${e.javaClass.simpleName}: ${e.toString()}"
                                settingsError = "Причина ошибки: $detail"
                                message = "Ошибка сохранения настроек"
                            } finally {
                                savingSettings = false
                            }
                        }
                    }
                ) {
                    Text(if (savingSettings) "СОХРАНЕНИЕ…" else "СОХРАНИТЬ НАСТРОЙКИ")
                }
                Text(message,color=Muted,fontSize=12.sp)
                if(settingsError.isNotBlank()) Text(settingsError,color=Color(0xFFFF7777),fontSize=14.sp,fontWeight=FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun SoundPickerRow(label: String, selected: String?, onChooseSystem: () -> Unit, context: Context, onChooseFile: () -> Unit) {
    val title = when {
        selected == null -> "Системный звук по умолчанию"
        selected.isEmpty() -> "Без звука"
        else -> RingtoneManager.getRingtone(context, Uri.parse(selected))?.getTitle(context) ?: "Выбранный аудиофайл"
    }
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text(label, color=White)
        Text(title, color=Muted, fontSize=13.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(onClick=onChooseSystem, modifier=Modifier.weight(1f)) { Text("СИСТЕМНЫЙ") }
            Button(onClick=onChooseFile, modifier=Modifier.weight(1f)) { Text("МОЙ ФАЙЛ") }
        }
        OutlinedButton(onClick={
            val uri = when {
                selected == null -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                selected.isEmpty() -> null
                else -> Uri.parse(selected)
            }
            if (uri != null) RingtoneManager.getRingtone(context,uri)?.play()
        }, modifier=Modifier.fillMaxWidth()) { Text("ПРОСЛУШАТЬ") }
    }
}

@Composable
private fun NumberField(
    label:String,
    value:String,
    onChange:(String)->Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    valueFontSize: androidx.compose.ui.unit.TextUnit = 16.sp,
    labelFontSize: androidx.compose.ui.unit.TextUnit = 14.sp,
    centerValue: Boolean = false
) {
    OutlinedTextField(
        value, onChange,
        label = { Text(label, fontSize = labelFontSize) },
        modifier = modifier,
        singleLine = true,
        textStyle = LocalTextStyle.current.copy(
            fontSize = valueFontSize,
            textAlign = if (centerValue) TextAlign.Center else TextAlign.Start
        )
    )
}

@Composable
private fun OutputStatusBox(enabled: Boolean, busy: Boolean, label: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(Color.Transparent, RoundedCornerShape(12.dp))
            .then(Modifier)
            .padding(0.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(12.dp),
            color = Color.Transparent,
            border = androidx.compose.foundation.BorderStroke(2.dp, Color(0xFFB7D7F7))
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    if (enabled) "ВКЛ" else "ВЫКЛ",
                    color = if (enabled) Green else Muted,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun ProgramRow(name:String,selected:Boolean,enabled:Boolean,onClick:()->Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) Color(0xFF174B39) else Blue,
            contentColor = White,
            disabledContainerColor = Panel,
            disabledContentColor = Muted
        )
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(name, color = White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(if (selected) "Выбрано" else "Выбрать", color = Green)
        }
    }
}

// Keep the Compose screen clear of system navigation and the on-screen keyboard.
