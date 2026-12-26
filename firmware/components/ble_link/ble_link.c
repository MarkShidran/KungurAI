#include "ble_link.h"
#include "sdkconfig.h"

#if CONFIG_KUNGUR_ENABLE_BLE
#if !CONFIG_BT_NIMBLE_ENABLED || !CONFIG_BT_NIMBLE_MEM_ALLOC_MODE_INTERNAL
#error "KungurAI BLE requires NimBLE with internal memory allocation"
#endif
#include "capsule_bsp.h"
#include "notes_store.h"
#include "note_logic.h"
#include "cJSON.h"
#include "esp_crc.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "host/ble_hs.h"
#include "host/ble_store.h"
#include "host/util/util.h"
#include "nimble/nimble_port.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"
#include <errno.h>
#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

void ble_store_config_init(void);

static const char *TAG = "ble";

#define UUID(id) BLE_UUID128_INIT(0x42,0x1d,0x0b,0x8e,0x6f,0x3c,0x2a,0x9d,0x8e,0x4b,0x1f,0x5e,id,0x00,0xc1,0xa7)

static const ble_uuid128_t service_uuid = UUID(1), control_uuid = UUID(2), data_uuid = UUID(3);
static uint16_t control_handle, data_handle;
static uint8_t address_type;
static atomic_bool synced, peer_drained, stopping, peer_synced;
static atomic_uint generation;
static const atomic_bool *cancelled;
static bool auto_bonded_only;
static int64_t deadline;
static QueueHandle_t commands;
static SemaphoreHandle_t joined;
typedef struct { uint16_t conn; unsigned gen; char text[128]; } command_t;

static void touch_window(void)
{
    deadline = esp_timer_get_time() + 90000000;
}

static bool within_window(void)
{
    return !*cancelled && esp_timer_get_time() < deadline;
}

static bool current(const command_t *cmd)
{
    struct ble_gap_conn_desc desc;
    return within_window() && cmd->gen == generation &&
           ble_gap_conn_find(cmd->conn, &desc) == 0 &&
           desc.sec_state.encrypted &&
           (!auto_bonded_only || desc.sec_state.bonded);
}

static int control_write(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctx, void *arg)
{
    (void)attr;
    (void)arg;
    if (ctx->op != BLE_GATT_ACCESS_OP_WRITE_CHR) return 0;
    command_t cmd = {.conn = conn, .gen = generation};
    if (stopping || !current(&cmd)) return BLE_ATT_ERR_INSUFFICIENT_ENC;
    uint16_t n = OS_MBUF_PKTLEN(ctx->om);
    if (!n || n >= sizeof(cmd.text)) return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
    if (ble_hs_mbuf_to_flat(ctx->om, cmd.text, sizeof(cmd.text) - 1, &n) ||
        memchr(cmd.text, 0, n)) return BLE_ATT_ERR_UNLIKELY;
    while (n && (cmd.text[n - 1] == '\n' || cmd.text[n - 1] == '\r')) n--;
    cmd.text[n] = 0;
    return xQueueSend(commands, &cmd, 0) == pdTRUE ? 0 : BLE_ATT_ERR_INSUFFICIENT_RES;
}

static int data_access(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctx, void *arg)
{
    (void)conn;
    (void)attr;
    (void)ctx;
    (void)arg;
    return 0;
}

static const struct ble_gatt_svc_def services[] = {
    {.type = BLE_GATT_SVC_TYPE_PRIMARY, .uuid = &service_uuid.u,
     .characteristics = (struct ble_gatt_chr_def[]) {
        {.uuid = &control_uuid.u, .access_cb = control_write, .val_handle = &control_handle,
         .flags = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_ENC | BLE_GATT_CHR_F_NOTIFY},
        {.uuid = &data_uuid.u, .access_cb = data_access, .val_handle = &data_handle,
         .flags = BLE_GATT_CHR_F_NOTIFY},
        {0},
    }},
    {0},
};

