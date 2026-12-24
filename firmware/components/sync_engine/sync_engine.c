#include "sync_engine.h"
#include "capsule_bsp.h"
#include "notes_store.h"
#include "esp_crt_bundle.h"
#include "esp_event.h"
#include "esp_heap_caps.h"
#include "esp_http_client.h"
#include "esp_log.h"
#include "esp_netif_sntp.h"
#include "esp_wifi.h"
#include "freertos/FreeRTOS.h"
#include "freertos/event_groups.h"
#include "cJSON.h"
#include <stdio.h>
#include <string.h>

#define CONNECTED BIT0
#define DISCONNECTED BIT1

static void on_net_event(void *arg, esp_event_base_t base, int32_t id, void *data)
{
    (void)data;
    EventGroupHandle_t events = arg;
    if (base == IP_EVENT && id == IP_EVENT_STA_GOT_IP) xEventGroupSetBits(events, CONNECTED);
    if (base == WIFI_EVENT && id == WIFI_EVENT_STA_DISCONNECTED) xEventGroupSetBits(events, DISCONNECTED);
}

static bool connect_scanned(const device_config_t *cfg, EventGroupHandle_t events, const atomic_bool *cancel)
{
    if (esp_wifi_scan_start(NULL, true) != ESP_OK) {
        ESP_LOGE("sync", "esp_wifi_scan_start failed");
        return false;
    }
    wifi_ap_record_t ap, candidates[5];
    bool found[5] = {false};
    unsigned scanned = 0, matched = 0;
    while (!*cancel && esp_wifi_scan_get_ap_record(&ap) == ESP_OK) {
        scanned++;
        for (size_t i = 0; i < cfg->wifi_count; i++) {
            const wifi_network_t *network = &cfg->wifi[i];
            if (strcmp(network->ssid, (const char *)ap.ssid)) continue;
            bool secure = ap.authmode == WIFI_AUTH_WPA2_PSK || ap.authmode == WIFI_AUTH_WPA_WPA2_PSK ||
                          ap.authmode == WIFI_AUTH_WPA3_PSK || ap.authmode == WIFI_AUTH_WPA2_WPA3_PSK;
            if ((network->password[0] ? secure : ap.authmode == WIFI_AUTH_OPEN) &&
                (!found[i] || candidates[i].rssi < ap.rssi)) {
                candidates[i] = ap;
                if (!found[i]) matched++;
                found[i] = true;
            }
        }
    }
    esp_wifi_clear_ap_list();
    ESP_LOGI("sync", "Wi-Fi scan: aps=%u matched=%u", scanned, matched);

    for (size_t i = 0; i < cfg->wifi_count && !*cancel; i++) {
        if (!found[i]) continue;
        const wifi_network_t *network = &cfg->wifi[i];
        ESP_LOGI("sync", "Wi-Fi connecting ch=%u rssi=%d auth=%d",
                 (unsigned)candidates[i].primary, (int)candidates[i].rssi, (int)candidates[i].authmode);
        wifi_config_t sta = {0};
        memcpy(sta.sta.ssid, network->ssid, strlen(network->ssid));
        memcpy(sta.sta.password, network->password, strlen(network->password));
        memcpy(sta.sta.bssid, candidates[i].bssid, sizeof(sta.sta.bssid));
        sta.sta.bssid_set = true;
        sta.sta.channel = candidates[i].primary;
        sta.sta.threshold.authmode = network->password[0] ? WIFI_AUTH_WPA2_PSK : WIFI_AUTH_OPEN;
        xEventGroupClearBits(events, CONNECTED | DISCONNECTED);
        if (esp_wifi_set_config(WIFI_IF_STA, &sta) != ESP_OK || esp_wifi_connect() != ESP_OK) continue;
        for (int attempt = 0; attempt < 30 && !*cancel; attempt++) {
            EventBits_t bits = xEventGroupWaitBits(events, CONNECTED | DISCONNECTED, pdTRUE, pdFALSE,
                                                   pdMS_TO_TICKS(500));
            if (bits & CONNECTED) {
                ESP_LOGI("sync", "Wi-Fi connected");
                return true;
            }
            if (bits & DISCONNECTED) {
                ESP_LOGW("sync", "Wi-Fi disconnected");
                break;
            }
        }
        esp_wifi_disconnect();
        xEventGroupWaitBits(events, DISCONNECTED, pdTRUE, pdFALSE, pdMS_TO_TICKS(100));
    }
    ESP_LOGW("sync", "Wi-Fi connect failed / no matching 2.4GHz AP");
    return false;
}

typedef struct {
    const device_config_t *cfg;
    const atomic_bool *cancel;
    char *buffer;
    bool failed;
} upload_ctx_t;

static bool accepted(esp_http_client_handle_t http, char *response)
{
    int len = esp_http_client_read_response(http, response, 2047);
    if (len <= 0 || !esp_http_client_is_complete_data_received(http)) return false;
    response[len] = 0;
    cJSON *root = cJSON_ParseWithOpts(response, NULL, true);
    const cJSON *ok = cJSON_GetObjectItemCaseSensitive(root, "ok");
    const cJSON *mode = cJSON_GetObjectItemCaseSensitive(root, "mode");
    const cJSON *id = cJSON_GetObjectItemCaseSensitive(root, "id");
    bool valid = cJSON_IsTrue(ok) && cJSON_IsString(mode) && !strcmp(mode->valuestring, "note") &&
                 cJSON_IsString(id) && strlen(id->valuestring) == 32 &&
                 strspn(id->valuestring, "0123456789abcdefABCDEF") == 32;
    cJSON_Delete(root);
    return valid;
}

