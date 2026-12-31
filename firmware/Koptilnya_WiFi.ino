#include <ESP8266WiFi.h>
#include <ESP8266WebServer.h>
#include <OneWire.h>
#include <DallasTemperature.h>
#include <EEPROM.h>
#include <Wire.h>

// Автоматика для коптильни v1.0
// D2: общая шина DS18B20; D5: ТЭНы; D6: парогенератор.
// LCD1602 I2C: SDA=D7, SCL=D1 (GPIO ESP8266 работают только с логикой 3.3 В).
// Физические выходы разрешены; каждый канал дополнительно блокируется при неисправности своего датчика.
#define ONE_WIRE_BUS D2
#define HEATER_PIN D5
#define STEAM_PIN D6
#define LCD_SDA_PIN D7
#define LCD_SCL_PIN D1
#define OUTPUTS_HARDWARE_ENABLED true

// Минимальный драйвер LCD1602 через типичный PCF8574 I2C backpack.
// Поддерживаются распространённые адреса 0x27 и 0x3F и стандартная разводка PCF8574.
uint8_t lcdAddress = 0;
bool lcdFound = false;
unsigned long lastLcdRefresh = 0;

static const char* AP_NAME = "Koptilnya";
static const char* AP_PASSWORD = "koptilnya8266"; // заменить на уникальный пароль перед эксплуатацией
static const uint32_t WIFI_MAGIC = 0x4B4F5054;
static const uint32_t SETTINGS_MAGIC = 0x4B505631;
static const int SETTINGS_ADDR = 256;
static const uint8_t SETTINGS_VERSION = 2;

DeviceAddress chamberSensor = {0x28,0xCC,0x23,0x87,0x00,0xCB,0x7C,0xD9};
DeviceAddress steamSensor;
bool steamSensorFound = false;

OneWire oneWire(ONE_WIRE_BUS);
DallasTemperature sensors(&oneWire);
ESP8266WebServer server(80);

struct WiFiConfig {
  uint32_t magic;
  char ssid[33];
  char password[64];
} wifiConfig;

enum ProgramId : uint8_t { PROGRAM_OFF=0, PROGRAM_HEATING=1, PROGRAM_DRYING=2, PROGRAM_SMOKING=3, PROGRAM_MANUAL=4 };

struct PersistentSettings {
  uint32_t magic;
  uint8_t version;
  uint8_t program;
  uint8_t pulseEnabled;
  uint8_t steamEnabled;
  uint16_t pulseWorkSec;
  uint16_t pulseRestSec;
  float chamberOffset;
  float steamOffset;
  float chamberHysteresis;
  float steamHysteresis;
  float steamLow;
  float steamHigh;
  float manualTarget;
} cfg;

float chamberRaw = DEVICE_DISCONNECTED_C;
float steamRaw = DEVICE_DISCONNECTED_C;
float chamberTemp = DEVICE_DISCONNECTED_C;
float steamTemp = DEVICE_DISCONNECTED_C;
bool chamberOK = false;
bool steamOK = false;
bool heaterState = false;
bool steamState = false;
bool chamberDemand = false;
bool steamDemand = false;
bool masterStop = false;
unsigned long lastMeasure = 0;
unsigned long pulsePhaseStarted = 0;
bool pulseWorkPhase = true;

float programLow() {
  switch (cfg.program) {
    case PROGRAM_HEATING: return 45.0f;
    case PROGRAM_DRYING: return 60.0f;
    case PROGRAM_SMOKING: return 80.0f;
    case PROGRAM_MANUAL: return cfg.manualTarget;
    default: return 0.0f;
  }
}
float programHigh() {
  if (cfg.program == PROGRAM_OFF) return 0.0f;
  return min(programLow() + cfg.chamberHysteresis, 125.0f);
}
const char* programName() {
  switch (cfg.program) {
    case PROGRAM_HEATING: return "Отепление";
    case PROGRAM_DRYING: return "Обсушка";
    case PROGRAM_SMOKING: return "Копчение / Варка";
    case PROGRAM_MANUAL: return "Ручная настройка";
    default: return "Выключено";
  }
}