static int gap_event(struct ble_gap_event *event, void *arg)
{
    (void)arg;
    switch (event->type) {
    case BLE_GAP_EVENT_CONNECT:
        if (event->connect.status) {
            ESP_LOGW(TAG, "connect failed status=%d", event->connect.status);
            peer_drained = true;
        } else {
            uint16_t conn = event->connect.conn_handle;
            generation++;
            if (!auto_bonded_only) touch_window();
            ESP_LOGI(TAG, "connected handle=%u", conn);
            ble_gap_set_prefered_le_phy(conn, BLE_GAP_LE_PHY_2M_MASK, BLE_GAP_LE_PHY_2M_MASK,
                                        BLE_GAP_LE_PHY_CODED_ANY);
            ble_gap_set_data_len(conn, 251, 2120);
            struct ble_gap_upd_params up = {.itvl_min = 6, .itvl_max = 12, .latency = 0,
                                            .supervision_timeout = 500};
            ble_gap_update_params(conn, &up);
        }
        break;
    case BLE_GAP_EVENT_DISCONNECT:
        ESP_LOGI(TAG, "disconnected reason=%d", event->disconnect.reason);
        generation++;
        peer_drained = true;
        break;
    case BLE_GAP_EVENT_ENC_CHANGE: {
        struct ble_gap_conn_desc desc;
        bool found = ble_gap_conn_find(event->enc_change.conn_handle, &desc) == 0;
        if (found) {
            ESP_LOGI(TAG, "enc_change status=%d enc=%u bonded=%u",
                     event->enc_change.status, desc.sec_state.encrypted, desc.sec_state.bonded);
        } else {
            ESP_LOGI(TAG, "enc_change status=%d", event->enc_change.status);
        }
        if (auto_bonded_only) {
            if (event->enc_change.status != 0 || !found ||
                !desc.sec_state.encrypted || !desc.sec_state.bonded) {
                ESP_LOGW(TAG, "auto BLE: rejecting unbonded peer");
                ble_gap_terminate(event->enc_change.conn_handle, BLE_ERR_REM_USER_CONN_TERM);
            } else {
                touch_window();
            }
        }
        break;
    }
    case BLE_GAP_EVENT_REPEAT_PAIRING: {
        if (auto_bonded_only) {
            ESP_LOGW(TAG, "auto BLE: ignoring repeat_pairing");
            return BLE_GAP_REPEAT_PAIRING_IGNORE;
        }
        struct ble_gap_conn_desc desc;
        if (ble_gap_conn_find(event->repeat_pairing.conn_handle, &desc) == 0)
            ble_store_util_delete_peer(&desc.peer_id_addr);
        ESP_LOGI(TAG, "repeat_pairing: clearing stale bond");
        return BLE_GAP_REPEAT_PAIRING_RETRY;
    }
    case BLE_GAP_EVENT_ADV_COMPLETE:
        if (!stopping && within_window()) peer_drained = true;
        break;
    case BLE_GAP_EVENT_MTU:
        ESP_LOGI(TAG, "MTU=%u", event->mtu.value);
        break;
    default:
        break;
    }
    return 0;
}

static bool advertise(void)
{
    const char name[] = "KungurAI";
    struct ble_hs_adv_fields adv = {.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP,
                                    .uuids128 = &service_uuid, .num_uuids128 = 1,
                                    .uuids128_is_complete = 1};
    struct ble_hs_adv_fields response = {.name = (const uint8_t *)name, .name_len = sizeof(name) - 1,
                                         .name_is_complete = 1};
    struct ble_gap_adv_params params = {.conn_mode = BLE_GAP_CONN_MODE_UND,
                                        .disc_mode = BLE_GAP_DISC_MODE_GEN,
                                        .itvl_min = BLE_GAP_ADV_ITVL_MS(100),
                                        .itvl_max = BLE_GAP_ADV_ITVL_MS(150)};
    int rc = ble_gap_adv_set_fields(&adv);
    if (rc != 0) {
        ESP_LOGE(TAG, "adv set_fields failed rc=%d", rc);
        return false;
    }
    rc = ble_gap_adv_rsp_set_fields(&response);
    if (rc != 0) {
        ESP_LOGE(TAG, "adv rsp_set_fields failed rc=%d", rc);
        return false;
    }
    rc = ble_gap_adv_start(address_type, NULL, BLE_HS_FOREVER, &params, gap_event, NULL);
    if (rc != 0 && rc != BLE_HS_EALREADY) {
        ESP_LOGE(TAG, "adv start failed rc=%d", rc);
        return false;
    }
    ESP_LOGI(TAG, "advertising KungurAI");
    return true;
}

