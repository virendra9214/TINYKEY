<p align="center">
  <img src="tinykey_logo.jpeg" alt="TinyKey Logo" width="120" />
</p>

# TinyKey

**TinyKey** is a keychain-sized retro handheld console, smartwatch companion, and BLE HID media/camera remote built on the **Seeed Studio XIAO ESP32-S3**, paired with a custom **Gasoline Can** 3D-printed enclosure and a native **Kotlin / Jetpack Compose** Android companion app (`TinyKeyApp`).

---

## Repository Contents

| Path | Description |
| :--- | :--- |
| `tinykey.ino` | ESP32-S3 firmware: 20+ built-in & 4 bonus BLE-unlockable mini-games, 16 watch faces, 12 home animations, Reminders, App Notifications, Find My Phone, HID Music Control & Camera Shutter, Stopwatch & Custom Timer |
| `TinyKeyApp/` | Android companion app (Kotlin, Jetpack Compose, Jetpack Navigation Compose, BLE GATT sync, NotificationListenerService) |
| `tinykey_enclosure.step` | Complete 3D Gasoline-Can enclosure assembly (STEP) |
| `tinykey_enclosure-GasCan_Top_Shell.step` | Printable top shell (STEP) |
| `tinykey_enclosure-GasCan_Bottom_Shell.step` | Printable bottom shell (STEP) |
| `tinykey_enclosure-GasCan_Spout_Cap.step` | Spout cap accessory (STEP) |
| `tinykey_enclosure.FCStd` | Editable FreeCAD source project |
| `key_smart.step` | Reference device geometry |

---

## 1. Hardware Wiring (Seeed Studio XIAO ESP32-S3)

| Component | Pin | GPIO | Notes |
| :--- | :--- | :--- | :--- |
| **OLED SDA (128×64 I2C)** | `D4` | `GPIO 5` | Default I2C address `0x3C` (flipped 180° by default via `DEFAULT_OLED_FLIP = true`) |
| **OLED SCL (128×64 I2C)** | `D5` | `GPIO 6` | 400 kHz I2C |
| **D-Pad Up** | `D3` | `GPIO 4` | Active-LOW to `GND` (external pull-up resistor) |
| **D-Pad Down** | `D1` | `GPIO 2` | Active-LOW to `GND` (external pull-up resistor) |
| **D-Pad Left** | `D2` | `GPIO 3` | Active-LOW to `GND` (external pull-up resistor) |
| **D-Pad Right** | `D6` | `GPIO 43` | Active-LOW to `GND` (**requires USB CDC On Boot = Enabled** so UART0 TX stays off GPIO 43) |
| **Button A (Select / Wake)** | `D10` | `GPIO 9` | Active-LOW to `GND` (external pull-up; wakes from Deep Sleep) |
| **Button B (Back / Pause)** | `D9` | `GPIO 8` | Active-LOW to `GND` (external pull-up) |
| **Power** | `BAT+` / `BAT-` | — | 3.7V LiPo (e.g., 802030) soldered directly to XIAO battery pads |

### Free / Empty Pins Available for a Buzzer
The XIAO ESP32-S3 header exposes 11 GPIO pins (`D0`–`D10`). Eight are used by the OLED and buttons, leaving **3 free pins**:
- **`D0` (`GPIO 1`) — Recommended for Passive/Active Buzzer**: Clean PWM-capable (`ledc` / `tone()`) pin, free because `HAS_BATTERY_DIVIDER` is `0`.
- **`D8` (`GPIO 7`) — Also Free**: Clean PWM-capable SPI SCK pin (not used elsewhere).
- **`D7` (`GPIO 44`) — Free (with USB CDC On Boot = Enabled)**: UART0 RX pin; works as a buzzer pin as long as `USB CDC On Boot = Enabled` stays set.

---

## 2. Firmware Setup (`tinykey.ino`)

### Option A: Arduino IDE
1. Install the **esp32** board package (`3.x`, tested with `3.3.12`) via **Boards Manager**.
2. Install libraries via **Library Manager**:
   - `Adafruit GFX Library`
   - `Adafruit SSD1306`
3. Open `tinykey.ino` and configure **Tools**:
   - **Board**: `XIAO_ESP32S3`
   - **USB CDC On Boot**: `Enabled` *(critical — keeps serial debug off `D6 / GPIO 43`)*
   - **Port**: Select your XIAO ESP32-S3 COM port
