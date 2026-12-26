#include "ble_link.h"
#include "capsule_bsp.h"
#include "config_store.h"
#include "note_logic.h"
#include "notes_store.h"
#include "recorder.h"
#include "sync_engine.h"
#include "usb_msc.h"
#include "driver/gpio.h"
#include "driver/usb_serial_jtag.h"
#include "hal/usb_serial_jtag_ll.h"
#include "esp_event.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "esp_netif.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "nvs_flash.h"
#include "nvs.h"
#include <stdatomic.h>
#include <errno.h>
#include <sys/stat.h>

static device_config_t cfg;
static buttons_t buttons;
static mode_t_note mode;
static unsigned pending, failures;
static bool sd_ok, network_ready, nvs_ready, rtc_ok, low_battery, boot_sync;
static uint32_t last_activity, last_led, last_battery, error_since, cancelled_at;
static bool show_error, recover_after_record;
static atomic_bool job_done, job_cancel;
static bool job_result;
static bool ble_auto_mode, ble_interrupt_for_rec, auto_ble_armed, defer_sync;
static uint32_t ble_search_ms, record_saved_ms;

static uint32_t millis(void) { return esp_timer_get_time() / 1000; }

static void error_signal(void)
{
    error_since = millis();
    show_error = true;
    capsule_tone(TONE_ERROR, cfg.sound);
}

static void refresh_pending(void)
{
    pending = sd_ok ? notes_pending(RECORDINGS) : 0;
}

static void save_failures(void)
{
    nvs_handle_t handle;
    if (nvs_open("kungur", NVS_READWRITE, &handle) == ESP_OK) {
        if (nvs_set_u8(handle, "sync_failures", failures) == ESP_OK) nvs_commit(handle);
        nvs_close(handle);
    }
}

static void sync_job(void *arg)
{
    mode_t_note job = (mode_t_note)(uintptr_t)arg;
    job_result = job == WIFI ? sync_engine_run(&cfg, &job_cancel)
                             : ble_link_run(&cfg, &job_cancel, ble_auto_mode, ble_search_ms);
    job_done = true;
    vTaskDelete(NULL);
}

static bool configured(void)
{
    return network_ready && cfg.wifi_count && cfg.server_url[0] && cfg.api_key[0];
}

static bool poll_usb_auto_ble;

