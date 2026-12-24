#include "config_store.h"
#include "note_logic.h"
#include "notes_store.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static void test_buttons(void)
{
    buttons_t b;
    assert(buttons_boot(&b, true, false, 0) == START_PTT);
    assert(buttons_step(&b, PTT, false, false, 500) == NONE);
    assert(buttons_step(&b, PTT, false, false, 525) == STOP_NOTE);

    assert(buttons_boot(&b, false, false, 0) == NONE);
    assert(buttons_step(&b, IDLE, true, false, 100) == NONE);
    assert(buttons_step(&b, IDLE, false, false, 103) == NONE);
    assert(buttons_step(&b, IDLE, false, false, 130) == NONE);
    assert(buttons_step(&b, IDLE, true, false, 200) == NONE);
    assert(buttons_step(&b, IDLE, true, false, 225) == NONE);
    assert(buttons_step(&b, IDLE, false, false, 350) == NONE);
    assert(buttons_step(&b, IDLE, false, false, 375) == NONE);
    assert(buttons_step(&b, IDLE, false, false, 724) == NONE);
    assert(buttons_step(&b, IDLE, false, false, 725) == START_HANDS_FREE);
    assert(buttons_step(&b, HANDS_FREE, true, false, 800) == NONE);
    assert(buttons_step(&b, HANDS_FREE, true, false, 825) == NONE);
    assert(buttons_step(&b, HANDS_FREE, false, false, 880) == NONE);
    assert(buttons_step(&b, HANDS_FREE, false, false, 905) == STOP_NOTE);

    buttons_boot(&b, false, false, 0);
    buttons_step(&b, IDLE, true, false, 100);
    buttons_step(&b, IDLE, true, false, 125);
    assert(buttons_step(&b, IDLE, true, false, 499) == NONE);
    assert(buttons_step(&b, IDLE, true, false, 500) == START_PTT);

    buttons_boot(&b, false, false, 0);
    buttons_step(&b, IDLE, false, true, 100);
    buttons_step(&b, IDLE, false, true, 125);
    buttons_step(&b, IDLE, false, false, 200);
    assert(buttons_step(&b, IDLE, false, false, 225) == NONE);
    assert(buttons_step(&b, IDLE, false, false, 574) == NONE);
    assert(buttons_step(&b, IDLE, false, false, 575) == SYNC_WIFI);

    buttons_step(&b, IDLE, false, true, 600);
    buttons_step(&b, IDLE, false, true, 625);
    buttons_step(&b, IDLE, false, false, 660);
    buttons_step(&b, IDLE, false, false, 685);
    buttons_step(&b, IDLE, false, true, 740);
    buttons_step(&b, IDLE, false, true, 765);
    buttons_step(&b, IDLE, false, false, 820);
    assert(buttons_step(&b, IDLE, false, false, 845) == START_BLE);

    buttons_step(&b, IDLE, false, true, 1000);
    buttons_step(&b, IDLE, false, true, 1025);
    assert(buttons_step(&b, IDLE, false, true, 2999) == NONE);
    assert(buttons_step(&b, IDLE, false, true, 3000) == ENTER_MSC);
    assert(buttons_step(&b, MSC, false, true, 5100) == NONE);
    buttons_step(&b, MSC, false, false, 5200);
    buttons_step(&b, MSC, false, false, 5225);
    buttons_step(&b, MSC, false, true, 5300);
    buttons_step(&b, MSC, false, true, 5325);
    assert(buttons_step(&b, MSC, false, true, 7300) == EXIT_MSC);

    buttons_boot(&b, true, true, 0);
    assert(buttons_step(&b, HANDS_FREE, true, true, 5100) == NONE);
    assert(buttons_step(&b, HANDS_FREE, true, true, 10100) == NONE);
    assert(buttons_step(&b, IDLE, true, true, 10101) == NONE);
    assert(buttons_step(&b, IDLE, true, true, 15100) == NONE);
    assert(buttons_step(&b, IDLE, true, true, 15101) == REBOOT);
    puts("PASS buttons and mode guards");
}

static void test_wav(void)
{
    uint8_t h[WAV_HEADER_BYTES];
    wav_header(h, 32000);
    assert(!memcmp(h, "RIFF", 4) && !memcmp(h + 8, "WAVEfmt ", 8));
    assert(!memcmp(h + 36, "data", 4));
    assert(h[4] == 0x24 && h[5] == 0x7d && h[22] == 1 && h[24] == 0x80 &&
           h[25] == 0x3e && h[34] == 16 && h[40] == 0 && h[41] == 0x7d);
    assert(wav_valid(h, 32044));
    assert(!wav_valid(h, 32043));
    wav_header(h, 31998);
    assert(!wav_valid(h, 32042));
    wav_header(h, 28800000);
    assert(wav_valid(h, 28800044));
    wav_header(h, WAV_MAX_BYTES - WAV_HEADER_BYTES + 2);
    assert(!wav_valid(h, WAV_MAX_BYTES + 2));
    puts("PASS WAV header, 1.0-second threshold and upload size");
}

