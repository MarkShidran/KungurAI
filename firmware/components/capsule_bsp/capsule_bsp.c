#include "capsule_bsp.h"
#include "driver/gpio.h"
#include "driver/i2c_master.h"
#include "driver/ledc.h"
#include "driver/spi_master.h"
#include "driver/sdspi_host.h"
#include "esp_adc/adc_oneshot.h"
#include "esp_adc/adc_cali_scheme.h"
#include "esp_log.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "esp_vfs_fat.h"
#include "ff.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "led_strip.h"
#include "soc/rtc_cntl_struct.h"
#include "soc/usb_serial_jtag_struct.h"
#include <stdlib.h>
#include <string.h>
#include <sys/time.h>

static i2c_master_dev_handle_t rtc;
static led_strip_handle_t strip;
static adc_oneshot_unit_handle_t adc;
static adc_cali_handle_t cal;
static sdmmc_card_t *mounted_card;
static sdspi_dev_handle_t raw_device;
static bool spi_ready;

static bool rtc_read(uint8_t reg, uint8_t *data, size_t size)
{
    return rtc && i2c_master_transmit_receive(rtc, &reg, 1, data, size, 50) == ESP_OK;
}

static bool rtc_write(uint8_t reg, const uint8_t *data, size_t size)
{
    uint8_t bus[8] = {reg};
    if (!rtc || size > 7) return false;
    for (size_t i = 0; i < size; i++) bus[i + 1] = data[i];
    return i2c_master_transmit(rtc, bus, size + 1, 50) == ESP_OK;
}

static bool rtc_byte(uint8_t reg, uint8_t value)
{
    return rtc_write(reg, &value, 1);
}

static uint8_t bcd(unsigned value) { return ((value / 10) << 4) | (value % 10); }
static unsigned decimal(uint8_t value) { return (value >> 4) * 10 + (value & 15); }

static bool read_calendar(time_t *epoch)
{
    uint8_t r[7];
    if (!rtc_read(2, r, sizeof(r)) || (r[0] & 0x80)) return false;
    struct tm tm = {
        .tm_sec = decimal(r[0] & 0x7f), .tm_min = decimal(r[1] & 0x7f),
        .tm_hour = decimal(r[2] & 0x3f), .tm_mday = decimal(r[3] & 0x3f),
        .tm_mon = (int)decimal(r[5] & 0x1f) - 1, .tm_year = 100 + decimal(r[6]),
    };
    if (tm.tm_sec > 59 || tm.tm_min > 59 || tm.tm_hour > 23 ||
        tm.tm_mday < 1 || tm.tm_mday > 31 || tm.tm_mon < 0 || tm.tm_mon > 11) return false;
    *epoch = mktime(&tm);
    return *epoch >= 946684800 && *epoch < CLOCK_VALID_UNTIL;
}

static bool write_calendar(time_t epoch)
{
    struct tm tm;
    if (!gmtime_r(&epoch, &tm)) return false;
    const uint8_t data[] = {bcd(tm.tm_sec), bcd(tm.tm_min), bcd(tm.tm_hour),
                            bcd(tm.tm_mday), tm.tm_wday, bcd(tm.tm_mon + 1), bcd(tm.tm_year % 100)};
    return rtc_write(2, data, sizeof(data));
}

bool capsule_clock_save(void)
{
    time_t epoch = time(NULL);
    return epoch >= CLOCK_VALID_FROM && epoch < CLOCK_VALID_UNTIL && write_calendar(epoch);
}

bool capsule_clock_set(time_t epoch)
{
    if (epoch < CLOCK_VALID_FROM || epoch >= CLOCK_VALID_UNTIL) return false;
    struct timeval tv = {.tv_sec = epoch};
    return settimeofday(&tv, NULL) == 0 && write_calendar(epoch);
}

bool capsule_schedule(unsigned minutes)
{
    if (!rtc) return false;
    if (!rtc_byte(0x01, 0) || !rtc_byte(0x0e, 3)) return false;
    if (!minutes) return true;
    if (minutes <= 255)
        return rtc_byte(0x0f, minutes) && rtc_byte(0x01, 1) && rtc_byte(0x0e, 0x83);

    // Eight-bit countdown tops out at 255 minutes. The calendar alarm handles 360.
    time_t epoch;
    if (!read_calendar(&epoch)) {
        epoch = 946684800; // Synthetic calendar for alarms only, never used to timestamp a note.
        if (!write_calendar(epoch)) return false;
    }
    epoch = (epoch / 60 + minutes) * 60;
    struct tm tm;
    if (!gmtime_r(&epoch, &tm)) return false;
    uint8_t alarm[] = {bcd(tm.tm_min), bcd(tm.tm_hour), bcd(tm.tm_mday), 0x80};
    return rtc_write(0x09, alarm, sizeof(alarm)) && rtc_byte(0x01, 2);
}

