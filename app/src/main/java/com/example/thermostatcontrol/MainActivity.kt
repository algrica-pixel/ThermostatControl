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
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
    var ip by remember { mutableStateOf("192.168.4.1") }
    var wifiSsid by remember { mutableStateOf("") }
    var wifiPassword by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<ThermostatStatus?>(null) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Ожидание подключения") }
    var busy by remember { mutableStateOf(false) }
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
                delay(500)
                status = ThermostatApi.getStatus(ip)
            } catch (e: Exception) {
                error = e.message ?: "Ошибка запроса"
            } finally {
                busy = false
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Автоматика для коптильни", style = MaterialTheme.typography.headlineSmall)
        Text("algrica@yandex.ru", style = MaterialTheme.typography.bodySmall)

        OutlinedTextField(
            value = ip,
            onValueChange = { ip = it },
            label = { Text("IP-адрес NodeMCU") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Text(message)
        if (error.isNotBlank()) {
            Text(error, color = MaterialTheme.colorScheme.error)
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("НАСТРОЙКИ WI-FI", style = MaterialTheme.typography.titleMedium)
                Text("Сначала подключи телефон к сети Koptilnya.")
                OutlinedTextField(
                    value = wifiSsid,
                    onValueChange = { wifiSsid = it },
                    label = { Text("Имя домашней сети Wi-Fi") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = wifiPassword,
                    onValueChange = { wifiPassword = it },
                    label = { Text("Пароль домашней сети") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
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
                ) {
                    Text("Сохранить и подключить")
                }
                Text(
                    "Сеть контроллера: ${status?.ap ?: "Koptilnya"} " +
                        "(${status?.apIp ?: "192.168.4.1"})"
                )
                Text(
                    "Домашний Wi-Fi: " +
                        if (status?.staConnected == true)
                            "подключён, IP ${status?.staIp}"
                        else "не подключён"
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("ТЕКУЩАЯ ТЕМПЕРАТУРА", style = MaterialTheme.typography.labelMedium)
                Text(
                    status?.temperature?.let { "%.2f °C".format(it) } ?: "-- °C",
                    style = MaterialTheme.typography.displayMedium
                )
                Text(
                    "Датчик: " +
                        if (status?.sensorOk == true) "НОРМА" else "ОШИБКА / НЕТ ДАННЫХ"
                )
            }
        }

        HorizontalDivider()
        Text(
            "Управление нагревателями пока не подключено. " +
                "Эта версия приложения предназначена только для проверки связи и настройки Wi-Fi.",
            style = MaterialTheme.typography.bodySmall
        )
        Spacer(Modifier.height(8.dp))
    }
}
