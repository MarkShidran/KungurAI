# Единый протокол и контракты KungurAI (`v0.1.0`)

Все подсистемы (`cloud/`, `cloud/web/`, `firmware/`, `android_sync/`) обязаны строго соблюдать этот контракт.

---

## 1. Device → Cloud HTTP API

Базовый URL задаётся пользователем в `config.json` (`server_url`) без завершающего `/`, например `https://notes.example.org` или `http://192.168.1.10:8080`.

### 1.1 Служебные эндпоинты
- **`GET /health`** → `200 OK`:
  ```json
  {"ok": true, "service": "kungur-cloud", "version": "0.1.0"}
  ```
- **`GET /v1/capabilities`** → `200 OK`:
  ```json
  {
    "service": "kungur-cloud",
    "version": "0.1.0",
    "formats": ["audio/wav", "audio/ogg"],
    "max_upload_bytes": 33554432,
    "modes": ["note", "text", "meeting"]
  }
  ```

### 1.2 Авторизация устройств (PAT и OAuth Device Flow)
Токен передаётся в заголовке `Authorization: Bearer <token>`. Персональные токены устройств имеют формат `arc_pat_<random>` (в БД хранятся только SHA-256 хэши).

Допустимые scopes: `ingest:note`, `ingest:text`, `ingest:meeting`, `status:read`.

- **`GET /oauth/me`** (`Authorization: Bearer <token>`) → `200 OK`:
  ```json
  {"id": "<device_id>", "name": "<device_name>", "scope": "ingest:note ingest:text ingest:meeting status:read", "expires": 1800000000}
  ```
- **`POST /oauth/device/code`** (JSON или `application/x-www-form-urlencoded`):
  - Тело: `{"client_id": "kungur-capsule", "device_name": "...", "scope": "..."}`
  - Ответ `200 OK`: `{"device_code", "user_code", "verification_uri", "verification_uri_complete", "expires_in": 600, "interval": 5}`
- **`POST /oauth/token`** (`urn:ietf:params:oauth:grant-type:device_code` или `refresh_token`) → `200 OK`:
  `{"access_token", "refresh_token", "token_type": "Bearer", "expires_in": 3600, "refresh_expires_in": 7776000, "scope", "device_id"}`
- **`POST /oauth/revoke`** (`{"token": "...", "client_id": "..."}`) → `200 OK`: `{}`

### 1.3 `POST /ingest` (основной эндпоинт загрузки с устройства и Android)
- Тело: **сырые бинарные байты аудио** (или UTF-8 текст / JSON `{"text": "..."}` при `X-Input-Type: text`).
- Заголовки:
  - `Authorization: Bearer <token>` (обязателен; `401` при неверном/отозванном токене, `403` при нехватке scope).
  - `X-Input-Type: note | text | meeting` (по умолчанию допускается требовать явный заголовок; `400` при неизвестном значении).
  - `Content-Type`: `audio/wav`, `audio/x-wav`, `audio/wave`, `audio/ogg`, `audio/opus`, `audio/mpeg`, `audio/mp3`, `audio/mp4`, `audio/m4a`, `audio/x-m4a`, `audio/aac`, `audio/webm`, `audio/flac`, `audio/x-flac`, `application/json`, `text/plain`.
  - `X-Filename` (опционально): например `20261224_173000_NOTE.wav` (приоритет расширения над MIME; время `YYYYMMDD_HHMMSS` интерпретируется как **UTC** для извлечения `recorded_at`).
  - Для `meeting` (обратная совместимость с Arc Pocket): `X-Meeting-Id`, `X-Segment-Index` (0-based int), `X-Segment-Total` (опц.), `X-Segment-Last` (`1`/`true`/`yes`), `X-Speakers` (1–32), `X-Meeting-Title`.
- Query-параметры: `?title=`, `?speakers=`, `?wait=1`.
- Лимиты: макс. тело **32 МиБ** (`33554432` байт; при превышении `413`). Пустое тело → `400`.
- **Долговечность и дедупликация:**
  - Аудио сохраняется на диск и строка в SQLite WAL коммитится **ДО** возврата `202 Accepted`.
  - Для `note` выполняется дедупликация по `(device_id, sha256)`: повторная отправка того же файла возвращает существующую запись без повторного ASR.
  - Для `meeting` сегменты хранятся в SQLite таблице `segments` с `UNIQUE(device_id, meeting_id, segment_index)`. Повтор с тем же SHA-256 идемпотентен, с другим — `409 Conflict`.
