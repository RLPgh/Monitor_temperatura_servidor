/*
 * Prototipo ESP32 - Monitor de Temperatura para Sala de Servidores
 * Integración Bluetooth Clásico SPP + Seguridad ISO 27400 (PIN + CRC-16)
 * + Buffer temporal offline + Control dual (DHT22 / Manual desde Android)
 *
 * Hardware (según informe previo):
 * - DHT22 DATA -> GPIO 4 (3.3V y GND)
 * - LED Verde   -> GPIO 25 (vía resistencia 220 ohm)
 * - LED Amarillo-> GPIO 26 (vía resistencia 220 ohm)
 * - LED Rojo    -> GPIO 27 (vía resistencia 220 ohm)
 */

#include <DHT.h>
#include "BluetoothSerial.h"

#if !defined(CONFIG_BT_ENABLED) || !defined(CONFIG_BLUEDROID_ENABLED)
#error Bluetooth no está habilitado en la configuración de esta placa ESP32.
#endif

// Pines del prototipo
#define PIN_SENSOR   4
#define TIPO_SENSOR  DHT22
#define PIN_VERDE    25
#define PIN_AMARILLO 26
#define PIN_ROJO     27

// Parámetros ASHRAE TC 9.9
const float OPTIMO_MIN  = 18.0;
const float OPTIMO_MAX  = 27.0;
const float CRITICO_MIN = 15.0;
const float CRITICO_MAX = 32.0;
const float HISTERESIS  = 1.0;

// Seguridad y Bluetooth
const char* BT_DEVICE_NAME = "ESP32_TempServer";
const char* AUTH_PIN       = "2026";

// Estado del sistema
enum Estado { VERDE = 0, AMARILLO = 1, ROJO = 2 };
Estado estado = VERDE;

bool modoManual = false;
float tempManual = 25.0;
bool sesionAutenticada = false;
bool clienteAnterior = false;

unsigned long intervaloMs = 2000;
unsigned long ultimoMuestreo = 0;

DHT dht(PIN_SENSOR, TIPO_SENSOR);
BluetoothSerial SerialBT;

// Buffer circular temporal en RAM para lecturas sin conexión Bluetooth (Rúbrica 3.1.1.19)
struct RegistroOffline {
  float temp;
  Estado est;
  bool manual;
  unsigned long timestampMs;
};

const int BUFFER_CAP = 60;
RegistroOffline offlineBuffer[BUFFER_CAP];
int bufHead = 0;
int bufCount = 0;

String rxLine = "";

// --- Utilidades de estado y LEDs ---

Estado clasificar(float t) {
  if (t >= CRITICO_MAX || t < CRITICO_MIN) return ROJO;
  if (t >= OPTIMO_MAX  || t < OPTIMO_MIN)  return AMARILLO;
  return VERDE;
}

void actualizarEstado(float t) {
  Estado nuevo = clasificar(t);
  if (nuevo > estado) {
    estado = nuevo;
  } else if (nuevo < estado) {
    int conMargen  = (int)clasificar(t + HISTERESIS);
    int conMargen2 = (int)clasificar(t - HISTERESIS);
    if (conMargen2 > conMargen) conMargen = conMargen2;
    if (conMargen < (int)estado) estado = (Estado)conMargen;
  }
}

void mostrarEstado() {
  digitalWrite(PIN_VERDE,    estado == VERDE    ? HIGH : LOW);
  digitalWrite(PIN_AMARILLO, estado == AMARILLO ? HIGH : LOW);
  digitalWrite(PIN_ROJO,     estado == ROJO     ? HIGH : LOW);
}

const char* codigoEstado(Estado e) {
  return e == VERDE ? "VERDE" : (e == AMARILLO ? "AMARILLO" : "ROJO");
}

// --- Integridad CRC-16/CCITT-FALSE (idéntico al de Android) ---

uint16_t computeCrc16(const String& payload) {
  uint16_t crc = 0xFFFF;
  for (size_t i = 0; i < payload.length(); i++) {
    crc ^= ((uint16_t)(uint8_t)payload[i]) << 8;
    for (int b = 0; b < 8; b++) {
      if (crc & 0x8000) {
        crc = (crc << 1) ^ 0x1021;
      } else {
        crc <<= 1;
      }
    }
  }
  return crc;
}

void sendSignedBT(const String& payload) {
  uint16_t crc = computeCrc16(payload);
  char crcHex[5];
  snprintf(crcHex, sizeof(crcHex), "%04X", crc);
  String frame = payload + "*" + String(crcHex);
  SerialBT.println(frame);
  Serial.println("[BT-TX] " + frame);
}

bool verifyAndExtract(const String& rawLine, String& outPayload) {
  String trimmed = rawLine;
  trimmed.trim();
  int sep = trimmed.lastIndexOf('*');
  if (sep <= 0 || sep + 5 != (int)trimmed.length()) return false;

  String payload = trimmed.substring(0, sep);
  String rxCrc   = trimmed.substring(sep + 1);
  rxCrc.toUpperCase();

  char expectedHex[5];
  snprintf(expectedHex, sizeof(expectedHex), "%04X", computeCrc16(payload));
  if (rxCrc != String(expectedHex)) return false;

  outPayload = payload;
  return true;
}

// --- Buffer offline ---

void guardarEnBuffer(float t, Estado e, bool manual) {
  int idx = (bufHead + bufCount) % BUFFER_CAP;
  if (bufCount == BUFFER_CAP) {
    // Sobrescribe el más antiguo (buffer circular)
    bufHead = (bufHead + 1) % BUFFER_CAP;
  } else {
    bufCount++;
  }
  offlineBuffer[idx] = { t, e, manual, millis() };
}

