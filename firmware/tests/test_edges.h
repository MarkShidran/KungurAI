// Included by test_firmware.c to reuse its isolated filesystem and WAV fixture.
static unsigned passed, failed;
#define CHECK_CASE(label, condition) do { \
    if (condition) ++passed; \
    else { fprintf(stderr, "FAIL %s (line %d)\n", label, __LINE__); ++failed; } \
} while (0)

static void button_edges(void)
{
    buttons_t b;
    for (int key = 0; key < 2; ++key) {
        buttons_boot(&b, false, false, 0);
        CHECK_CASE(key ? "G0 bounce" : "WAKE bounce",
            buttons_step(&b, IDLE, !key, key, 100) == NONE &&
            buttons_step(&b, IDLE, !key, key, 123) == NONE &&
            buttons_step(&b, IDLE, false, false, 124) == NONE &&
            buttons_step(&b, IDLE, false, false, 600) == NONE);
    }
    for (int delayed = 0; delayed <= 1; ++delayed) {
        uint32_t rel = delayed ? 529 : 524;
        buttons_boot(&b, false, false, 0);
        buttons_step(&b, IDLE, true, false, 100);
        buttons_step(&b, IDLE, true, false, 130);
        CHECK_CASE(delayed ? "399 ms WAKE with 30 ms release debounce" : "399 ms WAKE",
            buttons_step(&b, IDLE, false, false, 499) == NONE &&
            buttons_step(&b, IDLE, false, false, rel) == NONE &&
            buttons_step(&b, IDLE, false, false, rel + 349) == NONE &&
            buttons_step(&b, IDLE, false, false, rel + 350) == START_HANDS_FREE);
    }
    buttons_boot(&b, false, false, 0);
    buttons_step(&b, HANDS_FREE, true, false, 100);
    buttons_step(&b, HANDS_FREE, true, false, 130);
    buttons_step(&b, HANDS_FREE, false, false, 499);
    CHECK_CASE("399 ms WAKE stop with 30 ms release debounce",
        buttons_step(&b, HANDS_FREE, false, false, 529) == STOP_NOTE);

    buttons_boot(&b, false, false, 0);
    buttons_step(&b, IDLE, false, true, 100);
    buttons_step(&b, IDLE, false, true, 130);
    buttons_step(&b, IDLE, false, false, 2099);
    CHECK_CASE("1999 ms G0 with 30 ms release debounce",
        buttons_step(&b, IDLE, false, false, 2129) == NONE &&
        buttons_step(&b, IDLE, false, false, 2479) == SYNC_WIFI);

    uint32_t t = UINT32_MAX - 200;
    buttons_boot(&b, false, false, t);
    buttons_step(&b, IDLE, true, false, t);
    buttons_step(&b, IDLE, true, false, t+25);
    CHECK_CASE("400 ms across clock wrap",
        buttons_step(&b, IDLE, true, false, t+399) == NONE &&
        buttons_step(&b, IDLE, true, false, t+400) == START_PTT);
    for (int ptt = 0; ptt < 2; ++ptt) {
        mode_t_note mode = ptt ? PTT : HANDS_FREE;
        buttons_boot(&b, ptt, false, 0);
        buttons_step(&b, mode, true, true, 100);
        CHECK_CASE(ptt ? "PTT combo" : "hands-free combo",
            buttons_step(&b, mode, true, true, 125) == NONE &&
            buttons_step(&b, mode, true, true, 5125) == NONE &&
            buttons_step(&b, mode, true, true, 10125) == NONE);
    }
    for (int twice = 0; twice < 2; ++twice) {
        buttons_boot(&b, false, false, 0);
        buttons_step(&b, IDLE, false, true, 100);
        buttons_step(&b, IDLE, false, true, 125);
        buttons_step(&b, IDLE, false, false, 175);
        assert(buttons_step(&b, IDLE, false, false, 200) == NONE);
        assert(buttons_step(&b, IDLE, false, false, 549) == NONE);
        if (!twice) {
            CHECK_CASE("single G0", buttons_step(&b, IDLE, false, false, 550) == SYNC_WIFI &&
                buttons_step(&b, IDLE, false, false, 551) == NONE);
        } else {
            CHECK_CASE("second G0 at 350 ms",
                buttons_step(&b, IDLE, false, true, 550) == NONE &&
                buttons_step(&b, IDLE, false, true, 575) == NONE &&
                buttons_step(&b, IDLE, false, false, 620) == NONE &&
                buttons_step(&b, IDLE, false, false, 645) == START_BLE &&
                buttons_step(&b, IDLE, false, false, 1000) == NONE);
        }
    }
    for (int msc = 0; msc < 2; ++msc) {
        mode_t_note mode = msc ? MSC : IDLE;
        buttons_boot(&b, false, false, 0);
        buttons_step(&b, mode, false, true, 100);
        buttons_step(&b, mode, false, true, 125);
        CHECK_CASE(msc ? "MSC exit" : "MSC entry",
            buttons_step(&b, mode, false, true, 2099) == NONE &&
            buttons_step(&b, mode, false, true, 2100) == (msc ? EXIT_MSC : ENTER_MSC) &&
            buttons_step(&b, mode, false, true, 4100) == NONE);
    }
    for (int hold = 0; hold < 2; ++hold) {
        buttons_boot(&b, false, false, 0);
        buttons_step(&b, MSC, true, false, 10);
        unsigned end = hold ? 420 : 90;
        CHECK_CASE(hold ? "MSC PTT blocked" : "MSC short click blocked",
            buttons_step(&b, MSC, true, false, 35) == NONE &&
            buttons_step(&b, MSC, true, false, end) == NONE &&
            buttons_step(&b, MSC, false, false, end+10) == NONE &&
            buttons_step(&b, MSC, false, false, end+35) == NONE);
    }
    for (int taps = 2; taps <= 4; ++taps) {
        buttons_boot(&b, false, false, 0);
        uint32_t now = 100;
        action_t last = NONE;
        for (int i = 0; i < taps; ++i) {
            buttons_step(&b, IDLE, true, false, now);
            buttons_step(&b, IDLE, true, false, now + 25);
            buttons_step(&b, IDLE, false, false, now + 70);
            last = buttons_step(&b, IDLE, false, false, now + 95);
            now += 150;
        }
        if (taps == 4) {
            CHECK_CASE("4x WAKE enters MSC immediately", last == ENTER_MSC);
        } else {
            uint32_t wait_from = now - 150 + 95;
            action_t want = taps == 2 ? START_BLE : SYNC_WIFI;
            CHECK_CASE(taps == 2 ? "2x WAKE starts BLE" : "3x WAKE syncs Wi-Fi",
                last == NONE &&
                buttons_step(&b, IDLE, false, false, wait_from + 349) == NONE &&
                buttons_step(&b, IDLE, false, false, wait_from + 350) == want);
        }
    }
    buttons_boot(&b, false, false, 0);
    buttons_step(&b, MSC, true, false, 100);
    buttons_step(&b, MSC, true, false, 125);
    CHECK_CASE("MSC exit via WAKE hold 2s",
        buttons_step(&b, MSC, true, false, 2099) == NONE &&
        buttons_step(&b, MSC, true, false, 2100) == EXIT_MSC &&
        buttons_step(&b, MSC, true, false, 4100) == NONE);
}