static void on_sync(void)
{
    int rc = ble_hs_util_ensure_addr(0);
    if (rc == 0) rc = ble_hs_id_infer_auto(0, &address_type);
    if (rc == 0) synced = true;
    else ESP_LOGE(TAG, "on_sync failed rc=%d", rc);
}

static void on_reset(int reason)
{
    ESP_LOGW(TAG, "host reset reason=%d", reason);
}

static void host_task(void *arg)
{
    (void)arg;
    nimble_port_run();
    xSemaphoreGive(joined);
    vTaskDelete(NULL);
}

static size_t payload_size(const command_t *cmd)
{
    unsigned mtu = ble_att_mtu(cmd->conn);
    return mtu >= 23 ? mtu - 3 : 20;
}

static bool notify(const command_t *cmd, uint16_t handle, const void *buf, size_t size)
{
    for (unsigned attempt = 0; attempt < 120 && current(cmd); attempt++) {
        struct os_mbuf *packet = ble_hs_mbuf_from_flat(buf, size);
        if (packet && !ble_gatts_notify_custom(cmd->conn, handle, packet)) return true;
        vTaskDelay(pdMS_TO_TICKS(10));
    }
    return false;
}

static bool line(const command_t *cmd, const char *json)
{
    size_t max = payload_size(cmd);
    for (size_t left = strlen(json); left;) {
        size_t len = left > max ? max : left;
        if (!notify(cmd, control_handle, json, len)) return false;
        json += len;
        left -= len;
    }
    return notify(cmd, control_handle, "\n", 1);
}

static void hello(const command_t *cmd, const device_config_t *cfg)
{
    cJSON *root = cJSON_CreateObject();
    if (!root) return;
    if (cJSON_AddStringToObject(root, "ev", "hello") &&
        cJSON_AddStringToObject(root, "fw", "0.1.0") &&
        cJSON_AddNumberToObject(root, "pending", notes_pending(RECORDINGS)) &&
        cJSON_AddNumberToObject(root, "receipts", 1) &&
        cJSON_AddNumberToObject(root, "clock", 1) &&
        cJSON_AddStringToObject(root, "server_url", cfg->server_url) &&
        cJSON_AddStringToObject(root, "api_key", cfg->api_key) &&
        cJSON_AddStringToObject(root, "url", cfg->server_url) &&
        cJSON_AddStringToObject(root, "key", cfg->api_key)) {
        char *json = cJSON_PrintUnformatted(root);
        if (json) line(cmd, json);
        cJSON_free(json);
    }
    cJSON_Delete(root);
}

typedef struct { const command_t *cmd; unsigned count; } list_ctx_t;

static bool list_item(const note_t *note, void *arg)
{
    list_ctx_t *ctx = arg;
    if (!current(ctx->cmd)) return false;
    if (note->delivery == 2) return true;
    char json[310], id[NOTE_NAME_CAP];
    snprintf(id, sizeof(id), "%.*s", (int)strlen(note->name) - 4, note->name);
    struct tm tm = {0};
    time_t ts = 0;
    char *end = strptime(id, "%Y%m%d_%H%M%S", &tm);
    if (end && !strcmp(end, "_NOTE")) ts = mktime(&tm);
    snprintf(json, sizeof(json), "{\"ev\":\"item\",\"n\":\"%s\",\"id\":\"%s\",\"t\":\"note\","
             "\"mid\":\"\",\"si\":-1,\"st\":0,\"sp\":0,\"d\":%" PRIu32 ",\"ts\":%lld,\"f\":\"wav\",\"sz\":%" PRIu32 "}",
             note->name, id, (note->size - WAV_HEADER_BYTES) / PCM_BYTES_PER_SEC, (long long)ts, note->size);
    if (!line(ctx->cmd, json)) return false;
    ctx->count++;
    return true;
}