- **Ответы:**
  - `note` (по умолчанию асинхронно) → `202 Accepted`:
    ```json
    {"ok": true, "mode": "note", "id": "<32-hex>", "status": "queued", "status_url": "/v1/notes/<id>"}
    ```
  - `note` с `?wait=1` (ожидание до 60 с): `200 OK` с `transcript`, `summary`, `title`, если обработка успела завершиться, иначе `202`.
  - `text` → `202 Accepted` (или `200` с `?wait=1`): аналогичная структура, `mode: "text"`.
  - `meeting` → `202 Accepted`:
    ```json
    {"ok": true, "mode": "meeting", "meeting_id": "<id>", "segment_index": 0, "buffered": 1, "expected": 3, "status_url": "/status/<id>"}
    ```
- Формат ошибок: `{"ok": false, "error": "<код или описание>"}`. Коды: `400`, `401`, `403`, `404`, `409`, `413`, `415`, `422`, `429`, `500`, `503`.

### 1.4 Асинхронный API `/v1/notes` и `/status/{id}`
- **`POST /v1/notes`**:
  - Заголовки: `Authorization: Bearer <token>`, `Idempotency-Key` (16–128 символов `[A-Za-z0-9][A-Za-z0-9._:-]{15,127}`), опц. `X-Content-SHA256` (64 hex), `X-Note-Intent: capture | command` (по умолчанию `command`), `X-Filename`, `Content-Type: audio/wav | audio/ogg`.
  - Конфликт `Idempotency-Key` с другим SHA-256 → `409 Conflict`. Несовпадение `X-Content-SHA256` → `422`.
  - Ответ `202 Accepted`:
    ```json
    {
      "ok": true,
      "id": "<32-hex>",
      "state": "accepted",
      "accepted": true,
      "audio_durable": true,
      "intent": "command",
      "audio_url": "/v1/notes/<id>/audio",
      "transcript_url": "/v1/notes/<id>/transcript",
      "status_url": "/v1/notes/<id>",
      "content_sha256": "<64-hex>",
      "size_bytes": 12345
    }
    ```
- **`GET /v1/notes/{id}`** → `200 OK` (требует `status:read` и принадлежности устройству). Возвращает состояние (`accepted`/`processing`/`completed`/`failed`), `transcript`, `summary`, `title`, `tags`, `action_items`, `audio_url`, `transcript_url`.
- **`GET /v1/notes/{id}/audio`** → бинарный поток с поддержкой `Accept-Ranges: bytes` / `206 Partial Content`.
- **`GET /v1/notes/{id}/transcript`** → `text/plain; charset=utf-8` (или `404` если ещё не готово).
- **`POST /v1/notes/{id}/retry-transcription`** → `202 Accepted` (требует scope `ingest:note`).
- **`GET /status/{id}`** → `200 OK`: `{"ok": true, "meeting_id": "<id>", "status": "collecting|queued|running|done|error", "buffered": 1, "expected": 3, "detail": ""}`.

---

## 2. Web UI ↔ Cloud Backend API (`/api/ui/*`)

Все запросы работают с `credentials: "same-origin"` и cookie-сессией `kungur_session` (`HttpOnly; SameSite=Lax; Path=/`, `Secure` при HTTPS).
Для **всех** мутирующих запросов (`POST`, `PUT`, `PATCH`, `DELETE`) на `/api/ui/*` обязателен CSRF-заголовок:
```http
X-Requested-With: KungurUI
```

### 2.1 Аутентификация владельца
- `GET /api/ui/auth/status` → `200`: `{"initialized": bool, "authenticated": bool, "username": string | null}`
- `POST /api/ui/auth/setup` `{"username": string, "password": string}` → `200`: `{"ok": true, "username": string}` (`409` если уже инициализировано; пароль от 8 символов).
- `POST /api/ui/auth/login` `{"username": string, "password": string}` → `200`: `{"ok": true, "username": string}` (`401` при неверных данных).
- `POST /api/ui/auth/logout` → `200`: `{"ok": true}`.

Все остальные `/api/ui/*` требуют валидной сессии (`401` без неё).

### 2.2 Заметки
Схемы:
```json
// NoteSummary
{
  "id": "<32-hex>",
  "title": "Идея по проекту",
  "summary": "Краткая выжимка...",
  "preview": "Краткая выжимка...",
  "tags": ["идея", "проект"],
  "status": "queued | transcribing | summarizing | ready | failed",
  "input_type": "note | text | meeting",
  "duration_sec": 18.4,
  "created_at": "2026-12-24T14:30:00Z",
  "recorded_at": "2026-12-24T14:29:40Z",
  "device_name": "Capsule",
  "has_audio": true,
  "error_message": null
}
```
```json
// NoteDetail (расширяет NoteSummary)
{
  "...NoteSummary": "...",
  "transcript": "Полный текст...",
  "action_items": [{"text": "Проверить расчёт", "done": false}],
  "audio_url": "/api/ui/notes/<id>/audio",
  "markdown_url": "/api/ui/notes/<id>/markdown",
  "asr_provider": "openai_compatible",
  "asr_model": "whisper-1",
  "llm_provider": "openrouter",
  "llm_model": "gpt-4o-mini",
  "telegram_sent": false,
  "markdown_exported": true
}
```