static void test_config(void)
{
    device_config_t cfg;
    assert(config_load("cfg", &cfg));
    assert(cfg.wifi_count == 1 && cfg.sound && cfg.max_note_minutes == 15 && !cfg.hour_count);
    assert(access("cfg/config.json.bak", F_OK) == 0);
    assert(write_file("cfg/config.json", "{\"sound\":false,\"sync_hours\":[0,23],"
                      "\"server_url\":\"http://example.test/\",\"max_note_minutes\":17}"));
    assert(config_load("cfg", &cfg));
    assert(!cfg.sound && cfg.hour_count == 2 && cfg.sync_hours[1] == 23);
    assert(!strcmp(cfg.server_url, "http://example.test") && cfg.max_note_minutes == 17);
    assert(write_file("cfg/config.json", "interrupted"));
    assert(config_load("cfg", &cfg) && !cfg.sound);
    assert(rename("cfg/config.json.bak", "cfg/config.json.bak.old") == 0);
    assert(unlink("cfg/config.json") == 0);
    assert(config_load("cfg", &cfg) && !cfg.sound);
    assert(access("cfg/config.json.bak", F_OK) == 0);
    assert(!config_parse("{\"max_note_minutes\":18}", &cfg));
    assert(!config_parse("{\"sync_hours\":[24]}", &cfg));
    assert(!config_parse("{\"wifi\":[{}, {}, {}, {}, {}, {}]}", &cfg));
    assert(!config_parse("{\"sound\":0}", &cfg));
    puts("PASS config template, validation, backup and interrupted recovery");
}

static void make_wav(const char *name, uint32_t pcm)
{
    char path[NOTE_PATH_CAP];
    assert(notes_path(path, "notes", name));
    FILE *f = fopen(path, "wb");
    assert(f);
    uint8_t h[WAV_HEADER_BYTES];
    wav_header(h, pcm);
    assert(fwrite(h, 1, sizeof(h), f) == sizeof(h));
    assert(fseek(f, pcm - 1, SEEK_CUR) == 0 && fputc(0, f) != EOF);
    assert(durable_close(f));
}

static void test_notes(void)
{
    assert(notes_recover("notes"));
    assert(write_file("notes/.tmp_rec.wav", "incomplete"));
    assert(write_file("notes/.tmp_meta", "incomplete"));
    make_wav("rec000001_NOTE.wav", 32000);
    make_wav("rec000002_NOTE.wav", 31998);
    for (unsigned i = 3; i <= 350; i++) {
        char name[NOTE_NAME_CAP];
        snprintf(name, sizeof(name), "rec%06u_NOTE.wav", i);
        make_wav(name, 32000);
    }
    assert(notes_recover("notes"));
    assert(access("notes/.tmp_rec.wav", F_OK) != 0 && access("notes/.tmp_meta", F_OK) != 0);
    assert(access("notes/rec000001_NOTE.json", F_OK) == 0);
    assert(access("notes/rec000002_NOTE.json", F_OK) != 0);
    assert(notes_pending("notes") == 349);
    assert(!notes_remove_oldest_confirmed("notes"));
    assert(!notes_receipt("notes", "../escape_NOTE.wav", 2, 202));
    assert(notes_receipt("notes", "rec000001_NOTE.wav", 1, 0));
    assert(notes_receipt("notes", "rec000001_NOTE.wav", 0, 503));
    note_t note;
    assert(notes_read("notes", "rec000001_NOTE.wav", &note) && note.delivery == 1 && note.last_http == 503);
    assert(!notes_receipt("notes", "rec000001_NOTE.wav", 2, 404));
    assert(notes_receipt("notes", "rec000001_NOTE.wav", 2, 202));
    assert(notes_receipt("notes", "rec000001_NOTE.wav", 1, 0));
    assert(rename("notes/rec000001_NOTE.json", "notes/rec000001_NOTE.json.old") == 0);
    assert(notes_recover("notes") && notes_pending("notes") == 348);
    assert(notes_read("notes", "rec000001_NOTE.wav", &note) && note.delivery == 2 && note.last_http == 202);
    assert(notes_remove_oldest_confirmed("notes"));
    assert(!notes_read("notes", "rec000001_NOTE.wav", &note));
    assert(access("notes/rec000001_NOTE.json.old", F_OK) != 0);
    assert(notes_pending("notes") == 348 && !notes_remove_oldest_confirmed("notes"));
    puts("PASS 350-entry directory, orphan WAVs, receipts and confirmed-only cleanup");
}

static void test_backoff(void)
{
    const unsigned expect[] = {1, 5, 30, 120, 360, 360};
    for (unsigned i = 0; i < sizeof(expect) / sizeof(*expect); i++) assert(retry_minutes(i) == expect[i]);
    assert(retry_minutes(1000) == 360);
    puts("PASS auto-sync backoff");
}

#include "test_edges.h"

int main(void)
{
    test_buttons();
    test_wav();
    test_config();
    test_notes();
    test_backoff();
    puts("All five host test groups passed.");
    return test_edges();
}