static void wav_edges(void)
{
    uint8_t header[WAV_HEADER_BYTES];
    const uint32_t max_pcm = WAV_MAX_BYTES - WAV_HEADER_BYTES;
    const uint32_t sizes[] = {31998, 32000, 32001, max_pcm, max_pcm+2};
    for (unsigned i = 0; i < sizeof(sizes)/sizeof(*sizes); ++i) {
        wav_header(header, sizes[i]);
        CHECK_CASE("PCM size", wav_valid(header, sizes[i]+WAV_HEADER_BYTES) ==
                   (sizes[i] == 32000 || sizes[i] == max_pcm));
    }
    for (int i = 0; i <= 8; i += 8) {
        wav_header(header, 32000);
        header[i] ^= 1;
        CHECK_CASE(i ? "WAVE" : "RIFF", !wav_valid(header, 32044));
    }
}

static void config_edges(void)
{
    device_config_t cfg;
    const char *invalid[] = {
        ("{\"wifi\":[{\"ssid\":\"1\"},{\"ssid\":\"2\"},{\"ssid\":\"3\"},"
        "{\"ssid\":\"4\"},{\"ssid\":\"5\"},{\"ssid\":\"6\"}]}"),
        "{\"wifi\":[{\"ssid\":\"\"}]}",
        "{\"api_key\":\"test\\r\\nX-Test: value\"}",
        "{\"server_url\":\"https://example.test\\r\\nX-Test: value\"}",
        "{\"server_url\":\"example.test\"}",
        "{\"max_note_minutes\":0}", "{\"max_note_minutes\":18}",
        "{\"max_note_minutes\":1.5}", "{\"sync_hours\":[0,1,2,3,4,5,6,7,8]}",
        "{\"sync_hours\":[-1]}"
    };
    for (unsigned i = 0; i < sizeof(invalid)/sizeof(*invalid); ++i)
        CHECK_CASE(invalid[i], !config_parse(invalid[i], &cfg));
    CHECK_CASE("valid boundaries", config_parse(
        "{\"max_note_minutes\":1,\"sync_hours\":[0,1,2,3,4,5,6,23]}", &cfg) &&
        cfg.hour_count == 8 && cfg.max_note_minutes == 1);
    assert(mkdir("backup", 0700) == 0);
    assert(write_file("backup/config.json", "{\"max_note_minutes\":"));
    assert(write_file("backup/config.json.bak", "{\"max_note_minutes\":7}"));
    assert(write_file("backup/config.json.bak.old", "{\"max_note_minutes\":8}"));
    CHECK_CASE("prefer bak", config_load("backup", &cfg) && cfg.max_note_minutes == 7);
    assert(write_file("backup/config.json.bak", "bad"));
    CHECK_CASE("fallback bak.old", config_load("backup", &cfg) && cfg.max_note_minutes == 8);
}