static bool upload(const note_t *note, void *arg)
{
    upload_ctx_t *ctx = arg;
    if (*ctx->cancel) return false;
    if (note->delivery >= 2) return true;
    char path[NOTE_PATH_CAP], url[272], auth[264];
    if (!notes_path(path, RECORDINGS, note->name)) return false;
    snprintf(url, sizeof(url), "%s/ingest", ctx->cfg->server_url);
    snprintf(auth, sizeof(auth), "Bearer %s", ctx->cfg->api_key);
    FILE *file = fopen(path, "rb");
    if (!file) return false;
    esp_http_client_config_t config = {.url = url, .method = HTTP_METHOD_POST, .timeout_ms = 10000,
                                        .crt_bundle_attach = esp_crt_bundle_attach,
                                        .disable_auto_redirect = true};
    ESP_LOGI("sync", "POST %s (%u B, free_heap=%u)", note->name, (unsigned)note->size,
             (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
    esp_http_client_handle_t http = esp_http_client_init(&config);
    int status = 0;
    uint32_t sent = 0;
    bool durable = false;
    if (http && esp_http_client_set_header(http, "Authorization", auth) == ESP_OK &&
        esp_http_client_set_header(http, "X-Input-Type", "note") == ESP_OK &&
        esp_http_client_set_header(http, "Content-Type", "audio/wav") == ESP_OK &&
        esp_http_client_set_header(http, "X-Filename", note->name) == ESP_OK &&
        esp_http_client_open(http, note->size) == ESP_OK) {
        while (sent < note->size && !*ctx->cancel) {
            size_t n = fread(ctx->buffer, 1, 4096, file);
            if (!n || n > note->size - sent) break;
            size_t off = 0;
            while (off < n && !*ctx->cancel) {
                int count = esp_http_client_write(http, ctx->buffer + off, n - off);
                if (count <= 0) break;
                off += count;
            }
            if (off != n) break;
            sent += n;
        }
        if (sent == note->size && esp_http_client_fetch_headers(http) >= 0) {
            status = esp_http_client_get_status_code(http);
            durable = (status == 200 || status == 202) && accepted(http, ctx->buffer);
        }
    }
    ESP_LOGI("sync", "HTTP status=%d durable=%d sent=%u/%u", status, durable,
             (unsigned)sent, (unsigned)note->size);
    if (http) esp_http_client_cleanup(http);
    fclose(file);
    bool permanent_reject = !durable && status >= 400 && status < 500 &&
                            status != 401 && status != 403 && status != 429;
    int next_delivery = durable ? 2 : (permanent_reject ? 3 : 0);
    if (!notes_receipt(RECORDINGS, note->name, next_delivery, status) || (!durable && !permanent_reject))
        ctx->failed = true;
    return !*ctx->cancel && status != 401 && status != 403 && status != 429 && status < 500 && status != 0;
}

bool sync_engine_run(const device_config_t *cfg, const atomic_bool *cancel)
{
    if (!notes_pending(RECORDINGS)) return true;
    if (!cfg->wifi_count || !cfg->server_url[0] || !cfg->api_key[0]) return false;
    EventGroupHandle_t events = xEventGroupCreate();
    if (!events) return false;
    esp_netif_t *netif = esp_netif_create_default_wifi_sta();
    wifi_init_config_t wifi = WIFI_INIT_CONFIG_DEFAULT();
    esp_event_handler_instance_t link_handler = NULL, ip_handler = NULL;
    bool inited = netif && esp_wifi_init(&wifi) == ESP_OK;
    bool started = inited && esp_wifi_set_storage(WIFI_STORAGE_RAM) == ESP_OK &&
        esp_event_handler_instance_register(WIFI_EVENT, WIFI_EVENT_STA_DISCONNECTED, on_net_event,
                                            events, &link_handler) == ESP_OK &&
        esp_event_handler_instance_register(IP_EVENT, IP_EVENT_STA_GOT_IP, on_net_event,
                                            events, &ip_handler) == ESP_OK &&
        esp_wifi_set_mode(WIFI_MODE_STA) == ESP_OK && esp_wifi_start() == ESP_OK;
    bool ok = false;
    if (started && connect_scanned(cfg, events, cancel)) {
        esp_sntp_config_t ntp = ESP_NETIF_SNTP_DEFAULT_CONFIG("pool.ntp.org");
        bool ntp_ok = false;
        if (esp_netif_sntp_init(&ntp) == ESP_OK) {
            for (int i = 0; i < 16 && !*cancel; i++) {
                if (esp_netif_sntp_sync_wait(pdMS_TO_TICKS(500)) == ESP_OK) {
                    ntp_ok = capsule_clock_save();
                    break;
                }
            }
            esp_netif_sntp_deinit();
        }
        ESP_LOGI("sync", "SNTP %s", ntp_ok ? "ok" : "timeout");
        upload_ctx_t ctx = {.cfg = cfg, .cancel = cancel, .buffer = malloc(4096)};
        ok = ctx.buffer && notes_visit(RECORDINGS, upload, &ctx) && !ctx.failed;
        free(ctx.buffer);
    }
    if (inited) {
        esp_wifi_stop();
        if (esp_wifi_deinit() != ESP_OK) {
            // Do not admit a second mode if the driver failed to release its resources.
            capsule_reboot();
        }
    }
    if (ip_handler) esp_event_handler_instance_unregister(IP_EVENT, IP_EVENT_STA_GOT_IP, ip_handler);
    if (link_handler) esp_event_handler_instance_unregister(WIFI_EVENT, WIFI_EVENT_STA_DISCONNECTED, link_handler);
    if (netif) esp_netif_destroy_default_wifi(netif);
    vEventGroupDelete(events);
    return ok;
}
