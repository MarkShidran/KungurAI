#include "note_logic.h"
#include <string.h>

enum { DEBOUNCE_MS = 25, WAKE_HOLD = 400, G0_HOLD = 2000, DOUBLE_MS = 350 };

action_t buttons_boot(buttons_t *b, bool wake, bool g0, uint32_t now)
{
    *b = (buttons_t){
        .wake = {wake, wake, wake && !g0, now, now},
        .g0 = {g0, g0, g0 && !wake, now, now},
    };
    return wake && !g0 ? START_PTT : NONE;
}

// Returns true only for the release edge; .held consumes long presses.
static bool update(button_t *b, bool raw, uint32_t now)
{
    if (raw != b->raw) {
        b->raw = raw;
        b->changed = now;
    }
    if (b->stable == raw || now - b->changed < DEBOUNCE_MS) return false;
    b->stable = raw;
    if (raw) {
        b->down = b->changed;
        b->held = false;
    }
    return !raw;
}

action_t buttons_step(buttons_t *b, mode_t_note mode, bool wake, bool g0, uint32_t now)
{
    bool wr = update(&b->wake, wake, now);
    bool gr = update(&b->g0, g0, now);
    if (mode == PTT) {
        b->click = false;
        b->wake_clicks = 0;
        return wr ? STOP_NOTE : NONE;
    }
    if (mode == HANDS_FREE) {
        b->click = false;
        b->wake_clicks = 0;
        return wr && b->wake.changed - b->wake.down < WAKE_HOLD ? STOP_NOTE : NONE;
    }

    if (b->wake.stable && b->g0.stable) {
        b->click = false;
        b->wake_clicks = 0;
        b->suppress = true;
        if (!b->combo) {
            b->combo = true;
            b->combo_since = now;
        }
        return now - b->combo_since >= 5000 ? REBOOT : NONE;
    }
    b->combo = false;
    if (b->suppress) {
        b->wake_clicks = 0;
        if (!b->wake.stable && !b->g0.stable) b->suppress = false;
        return NONE;
    }

    if ((mode == IDLE || mode == MSC) && b->g0.stable && g0 && !wake &&
        !b->g0.held && now - b->g0.down >= G0_HOLD) {
        b->g0.held = true;
        b->click = false;
        b->wake_clicks = 0;
        return mode == IDLE ? ENTER_MSC : EXIT_MSC;
    }
    if (mode == MSC && b->wake.stable && wake && !g0 &&
        !b->wake.held && now - b->wake.down >= G0_HOLD) {
        b->wake.held = true;
        b->click = false;
        b->wake_clicks = 0;
        return EXIT_MSC;
    }
    if (mode != IDLE) {
        b->click = false;
        b->wake_clicks = 0;
        return NONE;
    }
    if (b->wake.stable && wake && !g0 && !b->wake.held && now - b->wake.down >= WAKE_HOLD) {
        b->wake.held = true;
        b->click = false;
        b->wake_clicks = 0;
        return START_PTT;
    }
    if (wr && !b->wake.held && b->wake.changed - b->wake.down < WAKE_HOLD) {
        b->click = false;
        if (b->wake_clicks < 4) b->wake_clicks++;
        b->wake_click_since = now;
        if (b->wake_clicks == 4) {
            b->wake_clicks = 0;
            return ENTER_MSC;
        }
    }
    if (b->wake_clicks && !wake && !b->wake.stable && now - b->wake_click_since >= DOUBLE_MS) {
        uint8_t n = b->wake_clicks;
        b->wake_clicks = 0;
        if (n == 1) return START_HANDS_FREE;
        if (n == 2) return START_BLE;
        if (n == 3) return SYNC_WIFI;
    }
    if (gr && !b->g0.held && b->g0.changed - b->g0.down < G0_HOLD) {
        b->wake_clicks = 0;
        if (b->click && b->g0.down - b->click_since <= DOUBLE_MS) {
            b->click = false;
            return START_BLE;
        }
        b->click = true;
        b->click_since = now;
    }
    if (b->click && !g0 && !b->g0.stable && now - b->click_since >= DOUBLE_MS) {
        b->click = false;
        return SYNC_WIFI;
    }
    return NONE;
}

unsigned retry_minutes(unsigned failures)
{
    static const unsigned minutes[] = {1, 5, 30, 120, 360};
    return minutes[failures < 4 ? failures : 4];
}

static void le32(uint8_t *p, uint32_t v)
{
    for (unsigned i = 0; i < 4; ++i) p[i] = v >> (8 * i);
}

void wav_header(uint8_t h[WAV_HEADER_BYTES], uint32_t pcm)
{
    static const uint8_t base[44] = {
        'R','I','F','F', 0,0,0,0, 'W','A','V','E','f','m','t',' ',
        16,0,0,0, 1,0, 1,0, 0x80,0x3e,0,0, 0x00,0x7d,0,0,
        2,0,16,0, 'd','a','t','a',0,0,0,0
    };
    memcpy(h, base, sizeof(base));
    le32(h + 4, pcm + 36);
    le32(h + 40, pcm);
}

bool wav_valid(const uint8_t h[WAV_HEADER_BYTES], uint32_t size)
{
    if (size < WAV_HEADER_BYTES + PCM_BYTES_PER_SEC || size > WAV_MAX_BYTES || size % 2) return false;
    uint8_t expected[WAV_HEADER_BYTES];
    wav_header(expected, size - WAV_HEADER_BYTES);
    return memcmp(expected, h, sizeof(expected)) == 0;
}
