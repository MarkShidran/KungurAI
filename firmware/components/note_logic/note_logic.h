#pragma once
#include <stdbool.h>
#include <stdint.h>

typedef enum { IDLE, PTT, HANDS_FREE, WIFI, BLE, MSC } mode_t_note;
typedef enum { NONE, START_PTT, START_HANDS_FREE, STOP_NOTE, SYNC_WIFI,
               START_BLE, ENTER_MSC, EXIT_MSC, REBOOT } action_t;
typedef struct {
    bool stable, raw, held;
    uint32_t changed, down;
} button_t;
typedef struct {
    button_t wake, g0;
    bool combo, suppress, click;
    uint8_t wake_clicks;
    uint32_t combo_since, click_since, wake_click_since;
} buttons_t;

action_t buttons_boot(buttons_t *b, bool wake, bool g0, uint32_t now);
action_t buttons_step(buttons_t *b, mode_t_note mode, bool wake, bool g0, uint32_t now);
unsigned retry_minutes(unsigned failures);

#define WAV_HEADER_BYTES 44
#define PCM_BYTES_PER_SEC 32000u
#define WAV_MAX_BYTES 33554432u
void wav_header(uint8_t out[WAV_HEADER_BYTES], uint32_t pcm);
bool wav_valid(const uint8_t header[WAV_HEADER_BYTES], uint32_t size);
