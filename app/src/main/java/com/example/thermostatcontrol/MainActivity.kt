package com.example.thermostatcontrol

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ThermostatScreen()
                }
            }
        }
    }
}

@Composable
private fun ThermostatScreen() {
    var ip by remember { mutableStateOf("192.168.1.50") }
    var low by remember { mutableStateOf("10") }
    var high by remember { mutableStateOf("12") }
    var correction by remember { mutableStateOf("0") }
    var status by remember { mutableStateOf<ThermostatStatus?>(null) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Ожидание подключения") }
    var initializedForIp by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(ip) {
        while (true) {
            try {
                val newStatus = ThermostatApi.getStatus(ip)
                status = newStatus
                error = ""
                message = "Связь с контроллером установлена"
                if (initializedForIp != ip) {
                    low = newStatus.low.toString()
                    high = newStatus.high.toString()
                    correction = newStatus.correction.toString()
                    initializedForIp = ip
                }
            } catch (e: Exception) {
                error = e.message ?: "Нет связи"
                message = "Контроллер недоступен"
            }
            delay(2500)
        }
    }

    fun command(action: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                action()
                message = "Команда выполнена"
                error = ""
                status = ThermostatApi.getStatus(ip)
            } catch (e: Exception) {
                error = e.message ?: "Ошибка запроса"
            } finally {
                busy = false
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("THERMOSTAT CONTROL", style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            value = ip, onValueChange = { ip = it },
            label = { Text("IP-адрес NodeMCU") },
            modifier = Modifier.fillMaxWidth(), singleLine = true
        )
        Text(message)
        if (error.isNotBlank()) {
            Text(error, color = MaterialTheme.colorScheme.error)
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("ТЕКУЩАЯ ТЕМПЕРАТУРА", style = MaterialTheme.typography.labelMedium)
                Text(
                    status?.temperature?.let { "%.1f °C".format(it) } ?: "-- °C",
                    style = MaterialTheme.typography.displayMedium
                )
                Text("Датчик: " + if (status?.sensorOk == true) "НОРМА" else "ОШИБКА / НЕТ ДАННЫХ")
                Text("Wi-Fi контроллера: " + if (status?.wifi == true) "ПОДКЛЮЧЁН" else "НЕТ СВЯЗИ")
                Text("Выход нагрева: " + if (status?.heater == true) "ВКЛЮЧЁН" else "ВЫКЛЮЧЕН")
                Text("Режим: ${status?.mode ?: "--"}")
            }
        }

        HorizontalDivider()
        Text("Настройки", style = MaterialTheme.typography.titleLarge)

        OutlinedTextField(
            value = low, onValueChange = { low = it },
            label = { Text("Нижний порог, °C") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = high, onValueChange = { high = it },
            label = { Text("Верхний порог, °C") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = correction, onValueChange = { correction = it },
            label = { Text("Коррекция датчика, °C") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                command {
                    ThermostatApi.saveSettings(ip, low, high, correction)
                }
            }
        ) { Text("Сохранить настройки") }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                enabled = !busy,
                modifier = Modifier.weight(1f),
                onClick = { command { ThermostatApi.setMode(ip, "auto") } }
            ) { Text("Авто") }

            OutlinedButton(
                enabled = !busy,
                modifier = Modifier.weight(1f),
                onClick = { command { ThermostatApi.setMode(ip, "off") } }
            ) { Text("Выключить") }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            "Прототип для локальной сети. Команды доступны только при связи. " +
                "Защитное отключение при ошибке датчика должно выполняться самим ESP8266.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}
