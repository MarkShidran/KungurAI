#include "recorder.h"
#include "capsule_bsp.h"
#include "config_store.h"
#include "notes_store.h"
#include "note_logic.h"
#include "driver/i2s_pdm.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/stream_buffer.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "nvs.h"
#include <math.h>
#include <stdatomic.h>
#include <stdio.h>
#include <sys/stat.h>
#include <unistd.h>

#define TEMP_WAV RECORDINGS "/.tmp_rec.wav"
#define STREAM_BYTES (64 * 1024)
static struct {
    FILE *file;
    i2s_chan_handle_t mic;
    StreamBufferHandle_t stream;
    SemaphoreHandle_t joined;
    uint8_t *storage;
    uint8_t *write_buf;
    uint32_t limit, captured, written;
    time_t started;
    unsigned rms_frames;
    atomic_bool end, failed, dma_overrun;
} rec;

static bool on_dma_overrun(i2s_chan_handle_t channel, i2s_event_data_t *event, void *arg)
{
    (void)channel;
    (void)event;
    (void)arg;
    atomic_store_explicit(&rec.dma_overrun, true, memory_order_relaxed);
    return false;
}

static void writer(void *unused)
{
    (void)unused;
    uint8_t *pcm = rec.write_buf;
    for (;;) {
        bool end = rec.end;
        size_t n = xStreamBufferReceive(rec.stream, pcm, 4096, pdMS_TO_TICKS(40));
        if (!n && end) break;
        if (!rec.failed && n) {
            size_t off = 0;
            while (off < n) {
                size_t w = fwrite(pcm + off, 1, n - off, rec.file);
                off += w;
                rec.written += w;
                if (off < n) {
                    if (!notes_remove_oldest_confirmed(RECORDINGS)) {
                        rec.failed = true;
                        break;
                    }
                    clearerr(rec.file);
                }
            }
        }
    }
    xSemaphoreGive(rec.joined);
    vTaskDelete(NULL);
}

static bool allocate_name(char name[NOTE_NAME_CAP])
{
    char path[NOTE_PATH_CAP];
    struct stat st;
    if (rec.started >= CLOCK_VALID_FROM && rec.started < CLOCK_VALID_UNTIL) {
        struct tm tm;
        gmtime_r(&rec.started, &tm);
        if (strftime(name, NOTE_NAME_CAP, "%Y%m%d_%H%M%S_NOTE.wav", &tm) &&
            notes_path(path, RECORDINGS, name) && stat(path, &st) != 0) return true;
    }
    nvs_handle_t nvs;
    if (nvs_open("kungur", NVS_READWRITE, &nvs) != ESP_OK) return false;
    uint32_t next = 0;
    esp_err_t err = nvs_get_u32(nvs, "rec_seq", &next);
    if (err == ESP_ERR_NVS_NOT_FOUND) err = ESP_OK;
    if (err == ESP_OK) {
        do {
            snprintf(name, NOTE_NAME_CAP, "rec%06lu_NOTE.wav", (unsigned long)++next);
            if (!notes_path(path, RECORDINGS, name)) {
                err = ESP_FAIL;
                break;
            }
        } while (stat(path, &st) == 0);
        if (err == ESP_OK) err = nvs_set_u32(nvs, "rec_seq", next);
        if (err == ESP_OK) err = nvs_commit(nvs);
    }
    nvs_close(nvs);
    return err == ESP_OK;
}

static void cleanup(void)
{
    if (rec.stream) vStreamBufferDelete(rec.stream);
    if (rec.joined) vSemaphoreDelete(rec.joined);
    free(rec.storage);
    free(rec.write_buf);
    rec.stream = NULL;
    rec.joined = NULL;
    rec.storage = NULL;
    rec.write_buf = NULL;
}

