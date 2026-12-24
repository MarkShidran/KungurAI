#pragma once
#include <stdbool.h>
#include <stdint.h>

#define NOTE_NAME_CAP 40
#define NOTE_PATH_CAP 256
typedef struct {
    char name[NOTE_NAME_CAP];
    uint32_t size;
    int delivery, last_http;
} note_t;

typedef bool (*note_visitor_t)(const note_t *note, void *ctx);
bool notes_path(char out[NOTE_PATH_CAP], const char *dir, const char *name);
bool notes_read(const char *dir, const char *name, note_t *note);
bool notes_receipt(const char *dir, const char *name, int delivery, int http);
bool notes_visit(const char *dir, note_visitor_t visit, void *ctx);
bool notes_recover(const char *dir);
unsigned notes_pending(const char *dir);
bool notes_remove_oldest_confirmed(const char *dir);
