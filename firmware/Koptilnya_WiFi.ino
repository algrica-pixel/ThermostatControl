#include <ESP8266WiFi.h>
#include <ESP8266WebServer.h>
#include <OneWire.h>
#include <DallasTemperature.h>
#include <EEPROM.h>

// ---------------- ПОДКЛЮЧЕНИЯ ----------------
#define ONE_WIRE_BUS D2
#define HEATER_PIN D5
#define STEAM_PIN D6

DeviceAddress chamberSensor = {
  0x28, 0xCC, 0x23, 0x87, 0x00, 0xCB, 0x7C, 0xD9
};

OneWire oneWire(ONE_WIRE_BUS);
DallasTemperature sensors(&oneWire);

const char* AP_NAME = "Koptilnya";
const char* AP_PASSWORD = "koptilnya8266";
ESP8266WebServer server(80);

struct WiFiConfig {
  uint32_t magic;
  char ssid[33];
  char password[64];
};
WiFiConfig wifiConfig;
const uint32_t CONFIG_MAGIC = 0x4B4F5054;
const int PROGRAM_EEPROM_ADDR = 128;

enum ProgramId : uint8_t {
  PROGRAM_OFF = 0,
  PROGRAM_HEATING = 1,
  PROGRAM_DRYING = 2,
  PROGRAM_SMOKING = 3
};

ProgramId selectedProgram = PROGRAM_OFF;
float targetLow = 0.0;
float targetHigh = 0.0;
float chamberTemperature = DEVICE_DISCONNECTED_C;
bool sensorOK = false;

OneWire* unusedOneWirePointer = nullptr;

void allOutputsOff() {
  digitalWrite(HEATER_PIN, LOW);
  digitalWrite(STEAM_PIN, LOW);
}

const char* programName(ProgramId id) {
  switch (id) {
    case PROGRAM_HEATING: return "Отепление";
    case PROGRAM_DRYING: return "Обсушка";
    case PROGRAM_SMOKING: return "Копчение / Варка";
    default: return "Нет";
  }
}

void applyProgram(ProgramId id) {
  selectedProgram = id;
  switch (id) {
    case PROGRAM_HEATING: targetLow = 45.0; targetHigh = 45.5; break;
    case PROGRAM_DRYING: targetLow = 60.0; targetHigh = 60.5; break;
    case PROGRAM_SMOKING: targetLow = 80.0; targetHigh = 80.5; break;
    default: targetLow = 0.0; targetHigh = 0.0; break;
  }

  // На этом этапе команды выбора программы НЕ управляют нагрузкой.
  allOutputsOff();
  EEPROM.write(PROGRAM_EEPROM_ADDR, (uint8_t)selectedProgram);
  EEPROM.commit();

  Serial.print("Выбрана программа: ");
  Serial.println(programName(selectedProgram));
  Serial.println("Выходы D5 и D6 принудительно выключены.");
}

void loadWiFiConfig() {
  EEPROM.begin(512);
  EEPROM.get(0, wifiConfig);
  if (wifiConfig.magic != CONFIG_MAGIC) {
    memset(&wifiConfig, 0, sizeof(wifiConfig));
    Serial.println("Домашний Wi-Fi еще не настроен");
  } else {
    wifiConfig.ssid[32] = '\0';
    wifiConfig.password[63] = '\0';
    Serial.println("Настройки Wi-Fi загружены");
  }

  uint8_t storedProgram = EEPROM.read(PROGRAM_EEPROM_ADDR);
  if (storedProgram <= PROGRAM_SMOKING) {
    applyProgram((ProgramId)storedProgram);
  } else {
    applyProgram(PROGRAM_OFF);
  }
}

void saveWiFiConfig() {
  wifiConfig.magic = CONFIG_MAGIC;
  EEPROM.put(0, wifiConfig);
  EEPROM.commit();
}

void connectHomeWiFi() {
  if (strlen(wifiConfig.ssid) == 0) return;
  Serial.print("Подключение к домашней сети: ");
  Serial.println(wifiConfig.ssid);
  WiFi.begin(wifiConfig.ssid, wifiConfig.password);
}

void handleStatus() {
  String json = "{";
  json += "\"temperature\":";
  json += sensorOK ? String(chamberTemperature, 2) : "null";
  json += ",\"sensorOK\":";
  json += sensorOK ? "true" : "false";
  json += ",\"ap\":\"Koptilnya\",\"apIp\":\"192.168.4.1\"";
  json += ",\"staConnected\":";
  json += WiFi.status() == WL_CONNECTED ? "true" : "false";
  json += ",\"staIp\":\"";
  json += WiFi.status() == WL_CONNECTED ? WiFi.localIP().toString() : "";
  json += "\"";
  json += ",\"program\":\"" + String(programName(selectedProgram)) + "\"";
  json += ",\"programId\":" + String((uint8_t)selectedProgram);
  json += ",\"targetLow\":" + String(targetLow, 1);
  json += ",\"targetHigh\":" + String(targetHigh, 1);
  json += ",\"heaterOutput\":false,\"steamOutput\":false";
  json += "}";
  server.send(200, "application/json", json);
}