bool recorder_start(unsigned minutes)
{
    uint32_t max_pcm = WAV_MAX_BYTES - WAV_HEADER_BYTES;
    uint32_t requested = minutes * 60u * PCM_BYTES_PER_SEC;
    rec.limit = requested < max_pcm ? requested : max_pcm;
    ESP_LOGI("recorder", "start: limit=%u", (unsigned)rec.limit);

    rec.captured = rec.written = rec.rms_frames = 0;
    rec.started = time(NULL);
    rec.end = rec.failed = rec.dma_overrun = false;
    uint8_t header[WAV_HEADER_BYTES];
    wav_header(header, 0);
    rec.file = NULL;
    for (int attempt = 0; attempt < 5; attempt++) {
        rec.file = fopen(TEMP_WAV, "wb");
        if (rec.file && fwrite(header, 1, sizeof(header), rec.file) == sizeof(header)) break;
        if (rec.file) {
            fclose(rec.file);
            rec.file = NULL;
            unlink(TEMP_WAV);
        }
        if (!notes_remove_oldest_confirmed(RECORDINGS)) break;
    }
    if (!rec.file) {
        ESP_LOGE("recorder", "fopen/header %s failed", TEMP_WAV);
        return false;
    }

    static StaticStreamBuffer_t stream_control;
    rec.storage = heap_caps_malloc(STREAM_BYTES + 1, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
    rec.write_buf = heap_caps_malloc(4096, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
    if (!rec.storage || !rec.write_buf) {
        ESP_LOGE("recorder", "heap_caps_malloc failed (storage=%p write_buf=%p)", rec.storage, rec.write_buf);
        goto fail;
    }
    rec.stream = xStreamBufferCreateStatic(STREAM_BYTES + 1, 2048, rec.storage, &stream_control);
    rec.joined = xSemaphoreCreateBinary();
    if (!rec.stream || !rec.joined) {
        ESP_LOGE("recorder", "stream/sem create failed");
        goto fail;
    }

    i2s_chan_config_t channel = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_0, I2S_ROLE_MASTER);
    channel.dma_desc_num = 8;
    channel.dma_frame_num = 256;
    i2s_pdm_rx_config_t pdm = {
        .clk_cfg = I2S_PDM_RX_CLK_DEFAULT_CONFIG(16000),
        .slot_cfg = I2S_PDM_RX_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_MONO),
        .gpio_cfg = {.clk = 40, .din = 41},
    };
    pdm.slot_cfg.slot_mask = I2S_PDM_SLOT_RIGHT;
    const i2s_event_callbacks_t callbacks = {.on_recv_q_ovf = on_dma_overrun};
    esp_err_t err = i2s_new_channel(&channel, NULL, &rec.mic);
    if (err != ESP_OK) {
        ESP_LOGE("recorder", "i2s_new_channel failed: %s", esp_err_to_name(err));
        goto fail;
    }
    err = i2s_channel_init_pdm_rx_mode(rec.mic, &pdm);
    if (err != ESP_OK) {
        ESP_LOGE("recorder", "i2s_channel_init_pdm_rx_mode failed: %s", esp_err_to_name(err));
        goto fail;
    }
    err = i2s_channel_register_event_callback(rec.mic, &callbacks, NULL);
    if (err != ESP_OK) {
        ESP_LOGE("recorder", "i2s_channel_register_event_callback failed: %s", esp_err_to_name(err));
        goto fail;
    }
    err = i2s_channel_enable(rec.mic);
    if (err != ESP_OK) {
        ESP_LOGE("recorder", "i2s_channel_enable failed: %s", esp_err_to_name(err));
        goto fail;
    }
    if (xTaskCreate(writer, "wav_writer", 8192, NULL, 4, NULL) == pdPASS) return true;
    ESP_LOGE("recorder", "xTaskCreate wav_writer failed");
    i2s_channel_disable(rec.mic);

fail:
    if (rec.mic) i2s_del_channel(rec.mic);
    rec.mic = NULL;
    fclose(rec.file);
    unlink(TEMP_WAV);
    cleanup();
    return false;
}

static rec_result_t finish(void)
{
    if (i2s_channel_disable(rec.mic) != ESP_OK || i2s_del_channel(rec.mic) != ESP_OK)
        capsule_reboot();
    if (rec.dma_overrun) rec.failed = true;
    rec.mic = NULL;
    rec.end = true;
    xSemaphoreTake(rec.joined, portMAX_DELAY);
    cleanup();

    bool ok = !rec.failed && rec.captured == rec.written;
    bool short_note = rec.written < PCM_BYTES_PER_SEC;
    ESP_LOGI("recorder", "finish: captured=%u written=%u failed=%d overrun=%d short=%d",
             (unsigned)rec.captured, (unsigned)rec.written, (int)rec.failed,
             (int)rec.dma_overrun, (int)short_note);
    if (ok && !short_note) {
        uint8_t header[WAV_HEADER_BYTES];
        wav_header(header, rec.written);
        ok = fseek(rec.file, 0, SEEK_SET) == 0 &&
             fwrite(header, 1, sizeof(header), rec.file) == sizeof(header);
        if (!ok) ESP_LOGE("recorder", "header update failed");
    }
    if (!short_note && ok) {
        ok = durable_close(rec.file);
        if (!ok) ESP_LOGE("recorder", "durable_close failed");
    } else if (fclose(rec.file) != 0) ok = false;

    if (!ok || short_note) {
        unlink(TEMP_WAV);
        return ok ? REC_SHORT : REC_FAILED;
    }

    char name[NOTE_NAME_CAP], path[NOTE_PATH_CAP];
    if (!allocate_name(name)) {
        ESP_LOGE("recorder", "allocate_name failed");
        unlink(TEMP_WAV);
        return REC_FAILED;
    }
    if (!notes_path(path, RECORDINGS, name) || rename(TEMP_WAV, path) != 0) {
        ESP_LOGE("recorder", "rename to %s failed", name);
        unlink(TEMP_WAV);
        return REC_FAILED;
    }
    if (!notes_receipt(RECORDINGS, name, 0, 0)) {
        ESP_LOGE("recorder", "notes_receipt failed for %s", name);
        return REC_FAILED;
    }
    ESP_LOGI("recorder", "saved %s (%u bytes)", name, (unsigned)(rec.written + WAV_HEADER_BYTES));
    return REC_SAVED;
}

rec_result_t recorder_step(bool stop)
{
    if (stop || rec.failed || rec.dma_overrun) return finish();
    int16_t pcm[320];
    size_t read = 0;
    size_t want = rec.limit - rec.captured;
    if (want > sizeof(pcm)) want = sizeof(pcm);
    esp_err_t err = i2s_channel_read(rec.mic, pcm, want, &read, 25);
    if ((err != ESP_OK && err != ESP_ERR_TIMEOUT) || read % 2) rec.failed = true;
    if (!rec.failed && read) {
        if (rec.rms_frames < 4) {
            uint64_t sum = 0;
            for (size_t i = 0; i < read / 2; i++) sum += (int32_t)pcm[i] * pcm[i];
            ESP_LOGI("recorder", "PDM frame %u RMS %.1f", ++rec.rms_frames, sqrt((double)sum / (read / 2)));
        }
        if (xStreamBufferSpacesAvailable(rec.stream) < read ||
            xStreamBufferSend(rec.stream, pcm, read, 0) != read) rec.failed = true;
        else rec.captured += read;
    }
    return rec.failed || rec.captured == rec.limit ? finish() : REC_MORE;
}
