<div align="center">

# 🌡️ ESP32 CYD TempLogger
### *ESP32-2432S028R (CYD) + DHT22 + Rust PC Logger + Android Companion App*
### *ระบบตรวจวัดและบันทึกอุณหภูมิและความชื้นอัจฉริยะด้วยจอ ESP32 CYD พร้อมโปรแกรม PC (Rust) และแอป Android*

![ESP32](https://img.shields.io/badge/-ESP32_CYD-E7352C?style=for-the-badge&logo=espressif&logoColor=white)
![Rust](https://img.shields.io/badge/-Rust-000000?style=for-the-badge&logo=rust&logoColor=white)
![Android](https://img.shields.io/badge/-Android_Compose-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![SQLite](https://img.shields.io/badge/-SQLite-003B57?style=for-the-badge&logo=sqlite&logoColor=white)

</div>

---

## 📝 Overview (ภาพรวมโครงการ)

An integrated local IoT temperature & humidity monitoring system built around the **ESP32-2432S028R (Cheap Yellow Display 2.8" 240×320)** and **DHT22** sensor. The ESP32 displays real-time temperature, humidity, and weather-reactive animated GIFs on its TFT screen, queues readings offline on MicroSD when Wi-Fi/PC is unavailable, and exposes a local HTTP API for the **Rust PC Logger** and **Android Companion App**.

ระบบวัดอุณหภูมิและความชื้นแบบทำงานในเครือข่ายท้องถิ่น (LAN / USB) โดยใช้บอร์ดจอ **ESP32 CYD (2.8" 240×320)** อ่านค่าจาก **DHT22** แสดงผลคู่กับภาพ GIF ตามช่วงอุณหภูมิ รองรับคิวข้อมูลออฟไลน์บน MicroSD และเชื่อมต่อกับ **โปรแกรม PC (Rust System Tray + Web Dashboard)** รวมถึง **แอป Android (Jetpack Compose)**

---

## 📥 Downloads (ดาวน์โหลดสำหรับใช้งาน)

- **Android App (`CYD-Temp-Monitor.apk`) & Windows PC Logger (`DHT22-Windows.zip`)**:
  Download the latest pre-built files from [**GitHub Releases**](../../releases/latest).
  - *บน Android: ดาวน์โหลดไฟล์ `CYD-Temp-Monitor.apk` แล้วกดเปิดเพื่อติดตั้ง (อนุญาต Install unknown apps หากระบบถาม)*

---

## 📁 Repository Structure (โครงสร้างโฟลเดอร์)

```text
├── firmware/
│   └── esp32_cyd_logging/        # ESP32 CYD Arduino/LovyanGFX firmware
│       ├── esp32_cyd_logging.ino
│       ├── LGFX_CYD.h            # Display & SPI pin configuration (CYD 2.8")
│       ├── thai_labels.h         # Thai label bitmaps/data
│       └── wifi_config.h.example # Template for Wi-Fi & PC URL (copy to wifi_config.h)
├── dht22-logger/                 # Rust PC Tray Logger & Local Web Dashboard (:5000)
│   ├── Cargo.toml
│   ├── Cargo.lock
│   ├── icons8.ico
│   ├── src/main.rs
│   └── templates/index.html
├── android_app/                  # Kotlin Jetpack Compose Android App
├── gifs/                         # Default GIFs for SD card / status states
│   ├── cold.gif                  # Cold state default (/cold.gif)
│   ├── comfy.gif                 # Comfortable state default (/comfy.gif)
│   └── hot.gif                   # Hot state default (/hot.gif)
├── deploy.ps1                    # Build dht22-logger & sync runtime files to production folder
└── .gitignore
```

---

## 🛠️ Setup & Usage (การติดตั้งและใช้งาน)

### 1. ESP32 CYD Firmware (`firmware/esp32_cyd_logging/`)
- **Hardware**: ESP32-2432S028R (CYD), DHT22 on `GPIO 27` (`DHTPIN`), MicroSD `CS = GPIO 5`.
- **Libraries**: `LovyanGFX`, `AnimatedGIF`, `DHT sensor library` (plus standard ESP32 core libraries: `WiFi`, `WebServer`, `HTTPClient`, `Preferences`, `SD`, `ESPmDNS`).
- **Configuration**:
  1. Copy `firmware/esp32_cyd_logging/wifi_config.h.example` to `firmware/esp32_cyd_logging/wifi_config.h` (this file is gitignored).
  2. Fill in `WIFI_SSID`, `WIFI_PASSWORD`, and `DEFAULT_PC_URL`.
  3. Open `esp32_cyd_logging.ino` in Arduino IDE and flash to your ESP32 board.
- **Default SD Card GIFs**:
  Copy `gifs/cold.gif`, `gifs/comfy.gif`, and `gifs/hot.gif` to the root of your MicroSD card (`/cold.gif`, `/comfy.gif`, `/hot.gif`).

### 2. Rust PC Logger (`dht22-logger/`)
- **Requirements**: Rust toolchain (`cargo`).
- Build & run locally:
  ```powershell
  cargo build --release --manifest-path .\dht22-logger\Cargo.toml
  ```
- Serves the local Web Dashboard on `http://127.0.0.1:5000`, logs hourly/rolling readings into `sensor_log.db` (SQLite), runs in the Windows System Tray, and syncs display settings (`display_config.json`) & GIFs to the ESP32 over Wi-Fi or USB Serial.

### 3. Deploy to Production Runtime (`deploy.ps1`)
Keep source code in this Git repository and deploy compiled runtime files to your production folder (default: `E:\Games\DataLogger`) without touching `sensor_log.db`, `display_config.json`, or existing custom GIFs:

```powershell
.\deploy.ps1
```

To also copy the default GIFs into the production `gifs/` folder:
```powershell
.\deploy.ps1 -CopyDefaultGifs
```

### 4. Android Companion App (`android_app/`)
- Open `android_app/` in Android Studio (Kotlin + Jetpack Compose + Material 3, Gradle wrapper included).
- Discovers and connects to the ESP32 CYD on your LAN to monitor readings and customize display settings/media.
