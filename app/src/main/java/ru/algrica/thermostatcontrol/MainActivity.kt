package ru.algrica.thermostatcontrol

import android.os.Bundle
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
        setContent { ThermostatScreen() }
    }
}

@Composable
private fun ThermostatScreen() {
    var ip by remember { mutableStateOf("192.168.4.1") }
    var wifiSsid by remember { mutableStateOf("") }
    var wifiPassword by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<ThermostatStatus?>(null) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Ожидание подключения к контроллеру") }
    var busy by remember { mutableStateOf(false) }
    var pulse by remember { mutableStateOf(true) }
    var heaterOn by remember { mutableStateOf(false) }
    var steamOn by remember { mutableStateOf(false) }
    var workSeconds by remember { mutableIntStateOf(30) }
    var restSeconds by remember { mutableIntStateOf(60) }
    var steamOnTemp by remember { mutableStateOf("80.0") }
    var steamOffTemp by remember { mutableStateOf("80.5") }
    var selectedProgram by remember { mutableStateOf("Нет") }
    var showStopConfirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(ip) {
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

    fun runCommand(action: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                action()
                message = "Команда отправлена"
                error = ""
                delay(700)
                status = ThermostatApi.getStatus(ip)
            } catch (e: Exception) {
                error = e.message ?: "Ошибка запроса"
            } finally {
                busy = false
            }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        background = Navy, surface = Panel, primary = Blue, onPrimary = White,
        onBackground = White, onSurface = White
    )) {
        Column(
            Modifier.fillMaxSize().background(Navy).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Автоматика для коптильни", fontSize = 23.sp, fontWeight = FontWeight.Bold, color = White)
                Text("algrica@yandex.ru", fontSize = 14.sp, color = White)
            }

            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("НАСТРОЙКИ WI-FI", color = White, fontWeight = FontWeight.Bold)
                    Text("Подключи телефон к точке доступа Koptilnya.", color = Muted)
                    OutlinedTextField(
                        value = ip, onValueChange = { ip = it },
                        label = { Text("Адрес контроллера") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    OutlinedTextField(
                        value = wifiSsid, onValueChange = { wifiSsid = it },
                        label = { Text("Имя домашней сети Wi-Fi") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    OutlinedTextField(
                        value = wifiPassword, onValueChange = { wifiPassword = it },
                        label = { Text("Пароль домашней сети") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        visualTransformation = PasswordVisualTransformation()
                    )
                    Button(
                        enabled = !busy && wifiSsid.isNotBlank() &&
                            (wifiPassword.isEmpty() || wifiPassword.length >= 8),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            runCommand {
                                ThermostatApi.saveWiFi(ip, wifiSsid.trim(), wifiPassword)
                                wifiPassword = ""
                            }
                        }
                    ) { Text(if (busy) "Подождите…" else "Сохранить и подключить") }
                    Text("Точка доступа: ${status?.ap ?: "Koptilnya"} (${status?.apIp ?: "192.168.4.1"})", color = Muted)
                    Text(
                        "Домашняя сеть: " + if (status?.staConnected == true)
                            "подключена, IP ${status?.staIp}" else "не подключена",
                        color = Muted
                    )
                    Text(message, color = Muted, fontSize = 12.sp)
                    if (error.isNotBlank()) Text(error, color = Color(0xFFFF7777), fontSize = 12.sp)
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("ТЕКУЩАЯ ТЕМПЕРАТУРА", color = Muted, fontSize = 12.sp)
                        Text(status?.temperature?.let { "%.2f °C".format(it) } ?: "-- °C",
                            color = White, fontSize = 42.sp, fontWeight = FontWeight.Bold)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("Датчик", color = Muted)
                        Text(if (status?.sensorOk == true) "НОРМА" else "НЕТ ДАННЫХ",
                            color = if (status?.sensorOk == true) Green else Color(0xFFFF7777))
                    }
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Тэны", fontSize = 25.sp, fontWeight = FontWeight.Bold)
                        Text(if (heaterOn) "Включены (демо)" else "Выключены",
                            color = if (heaterOn) Green else Muted)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        ModeButton("Обычный режим", !pulse, Modifier.weight(1f)) { pulse = false }
                        ModeButton("Импульсный", pulse, Modifier.weight(1f)) { pulse = true }
                    }
                    if (pulse) {
                        Text("Время работы: $workSeconds сек", color = White)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SmallButton("−") { workSeconds = (workSeconds - 5).coerceAtLeast(5) }
                            Slider(workSeconds.toFloat(), { workSeconds = it.toInt() }, valueRange = 5f..600f, modifier = Modifier.weight(1f))
                            SmallButton("+") { workSeconds = (workSeconds + 5).coerceAtMost(600) }
                        }
                        Text("Время отдыха: $restSeconds сек", color = White)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SmallButton("−") { restSeconds = (restSeconds - 5).coerceAtLeast(5) }
                            Slider(restSeconds.toFloat(), { restSeconds = it.toInt() }, valueRange = 5f..600f, modifier = Modifier.weight(1f))
                            SmallButton("+") { restSeconds = (restSeconds + 5).coerceAtMost(600) }
                        }
                    } else {
                        Text("Температурное управление будет доступно после подключения алгоритма ESP8266.", color = Muted)
                    }
                    Button(onClick = {
                        heaterOn = !heaterOn
                        message = "Это демонстрационное переключение — команда на ESP8266 не отправляется"
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (heaterOn) "Остановить (демо)" else "Запустить (демо)")
                    }
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Парогенератор", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                        Switch(checked = steamOn, onCheckedChange = {
                            steamOn = it
                            message = "Это демонстрационное переключение — команда на ESP8266 не отправляется"
                        })
                    }
                    OutlinedTextField(steamOnTemp, { steamOnTemp = it },
                        label = { Text("Температура включения, °C") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(steamOffTemp, { steamOffTemp = it },
                        label = { Text("Температура отключения, °C") }, modifier = Modifier.fillMaxWidth())
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Программы", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    ProgramRow("Отепление", "45–45.5 °C", selectedProgram == "Отепление") { selectedProgram = "Отепление" }
                    ProgramRow("Обсушка", "60–60.5 °C", selectedProgram == "Обсушка") { selectedProgram = "Обсушка" }
                    ProgramRow("Копчение / Варка", "80–80.5 °C", selectedProgram == "Копчение / Варка") {
                        selectedProgram = "Копчение / Варка"
                    }
                    Text("Выбрана программа: $selectedProgram", color = Green)
                }
            }

            Button(onClick = { showStopConfirm = true },
                modifier = Modifier.fillMaxWidth().height(58.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE32636)),
                shape = RoundedCornerShape(14.dp)) {
                Text("ВЫКЛЮЧИТЬ НАГРЕВ", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            if (showStopConfirm) {
                AlertDialog(
                    onDismissRequest = { showStopConfirm = false },
                    title = { Text("Выключить нагрев?") },
                    text = { Text("Тэны будут выключены. Вы уверены, что хотите продолжить?") },
                    confirmButton = {
                        Button(onClick = {
                            heaterOn = false
                            steamOn = false
                            message = "Отключено только на демонстрационном экране"
                            showStopConfirm = false
                        }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE32636))) {
                            Text("Да, выключить")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showStopConfirm = false }) { Text("Отмена") }
                    },
                    containerColor = Panel, titleContentColor = White, textContentColor = Muted
                )
            }
            Text("ВНИМАНИЕ: управление нагревателями пока демонстрационное. Реальные выходы ESP8266 не управляются.",
                color = Color(0xFFFFD27A), fontSize = 12.sp)
        }
    }
}

@Composable
private fun ModeButton(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier,
        colors = ButtonDefaults.buttonColors(containerColor = if (selected) Blue else Color(0xFF29496F)),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) { Text(label, fontSize = 12.sp) }
}

@Composable
private fun SmallButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)) {
        Text(label, fontSize = 20.sp)
    }
}

@Composable
private fun ProgramRow(name: String, range: String, selected: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = if (selected) Color(0xFF174B39) else Color.Transparent)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, color = White)
            Text(range, color = Muted)
            Text(if (selected) "Выбрано" else "Выбрать", color = Green)
        }
    }
}