Эндпоинты:
- `GET /api/ui/notes?q=&tag=&status=&limit=50&offset=0` → `200`: `{"total": int, "tags": string[], "items": NoteSummary[]}`
- `GET /api/ui/notes/{id}` → `200`: `NoteDetail`
- `POST /api/ui/notes/upload` (`multipart/form-data`: файл `file` ИЛИ текстовое поле `text`, опц. `title`) → `202`: `NoteDetail`
- `PATCH /api/ui/notes/{id}` (`{"title"?, "summary"?, "tags"?, "action_items"?, "transcript"?}`) → `200`: `NoteDetail`
- `DELETE /api/ui/notes/{id}` → `200`: `{"ok": true}`
- `POST /api/ui/notes/{id}/reprocess` (`{"stage": "all" | "llm"}`) → `202`: `{"ok": true, "status": "queued"}`
- `GET /api/ui/notes/{id}/audio` → поток аудио с `Accept-Ranges: bytes` / `206 Partial Content`
- `GET /api/ui/notes/{id}/markdown` → файл `.md` (`Content-Disposition: attachment`)
- `GET /api/ui/export.zip` → ZIP-архив всех заметок в формате Markdown с YAML frontmatter

### 2.3 Устройства
- `GET /api/ui/devices` → `200`:
  `{"items": [{"id", "name", "scopes": string[], "created_at", "last_used_at": string|null, "expires_at": string|null, "revoked": bool}]}`
- `POST /api/ui/devices` `{"name": string, "scopes"?: string[], "expires_days"?: int}` → `201`:
  ```json
  {
    "device": { "id": "...", "name": "...", "scopes": [...], "created_at": "...", "last_used_at": null, "expires_at": "...", "revoked": false },
    "token": "arc_pat_...",
    "config_snippet": {
      "wifi": [{"ssid": "YOUR_2_4_GHZ_WIFI", "password": "YOUR_PASSWORD"}],
      "server_url": "http://localhost:8080",
      "api_key": "arc_pat_...",
      "tz_offset_min": 180,
      "max_note_minutes": 15,
      "sound": true,
      "led_brightness": 40,
      "sync_after_record": true,
      "sync_hours": [],
      "ble_enabled": true
    }
  }
  ```
- `PATCH /api/ui/devices/{id}` `{"name": string}` → `200`: `{"ok": true}`
- `DELETE /api/ui/devices/{id}` → `200`: `{"ok": true}` (отзывает токен)

### 2.4 Настройки провайдеров и доставки
- `GET /api/ui/settings` → `200` (секреты маскируются, полные ключи никогда не возвращаются):
  ```json
  {
    "public_url": "http://localhost:8080",
    "timezone": "UTC",
    "asr": {
      "provider": "openai_compatible",
      "base_url": "https://api.openai.com/v1",
      "model": "whisper-1",
      "language": "ru",
      "has_api_key": false,
      "api_key_preview": ""
    },
    "llm": {
      "provider": "disabled",
      "base_url": "https://api.openai.com/v1",
      "model": "gpt-4o-mini",
      "system_prompt": "...",
      "has_api_key": false,
      "api_key_preview": ""
    },
    "telegram": {
      "enabled": false,
      "chat_id": "",
      "include_transcript": true,
      "has_bot_token": false,
      "bot_token_preview": ""
    },
    "markdown_export": {
      "enabled": true,
      "export_dir": "/data/exports"
    }
  }
  ```
  Значения `asr.provider`: `"openai_compatible" | "openrouter" | "faster_whisper"`.
  Значения `llm.provider`: `"disabled" | "openai_compatible" | "anthropic"`.
- `PUT /api/ui/settings` → принимает ту же структуру; для замены секрета передаётся `asr.api_key`, `llm.api_key` или `telegram.bot_token`; для очистки — `clear_api_key: true` / `clear_bot_token: true`. Возвращает `200` обновлённые маскированные настройки.
- `POST /api/ui/settings/test-asr` → `200`: `{"ok": bool, "detail": string}`
- `POST /api/ui/settings/test-llm` → `200`: `{"ok": bool, "detail": string, "reply": string | null}`
- `POST /api/ui/settings/test-telegram` → `200`: `{"ok": bool, "detail": string}`

### 2.5 Загрузки (Android APK)
Оба эндпоинта требуют валидной cookie-сессии `kungur_session` (`401` без неё).

