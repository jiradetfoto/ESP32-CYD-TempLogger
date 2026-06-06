# Changelog

All notable changes to this project will be documented in this file.

## [3.0.0] - 2026-06-06
### Added (สิ่งที่เพิ่มเข้ามา)
- **Blynk IoT Cloud Integration:** The PC now acts as an IoT Gateway, sending real-time temperature and humidity data to the Blynk Cloud via HTTP REST API every 15 seconds.
  - *เพิ่มระบบส่งข้อมูลอุณหภูมิและความชื้นแบบ Real-time ขึ้น Blynk IoT Cloud ผ่าน HTTP REST API ทุกๆ 15 วินาที*
- **External Configuration File (`config.json`):** Blynk credentials (Auth Token, Server, Update Interval) are now loaded from a separate `config.json` file instead of being hardcoded in the source code.
  - *แยกข้อมูลรหัสลับ Blynk ออกจากซอร์สโค้ด ไปเก็บไว้ในไฟล์ `config.json` ที่แยกต่างหาก*
- **Auto-Generated Config:** On first run, if `config.json` does not exist, the program will automatically create one with empty default values and display a setup guide message.
  - *เมื่อรันครั้งแรก หากไม่มีไฟล์ config.json ระบบจะสร้างขึ้นมาให้อัตโนมัติพร้อมแสดงคำแนะนำ*
- **Graceful Blynk Fallback:** If no Blynk Auth Token is provided, the Blynk feature is silently disabled. SQLite logging and the local Web Dashboard continue to work normally without any errors.
  - *หากไม่มี Token ระบบจะปิด Blynk อัตโนมัติโดยไม่มี Error ส่วน SQLite และ Web Dashboard ยังทำงานได้ปกติ*
- **Example Config File (`config.json.example`):** Included as a reference for new users to quickly set up their own Blynk connection.
  - *มีไฟล์ตัวอย่างให้ผู้ใช้ใหม่สามารถก๊อปปี้ไปตั้งค่าใช้งานได้ทันที*

### Changed (สิ่งที่เปลี่ยนแปลง)
- **Dependency Update:** Added `requests` library for HTTP API communication with Blynk Cloud.
  - *เพิ่มไลบรารี `requests` สำหรับการสื่อสาร HTTP API กับ Blynk Cloud*
- **README & Documentation:** Completely rewritten to v3.0 with bilingual (Thai/English) content, system architecture diagram, and comprehensive setup guide for Blynk IoT.
  - *เขียน README ใหม่ทั้งหมดเป็นเวอร์ชัน 3.0 พร้อมเนื้อหา 2 ภาษา (ไทย/อังกฤษ) และคู่มือการตั้งค่า Blynk IoT*

### Security (ความปลอดภัย)
- **`.gitignore` Updated:** Added rules to prevent accidental upload of `config.json` (containing secrets) and `sensor_log.db` (local database) to Git repositories.
  - *อัปเดต `.gitignore` เพื่อป้องกันการอัปโหลดไฟล์ config.json (ที่มีรหัสลับ) และ sensor_log.db (ฐานข้อมูลส่วนตัว) ขึ้น Git*

---

## [2.0.0] - 2026-05-02

### Added (สิ่งที่เพิ่มเข้ามา)
- **Web Dashboard:** Integrated a Flask-based web server to serve a modern environment dashboard using Tailwind CSS and Chart.js.
  - *เพิ่มระบบ Web Dashboard สำหรับดูกราฟและข้อมูลแบบ Real-time ผ่านเบราว์เซอร์*
- **SQLite Integration:** Migrated from CSV storage to a robust SQLite database for better data integrity and querying.
  - *เปลี่ยนระบบเก็บข้อมูลจาก CSV เป็นฐานข้อมูล SQLite เพื่อความเสถียรและการสืบค้นที่รวดเร็ว*
- **Hourly Alignment:** Added logic to precisely align data saves to the start of each hour (e.g., 10:00, 11:00) based on the system clock.
  - *ระบบบันทึกข้อมูลให้ตรงตามต้นชั่วโมงของนาฬิกาคอมพิวเตอร์อัตโนมัติ*
- **Extremes Statistics:** Added API endpoints and UI cards to display Daily, Monthly, and All-Time Max/Min temperature records.
  - *เพิ่มการแสดงสถิติอุณหภูมิสูงสุด-ต่ำสุด รายวัน, รายเดือน และตลอดกาล*
- **System Tray Support:** Added a system tray icon using `pystray` for background operation and easy exit.
  - *เพิ่มไอคอนที่มุมขวาล่าง (System Tray) เพื่อให้รันโปรแกรมเป็นเบื้องหลังได้*
- **PyInstaller Compatibility:** Implemented dynamic path resolution to support running the script as a standalone `.exe`.
  - *ปรับปรุงโค้ดให้รองรับการแปลงเป็นไฟล์ .exe สำหรับใช้งานทั่วไป*

### Changed (สิ่งที่เปลี่ยนแปลง)
- **Architecture Shift:** Moved the hourly average calculation logic from the Arduino firmware to the Python backend to improve hardware stability.
  - *ย้ายการคำนวณค่าเฉลี่ยจากบอร์ด Arduino มาไว้ที่คอมพิวเตอร์ เพื่อให้บอร์ดทำงานได้เสถียรขึ้น*
- **Arduino Firmware:** Simplified the sketch to focus on real-time sensor reading and serial transmission.
  - *ปรับโค้ด Arduino ให้เหลือแค่การอ่านค่าเซนเซอร์และส่งข้อมูลแบบ Real-time*
- **UI Design:** Upgraded the dashboard to a premium Dark Mode / Glassmorphism aesthetic.
  - *ปรับโฉมหน้าเว็บให้ทันสมัยในรูปแบบ Dark Mode และ Glassmorphism*

### Removed (สิ่งที่ตัดออก)
- **CSV Logging:** Legacy CSV logging has been replaced by the SQLite database system.
  - *ยกเลิกการบันทึกข้อมูลลงไฟล์ CSV โดยเปลี่ยนไปใช้ SQLite แทน*

---

## [1.1.0] - 2025-02-28
### Added
- **Auto-Reconnect System:** The Python logger now automatically attempts to reconnect if the Arduino is disconnected.
- **Enhanced Error Handling:** Improved data validation for malformed serial data.

### Fixed
- Fixed an issue where the Python script would terminate upon losing the serial connection.
