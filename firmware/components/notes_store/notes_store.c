#include "notes_store.h"
#include "config_store.h"
#include "note_logic.h"
#include "cJSON.h"
#include <dirent.h>
#include <errno.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static bool valid_name(const char *name)
{
    size_t len = strlen(name);
    if (len < 10 || len >= NOTE_NAME_CAP || strcmp(name + len - 9, "_NOTE.wav")) return false;
    for (size_t i = 0; i < len - 9; i++) {
        char c = name[i];
        if ((c < '0' || c > '9') && (c < 'a' || c > 'z') && c != '_') return false;
    }
    return true;
}

bool notes_path(char out[NOTE_PATH_CAP], const char *dir, const char *name)
{
    return valid_name(name) && snprintf(out, NOTE_PATH_CAP, "%s/%s", dir, name) < NOTE_PATH_CAP;
}

static bool metadata_path(char out[NOTE_PATH_CAP], const char *dir, const char *name)
{
    if (!notes_path(out, dir, name) || strlen(out) + 1 >= NOTE_PATH_CAP) return false;
    memcpy(out + strlen(out) - 3, "json", 5);
    return true;
}

static bool previous_path(char out[NOTE_PATH_CAP], const char *dir, const char *name)
{
    if (!metadata_path(out, dir, name) || strlen(out) + 4 >= NOTE_PATH_CAP) return false;
    strcat(out, ".old");
    return true;
}

static bool read_metadata(const char *path, note_t *note)
{
    FILE *f = fopen(path, "rb");
    if (!f) return false;
    char json[512];
    size_t len = fread(json, 1, sizeof(json) - 1, f);
    bool complete = feof(f) && !ferror(f);
    fclose(f);
    if (!complete) return false;
    json[len] = 0;
    cJSON *root = cJSON_ParseWithOpts(json, NULL, true);
    cJSON *d = cJSON_GetObjectItemCaseSensitive(root, "delivery");
    cJSON *h = cJSON_GetObjectItemCaseSensitive(root, "last_http");
    bool ok = cJSON_IsNumber(d) && d->valuedouble == d->valueint &&
              d->valueint >= 0 && d->valueint <= 3;
    if (ok) {
        note->last_http = cJSON_IsNumber(h) ? h->valueint : 0;
        note->delivery = d->valueint;
        if (note->delivery == 2 && (note->last_http < 200 || note->last_http >= 300))
            note->delivery = 0;
        if (note->delivery == 3 &&
            (note->last_http < 400 || note->last_http >= 500 ||
             note->last_http == 401 || note->last_http == 403 || note->last_http == 429))
            note->delivery = 0;
    }
    cJSON_Delete(root);
    return ok;
}

static bool load_metadata(const char *dir, const char *name, note_t *note)
{
    char path[NOTE_PATH_CAP];
    return (metadata_path(path, dir, name) && read_metadata(path, note)) ||
           (previous_path(path, dir, name) && read_metadata(path, note));
}

bool notes_read(const char *dir, const char *name, note_t *note)
{
    char path[NOTE_PATH_CAP];
    struct stat st;
    if (!notes_path(path, dir, name) || stat(path, &st) != 0 || !S_ISREG(st.st_mode) ||
        st.st_size > WAV_MAX_BYTES || st.st_size < WAV_HEADER_BYTES) return false;
    FILE *f = fopen(path, "rb");
    if (!f) return false;
    uint8_t header[WAV_HEADER_BYTES];
    bool ok = fread(header, 1, sizeof(header), f) == sizeof(header) && wav_valid(header, st.st_size);
    fclose(f);
    if (!ok) return false;
    *note = (note_t){.size = st.st_size};
    strcpy(note->name, name);
    load_metadata(dir, name, note);
    return true;
}