// LCD1602 I2C low-level functions (PCF8574 common pin mapping).
void lcdExpanderWrite(uint8_t data) {
  Wire.beginTransmission(lcdAddress);
  Wire.write(data | 0x08); // backlight ON
  Wire.endTransmission();
}
void lcdPulseEnable(uint8_t data) {
  lcdExpanderWrite(data | 0x04);
  delayMicroseconds(1);
  lcdExpanderWrite(data & (uint8_t)~0x04);
  delayMicroseconds(50);
}
void lcdWrite4Bits(uint8_t value) {
  lcdExpanderWrite(value);
  lcdPulseEnable(value);
}
void lcdSend(uint8_t value, uint8_t mode) {
  uint8_t high = (value & 0xF0) | mode;
  uint8_t low = ((value << 4) & 0xF0) | mode;
  lcdWrite4Bits(high);
  lcdWrite4Bits(low);
}
void lcdCommand(uint8_t value) { lcdSend(value, 0x00); }
void lcdData(uint8_t value) { lcdSend(value, 0x01); }
void lcdSetCursor(uint8_t col, uint8_t row) {
  static const uint8_t rowOffsets[] = {0x00, 0x40};
  lcdCommand(0x80 | (col + rowOffsets[row > 0 ? 1 : 0]));
}
void lcdPrintLine(uint8_t row, String value) {
  if (value.length() > 16) value.remove(16);
  while (value.length() < 16) value += ' ';
  lcdSetCursor(0, row);
  for (uint8_t i=0; i<16; i++) lcdData((uint8_t)value[i]);
}
void lcdInitialize() {
  Wire.begin(LCD_SDA_PIN, LCD_SCL_PIN);
  Wire.setClock(100000);
  const uint8_t candidates[] = {0x27, 0x3F};
  for (uint8_t i=0; i<sizeof(candidates); i++) {
    Wire.beginTransmission(candidates[i]);
    if (Wire.endTransmission() == 0) { lcdAddress = candidates[i]; lcdFound = true; break; }
  }
  if (!lcdFound) return;
  delay(50);
  lcdWrite4Bits(0x30); delay(5);
  lcdWrite4Bits(0x30); delayMicroseconds(150);
  lcdWrite4Bits(0x30);
  lcdWrite4Bits(0x20);
  lcdCommand(0x28); // 4-bit, 2 lines, 5x8 font
  lcdCommand(0x08); // display off during setup
  lcdCommand(0x01); delay(2);
  lcdCommand(0x06); // entry mode
  lcdCommand(0x0C); // display on, cursor off
}
void updateLcd() {
  if (!lcdFound || millis() - lastLcdRefresh < 1000UL) return;
  lastLcdRefresh = millis();

  // Экран только отображает состояние. Он не меняет управление выходами,
  // обработку датчиков или логику Wi-Fi.
  const bool connectionAvailable =
      (WiFi.status() == WL_CONNECTED) || (WiFi.softAPgetStationNum() > 0);

  // Собираем активные информационные сообщения и циклически показываем их,
  // если одновременно присутствует несколько ошибок.
  uint8_t errorPages[3];
  uint8_t errorCount = 0;
  if (!chamberOK) errorPages[errorCount++] = 1;
  if (!steamOK) errorPages[errorCount++] = 2;
  if (!connectionAvailable) errorPages[errorCount++] = 3;

  static uint8_t errorPageIndex = 0;
  static unsigned long lastErrorPageChange = 0;

  if (errorCount > 0) {
    if (millis() - lastErrorPageChange >= 2500UL) {
      errorPageIndex++;
      lastErrorPageChange = millis();
    }
    errorPageIndex %= errorCount;

    switch (errorPages[errorPageIndex]) {
      case 1:
        lcdPrintLine(0, "ERROR: CHAMBER");
        lcdPrintLine(1, "SENSOR FAILED");
        break;
      case 2:
        lcdPrintLine(0, "ERROR: STEAM");
        lcdPrintLine(1, "SENSOR FAILED");
        break;
      case 3:
        lcdPrintLine(0, "WIFI: NO LINK");
        lcdPrintLine(1, "CHECK CONNECTION");
        break;
    }
    return;
  }

  // Главный экран: температура камеры, заданный диапазон и состояния выходов.
  String chamberValue = chamberOK ? String(chamberTemp, 1) : String("--,-");
  chamberValue.replace('.', ',');
  String line1 = "TEMP KAM: " + chamberValue;

  String range;
  if (cfg.program == PROGRAM_OFF) {
    range = "--,-";
  } else {
    String low = String(programLow(), 1);
    String high = String(programHigh(), 1);
    low.replace('.', ',');
    high.replace('.', ',');
    range = low + "-" + high;
  }

  String line2 = range;
  line2 += heaterState ? " T+" : " T-";
  line2 += steamState ? " P+" : " P-";

  lcdPrintLine(0, line1);
  lcdPrintLine(1, line2);
}

