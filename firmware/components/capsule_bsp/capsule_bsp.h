#pragma once
#include <stdbool.h>
#include <time.h>
#include <stdint.h>
#include "sdmmc_cmd.h"

#define SD_ROOT "/sdcard"
#define RECORDINGS SD_ROOT "/recordings"
#define CONFIG_DIR SD_ROOT "/config"
#define HOLD_PIN 46
#define BUZZER_PIN 2
#define WAKE_PIN 42
#define G0_PIN 0
#define CLOCK_VALID_FROM ((time_t)1704067200)
#define CLOCK_VALID_UNTIL ((time_t)4102444800LL)

typedef enum { LED_READY, LED_PENDING, LED_PTT, LED_HANDS_FREE, LED_WIFI, LED_BLE, LED_MSC, LED_ERROR } led_state_t;
typedef enum { TONE_PTT, TONE_HANDS_FREE, TONE_PTT_STOP, TONE_HANDS_FREE_STOP,
               TONE_SYNC, TONE_ERROR, TONE_BLE, TONE_MSC } tone_t;

bool capsule_init(bool *timer_wake);
bool capsule_wake(void);
bool capsule_g0(void);
void capsule_led(led_state_t state, int brightness);
void capsule_tone(tone_t tone, bool enabled);
int capsule_battery_mv(void);
bool capsule_clock_set(time_t epoch);
bool capsule_clock_save(void);
bool capsule_schedule(unsigned minutes);
void capsule_power_off(void);
void capsule_reboot(void);
bool capsule_sd_mount(void);
bool capsule_sd_unmount(void);
sdmmc_card_t *capsule_sd_raw_open(void);
void capsule_sd_raw_close(sdmmc_card_t *card);
bool capsule_sd_free(uint64_t *bytes);