static void store_edges(void)
{
    char path[NOTE_PATH_CAP];
    const char *bad[] = {"../a_NOTE.wav", "dir/a_NOTE.wav", "a_NOTE.ogg",
                         "a_NOTE.wav.json", "a_NOTE.wav/../b_NOTE.wav"};
    for (unsigned i = 0; i < sizeof(bad)/sizeof(*bad); ++i)
        CHECK_CASE(bad[i], !notes_path(path, "notes", bad[i]));
    assert(mkdir("edge-store", 0700) == 0 && chdir("edge-store") == 0);
    assert(notes_recover("notes"));
    make_wav("rec000003_NOTE.wav", 32000);
    make_wav("rec000004_NOTE.wav", 32000);
    make_wav("rec000005_NOTE.wav", 32000);
    assert(notes_recover("notes"));
    const char *name = "rec000003_NOTE.wav";
    note_t note;
    assert(write_file("notes/rec000003_NOTE.json", "{\"delivery\":2,\"last_http\":500}"));
    CHECK_CASE("invalid confirmation", notes_read("notes", name, &note) && note.delivery == 0);
    assert(notes_receipt("notes", "rec000004_NOTE.wav", 1, 0));
    assert(notes_receipt("notes", "rec000005_NOTE.wav", 2, 204));
    CHECK_CASE("only confirmed removable", notes_remove_oldest_confirmed("notes") &&
        !notes_remove_oldest_confirmed("notes") &&
        access("notes/rec000005_NOTE.wav", F_OK) != 0 &&
        notes_read("notes", name, &note) && note.delivery == 0 &&
        notes_read("notes", "rec000004_NOTE.wav", &note) && note.delivery == 1);
    assert(write_file("notes/.tmp_interrupted", "partial"));
    assert(write_file("notes/.tmpkeep", "keep"));
    CHECK_CASE("tmp prefix", notes_recover("notes") && notes_recover("notes") &&
        access("notes/.tmp_interrupted", F_OK) != 0 && access("notes/.tmpkeep", F_OK) == 0);
    CHECK_CASE("rejected 4xx skipped and preserved",
        !notes_receipt("notes", name, 3, 401) &&
        !notes_receipt("notes", name, 3, 429) &&
        notes_receipt("notes", name, 3, 413) &&
        notes_read("notes", name, &note) && note.delivery == 3 && note.last_http == 413 &&
        notes_pending("notes") == 1 &&
        !notes_remove_oldest_confirmed("notes") &&
        notes_read("notes", name, &note) && note.delivery == 3);
}

static int test_edges(void)
{
    button_edges();
    wav_edges();
    config_edges();
    store_edges();
    printf("Edge cases: %u passed, %u failed\n", passed, failed);
    return failed != 0;
}