void writeOutputs(bool heater, bool steam) {
  heaterState = false;
  steamState = false;
  if (OUTPUTS_HARDWARE_ENABLED) {
    digitalWrite(HEATER_PIN, heater ? HIGH : LOW);
    digitalWrite(STEAM_PIN, steam ? HIGH : LOW);
    heaterState = heater;
    steamState = steam;
  } else {
    digitalWrite(HEATER_PIN, LOW);
    digitalWrite(STEAM_PIN, LOW);
  }
}

bool validTemp(float t) { return t != DEVICE_DISCONNECTED_C && t > -55.0f && t <= 125.0f; }

void defaults() {
  memset(&cfg, 0, sizeof(cfg));
  cfg.magic = SETTINGS_MAGIC;
  cfg.version = SETTINGS_VERSION;
  cfg.program = PROGRAM_OFF;
  cfg.pulseEnabled = 0;
  cfg.steamEnabled = 0;
  cfg.pulseWorkSec = 30;
  cfg.pulseRestSec = 60;
  cfg.chamberOffset = 0.0f;
  cfg.steamOffset = 0.0f;
  cfg.chamberHysteresis = 0.5f;
  cfg.steamHysteresis = 0.5f;
  cfg.steamLow = 80.0f;
  cfg.steamHigh = 80.5f;
  cfg.manualTarget = 70.0f;
}

void saveSettings() {
  cfg.magic = SETTINGS_MAGIC;
  cfg.version = SETTINGS_VERSION;
  EEPROM.put(SETTINGS_ADDR, cfg);
  EEPROM.commit();
}

void loadSettings() {
  EEPROM.get(SETTINGS_ADDR, cfg);
  if (cfg.magic != SETTINGS_MAGIC || cfg.version != SETTINGS_VERSION ||
      cfg.program > PROGRAM_MANUAL || cfg.pulseWorkSec < 5 || cfg.pulseWorkSec > 600 ||
      cfg.pulseRestSec < 5 || cfg.pulseRestSec > 600 ||
      cfg.chamberOffset < -5.0f || cfg.chamberOffset > 5.0f ||
      cfg.steamOffset < -5.0f || cfg.steamOffset > 5.0f ||
      cfg.chamberHysteresis < 0.1f || cfg.chamberHysteresis > 5.0f ||
      cfg.steamHysteresis < 0.1f || cfg.steamHysteresis > 125.0f ||
      cfg.steamLow < 0.0f || cfg.steamLow > 120.0f ||
      cfg.steamHigh <= cfg.steamLow || cfg.steamHigh > 125.0f ||
      cfg.manualTarget < 0.0f || cfg.manualTarget > 125.0f) {
    defaults();
    saveSettings();
  }
}

void loadWiFi() {
  EEPROM.get(0, wifiConfig);
  if (wifiConfig.magic != WIFI_MAGIC) memset(&wifiConfig, 0, sizeof(wifiConfig));
  wifiConfig.ssid[32] = '\0';
  wifiConfig.password[63] = '\0';
}

void discoverSensors() {
  steamSensorFound = false;
  DeviceAddress address;
  for (uint8_t i=0; i<sensors.getDeviceCount(); i++) {
    if (!sensors.getAddress(address, i)) continue;
    if (memcmp(address, chamberSensor, 8) == 0) continue;
    memcpy(steamSensor, address, 8);
    steamSensorFound = true;
    break;
  }
}

