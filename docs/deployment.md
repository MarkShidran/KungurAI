# Развёртывание автономного облака KungurAI

Руководство по запуску **KungurAI Cloud** (backend + worker + Notes Vault Web UI) на любом VPS, домашнем сервере или NAS с Docker.

## 1. Клонирование и запуск Docker Compose

```sh
git clone <URL_ТВОЕГО_ФОРКА> kungurai
cd kungurai/cloud
cp .env.example .env   # опционально; ключи можно ввести позже в веб-интерфейсе
chmod 600 .env
mkdir -p data/exports exports downloads
# На Linux (UID/GID пользователя kungur в контейнере — 10001; на Docker Desktop macOS пропусти):
sudo chown -R 10001:10001 data data/exports exports
docker compose up -d --build
```

По умолчанию Compose поднимает два непривилегированных контейнера (`api` и `worker`) из одного образа:
- `api` слушает `127.0.0.1:8080` (порт меняется через `BIND_ADDRESS` в `.env`, например `0.0.0.0:8080` для локальной сети).
- `./data` хранит базу SQLite (`WAL`), исходное аудио и настройки.
- `./exports` хранит экспортированные Markdown-файлы с YAML frontmatter (совместимо с Obsidian).
- `./downloads` (опционально) — положи сюда `KungurAI-Sync.apk`, чтобы скачивать Android-приложение прямо из раздела **«Старт и гид»** / **«Устройства»** в Web UI (также поддерживается путь `KUNGUR_APK_PATH`).
- Внешние Postgres и Redis не требуются.

Проверка состояния:

```sh
docker compose ps
curl -s http://127.0.0.1:8080/health
```

Ожидаемый ответ: `{"ok": true, "service": "kungur-cloud", "version": "0.1.0"}`.

## 2. Настройка HTTPS (reverse proxy)

Для работы M5Stack Capsule и Android вне домашней сети нужен валидный HTTPS-сертификат.

### Вариант A: Caddy (самый простой)

```caddyfile
notes.example.org {
    request_body {
        max_size 34MB
    }
    reverse_proxy 127.0.0.1:8080
}
```

### Вариант B: Nginx

```nginx
server {
    listen 443 ssl http2;
    server_name notes.example.org;

    # ssl_certificate / ssl_certificate_key — путь к твоим сертификатам
    client_max_body_size 34m;

    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_read_timeout 180s;
        proxy_send_timeout 180s;
    }
}
```

- В обоих вариантах задай в `cloud/.env` переменную `FORWARDED_ALLOW_IPS` равной подсети Docker-моста или точному IP reverse proxy (например, `FORWARDED_ALLOW_IPS=172.16.0.0/12`), чтобы FastAPI доверял `X-Forwarded-Proto: https` и выставлял флаг `Secure` на cookie сессии `kungur_session`.

## 3. Первичная настройка в браузере

1. Открой `https://notes.example.org` (или `http://127.0.0.1:8080`).
2. Создай аккаунт владельца (пароль минимум 8 символов).
3. Перейди в **«Настройки»**:
   - **Сервер:** укажи публичный `public_url` (без `/` в конце) и часовой пояс.
   - **Транскрибация (ASR):** выбери пресет и введи API Key:
     - **OpenAI Whisper** (`openai_compatible`, `https://api.openai.com/v1`, `whisper-1`);
     - **Groq Whisper** (`openai_compatible`, `https://api.groq.com/openai/v1`, `whisper-large-v3-turbo`);
     - **OpenRouter · ElevenLabs Scribe v2** (`openrouter`, `https://openrouter.ai/api/v1`, `elevenlabs/scribe-v2`);
     - **Local Faster-Whisper** (требует сборки образа с `LOCAL_ASR=true` в `.env`);
     - любой другой OpenAI-совместимый `/audio/transcriptions`.
     Нажми **«Проверить ASR»**.
   - **LLM-обработка:** выбери `OpenAI`, `OpenRouter`, `Anthropic Claude`, локальную `Ollama`, свой OpenAI-совместимый endpoint или **«Отключено»** (будут сохраняться только расшифровки). Нажми **«Проверить LLM»**.
   - **Telegram (опционально):** создай бота через `@BotFather`, вставь Bot Token и свой Chat ID, нажми **«Отправить тест в Telegram»**.
   - **Экспорт в Markdown:** при включённом экспорте все готовые заметки автоматически записываются в `./exports` (плюс в интерфейсе доступна выгрузка архива `.zip`).

## 4. Подключение M5Stack Capsule v1.1

1. В веб-интерфейсе перейди в **«Устройства» → «Добавить устройство»**.
2. Введи имя (например, `Capsule`) и выпусти токен `arc_pat_...` (показывается **один раз**).
3. В том же окне можно указать SSID и пароль твоей сети **Wi-Fi 2.4 ГГц** (локально в браузере, на сервер не отправляются) и нажать **«Скачать config.json»**.
4. Переведи Capsule в режим USB-MSC (**`4×` клик `WAKE`** в IDLE или команда `M` по USB Serial), скопируй `config.json` в `/config/config.json` на томе `KUNGUR_AI`.
5. Безопасно извлеки том в ОС и удерживай **`WAKE` ≥ 2 с** (или нажми `RST`) для выхода и перезагрузки.
6. Проверь отправку: зажми `WAKE`, скажи пару слов (≥1 с), отпусти. Через несколько секунд заметка появится в хранилище.

## 5. Резервное копирование и обновление

Бэкап (останови сервисы перед копированием SQLite WAL, либо используй `sqlite3 .backup`):

```sh
cd cloud
docker compose down
tar -czf kungurai-backup-$(date +%F).tar.gz ./data ./exports .env
docker compose up -d
```

Обновление после `git pull`:

```sh
cd cloud
docker compose build
docker compose up -d
```

Схема SQLite обновляется автоматически при старте `api`.

## 6. Замечания по безопасности

- В API секреты провайдеров всегда маскируются и не возвращаются в браузер, но в файле SQLite (`./data`) они хранятся без дополнительного шифрования — ограничивай права доступа к каталогу `./data` и бэкапам.
- По умолчанию `api` привязан к `127.0.0.1:8080`, чтобы не открывать HTTP без TLS наружу.
- Если в локальной сети используешь `http://` с Android-приложением **KungurAI Sync**, это разрешено для приватных адресов (`192.168.x.x`, `10.x.x.x`, `172.16–31.x.x`, `.local`). Для публичного домена всегда используй HTTPS.
