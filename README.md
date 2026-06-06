
<div align="center">

# 🌡️ Arduino & Python TempLogger (v3.0)
### *IoT Logging System with Blynk Cloud, SQLite, Web Dashboard & Hourly Stats*
### *ระบบ IoT บันทึกอุณหภูมิผ่าน Blynk Cloud พร้อมฐานข้อมูล SQLite และหน้า Dashboard*

![Arduino](https://img.shields.io/badge/-Arduino-00979D?style=for-the-badge&logo=Arduino&logoColor=white)
![Python](https://img.shields.io/badge/-Python-3776AB?style=for-the-badge&logo=python&logoColor=white)
![Flask](https://img.shields.io/badge/-Flask-000000?style=for-the-badge&logo=flask&logoColor=white)
![Blynk](https://img.shields.io/badge/-Blynk_IoT-23C48E?style=for-the-badge&logo=blynk&logoColor=white)
![Tailwind](https://img.shields.io/badge/-TailwindCSS-38B2AC?style=for-the-badge&logo=tailwind-css&logoColor=white)
![Status](https://img.shields.io/badge/Status-Stable-success?style=for-the-badge)

</div>

---

### 📝 Project Overview (ภาพรวมโครงการ)
An intelligent temperature and humidity logging system that bridges Arduino hardware with a Python backend. The PC acts as an **IoT Gateway**, receiving raw sensor data from Arduino via USB Serial and forwarding it to the **Blynk IoT Cloud** for remote monitoring from anywhere in the world — all while simultaneously storing data locally in an SQLite database and serving a beautiful local Web Dashboard.

ระบบบันทึกอุณหภูมิและความชื้นอัจฉริยะที่เชื่อมต่อระหว่าง Arduino และ Python โดยคอมพิวเตอร์ PC ทำหน้าที่เป็น **IoT Gateway** รับข้อมูลดิบจากเซนเซอร์ผ่าน USB Serial แล้วส่งต่อขึ้น **Blynk IoT Cloud** เพื่อดูข้อมูลแบบ Real-time ได้จากทุกที่ในโลกผ่านแอปมือถือหรือเว็บ Blynk พร้อมทั้งเก็บข้อมูลลงฐานข้อมูล SQLite ในเครื่องและเปิดหน้า Web Dashboard ให้ดูในเครือข่ายท้องถิ่นได้อีกด้วย

---

## 🏗️ System Architecture (สถาปัตยกรรมระบบ)
```
[ Arduino + DHT22 ]
       │  USB Serial (sends raw data every ~2 seconds)
       ▼
[ PC (Python Gateway) ]
       ├── SQLite Database (hourly average, local storage)
       ├── Local Web Dashboard (http://localhost:5000)
       └── Blynk IoT Cloud (real-time, every 15 seconds)
              │
              ▼
       [ Blynk Mobile App / Web Console ]
```

---

## 🚀 Key Features (ฟีเจอร์เด่น)

- ☁️ **Blynk IoT Cloud:** Send real-time temperature & humidity data to Blynk Cloud for remote monitoring via mobile app or web console.
  - *ส่งข้อมูลอุณหภูมิและความชื้นแบบ Real-time ขึ้น Blynk Cloud เพื่อดูผ่านมือถือหรือเว็บจากทุกที่*
- 🌐 **Local Web Dashboard:** Beautiful line chart dashboard with Tailwind CSS and Chart.js (accessible at `http://localhost:5000`).
  - *หน้าจอแสดงผลกราฟเส้นสวยงามด้วย Tailwind CSS และ Chart.js*
- 💾 **SQLite Database:** Robust local data storage with hourly average calculations.
  - *จัดเก็บข้อมูลลงฐานข้อมูลมาตรฐาน มั่นคง และสืบค้นย้อนหลังได้รวดเร็ว*
- ⏱️ **Hourly Alignment:** Automatically saves averaged data at the start of every hour (e.g., 10:00, 11:00).
  - *บันทึกข้อมูลค่าเฉลี่ยทุก "ต้นชั่วโมง" อัตโนมัติ เพื่อความเป็นระเบียบของข้อมูล*
- 📊 **Advanced Stats:** Daily, Monthly, and All-Time Max/Min temperature records with timestamps.
  - *คำนวณค่าสูงสุด-ต่ำสุด ของวัน, เดือน และตลอดกาล พร้อมระบุเวลาที่เกิดขึ้น*
- 🖥️ **System Tray:** Runs silently in the system tray with support for windowless mode (`pythonw`).
  - *ทำงานเงียบๆ อยู่ที่มุมขวาล่าง และรองรับการรันแบบซ่อนหน้าต่าง*
- 🔒 **Secure Config:** Blynk credentials are stored in a separate `config.json` file (excluded from Git) — safe for sharing and distribution.
  - *ข้อมูลรหัสลับ Blynk ถูกเก็บในไฟล์ config.json แยกต่างหาก (ไม่ถูกอัปโหลดขึ้น Git) ปลอดภัยสำหรับการแจกจ่าย*

---

## 🛠️ Hardware & Wiring (อุปกรณ์และการต่อวงจร)

- 1️⃣ **Arduino Board** (Uno/Nano)
- 2️⃣ **DHT22 Sensor** (Pin 2)
- 3️⃣ **I2C LCD Display 16x2** (SDA -> A4, SCL -> A5)

---

## 💻 Installation & Usage (การติดตั้งและใช้งาน)

### 1. Arduino Setup
1. Install Arduino Libraries: `DHT sensor library` and `LiquidCrystal I2C`
   - *ติดตั้ง Library: `DHT sensor library` และ `LiquidCrystal I2C`*
2. Upload the sketch from `arduino/sensor_logging/` to your board.
   - *อัปโหลดโค้ดในโฟลเดอร์ `arduino/sensor_logging/` ลงบอร์ด*

### 2. Python Setup
1. Install Python 3.x / *ติดตั้ง Python 3.x*
2. Install required libraries / *ติดตั้ง Libraries ที่จำเป็น:*
   ```bash
   pip install pyserial pystray Pillow flask requests
   ```

### 3. Blynk IoT Setup (Optional / ตั้งค่า Blynk - ทำหรือไม่ทำก็ได้)
> If you skip this step, the program will still work normally with local SQLite storage and Web Dashboard. Only the Blynk cloud feature will be disabled.
>
> *หากข้ามขั้นตอนนี้ โปรแกรมจะยังคงทำงานได้ปกติกับ SQLite และ Web Dashboard ในเครื่อง เพียงแค่ฟีเจอร์ Blynk Cloud จะถูกปิดไว้*

1. Register and log in at [blynk.cloud](https://blynk.cloud)
   - *สมัครและเข้าสู่ระบบที่ [blynk.cloud](https://blynk.cloud)*
2. Create a **Template** (e.g., `Temp Logger`), Hardware: `Arduino`, Connection: `WiFi`
   - *สร้าง Template ใหม่ เช่น `Temp Logger`*
3. Add **Datastreams**:
   - `V1` → Temperature (Double, Min: 0, Max: 100, Unit: °C)
   - `V2` → Humidity (Double, Min: 0, Max: 100, Unit: %)
4. Create a **Device** from the template and copy the **Auth Token**.
   - *สร้าง Device จาก Template แล้วก๊อปปี้ Auth Token*
5. Copy `python/config.json.example` to `python/config.json` and fill in your token:
   - *ก๊อปปี้ไฟล์ตัวอย่างแล้วใส่ Token ของคุณ:*
   ```json
   {
     "BLYNK_TEMPLATE_NAME": "Temp Logger",
     "BLYNK_AUTH_TOKEN": "YOUR_TOKEN_HERE",
     "BLYNK_SERVER": "blynk.cloud",
     "BLYNK_UPDATE_INTERVAL": 15
   }
   ```
   > **Note:** If you run the program without creating `config.json` first, the program will automatically generate one for you with empty values.
   >
   > *หมายเหตุ: หากยังไม่ได้สร้างไฟล์ config.json ระบบจะสร้างขึ้นมาให้อัตโนมัติเมื่อรันโปรแกรมครั้งแรก*

### 4. Start Program (เริ่มรันโปรแกรม)
```bash
python python/DHT22.py
```
*Run in windowless mode (no console window) / รันแบบซ่อนหน้าต่าง:*
```bash
pythonw python/DHT22.py
```

### 5. View Dashboard (ดูข้อมูล)
- **Local Dashboard:** Open your browser to 👉 **http://localhost:5000**
- **Blynk Dashboard:** Open the Blynk mobile app or [blynk.cloud](https://blynk.cloud) web console.

---

## 📂 File Structure (โครงสร้างไฟล์)
| File / Folder | Description (EN) | คำอธิบาย (TH) |
|:---|:---|:---|
| `arduino/` | Arduino firmware sketch | โค้ดสำหรับบอร์ด Arduino |
| `python/DHT22.py` | Main Python script (Gateway + Web Server) | สคริปต์หลัก Python |
| `python/templates/` | HTML Dashboard template | ไฟล์ HTML Dashboard |
| `python/config.json.example` | Example configuration file for Blynk | ไฟล์ตัวอย่างการตั้งค่า Blynk |
| `python/config.json` | Your local config (auto-generated, git-ignored) | ไฟล์ตั้งค่าส่วนตัว (สร้างอัตโนมัติ, ไม่อัปโหลดขึ้น Git) |
| `python/sensor_log.db` | SQLite database (auto-generated, git-ignored) | ฐานข้อมูล SQLite (สร้างอัตโนมัติ, ไม่อัปโหลดขึ้น Git) |

---

### ⚙️ Configuration (การตั้งค่า)

| Setting | Location | Default | Description (EN) | คำอธิบาย (TH) |
|:---|:---|:---|:---|:---|
| `BAUD_RATE` | `DHT22.py` | `9600` | Serial communication speed | ความเร็วการเชื่อมต่อ Serial |
| `Port Detection` | `DHT22.py` | Auto | Automatically detects Arduino port | ค้นหาพอร์ต Arduino อัตโนมัติ |
| `BLYNK_AUTH_TOKEN` | `config.json` | `""` (empty) | Your Blynk device auth token | รหัส Token ของ Blynk |
| `BLYNK_SERVER` | `config.json` | `blynk.cloud` | Blynk server address | ที่อยู่เซิร์ฟเวอร์ Blynk |
| `BLYNK_UPDATE_INTERVAL` | `config.json` | `15` | Seconds between Blynk uploads | ความถี่ในการส่งข้อมูลไป Blynk (วินาที) |

---

## 📊 Data Flow Comparison (เปรียบเทียบการไหลของข้อมูล)

| Feature | 💾 SQLite (Local) | ☁️ Blynk (Cloud) |
|:---|:---|:---|
| **Data Type** / ชนิดข้อมูล | Hourly Average / ค่าเฉลี่ยรายชั่วโมง | Real-time Current / ค่าปัจจุบัน ณ วินาทีนั้น |
| **Frequency** / ความถี่ | Every 1 hour / ทุก 1 ชั่วโมง | Every 15 seconds / ทุก 15 วินาที |
| **Purpose** / จุดประสงค์ | Long-term historical analysis / วิเคราะห์ย้อนหลังระยะยาว | Real-time monitoring & alerts / ติดตามดูค่าแบบทันท่วงที |
| **Requires Internet** / ต้องการอินเทอร์เน็ต | ❌ No | ✅ Yes |

<br>

Developed with ❤️ by a passionate Arduino beginner.