void measureSensors() {
  sensors.requestTemperatures();
  chamberRaw = sensors.getTempC(chamberSensor);
  chamberOK = validTemp(chamberRaw);
  chamberTemp = chamberOK ? chamberRaw + cfg.chamberOffset : DEVICE_DISCONNECTED_C;

  steamOK = false;
  if (steamSensorFound) {
    steamRaw = sensors.getTempC(steamSensor);
    steamOK = validTemp(steamRaw);
    steamTemp = steamOK ? steamRaw + cfg.steamOffset : DEVICE_DISCONNECTED_C;
  } else {
    steamRaw = DEVICE_DISCONNECTED_C;
    steamTemp = DEVICE_DISCONNECTED_C;
  }
}

void applyControl() {
  bool heaterRequest = false;
  bool steamRequest = false;
  const unsigned long now = millis();

  if (!masterStop && cfg.program != PROGRAM_OFF && chamberOK) {
    const float low = programLow();
    const float high = programHigh();
    const bool demandBeforeUpdate = chamberDemand;
    if (chamberTemp <= low) chamberDemand = true;
    if (chamberTemp >= high) chamberDemand = false;

    if (cfg.pulseEnabled) {
      if (!chamberDemand) {
        pulseWorkPhase = true;
        pulsePhaseStarted = now;
        heaterRequest = false;
      } else {
        if (!demandBeforeUpdate) {
          pulseWorkPhase = true;
          pulsePhaseStarted = now;
        }
        unsigned long phaseMs = (unsigned long)(pulseWorkPhase ? cfg.pulseWorkSec : cfg.pulseRestSec) * 1000UL;
        if (now - pulsePhaseStarted >= phaseMs) {
          pulseWorkPhase = !pulseWorkPhase;
          pulsePhaseStarted = now;
        }
        heaterRequest = pulseWorkPhase;
      }
    } else {
      heaterRequest = chamberDemand;
    }
  } else {
    heaterRequest = false;
    chamberDemand = false;
    pulseWorkPhase = true;
    pulsePhaseStarted = now;
  }

  if (!masterStop && cfg.steamEnabled && steamOK) {
    if (steamTemp <= cfg.steamLow) steamDemand = true;
    if (steamTemp >= cfg.steamHigh) steamDemand = false;
    steamRequest = steamDemand;
  } else {
    steamRequest = false;
    steamDemand = false;
  }

  if (!chamberOK || masterStop) heaterRequest = false;
  if (!steamOK || !cfg.steamEnabled || masterStop) steamRequest = false;
  writeOutputs(heaterRequest, steamRequest);
}

String jsonBool(bool v) { return v ? "true" : "false"; }

void handleStatus() {
  String j = "{";
  j += "\"temperature\":" + (chamberOK ? String(chamberTemp,2) : "null");
  j += ",\"sensorOK\":" + jsonBool(chamberOK);
  j += ",\"steamTemperature\":" + (steamOK ? String(steamTemp,2) : "null");
  j += ",\"steamSensorOK\":" + jsonBool(steamOK);
  j += ",\"steamSensorFound\":" + jsonBool(steamSensorFound);
  j += ",\"ap\":\"Koptilnya\",\"apIp\":\"192.168.4.1\"";
  j += ",\"staConnected\":" + jsonBool(WiFi.status()==WL_CONNECTED);
  j += ",\"staIp\":\"" + (WiFi.status()==WL_CONNECTED ? WiFi.localIP().toString() : String("")) + "\"";
  j += ",\"program\":\"" + String(programName()) + "\"";
  j += ",\"programId\":" + String(cfg.program);
  j += ",\"targetLow\":" + String(programLow(),1);
  j += ",\"targetHigh\":" + String(programHigh(),1);
  j += ",\"manualTarget\":" + String(cfg.manualTarget,1);
  j += ",\"heaterOutput\":" + jsonBool(heaterState);
  j += ",\"steamOutput\":" + jsonBool(steamState);
  j += ",\"outputsHardwareEnabled\":" + jsonBool(OUTPUTS_HARDWARE_ENABLED);
  j += ",\"masterStop\":" + jsonBool(masterStop);
  j += ",\"pulseEnabled\":" + jsonBool(cfg.pulseEnabled);
  j += ",\"pulseWorkSec\":" + String(cfg.pulseWorkSec);
  j += ",\"pulseRestSec\":" + String(cfg.pulseRestSec);
  j += ",\"steamEnabled\":" + jsonBool(cfg.steamEnabled);
  j += ",\"chamberOffset\":" + String(cfg.chamberOffset,1);
  j += ",\"steamOffset\":" + String(cfg.steamOffset,1);
  j += ",\"chamberHysteresis\":" + String(cfg.chamberHysteresis,1);
  j += ",\"steamHysteresis\":" + String(cfg.steamHysteresis,1);
  j += ",\"steamLow\":" + String(cfg.steamLow,1);
  j += ",\"steamHigh\":" + String(cfg.steamHigh,1);
  j += "}";
  server.send(200,"application/json",j);
}

