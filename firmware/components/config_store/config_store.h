#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdio.h>

typedef struct {
    char ssid[33], password[65];
} wifi_network_t;
typedef struct {
    wifi_network_t wifi[5];
    size_t wifi_count;
    char server_url[256], api_key[256];
    int tz_offset_min, max_note_minutes, led_brightness;
    bool sound, sync_after_record, ble_enabled;
    int sync_hours[8];
    size_t hour_count;
} device_config_t;

bool config_load(const char *dir, device_config_t *out);
bool config_parse(const char *json, device_config_t *out);
bool durable_close(FILE *file);
bool write_file(const char *path, const char *data);
bool replace_file(const char *path, const char *temporary, const char *previous, const char *data);
