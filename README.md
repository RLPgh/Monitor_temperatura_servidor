# Monitor de Temperatura de Servidores

Sistema de monitoreo de temperatura para salas de servidores compuesto por un firmware para **ESP32** con sensor **DHT22** y una aplicación **Android (Kotlin)** conectada por **Bluetooth Clásico SPP**. Incluye validación de tramas mediante CRC-16, autenticación por PIN, buffer offline en el microcontrolador, historial local en SQLite y sincronización con Firebase Firestore.

## Estructura del repositorio

| Ruta | Descripción |
|------|-------------|
| `P_TEMP.ino` | Firmware principal para ESP32 (DHT22, LEDs de estado, Bluetooth SPP, PIN, CRC-16 y buffer offline). |
| `Proyecto_Android_Studio/` | Proyecto Android Studio en Kotlin (`minSdk 24`, `targetSdk 37`) con UI de monitoreo, modo manual/automático, alertas, SQLite y Firestore. |
| `app-debug.apk` | Compilación de depuración lista para instalar en Android. |

## Hardware y umbrales (ASHRAE TC 9.9)

- **Sensor DHT22 (DATA):** GPIO 4
- **LED Verde (óptimo):** GPIO 25 (`18.0 °C` a `< 27.0 °C`)
- **LED Amarillo (advertencia):** GPIO 26 (`15.0 °C` a `< 18.0 °C` o `27.0 °C` a `< 32.0 °C`)
- **LED Rojo (crítico):** GPIO 27 (`< 15.0 °C` o `>= 32.0 °C`)
- **Histéresis:** `1.0 °C`

## Inicio rápido

1. **Firmware ESP32:** abrir `P_TEMP.ino` en Arduino IDE, instalar la librería `DHT sensor library`, seleccionar la placa ESP32 y cargar el código. El dispositivo se anuncia por Bluetooth como `ESP32_TempServer`.
2. **Aplicación Android:** abrir `Proyecto_Android_Studio/` en Android Studio y compilar, o instalar directamente `app-debug.apk` en un dispositivo con Android 7.0 (API 24) o superior.
3. **Conexión:** emparejar `ESP32_TempServer` desde Bluetooth, abrir la app e ingresar el PIN configurado en el firmware (`AUTH_PIN`).
