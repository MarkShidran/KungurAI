#include "config_store.h"
#include "config_template.h"
#include "cJSON.h"
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define CONFIG_MAX 4096
#define FIELD(obj, name) cJSON_GetObjectItemCaseSensitive(obj, name)

bool durable_close(FILE *f)
{
    bool ok = fflush(f) == 0 && fsync(fileno(f)) == 0;
    return fclose(f) == 0 && ok;
}

bool write_file(const char *path, const char *data)
{
    FILE *f = fopen(path, "wb");
    if (!f) return false;
    bool ok = fputs(data, f) >= 0;
    return durable_close(f) && ok;
}

// FatFs does not replace an existing destination when renaming.
bool replace_file(const char *path, const char *temporary, const char *previous, const char *data)
{
    if (!write_file(temporary, data)) goto fail;
    struct stat st;
    bool had_original = stat(path, &st) == 0;
    if (had_original) {
        if (unlink(previous) != 0 && errno != ENOENT) goto fail;
        if (rename(path, previous) != 0) goto fail;
    }
    if (rename(temporary, path) == 0) {
        unlink(previous);
        return true;
    }
    if (had_original) rename(previous, path);
fail:
    unlink(temporary);
    return false;
}

static bool string_field(const cJSON *item, char *out, size_t cap)
{
    if (!item) return true;
    if (!cJSON_IsString(item) || strlen(item->valuestring) >= cap ||
        strpbrk(item->valuestring, "\r\n")) return false;
    strcpy(out, item->valuestring);
    return true;
}

static bool number_field(const cJSON *item, int min, int max, int *out)
{
    if (!item) return true;
    if (!cJSON_IsNumber(item) || item->valuedouble != item->valueint ||
        item->valueint < min || item->valueint > max) return false;
    *out = item->valueint;
    return true;
}

static bool bool_field(const cJSON *item, bool *out)
{
    if (!item) return true;
    if (!cJSON_IsBool(item)) return false;
    *out = cJSON_IsTrue(item);
    return true;
}

bool config_parse(const char *json, device_config_t *out)
{
    device_config_t cfg = {.tz_offset_min = 180, .max_note_minutes = 15, .led_brightness = 40,
                           .sound = true, .sync_after_record = true, .ble_enabled = true};
    cJSON *root = cJSON_ParseWithOpts(json, NULL, true);
    const cJSON *wifi = FIELD(root, "wifi"), *hours = FIELD(root, "sync_hours");
    bool ok = cJSON_IsObject(root) &&
              string_field(FIELD(root, "server_url"), cfg.server_url, sizeof(cfg.server_url)) &&
              string_field(FIELD(root, "api_key"), cfg.api_key, sizeof(cfg.api_key)) &&
              number_field(FIELD(root, "tz_offset_min"), -720, 840, &cfg.tz_offset_min) &&
              number_field(FIELD(root, "max_note_minutes"), 1, 17, &cfg.max_note_minutes) &&
              number_field(FIELD(root, "led_brightness"), 0, 100, &cfg.led_brightness) &&
              bool_field(FIELD(root, "sound"), &cfg.sound) &&
              bool_field(FIELD(root, "sync_after_record"), &cfg.sync_after_record) &&
              bool_field(FIELD(root, "ble_enabled"), &cfg.ble_enabled) &&
              (!wifi || (cJSON_IsArray(wifi) && cJSON_GetArraySize(wifi) <= 5)) &&
              (!hours || (cJSON_IsArray(hours) && cJSON_GetArraySize(hours) <= 8));
    const cJSON *it;
    cJSON_ArrayForEach(it, wifi) {
        if (!ok) break;
        wifi_network_t *net = &cfg.wifi[cfg.wifi_count++];
        ok = cJSON_IsObject(it) && string_field(FIELD(it, "ssid"), net->ssid, sizeof(net->ssid)) &&
             net->ssid[0] && string_field(FIELD(it, "password"), net->password, sizeof(net->password));
    }
    cJSON_ArrayForEach(it, hours) {
        if (!ok) break;
        ok = number_field(it, 0, 23, &cfg.sync_hours[cfg.hour_count++]);
    }
    size_t len = strlen(cfg.server_url);
    while (len && cfg.server_url[len - 1] == '/') cfg.server_url[--len] = 0;
    if (len && strncmp(cfg.server_url, "http://", 7) && strncmp(cfg.server_url, "https://", 8)) ok = false;
    if (ok) *out = cfg;
    cJSON_Delete(root);
    return ok;
}

static bool load(const char *path, char *json, device_config_t *out)
{
    FILE *f = fopen(path, "rb");
    if (!f) return false;
    size_t size = fread(json, 1, CONFIG_MAX + 1, f);
    bool ok = !ferror(f) && size <= CONFIG_MAX && !memchr(json, 0, size);
    fclose(f);
    if (!ok) return false;
    json[size] = 0;
    return config_parse(json, out);
}

bool config_load(const char *dir, device_config_t *out)
{
    char path[256], backup[256], temporary[256], previous[256];
    config_parse(config_template, out);
    if (snprintf(path, sizeof(path), "%s/config.json", dir) >= (int)sizeof(path) ||
        snprintf(backup, sizeof(backup), "%s/config.json.bak", dir) >= (int)sizeof(backup) ||
        snprintf(temporary, sizeof(temporary), "%s/.tmp_config", dir) >= (int)sizeof(temporary) ||
        snprintf(previous, sizeof(previous), "%s/config.json.bak.old", dir) >= (int)sizeof(previous)) return false;
    if (mkdir(dir, 0775) != 0 && errno != EEXIST) return false;
    char *json = malloc(CONFIG_MAX + 2);
    if (!json) return false;
    bool ok = load(path, json, out);
    if (ok) {
        replace_file(backup, temporary, previous, json);
    } else {
        struct stat st;
        bool missing = stat(path, &st) != 0 && errno == ENOENT;
        ok = load(backup, json, out) || load(previous, json, out);
        if (missing) {
            ok = write_file(temporary, ok ? json : config_template) && rename(temporary, path) == 0;
            if (ok && stat(backup, &st) != 0) {
                if (stat(previous, &st) == 0) rename(previous, backup);
                else write_file(backup, config_template);
            }
        }
    }
    unlink(temporary);
    free(json);
    return ok;
}