void handleProgram() {
  if (!server.hasArg("program")) { server.send(400,"application/json","{\"error\":\"program required\"}"); return; }
  String p=server.arg("program");
  if (p=="off") { cfg.program=PROGRAM_OFF; masterStop=false; }
  else if (p=="heating") { cfg.program=PROGRAM_HEATING; masterStop=false; }
  else if (p=="drying") { cfg.program=PROGRAM_DRYING; masterStop=false; }
  else if (p=="smoking") { cfg.program=PROGRAM_SMOKING; masterStop=false; }
  else if (p=="manual") {
    if (!server.hasArg("target") || !server.arg("target").length()) { server.send(400,"application/json","{\"error\":\"manual target required\"}"); return; }
    float target=server.arg("target").toFloat();
    if (target<0.0f || target>125.0f) { server.send(400,"application/json","{\"error\":\"manual target must be 0..125 C\"}"); return; }
    cfg.manualTarget=target; cfg.program=PROGRAM_MANUAL; masterStop=false;
  }
  else { server.send(400,"application/json","{\"error\":\"unknown program\"}"); return; }
  pulseWorkPhase=true; pulsePhaseStarted=millis(); chamberDemand=false;
  saveSettings();
  applyControl();
  server.send(200,"application/json","{\"accepted\":true}");
}

bool readFloatArg(const char* key, float &out, float minV, float maxV) {
  if (!server.hasArg(key)) return true;
  String s=server.arg(key); if (!s.length()) return false;
  out=s.toFloat(); return out>=minV && out<=maxV;
}
bool readIntArg(const char* key, uint16_t &out, uint16_t minV, uint16_t maxV) {
  if (!server.hasArg(key)) return true;
  long v=server.arg(key).toInt(); if (v<minV || v>maxV) return false;
  out=(uint16_t)v; return true;
}

void handleSettings() {
  PersistentSettings next=cfg;
  if (!readFloatArg("chamberOffset",next.chamberOffset,-5.0f,5.0f) ||
      !readFloatArg("steamOffset",next.steamOffset,-5.0f,5.0f) ||
      !readFloatArg("chamberHysteresis",next.chamberHysteresis,0.1f,5.0f) ||
      !readFloatArg("steamHysteresis",next.steamHysteresis,0.1f,125.0f) ||
      !readFloatArg("steamLow",next.steamLow,0.0f,120.0f) ||
      !readFloatArg("steamHigh",next.steamHigh,0.1f,125.0f) ||
      !readIntArg("pulseWorkSec",next.pulseWorkSec,5,600) ||
      !readIntArg("pulseRestSec",next.pulseRestSec,5,600) ||
      (server.hasArg("pulseEnabled") && server.arg("pulseEnabled")!="true" && server.arg("pulseEnabled")!="false") ||
      (server.hasArg("steamEnabled") && server.arg("steamEnabled")!="true" && server.arg("steamEnabled")!="false")) {
    server.send(400,"application/json","{\"error\":\"invalid settings\"}"); return;
  }
  if (server.hasArg("pulseEnabled")) next.pulseEnabled=server.arg("pulseEnabled")=="true";
  if (server.hasArg("steamEnabled")) next.steamEnabled=server.arg("steamEnabled")=="true";
  if (next.steamHigh<=next.steamLow || next.steamHigh-next.steamLow>125.0f) { server.send(400,"application/json","{\"error\":\"steam temperature band must be 0.1..125.0 C\"}"); return; }
  next.steamHysteresis = next.steamHigh - next.steamLow;
  if (next.pulseEnabled != cfg.pulseEnabled ||
      next.pulseWorkSec != cfg.pulseWorkSec ||
      next.pulseRestSec != cfg.pulseRestSec) {
    pulseWorkPhase = true;
    pulsePhaseStarted = millis();
  }
  cfg=next; saveSettings(); applyControl();
  server.send(200,"application/json","{\"saved\":true}");
}