static void get_file(const command_t *cmd, const char *name, uint32_t offset)
{
    char path[NOTE_PATH_CAP], json[192];
    note_t note;
    if (!notes_read(RECORDINGS, name, &note) || offset > note.size || !notes_path(path, RECORDINGS, name)) {
        line(cmd, "{\"ev\":\"error\",\"msg\":\"nofile_or_offset\"}");
        return;
    }
    FILE *f = fopen(path, "rb");
    if (!f) {
        line(cmd, "{\"ev\":\"error\",\"msg\":\"io\"}");
        return;
    }
    uint8_t buffer[520];
    uint32_t crc = 0, pos = 0;
    size_t capacity = payload_size(cmd) - 4;
    if (capacity > sizeof(buffer) - 4) capacity = sizeof(buffer) - 4;
    while (pos < note.size && current(cmd)) {
        // Hash the full file on resume, including the prefix already held by the phone.
        size_t n = pos < offset ? offset - pos : note.size - pos;
        size_t max = pos < offset ? sizeof(buffer) - 4 : capacity;
        if (n > max) n = max;
        if (fread(buffer + 4, 1, n, f) != n) break;
        crc = esp_crc32_le(crc, buffer + 4, n);
        if (pos >= offset) {
            for (unsigned i = 0; i < 4; i++) buffer[i] = pos >> (8 * i);
            if (!notify(cmd, data_handle, buffer, n + 4)) break;
            touch_window();
        }
        pos += n;
    }
    fclose(f);
    if (pos == note.size) {
        snprintf(json, sizeof(json), "{\"ev\":\"eof\",\"n\":\"%s\",\"size\":%" PRIu32
                 ",\"crc32\":\"%08" PRIx32 "\",\"sz\":%" PRIu32 ",\"crc\":\"%08" PRIx32 "\"}",
                 name, note.size, crc, note.size, crc);
        line(cmd, json);
    } else {
        line(cmd, "{\"ev\":\"error\",\"msg\":\"transfer\"}");
    }
}

static bool parse_integer(const char *text, long long min, long long max, long long *out)
{
    char *end;
    errno = 0;
    long long value = strtoll(text, &end, 10);
    if (end == text || *end || errno || value < min || value > max) return false;
    *out = value;
    return true;
}

static bool dispatch(command_t *cmd, const device_config_t *cfg)
{
    touch_window();
    char *cursor, *verb = strtok_r(cmd->text, " ", &cursor);
    char *name = strtok_r(NULL, " ", &cursor);
    char *number = strtok_r(NULL, " ", &cursor);
    if (!verb || strtok_r(NULL, " ", &cursor)) goto bad;
    ESP_LOGI(TAG, "cmd=%s", verb);
    peer_synced = true;
    if (!name && !strcmp(verb, "HELLO")) hello(cmd, cfg);
    else if (!name && !strcmp(verb, "LIST")) {
        list_ctx_t ctx = {.cmd = cmd};
        if (notes_visit(RECORDINGS, list_item, &ctx)) {
            char json[70];
            snprintf(json, sizeof(json), "{\"ev\":\"list_end\",\"n\":%u}", ctx.count);
            line(cmd, json);
        } else line(cmd, "{\"ev\":\"error\",\"msg\":\"list\"}");
    } else if (!name && !strcmp(verb, "BYE")) {
        line(cmd, "{\"ev\":\"bye\"}");
        vTaskDelay(pdMS_TO_TICKS(120));
        return false;
    } else {
        long long value = 0;
        if (name && !strcmp(verb, "GET") && (!number || parse_integer(number, 0, WAV_MAX_BYTES, &value))) {
            get_file(cmd, name, value);
        } else if (name && !number && !strcmp(verb, "TIME") &&
                   parse_integer(name, CLOCK_VALID_FROM, CLOCK_VALID_UNTIL - 1, &value)) {
            bool ok = capsule_clock_set(value);
            line(cmd, ok ? "{\"ev\":\"time\",\"ok\":true,\"rtc_saved\":true}" :
                           "{\"ev\":\"time\",\"ok\":false,\"rtc_saved\":false}");
        } else {
            bool ack = name && !number && !strcmp(verb, "ACK");
            bool cloud = name && number && !strcmp(verb, "CLOUD") && parse_integer(number, 100, 599, &value);
            if (!ack && !cloud) goto bad;
            int delivery = ack ? 1 : (value >= 200 && value < 300 ? 2 : 0);
            if (notes_receipt(RECORDINGS, name, delivery, value)) {
                char json[100];
                snprintf(json, sizeof(json), "{\"ev\":\"%s\",\"n\":\"%s\"}", cloud ? "cloud" : "ack", name);
                line(cmd, json);
            } else line(cmd, "{\"ev\":\"error\",\"msg\":\"receipt\"}");
        }
    }
    return true;
bad:
    line(cmd, "{\"ev\":\"error\",\"msg\":\"command\"}");
    return true;
}