bool capsule_init(bool *timer_wake)
{
    setenv("TZ", "UTC0", 1);
    tzset();
    gpio_config_t buttons = {.pin_bit_mask = (1ULL << WAKE_PIN) | 1ULL, .mode = GPIO_MODE_INPUT,
                             .pull_up_en = GPIO_PULLUP_ENABLE};
    gpio_config(&buttons);
    i2c_master_bus_handle_t bus;
    i2c_master_bus_config_t bus_cfg = {.i2c_port = I2C_NUM_0, .scl_io_num = 10, .sda_io_num = 8,
                                       .clk_source = I2C_CLK_SRC_DEFAULT, .glitch_ignore_cnt = 7};
    i2c_device_config_t dev_cfg = {.dev_addr_length = I2C_ADDR_BIT_LEN_7, .device_address = 0x51,
                                  .scl_speed_hz = 100000};
    if (i2c_new_master_bus(&bus_cfg, &bus) == ESP_OK) i2c_master_bus_add_device(bus, &dev_cfg, &rtc);
    uint8_t flags = 0;
    bool ok = rtc_read(1, &flags, 1) && capsule_schedule(0);
    *timer_wake = ok && (flags & 0x0c);
    time_t epoch;
    if (read_calendar(&epoch) && epoch >= CLOCK_VALID_FROM) {
        struct timeval tv = {.tv_sec = epoch};
        settimeofday(&tv, NULL);
    }

    gpio_set_level(38, 1);
    gpio_config(&(gpio_config_t){.pin_bit_mask = 1ULL << 38, .mode = GPIO_MODE_OUTPUT});
    led_strip_config_t leds = {.strip_gpio_num = 21, .max_leds = 1, .led_model = LED_MODEL_WS2812};
    led_strip_rmt_config_t rmt = {.resolution_hz = 10000000};
    if (led_strip_new_rmt_device(&leds, &rmt, &strip) == ESP_OK) led_strip_clear(strip);

    adc_oneshot_unit_init_cfg_t unit = {.unit_id = ADC_UNIT_1};
    adc_oneshot_chan_cfg_t channel = {.atten = ADC_ATTEN_DB_12, .bitwidth = ADC_BITWIDTH_DEFAULT};
    adc_cali_curve_fitting_config_t curve = {.unit_id = ADC_UNIT_1, .chan = ADC_CHANNEL_5,
                                              .atten = ADC_ATTEN_DB_12, .bitwidth = ADC_BITWIDTH_DEFAULT};
    if (adc_oneshot_new_unit(&unit, &adc) == ESP_OK &&
        adc_oneshot_config_channel(adc, ADC_CHANNEL_5, &channel) == ESP_OK)
        adc_cali_create_scheme_curve_fitting(&curve, &cal);
    return ok;
}

bool capsule_wake(void) { return gpio_get_level(WAKE_PIN) == 0; }
bool capsule_g0(void) { return gpio_get_level(G0_PIN) == 0; }

int capsule_battery_mv(void)
{
    if (!cal) return -1;
    int total = 0;
    for (int i = 0; i < 8; i++) {
        int raw, mv;
        if (adc_oneshot_read(adc, ADC_CHANNEL_5, &raw) != ESP_OK ||
            adc_cali_raw_to_voltage(cal, raw, &mv) != ESP_OK) return -1;
        total += mv;
    }
    return total / 4;
}

void capsule_led(led_state_t state, int brightness)
{
    if (!strip) return;
    static const uint8_t rgb[][3] = {
        [LED_READY] = {0, 60, 0}, [LED_PENDING] = {140, 80, 0},
        [LED_PTT] = {160, 0, 0}, [LED_HANDS_FREE] = {160, 0, 0},
        [LED_WIFI] = {0, 0, 170}, [LED_BLE] = {0, 125, 140},
        [LED_MSC] = {110, 0, 160}, [LED_ERROR] = {180, 0, 0},
    };
    unsigned phase = (esp_timer_get_time() / 1000) % 1600;
    unsigned triangle = phase < 800 ? phase : 1600 - phase;
    unsigned fraction = 20 + triangle / 10;
    if (state == LED_PTT || state == LED_MSC) fraction = 100;
    if (state == LED_ERROR) fraction = phase % 400 < 200 ? 100 : 0;
    unsigned scale = brightness * fraction;
    led_strip_set_pixel(strip, 0, rgb[state][0] * scale / 10000, rgb[state][1] * scale / 10000,
                        rgb[state][2] * scale / 10000);
    led_strip_refresh(strip);
}