4. Click **Upload**.

### Option B: Arduino CLI
```powershell
arduino-cli compile --fqbn "esp32:esp32:XIAO_ESP32S3:CDCOnBoot=cdc" --upload -p COM12 .
```
*(Replace `COM12` with your connected serial port.)*

---

## 3. Android Companion App Setup (`TinyKeyApp/`)

### Requirements
- Android Studio (or Gradle `9.6` + Android SDK with `compileSdk = 37`, `minSdk = 26`, `targetSdk = 35`, Java 17)
- Android phone with Bluetooth LE (Android 8.0+; tested on Android 15 / SDK 35)

### Build & Install
1. Open `TinyKeyApp/` in **Android Studio** (or set `sdk.dir=...` in `TinyKeyApp/local.properties`) and run on your phone, **or** build via CLI:
   ```powershell
   cd TinyKeyApp
   gradle assembleDebug
   adb install -r app\build\outputs\apk\debug\app-debug.apk
   ```
2. On the phone, open **TinyKey**:
   - Turn Bluetooth **ON** in TinyKey's menu (`BLUETOOTH -> ON`).
   - Tap **Tap to Connect** / **Connect & Sync** in the app and grant Bluetooth permissions + confirm the pairing prompt so both **BLE GATT Sync** and system **HID Consumer Control** bond automatically.
   - To forward selected phone notifications to TinyKey's **NOTIFS** menu, go to **Utilities → App Notifications → Enable Access** (or grant via ADB: `adb shell cmd notification allow_listener com.tinykey.companion/com.tinykey.companion.TinyKeyNotificationListener`) and check the apps you want forwarded.

---

## 4. Controls & Features Quick Guide

- **Home Watch Screen**:
  - **Any Arrow**: Open Main Menu
  - **A**: Jump directly to Games
  - Supports **16 Watch Faces** (`Digital`, `Analog`, `Flip`, `Classic`, `Custom Img`, `Img + Clock`, `Seconds`, `Binary`, `Radar`, `Minimal`, `Stacked`, `Numerals`, `Calif Dial`, `Modular`, `Activity`, `Solar`) + **12 Home Animations** (`None`, `Stars`, `Bounce`, `Matrix`, `Fuel Spark`, `Snow`, `Wave`, `Fireworks`, `Scanline`, `Pulse`, `Bloom`, `Leaves`).
- **Reminders (`REMINDERS`) & Notifications (`NOTIFS`)**:
  - **Up / Down**: Move selection
  - **Right**: Open scrollable full-text popup (**Up / Down** scroll text, **Left / B** back to list)
  - **A**: Check/uncheck reminder (syncs bidirectionally with phone) or clear notification
- **Find My Phone (`FIND PHONE`)**:
  - Press **A** to ring/stop the connected phone's alarm/ringtone & vibration.
- **Music Control (`MUSIC CTRL`) & Camera Shutter (`CAMERA KEY`)**:
  - **Music**: `Up / Down` = Volume `+/-`, `Left / Right` = Prev / Next track, `A` = Play / Pause.
  - **Camera**: Open your phone's Camera app and press `A` to capture (works even when the TinyKey app is closed once bonded over Bluetooth).
- **Drawing Board & Face Maker (in Android App)**:
  - **Face Maker**: Import any photo, select **Display 2:1 (128×64)** or **Custom Ratio** crop area, preview on the White TinyKey frame, and apply via BLE.
  - **Drawing Board**: Pixel/line/rect/circle brush tools, draggable & corner-resizable **Text Boxes**, live **Background Animations**, and **Preview on TinyKey** before sending.
- **Student Tools (`TOOLS`)**:
  - **Stopwatch** (with lap timing) and customizable **Timer** (Pomodoro 25m preset + custom minutes/seconds).

---

## 5. 3D Enclosure Printing Notes

Print the three separated parts for clean support-free assembly:
- `tinykey_enclosure-GasCan_Top_Shell.step`
- `tinykey_enclosure-GasCan_Bottom_Shell.step`
- `tinykey_enclosure-GasCan_Spout_Cap.step`

Designed for the XIAO ESP32-S3 + 128×64 I2C OLED + 802030 LiPo battery stacked beneath the PCB.
