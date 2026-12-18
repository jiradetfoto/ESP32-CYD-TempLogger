#pragma once
#define LGFX_USE_V1
#include <LovyanGFX.hpp>

// ============================================================
// ตั้งค่าฮาร์ดแวร์จอ ESP32-2432S028 (CYD 2.8" 240x320)
// CYD_PANEL_TYPE: 0 = ILI9341_2 (CYD ยอดนิยม), 1 = ST7789, 2 = ILI9341
// หากสีกลับด้าน (Negative) ให้เปลี่ยน CYD_INVERT_COLORS เป็น true/false
// หากสีแดง-น้ำเงินสลับกัน ให้เปลี่ยน CYD_RGB_ORDER เป็น true/false
// ============================================================
#define CYD_PANEL_TYPE    0
#define CYD_INVERT_COLORS false
#define CYD_RGB_ORDER     false

class LGFX : public lgfx::LGFX_Device {
#if CYD_PANEL_TYPE == 0
  lgfx::Panel_ILI9341_2 _panel_instance;
#elif CYD_PANEL_TYPE == 1
  lgfx::Panel_ST7789    _panel_instance;
#else
  lgfx::Panel_ILI9341   _panel_instance;
#endif
  lgfx::Bus_SPI         _bus_instance;
  lgfx::Light_PWM       _light_instance;

public:
  LGFX(void) {
    // 1. ตั้งค่า SPI Bus (ขา HSPI ของบอร์ด ESP32-2432S028)
    {
      auto cfg = _bus_instance.config();
      cfg.spi_host    = SPI2_HOST;
      cfg.spi_mode    = 0;
      cfg.freq_write  = 27000000;
      cfg.freq_read   = 8000000;
      cfg.spi_3wire   = false;
      cfg.use_lock    = true;
      cfg.dma_channel = SPI_DMA_CH_AUTO;
      cfg.pin_sclk    = 14;
      cfg.pin_mosi    = 13;
      cfg.pin_miso    = 12;
      cfg.pin_dc      = 2;
      _bus_instance.config(cfg);
      _panel_instance.setBus(&_bus_instance);
    }

    // 2. ตั้งค่า Panel หน้าจอ 240x320
    {
      auto cfg = _panel_instance.config();
      cfg.pin_cs           = 15;
      cfg.pin_rst          = -1;
      cfg.pin_busy         = -1;
      cfg.panel_width      = 240;
      cfg.panel_height     = 320;
      cfg.memory_width     = 240;
      cfg.memory_height    = 320;
      cfg.offset_x         = 0;
      cfg.offset_y         = 0;
      cfg.offset_rotation  = 0;
      cfg.dummy_read_pixel = 8;
      cfg.dummy_read_bits  = 1;
#if CYD_PANEL_TYPE == 1
      cfg.readable         = false;
#else
      cfg.readable         = true;
#endif
      cfg.invert           = CYD_INVERT_COLORS;
      cfg.rgb_order        = CYD_RGB_ORDER;
      cfg.dlen_16bit       = false;
      cfg.bus_shared       = false;
      _panel_instance.config(cfg);
    }

    // 3. ตั้งค่า Backlight PWM (GPIO 21)
    {
      auto cfg = _light_instance.config();
      cfg.pin_bl      = 21;
      cfg.invert      = false;
      cfg.freq        = 44100;
      cfg.pwm_channel = 7;
      _light_instance.config(cfg);
      _panel_instance.setLight(&_light_instance);
    }

    setPanel(&_panel_instance);
  }
};