bool ble_link_run(const device_config_t *cfg, const atomic_bool *cancel,
                  bool bonded_only, uint32_t search_timeout_ms)
{
    cancelled = cancel;
    auto_bonded_only = bonded_only;
    peer_synced = false;
    uint32_t win_ms = search_timeout_ms ? search_timeout_ms : 90000;
    deadline = esp_timer_get_time() + (int64_t)win_ms * 1000;
    synced = stopping = false;
    peer_drained = true;
    commands = xQueueCreate(5, sizeof(command_t));
    joined = xSemaphoreCreateBinary();
    bool initialized = commands && joined && nimble_port_init() == ESP_OK;
    bool ok = false;
    if (initialized) {
        ble_hs_cfg.sync_cb = on_sync;
        ble_hs_cfg.reset_cb = on_reset;
        ble_hs_cfg.store_status_cb = ble_store_util_status_rr;
        ble_hs_cfg.sm_io_cap = BLE_SM_IO_CAP_NO_IO;
        ble_hs_cfg.sm_mitm = 0;
        ble_hs_cfg.sm_sc = 1;
        if (bonded_only) {
            ble_hs_cfg.sm_bonding = 0;
            ble_hs_cfg.sm_our_key_dist = 0;
            ble_hs_cfg.sm_their_key_dist = 0;
        } else {
            ble_hs_cfg.sm_bonding = 1;
            ble_hs_cfg.sm_our_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
            ble_hs_cfg.sm_their_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
        }
        ble_svc_gap_init();
        ble_svc_gatt_init();
        ble_att_set_preferred_mtu(247);
        bool host_ready = !ble_gatts_count_cfg(services) && !ble_gatts_add_svcs(services) &&
            !ble_svc_gap_device_name_set("KungurAI");
        if (host_ready) {
            ble_store_config_init();
            if (bonded_only) {
                ble_addr_t peers[4];
                int peer_count = 0;
                if (ble_store_util_bonded_peers(peers, &peer_count, 4) != 0 || peer_count <= 0) {
                    ESP_LOGI(TAG, "auto BLE skipped: no bonded peers in NVS");
                    host_ready = false;
                } else {
                    ESP_LOGI(TAG, "auto BLE: %d bonded peer(s), search window %u ms",
                             peer_count, (unsigned)win_ms);
                }
            }
        }
        bool host_started = host_ready &&
            xTaskCreate(host_task, "nimble_host", 5120, NULL, 5, NULL) == pdPASS;
        if (host_started) {
            int64_t ready_by = esp_timer_get_time() + 5000000;
            while (!synced && within_window() && esp_timer_get_time() < ready_by)
                vTaskDelay(pdMS_TO_TICKS(25));
            ok = synced;
            while (ok && within_window()) {
                if (atomic_exchange(&peer_drained, false) && !advertise()) {
                    ok = false;
                    break;
                }
                command_t cmd;
                if (xQueueReceive(commands, &cmd, pdMS_TO_TICKS(50)) == pdTRUE &&
                    current(&cmd) && !dispatch(&cmd, cfg)) break;
            }
            stopping = true;
            if (nimble_port_stop() || xSemaphoreTake(joined, pdMS_TO_TICKS(3000)) != pdTRUE)
                capsule_reboot();
        }
        if (nimble_port_deinit() != ESP_OK) capsule_reboot();
    }
    if (commands) vQueueDelete(commands);
    if (joined) vSemaphoreDelete(joined);
    bool result = bonded_only ? (ok && peer_synced) : ok;
    ESP_LOGI(TAG, "ble_link_run done auto=%d ok=%d synced=%d", bonded_only, ok, (int)peer_synced);
    return result;
}
#else
bool ble_link_run(const device_config_t *cfg, const atomic_bool *cancel,
                  bool bonded_only, uint32_t search_timeout_ms)
{
    (void)cfg;
    (void)cancel;
    (void)bonded_only;
    (void)search_timeout_ms;
    return false;
}
#endif