static bool save_metadata(const char *dir, const note_t *note)
{
    char dst[NOTE_PATH_CAP], tmp[NOTE_PATH_CAP], previous[NOTE_PATH_CAP];
    if (!metadata_path(dst, dir, note->name) || !previous_path(previous, dir, note->name) ||
        snprintf(tmp, sizeof(tmp), "%s/.tmp_meta", dir) >= (int)sizeof(tmp)) return false;
    char json[160];
    static const char *const statuses[] = {"pending_sync", "phone_received", "synced", "rejected"};
    snprintf(json, sizeof(json), "{\"status\":\"%s\",\"delivery\":%d,\"last_http\":%d}\n",
             statuses[note->delivery], note->delivery, note->last_http);
    return replace_file(dst, tmp, previous, json);
}

bool notes_receipt(const char *dir, const char *name, int delivery, int http)
{
    note_t note;
    bool bad_rejected = delivery == 3 &&
                        (http < 400 || http >= 500 || http == 401 || http == 403 || http == 429);
    if (delivery < 0 || delivery > 3 ||
        (delivery == 2 && (http < 200 || http >= 300)) || bad_rejected ||
        !notes_read(dir, name, &note)) return false;
    if (note.delivery == 2) return true;
    if (note.delivery == 3 && delivery != 2) return true;
    if (delivery > note.delivery) note.delivery = delivery;
    if (http) note.last_http = http;
    return save_metadata(dir, &note);
}

static bool visit_directory(const char *dir, note_visitor_t visit, void *ctx)
{
    DIR *d = opendir(dir);
    if (!d) return false;
    struct dirent *entry;
    note_t note;
    bool ok;
    for (;;) {
        errno = 0;
        entry = readdir(d);
        if (!entry) {
            ok = errno == 0;
            break;
        }
        if (notes_read(dir, entry->d_name, &note) && !visit(&note, ctx)) {
            ok = false;
            break;
        }
    }
    closedir(d);
    return ok;
}

bool notes_visit(const char *dir, note_visitor_t visit, void *ctx)
{
    return visit_directory(dir, visit, ctx);
}

static bool recover_note(const note_t *note, void *ctx)
{
    const char *dir = ctx;
    note_t metadata = {0};
    return load_metadata(dir, note->name, &metadata) || save_metadata(dir, note);
}

bool notes_recover(const char *dir)
{
    if (mkdir(dir, 0775) != 0 && errno != EEXIST) return false;
    DIR *d = opendir(dir);
    if (!d) return false;
    struct dirent *entry;
    bool ok = true;
    while ((entry = readdir(d))) {
        if (strncmp(entry->d_name, ".tmp_", 5)) continue;
        char path[NOTE_PATH_CAP];
        if (snprintf(path, sizeof(path), "%s/%s", dir, entry->d_name) < (int)sizeof(path) &&
            unlink(path) != 0) ok = false;
    }
    closedir(d);
    return visit_directory(dir, recover_note, (void *)dir) && ok;
}

static bool count_pending(const note_t *note, void *ctx)
{
    if (note->delivery < 2) ++*(unsigned *)ctx;
    return true;
}

unsigned notes_pending(const char *dir)
{
    unsigned count = 0;
    notes_visit(dir, count_pending, &count);
    return count;
}

typedef struct {
    const char *dir;
    char name[NOTE_NAME_CAP];
    time_t modified;
} oldest_t;

static bool select_oldest(const note_t *note, void *ctx)
{
    oldest_t *oldest = ctx;
    char path[NOTE_PATH_CAP];
    struct stat st;
    if (note->delivery == 2 && notes_path(path, oldest->dir, note->name) && stat(path, &st) == 0 &&
        (!oldest->name[0] || st.st_mtime < oldest->modified ||
         (st.st_mtime == oldest->modified && strcmp(note->name, oldest->name) < 0))) {
        strcpy(oldest->name, note->name);
        oldest->modified = st.st_mtime;
    }
    return true;
}

bool notes_remove_oldest_confirmed(const char *dir)
{
    oldest_t oldest = {.dir = dir};
    if (!notes_visit(dir, select_oldest, &oldest) || !oldest.name[0]) return false;
    char path[NOTE_PATH_CAP];
    if (!notes_path(path, dir, oldest.name) || unlink(path) != 0) return false;
    if (metadata_path(path, dir, oldest.name)) unlink(path);
    if (previous_path(path, dir, oldest.name)) unlink(path);
    return true;
}