void handleProgram() {
  if (!server.hasArg("program")) {
    server.send(400, "application/json", "{\"error\":\"Нет параметра program\"}");
    return;
  }

  String value = server.arg("program");
  ProgramId id;
  if (value == "off") id = PROGRAM_OFF;
  else if (value == "heating") id = PROGRAM_HEATING;
  else if (value == "drying") id = PROGRAM_DRYING;
  else if (value == "smoking") id = PROGRAM_SMOKING;
  else {
    server.send(400, "application/json", "{\"error\":\"Неизвестная программа\"}");
    return;
  }

  applyProgram(id);
  String response = "{\"accepted\":true,\"program\":\"" +
                    String(programName(selectedProgram)) + "\"}";
  server.send(200, "application/json", response);
}

void handleWiFiSave() {
  if (!server.hasArg("ssid") || !server.hasArg("password")) {
    server.send(400, "application/json", "{\"error\":\"Нет параметров Wi-Fi\"}");
    return;
  }
  String ssid = server.arg("ssid");
  String password = server.arg("password");
  if (ssid.length() == 0 || ssid.length() > 32 ||
      password.length() > 63 ||
      (password.length() > 0 && password.length() < 8)) {
    server.send(400, "application/json", "{\"error\":\"Проверьте SSID или пароль\"}");
    return;
  }

  memset(&wifiConfig, 0, sizeof(wifiConfig));
  ssid.toCharArray(wifiConfig.ssid, sizeof(wifiConfig.ssid));
  password.toCharArray(wifiConfig.password, sizeof(wifiConfig.password));
  saveWiFiConfig();
  WiFi.disconnect();
  delay(300);
  connectHomeWiFi();
  server.send(200, "application/json", "{\"saved\":true,\"message\":\"Настройки сохранены\"}");
  Serial.println("Настройки домашнего Wi-Fi сохранены");
}

void setup() {
  digitalWrite(HEATER_PIN, LOW);
  digitalWrite(STEAM_PIN, LOW);
  pinMode(HEATER_PIN, OUTPUT);
  pinMode(STEAM_PIN, OUTPUT);
  allOutputsOff();

  Serial.begin(115200);
  delay(500);
  Serial.println();
  Serial.println("Автоматика для коптильни");

  sensors.begin();
  sensors.setWaitForConversion(true);
  if (sensors.isConnected(chamberSensor)) {
    Serial.println("Датчик термокамеры найден");
    sensors.requestTemperatures();
    chamberTemperature = sensors.getTempC(chamberSensor);
    sensorOK = chamberTemperature != DEVICE_DISCONNECTED_C &&
               chamberTemperature > -55.0 && chamberTemperature < 125.0;
  } else {
    Serial.println("ОШИБКА: датчик не найден");
  }

  loadWiFiConfig();
  WiFi.mode(WIFI_AP_STA);
  WiFi.softAP(AP_NAME, AP_PASSWORD);
  Serial.println("Точка доступа запущена");
  Serial.print("Имя сети: "); Serial.println(AP_NAME);
  Serial.print("Адрес: "); Serial.println(WiFi.softAPIP());
  connectHomeWiFi();

  server.on("/api/status", HTTP_GET, handleStatus);
  server.on("/api/wifi", HTTP_POST, handleWiFiSave);
  server.on("/api/program", HTTP_POST, handleProgram);
  server.on("/", HTTP_GET, []() {
    server.send(200, "text/plain", "Avtomatika dlya koptilni: ESP8266 is online");
  });
  server.begin();
  Serial.println("HTTP сервер запущен");
  allOutputsOff();
}

void loop() {
  server.handleClient();
  static unsigned long lastMeasure = 0;
  if (millis() - lastMeasure >= 2000) {
    lastMeasure = millis();
    sensors.requestTemperatures();
    chamberTemperature = sensors.getTempC(chamberSensor);
    sensorOK = chamberTemperature != DEVICE_DISCONNECTED_C &&
               chamberTemperature > -55.0 && chamberTemperature < 125.0;
    if (sensorOK) {
      Serial.print("Температура: ");
      Serial.print(chamberTemperature, 2);
      Serial.println(" C");
    } else {
      Serial.println("ОШИБКА датчика!");
      allOutputsOff();
    }
  }

  // Защитная заглушка этапа разработки: выходы всегда выключены.
  allOutputsOff();
}