void handleWiFiSave() {
  if (!server.hasArg("ssid") || !server.hasArg("password")) { server.send(400,"application/json","{\"error\":\"ssid/password required\"}"); return; }
  String ssid=server.arg("ssid"), password=server.arg("password");
  if (!ssid.length() || ssid.length()>32 || password.length()>63 ||
      (password.length()>0 && password.length()<8)) { server.send(400,"application/json","{\"error\":\"invalid SSID/password\"}"); return; }
  memset(&wifiConfig,0,sizeof(wifiConfig)); wifiConfig.magic=WIFI_MAGIC;
  ssid.toCharArray(wifiConfig.ssid,sizeof(wifiConfig.ssid));
  password.toCharArray(wifiConfig.password,sizeof(wifiConfig.password));
  EEPROM.put(0,wifiConfig); EEPROM.commit();
  WiFi.disconnect(); delay(200); WiFi.begin(wifiConfig.ssid,wifiConfig.password);
  server.send(200,"application/json","{\"saved\":true}");
}

void setup() {
  digitalWrite(HEATER_PIN,LOW); digitalWrite(STEAM_PIN,LOW);
  pinMode(HEATER_PIN,OUTPUT); pinMode(STEAM_PIN,OUTPUT); writeOutputs(false,false);
  Serial.begin(115200); delay(300);
  EEPROM.begin(1024); loadWiFi(); loadSettings();
  sensors.begin(); sensors.setResolution(10); sensors.setWaitForConversion(true);
  discoverSensors(); measureSensors();
  lcdInitialize();
  if (lcdFound) {
    lcdPrintLine(0, "SMART KOPTILNYA");
    lcdPrintLine(1, "LCD1602 READY");
  }
  pulseWorkPhase=true; pulsePhaseStarted=millis();

  WiFi.mode(WIFI_AP_STA); WiFi.softAP(AP_NAME,AP_PASSWORD);
  if (wifiConfig.ssid[0]) WiFi.begin(wifiConfig.ssid,wifiConfig.password);

  server.on("/api/status",HTTP_GET,handleStatus);
  server.on("/api/program",HTTP_POST,handleProgram);
  server.on("/api/settings",HTTP_POST,handleSettings);
  server.on("/api/wifi",HTTP_POST,handleWiFiSave);
  server.on("/",HTTP_GET,[](){server.send(200,"text/plain","Avtomatika dlya koptilni v1.0");});
  server.begin();
  Serial.println("Автоматика для коптильни v1.0 запущена");
  Serial.print("Датчиков на шине: "); Serial.println(sensors.getDeviceCount());
  Serial.print("Датчик термокамеры: "); Serial.println(chamberOK ? "OK" : "ОШИБКА");
  Serial.print("Датчик парогенератора: "); Serial.println(steamSensorFound ? "найден" : "не найден");
  Serial.println("ВНИМАНИЕ: OUTPUTS_HARDWARE_ENABLED=false, силовые выходы заблокированы.");
}

void loop() {
  server.handleClient();
  if (millis()-lastMeasure>=2000UL) {
    lastMeasure=millis();
    measureSensors();
    applyControl();
    if (!chamberOK) Serial.println("АВАРИЯ: датчик термокамеры, ТЭНы выключены");
    if (cfg.steamEnabled && !steamOK) Serial.println("АВАРИЯ: датчик парогенератора, выход выключен");
  }
  updateLcd();
  yield();
}