void enviarBufferOffline() {
  unsigned long now = millis();
  while (bufCount > 0) {
    RegistroOffline r = offlineBuffer[bufHead];
    bufHead = (bufHead + 1) % BUFFER_CAP;
    bufCount--;

    unsigned long ageSec = (now >= r.timestampMs) ? ((now - r.timestampMs) / 1000UL) : 0UL;
    String payload = "HIST:" + String(r.temp, 1) + ":" + codigoEstado(r.est) + ":" +
                     (r.manual ? "MANUAL" : "AUTO") + ":" + String(ageSec);
    sendSignedBT(payload);
    delay(25);
  }
  sendSignedBT("ACK:SYNC_DONE");
}

// --- Lectura y emisión ---

void procesarMuestreo(bool forzarEnvio) {
  float t = modoManual ? tempManual : dht.readTemperature();
  bool sensorOk = !isnan(t);

  if (!sensorOk) {
    estado = ROJO; // Falla segura
    Serial.println("Error de lectura DHT22 -> CRITICO (rojo)");
  } else {
    actualizarEstado(t);
    Serial.print("Temperatura: ");
    Serial.print(t, 1);
    Serial.print(" C -> ");
    Serial.print(codigoEstado(estado));
    Serial.println(modoManual ? " [MANUAL]" : " [DHT22]");
  }

  mostrarEstado();

  if (SerialBT.hasClient()) {
    String tempStr = sensorOk ? String(t, 1) : "NAN";
    String payload = "DATA:" + tempStr + ":" + codigoEstado(estado) + ":" +
                     (modoManual ? "MANUAL" : "AUTO") + ":" + (sensorOk ? "OK" : "ERR");
    sendSignedBT(payload);
  } else if (sensorOk && !forzarEnvio) {
    guardarEnBuffer(t, estado, modoManual);
  }
}

// --- Procesamiento de comandos entrantes desde Android ---

void handleCommand(const String& rawLine) {
  Serial.println("[BT-RX] " + rawLine);
  String payload;
  if (!verifyAndExtract(rawLine, payload)) {
    sendSignedBT("ERR:CRC_INVALIDO");
    return;
  }

  if (payload.startsWith("AUTH:")) {
    String pin = payload.substring(5);
    if (pin == String(AUTH_PIN)) {
      sesionAutenticada = true;
      sendSignedBT("ACK:AUTH_OK");
    } else {
      sesionAutenticada = false;
      sendSignedBT("ERR:AUTH_DENIED");
    }
    return;
  }

  if (!sesionAutenticada) {
    sendSignedBT("ERR:NO_AUTH");
    return;
  }

  if (payload == "MODE:AUTO") {
    modoManual = false;
    sendSignedBT("ACK:MODE_AUTO");
    procesarMuestreo(true);
  } else if (payload.startsWith("MODE:MANUAL:")) {
    float v = payload.substring(12).toFloat();
    if (v >= -40.0 && v <= 80.0) {
      modoManual = true;
      tempManual = v;
      sendSignedBT("ACK:MODE_MANUAL");
      procesarMuestreo(true);
    } else {
      sendSignedBT("ERR:TEMP_RANGO");
    }
  } else if (payload.startsWith("INTERVAL:")) {
    long ms = payload.substring(9).toInt();
    if (ms >= 2000 && ms <= 30000) {
      intervaloMs = (unsigned long)ms;
      sendSignedBT("ACK:INTERVAL");
    } else {
      sendSignedBT("ERR:INTERVAL_RANGO");
    }
  } else if (payload == "SYNC") {
    enviarBufferOffline();
  } else if (payload == "PING") {
    sendSignedBT("ACK:PONG");
  } else {
    sendSignedBT("ERR:CMD_DESCONOCIDO");
  }
}

void setup() {
  Serial.begin(115200);
  pinMode(PIN_VERDE, OUTPUT);
  pinMode(PIN_AMARILLO, OUTPUT);
  pinMode(PIN_ROJO, OUTPUT);
  dht.begin();

  // Autotest inicial de los 3 LEDs
  int pines[3] = { PIN_VERDE, PIN_AMARILLO, PIN_ROJO };
  for (int i = 0; i < 3; i++) {
    digitalWrite(pines[i], HIGH);
    delay(300);
    digitalWrite(pines[i], LOW);
  }

  SerialBT.begin(BT_DEVICE_NAME);
  Serial.println("ESP32 listo. Bluetooth SPP activo: " + String(BT_DEVICE_NAME));
  mostrarEstado();
}

void loop() {
  bool clienteActual = SerialBT.hasClient();
  if (clienteAnterior && !clienteActual) {
    // Al desconectarse el cliente se revoca la autenticación de sesión
    sesionAutenticada = false;
    Serial.println("Cliente Bluetooth desconectado. Buffer offline activo.");
  }
  clienteAnterior = clienteActual;

  // Leer comandos seriales Bluetooth sin bloquear
  while (SerialBT.available()) {
    char c = (char)SerialBT.read();
    if (c == '\n') {
      if (rxLine.length() > 0) {
        handleCommand(rxLine);
        rxLine = "";
      }
    } else if (c != '\r') {
      if (rxLine.length() < 120) {
        rxLine += c;
      }
    }
  }

  // Muestreo periódico no bloqueante
  unsigned long now = millis();
  if (now - ultimoMuestreo >= intervaloMs) {
    ultimoMuestreo = now;
    procesarMuestreo(false);
  }
}