- `GET /api/ui/downloads` → `200`:
  ```json
  {
    "android_apk": {
      "available": true,
      "filename": "KungurAI-Sync.apk",
      "version": "0.5.5",
      "size_bytes": 180224,
      "sha256": "<64-hex>",
      "download_url": "/api/ui/downloads/android.apk"
    }
  }
  ```
  Если APK не найден: `available: false`, `version: null`, `size_bytes: null`, `sha256: null`, `download_url: "/api/ui/downloads/android.apk"`.
- `GET /api/ui/downloads/android.apk` → `200`: бинарный поток `application/vnd.android.package-archive` с `Content-Disposition: attachment; filename="KungurAI-Sync.apk"` и `Cache-Control: no-store` (`404`, если APK недоступен).

---

## 3. Конфигурация устройства (`/sdcard/config/config.json`)

```json
{
  "wifi": [
    {"ssid": "YOUR_2_4_GHZ_WIFI", "password": "YOUR_PASSWORD"}
  ],
  "server_url": "",
  "api_key": "",
  "tz_offset_min": 180,
  "max_note_minutes": 15,
  "sound": true,
  "led_brightness": 40,
  "sync_after_record": true,
  "sync_hours": [],
  "ble_enabled": true
}
```
- `wifi`: до 5 сетей **2.4 ГГц** (ESP32-S3 не поддерживает 5 ГГц).
- `api_key`: токен `arc_pat_...` **без** префикса `Bearer `.
- `max_note_minutes`: лимит длительности hands-free заметки (по умолчанию 15 мин ≈ 28.8 МБ PCM WAV, строго ниже серверного лимита 32 МиБ).
- `led_brightness`: `0..100` (%).
- `sync_hours`: до 8 локальных часов `0..23`; `[]` отключает расписание.

---

## 4. BLE GATT протокол (совместим с Arc Pocket)
- Service UUID: `a7c10001-5e1f-4b8e-9d2a-3c6f8e0b1d42`
- Control Characteristic UUID: `a7c10002-5e1f-4b8e-9d2a-3c6f8e0b1d42` (write + notify, текстовые команды и JSON-строки ответов)
- Data Characteristic UUID: `a7c10003-5e1f-4b8e-9d2a-3c6f8e0b1d42` (notify, первые 4 байта LE32 = смещение байтов в файле)
- Команды:
  - `HELLO` → JSON с версией, числом ожидающих файлов, возможностями (`receipts`, `clock`), а также `server_url` и `api_key` (по защищённому зашифрованному соединению).
  - `LIST` → серия JSON `item` (`n,id,t,mid,si,st,sp,d,ts,f,sz`), завершается `list_end`.
  - `GET <filename> [offset]` → поток байтов через Data Characteristic, завершается `eof` (`size`, `crc32`).
  - `ACK <filename>` → подтверждает локальный приём телефоном (`delivery=1`).
  - `CLOUD <filename> <http_status>` → подтверждает приём сервером (`delivery=2` при `2xx`).
  - `TIME <utc_epoch>` → обновляет BM8563 RTC устройства.
  - `BYE` → корректное завершение BLE-сеанса.
- **Таймаут окна и коды ошибок:** окно 90 с продлевается при каждой валидной команде и передаче пакета данных (idle-таймаут). Коды `{"ev":"error","msg":"..."}`: `nofile_or_offset` (запись недоступна или неверное смещение), `transfer` (передача прервана), `list` (ошибка чтения списка), `receipt` (ошибка сохранения квитанции), `io` (ошибка ввода-вывода), `command` (недопустимая команда).
- **Авто-BLE после записи (`v0.1.0`):** если после сохранения заметки Wi-Fi не настроен или не нашёлся, Capsule сам запускает BLE-окно поиска на остаток **2 минут** от сохранения заметки (тихо, голубой LED), если в NVS уже есть хотя бы один сопряжённый телефон. В этом режиме принимаются **только** ранее сопряжённые телефоны (`sm_bonding=0`, проверка `desc.sec_state.bonded`, `REPEAT_PAIRING` игнорируется); нажатие `WAKE` прерывает поиск и сразу начинает новую запись. Если телефон не подключился за 2 минуты (или уже забрал запись по `ACK`), повторная синхронизация откладывается до следующей записи (без RTC-будильника).
- **Модель угроз (`v0.1.0`):** ручное сопряжение (`2× WAKE`) использует LE Secure Connections Just Works (`NO_IO`) с постоянным bonding в NVS (до 3 устройств, ротация round-robin, автоматическое пересопряжение при `REPEAT_PAIRING`). Поскольку экрана/PIN нет, в открытом ручном BLE-окне любое устройство поблизости может получить `server_url` и `api_key` из `HELLO`, скачать ожидающие записи и записать квитанции (`ACK`/`CLOUD`/`TIME`). Открывайте ручное окно только для привязки/синхронизации; при потере устройства отзовите токен в Web UI.