static action_t poll_usb_cmd(void)
{
    if (!usb_serial_jtag_is_connected() || !usb_serial_jtag_ll_rxfifo_data_available())
        return NONE;
    uint8_t buf[16];
    uint32_t n = usb_serial_jtag_ll_read_rxfifo(buf, sizeof(buf));
    for (uint32_t i = 0; i < n; i++) {
        if (buf[i] == 'M') return ENTER_MSC;
        if (buf[i] == 'W') return SYNC_WIFI;
        if (buf[i] == 'B') return START_BLE;
        if (buf[i] == 'A') {
            poll_usb_auto_ble = true;
            return NONE;
        }
        if (buf[i] == 'T') return START_HANDS_FREE;
        if (buf[i] == 'S') {
            ESP_LOGI("kungur", "Status: sd=%d cfg=%d rtc=%d pending=%u wifi=%u bat=%dmV heap=%u",
                     sd_ok, configured(), rtc_ok, pending, (unsigned)cfg.wifi_count,
                     capsule_battery_mv(),
                     (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
        }
    }
    return NONE;
}

static bool poll_usb_stop(void)
{
    if (!usb_serial_jtag_is_connected() || !usb_serial_jtag_ll_rxfifo_data_available())
        return false;
    uint8_t buf[16];
    uint32_t n = usb_serial_jtag_ll_read_rxfifo(buf, sizeof(buf));
    for (uint32_t i = 0; i < n; i++)
        if (buf[i] == 'T') return true;
    return false;
}

static void begin_job(mode_t_note job)
{
    if (!sd_ok || (job == WIFI && pending && !configured())) {
        error_signal();
        return;
    }
    if (job == WIFI && !pending) {
        capsule_tone(TONE_SYNC, cfg.sound);
        return;
    }
    if (job == BLE && !ble_auto_mode) capsule_tone(TONE_BLE, cfg.sound);
    job_done = job_cancel = false;
    ESP_LOGI("kungur", "Mode %d internal heap %u, largest block %u", job,
             (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT),
             (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
    if (xTaskCreate(sync_job, "sync", 10240, (void *)(uintptr_t)job, 4, NULL) == pdPASS)
        mode = job;
    else error_signal();
}

static void begin_ble_job(bool auto_mode, uint32_t timeout_ms)
{
    ble_auto_mode = auto_mode;
    ble_search_ms = timeout_ms;
    ble_interrupt_for_rec = false;
    begin_job(BLE);
    if (mode != BLE) ble_auto_mode = false;
}

static void begin_recording(mode_t_note recording)
{
    ESP_LOGI("kungur", "begin_recording mode=%d sd=%d nvs=%d", recording, sd_ok, nvs_ready);
    if (!sd_ok || !nvs_ready) {
        error_signal();
        return;
    }
    capsule_led(recording == PTT ? LED_PTT : LED_HANDS_FREE, cfg.led_brightness);
    capsule_tone(recording == PTT ? TONE_PTT : TONE_HANDS_FREE, cfg.sound);
    if (recording == PTT && !capsule_wake()) {
        ESP_LOGW("kungur", "PTT aborted: WAKE released during start tone");
        return;
    }
    if (recorder_start(cfg.max_note_minutes)) mode = recording;
    else error_signal();
}

static void show_state(uint32_t now)
{
    if (now - last_led < 40) return;
    last_led = now;
    if (show_error && now - error_since >= 4000) show_error = false;
    led_state_t state = LED_READY;
    switch (mode) {
    case PTT: state = LED_PTT; break;
    case HANDS_FREE: state = LED_HANDS_FREE; break;
    case WIFI: state = LED_WIFI; break;
    case BLE: state = LED_BLE; break;
    case MSC: state = LED_MSC; break;
    case IDLE:
        if (!sd_ok || show_error) state = LED_ERROR;
        else if (pending || low_battery) state = LED_PENDING;
        break;
    }
    capsule_led(state, cfg.led_brightness);
}

static void record_step(action_t action)
{
    rec_result_t result = recorder_step(action == STOP_NOTE || (mode == PTT && !buttons.wake.stable));
    if (result == REC_MORE) return;
    mode_t_note previous = mode;
    mode = IDLE;
    last_activity = millis();
    if (recover_after_record) {
        recover_after_record = false;
        sd_ok = notes_recover(RECORDINGS);
    }
    refresh_pending();
    ESP_LOGI("kungur", "record_step result=%d pending=%u configured=%d", result, pending, configured());
    if (result == REC_FAILED || !sd_ok) error_signal();
    if (result != REC_SAVED || !sd_ok) return;
    capsule_tone(previous == PTT ? TONE_PTT_STOP : TONE_HANDS_FREE_STOP, cfg.sound);
    defer_sync = false;
    record_saved_ms = millis();
    auto_ble_armed = cfg.sync_after_record && cfg.ble_enabled;
    if (cfg.sync_after_record) {
        if (configured()) {
            begin_job(WIFI);
        } else if (cfg.ble_enabled) {
            auto_ble_armed = false;
            begin_ble_job(true, 120000);
        }
    }
}

static void job_step(action_t action)
{
    if (action == REBOOT && !job_cancel) {
        cancelled_at = millis();
        ble_interrupt_for_rec = false;
        job_cancel = true;
    } else if (mode == BLE && ble_auto_mode && !job_cancel &&
               buttons.wake.stable && !buttons.g0.stable) {
        cancelled_at = millis();
        ble_interrupt_for_rec = true;
        job_cancel = true;
    }
    if (!job_done) {
        if (job_cancel && millis() - cancelled_at >= 15000) capsule_reboot();
        return;
    }
    if (job_cancel && !ble_interrupt_for_rec) capsule_reboot();
    refresh_pending();
    mode_t_note finished = mode;
    bool was_auto_ble = finished == BLE && ble_auto_mode;
    bool resume_rec = ble_interrupt_for_rec;
    ble_auto_mode = false;
    ble_interrupt_for_rec = false;
    if (finished == WIFI) {
        if (!pending) {
            failures = 0;
            auto_ble_armed = false;
            defer_sync = false;
        } else {
            if (failures < 5) failures++;
        }
        save_failures();
        if (pending && auto_ble_armed && cfg.ble_enabled) {
            auto_ble_armed = false;
            uint32_t elapsed = millis() - record_saved_ms;
            if (elapsed < 120000) {
                uint32_t left = 120000 - elapsed;
                ESP_LOGI("kungur", "Wi-Fi failed; auto BLE fallback (%u ms left)", (unsigned)left);
                mode = IDLE;
                last_activity = millis();
                begin_ble_job(true, left);
                return;
            }
            defer_sync = true;
        }
    }
    mode = IDLE;
    last_activity = millis();
    if (resume_rec) {
        defer_sync = true;
        begin_recording(capsule_wake() ? PTT : HANDS_FREE);
        return;
    }
    if (was_auto_ble) {
        defer_sync = true;
        if (job_result) {
            failures = 0;
            save_failures();
            capsule_tone(TONE_SYNC, cfg.sound);
        }
        return;
    }
    if (finished == BLE && job_result) {
        failures = 0;
        save_failures();
        defer_sync = true;
    }
    if (job_result) capsule_tone(TONE_SYNC, cfg.sound);
    else error_signal();
}

static void idle_step(action_t action, uint32_t now)
{
    static int64_t last_sync_hour = -1;
    if (action == REBOOT) capsule_reboot();
    if (action == START_PTT) begin_recording(PTT);
    if (action == START_HANDS_FREE) begin_recording(HANDS_FREE);
    if (action == SYNC_WIFI) {
        defer_sync = false;
        auto_ble_armed = false;
        begin_job(WIFI);
    }
#if CONFIG_KUNGUR_ENABLE_BLE
    if (action == START_BLE && cfg.ble_enabled) {
        defer_sync = false;
        auto_ble_armed = false;
        begin_ble_job(false, 90000);
    }
    if (poll_usb_auto_ble) {
        poll_usb_auto_ble = false;
        if (cfg.ble_enabled) begin_ble_job(true, 120000);
    }
#else
    poll_usb_auto_ble = false;
#endif
    if (action == ENTER_MSC) {
        capsule_tone(TONE_MSC, cfg.sound);
        if (usb_msc_start()) mode = MSC;
        else {
            sd_ok = capsule_sd_mount() && notes_recover(RECORDINGS);
            error_signal();
        }
    }
    if (action != NONE || mode != IDLE) {
        boot_sync = false;
        last_activity = millis();
        return;
    }
    if (pending && configured() && !defer_sync && !capsule_wake() && !capsule_g0()) {
        time_t epoch = time(NULL);
        int64_t hour = ((int64_t)epoch + cfg.tz_offset_min * 60) / 3600;
        bool scheduled = false;
        if (epoch >= CLOCK_VALID_FROM && hour != last_sync_hour) {
            for (size_t i = 0; i < cfg.hour_count; ++i)
                if (cfg.sync_hours[i] == hour % 24) scheduled = true;
        }
        if (boot_sync || scheduled) {
            boot_sync = false;
            last_sync_hour = hour;
            begin_job(WIFI);
            return;
        }
    }
    if (usb_serial_jtag_is_connected() || capsule_wake() || capsule_g0()) {
        last_activity = now;
        return;
    }
    if (now - last_activity >= 45000) {
        // After the first failed session use the first delay, then advance across boots.
        unsigned delay = (pending && configured() && !defer_sync)
                             ? retry_minutes(failures ? failures - 1 : 0)
                             : 0;
        if (!delay || (rtc_ok && capsule_schedule(delay))) {
            capsule_power_off();
            // USB-only power without SOF can keep the MCU alive. Restore HOLD if still running.
            vTaskDelay(pdMS_TO_TICKS(100));
            gpio_set_level(HOLD_PIN, 1);
            gpio_set_level(38, 1);
            capsule_schedule(0);
        } else {
            ESP_LOGE("kungur", "RTC unavailable; power remains on to preserve pending retry");
            error_signal();
        }
        last_activity = millis();
    }
}

void app_main(void)
{
    gpio_set_level(HOLD_PIN, 1);
    gpio_config(&(gpio_config_t){.pin_bit_mask = 1ULL << HOLD_PIN, .mode = GPIO_MODE_OUTPUT});
    gpio_set_level(BUZZER_PIN, 0);
    gpio_config(&(gpio_config_t){.pin_bit_mask = 1ULL << BUZZER_PIN, .mode = GPIO_MODE_OUTPUT});

    rtc_ok = capsule_init(&boot_sync);
    sd_ok = capsule_sd_mount();
    action_t boot = buttons_boot(&buttons, capsule_wake(), capsule_g0(), millis());

    esp_err_t nvs_err = nvs_flash_init();
    if (nvs_err == ESP_ERR_NVS_NO_FREE_PAGES || nvs_err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        nvs_flash_erase();
        nvs_err = nvs_flash_init();
    }
    nvs_ready = nvs_err == ESP_OK;
    network_ready = nvs_ready && esp_netif_init() == ESP_OK && esp_event_loop_create_default() == ESP_OK;
    nvs_handle_t handle;
    if (nvs_open("kungur", NVS_READONLY, &handle) == ESP_OK) {
        uint8_t value = 0;
        if (nvs_get_u8(handle, "sync_failures", &value) == ESP_OK) failures = value;
        nvs_close(handle);
    }
    bool valid_config = config_load(CONFIG_DIR, &cfg);
    if (boot == START_PTT && capsule_wake() && sd_ok) {
        boot_sync = false;
        sd_ok = mkdir(RECORDINGS, 0775) == 0 || errno == EEXIST;
        begin_recording(PTT);
        recover_after_record = mode == PTT;
    }
    if (!recover_after_record) sd_ok = sd_ok && notes_recover(RECORDINGS);
    if (mode == IDLE && (!sd_ok || !valid_config)) error_signal();
    if (mode == IDLE) {
        refresh_pending();
        if (boot_sync && pending && !configured() && failures < 5) {
            failures++;
            save_failures();
            boot_sync = false;
        }
    }
    last_activity = millis();
    ESP_LOGI("kungur", "Boot ready: sd=%d cfg=%d rtc=%d pending=%u bat=%dmV free_heap=%u",
             sd_ok, valid_config, rtc_ok, pending, capsule_battery_mv(),
             (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));

    for (;;) {
        uint32_t now = millis();
        show_state(now);
        bool wake = capsule_wake(), g0 = capsule_g0();
        action_t action = buttons_step(&buttons, mode, wake, g0, now);
        switch (mode) {
        case PTT:
        case HANDS_FREE:
            if (mode == HANDS_FREE && action == NONE && poll_usb_stop()) action = STOP_NOTE;
            record_step(action);
            // The I2S read provides the loop cadence; a second delay can starve the DMA ring.
            continue;
        case WIFI:
        case BLE:
            job_step(action);
            break;
        case MSC:
            if (action == REBOOT || (action == EXIT_MSC && usb_msc_can_exit())) {
                usb_msc_stop();
                capsule_reboot();
            }
            break;
        case IDLE:
            if (now - last_battery >= 5000 || !last_battery) {
                int mv = capsule_battery_mv();
                low_battery = mv > 0 && mv < 3500;
                last_battery = now;
            }
            if (action == NONE) action = poll_usb_cmd();
            idle_step(action, now);
            break;
        }
        vTaskDelay(pdMS_TO_TICKS(10));
    }
}