void capsule_tone(tone_t tone, bool enabled)
{
    if (!enabled) return;
    static const unsigned pitches[][4] = {
        [TONE_PTT] = {3200}, [TONE_HANDS_FREE] = {2700, 3500},
        [TONE_PTT_STOP] = {2600, 2600}, [TONE_HANDS_FREE_STOP] = {3400, 2500},
        [TONE_SYNC] = {2850, 3750}, [TONE_ERROR] = {2050, 2050, 2050},
        [TONE_BLE] = {2900, 3100}, [TONE_MSC] = {2400},
    };
    ledc_timer_config_t timer = {.speed_mode = LEDC_LOW_SPEED_MODE, .duty_resolution = LEDC_TIMER_8_BIT,
                                  .timer_num = LEDC_TIMER_0, .freq_hz = 3000, .clk_cfg = LEDC_AUTO_CLK};
    ledc_channel_config_t channel = {.gpio_num = BUZZER_PIN, .speed_mode = LEDC_LOW_SPEED_MODE,
                                    .channel = LEDC_CHANNEL_0, .timer_sel = LEDC_TIMER_0};
    if (ledc_timer_config(&timer) == ESP_OK && ledc_channel_config(&channel) == ESP_OK) {
        for (unsigned i = 0; pitches[tone][i]; i++) {
            ledc_set_freq(LEDC_LOW_SPEED_MODE, LEDC_TIMER_0, pitches[tone][i]);
            ledc_set_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0, 42);
            ledc_update_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0);
            vTaskDelay(pdMS_TO_TICKS(40));
            ledc_stop(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0, 0);
            vTaskDelay(pdMS_TO_TICKS(30));
        }
    }
    gpio_set_level(BUZZER_PIN, 0);
    gpio_set_direction(BUZZER_PIN, GPIO_MODE_OUTPUT);
}

void capsule_power_off(void)
{
    if (strip) led_strip_clear(strip);
    gpio_set_level(38, 0);
    gpio_set_level(HOLD_PIN, 0);
}

void capsule_reboot(void)
{
    USB_SERIAL_JTAG.conf0.phy_sel = 0;
    RTCCNTL.usb_conf.sw_usb_phy_sel = 0;
    RTCCNTL.usb_conf.sw_hw_usb_phy_sel = 0;
    vTaskDelay(pdMS_TO_TICKS(100));
    esp_restart();
}

static bool init_spi(void)
{
    if (spi_ready) return true;
    spi_bus_config_t cfg = {.mosi_io_num = 12, .miso_io_num = 39, .sclk_io_num = 14,
                            .quadwp_io_num = -1, .quadhd_io_num = -1, .max_transfer_sz = 16384};
    spi_ready = spi_bus_initialize(SPI2_HOST, &cfg, SPI_DMA_CH_AUTO) == ESP_OK;
    return spi_ready;
}

bool capsule_sd_mount(void)
{
    if (mounted_card) return true;
    if (!init_spi()) return false;
    sdmmc_host_t host = SDSPI_HOST_DEFAULT();
    host.slot = SPI2_HOST;
    sdspi_device_config_t slot = SDSPI_DEVICE_CONFIG_DEFAULT();
    slot.host_id = SPI2_HOST;
    slot.gpio_cs = 11;
    esp_vfs_fat_mount_config_t config = {.max_files = 8, .format_if_mount_failed = false};
    if (esp_vfs_fat_sdspi_mount(SD_ROOT, &host, &slot, &config, &mounted_card) != ESP_OK) return false;
    char label[32];
    if (f_getlabel("0:", label, NULL) == FR_OK && strcmp(label, "KUNGUR_AI") &&
        f_setlabel("0:KUNGUR_AI") != FR_OK) ESP_LOGW("capsule", "Could not set SD volume label");
    return true;
}

bool capsule_sd_unmount(void)
{
    if (!mounted_card) return true;
    esp_err_t err = esp_vfs_fat_sdcard_unmount(SD_ROOT, mounted_card);
    mounted_card = NULL;
    return err == ESP_OK;
}

sdmmc_card_t *capsule_sd_raw_open(void)
{
    if (mounted_card || !init_spi()) return NULL;
    sdspi_device_config_t slot = SDSPI_DEVICE_CONFIG_DEFAULT();
    slot.host_id = SPI2_HOST;
    slot.gpio_cs = 11;
    if (sdspi_host_init_device(&slot, &raw_device) != ESP_OK) return NULL;
    sdmmc_host_t host = SDSPI_HOST_DEFAULT();
    host.slot = raw_device;
    sdmmc_card_t *card = calloc(1, sizeof(*card));
    if (card && sdmmc_card_init(&host, card) == ESP_OK) return card;
    capsule_sd_raw_close(card);
    return NULL;
}

void capsule_sd_raw_close(sdmmc_card_t *card)
{
    sdspi_host_remove_device(raw_device);
    free(card);
}

bool capsule_sd_free(uint64_t *bytes)
{
    uint64_t total;
    return esp_vfs_fat_info(SD_ROOT, &total, bytes) == ESP_OK;
}
