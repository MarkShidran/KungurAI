# KungurAI

Автономный open-source монорепозиторий для карманного кнопочного диктофона без экрана на базе **M5Stack Capsule v1.1** (ESP32-S3FN8, 0 МБ PSRAM): прошивка устройства, self-hosted облако с лёгким веб-хранилищем заметок, Android BLE-синхронизатор и единый протокол.

Форкни репозиторий, подними `cloud/` на своём сервере через Docker Compose, подключи свой провайдер транскрибации (ASR) и LLM (по желанию) — и всё готово к работе.

## Структура репозитория

| Каталог | Назначение |
|---|---|
| [firmware/](firmware/) | Прошивка **ESP-IDF v5.4** для M5Stack Capsule v1.1: короткие голосовые заметки (удержание `WAKE`), средние записи (клик `WAKE`), потоковая запись WAV на microSD без PSRAM, Wi-Fi HTTPS/HTTP синк, USB-MSC и BLE |
| [cloud/](cloud/) | Автономный backend (**FastAPI + SQLite WAL + Worker + FFmpeg**, Docker Compose): приём аудио (`/ingest`, `/v1/notes`), авторизация устройств (`arc_pat_*` / OAuth Device Flow), адаптеры ASR и LLM, уведомления в Telegram и экспорт в Markdown/ZIP |
| [cloud/web/](cloud/web/) | Лёгкий веб-интерфейс **Notes Vault** (`Vite + React + TypeScript + Tailwind CSS`): хранилище заметок с поиском, тегами, аудиоплеером, задачами, выпуском токенов и `config.json` для устройства, настройкой ASR/LLM/Telegram |
| [android_sync/](android_sync/) | Автономный **Android APK-синхронизатор** (`com.kungurai.sync`, Java, minSdk 33): принимает заметки с Capsule по BLE, надёжно ставит их в очередь, синхронизирует часы устройства и отправляет на твой сервер |
| [docs/](docs/) | [protocol.md](docs/protocol.md) — единый HTTP/UI/BLE контракт · [hardware-capsule-v1.1.md](docs/hardware-capsule-v1.1.md) — распиновка, питание и управление · [deployment.md](docs/deployment.md) — руководство по развёртыванию |

## Быстрый старт

### 1. Автономное облако и Web UI (Docker Compose)

```sh
cd cloud
cp .env.example .env   # опционально: провайдеры можно настроить и прямо в UI
chmod 600 .env
mkdir -p data/exports exports downloads
# На Linux (UID/GID пользователя kungur в контейнере — 10001):
sudo chown -R 10001:10001 data data/exports exports
docker compose up -d --build
```

Открой `http://127.0.0.1:8080`, создай учётную запись владельца, подключи ASR/LLM (и при желании Telegram-бота), затем в разделе **«Устройства»** выпусти токен `arc_pat_...` и скачай готовый `config.json`.

Подробное руководство с HTTPS (Caddy / Nginx), бэкапами и обновлениями: [docs/deployment.md](docs/deployment.md) и [cloud/README.md](cloud/README.md).

### 2. Прошивка M5Stack Capsule v1.1 (ESP-IDF v5.4)

```sh
cd firmware
idf.py set-target esp32s3
idf.py build
idf.py size
```

Перед **первой** перепрошивкой обязательно сними 8 МБ бэкап заводской флеш-памяти (вне Git):

```sh
esptool.py --chip esp32s3 -p /dev/cu.usbmodemXXXX flash_id
esptool.py --chip esp32s3 -p /dev/cu.usbmodemXXXX -b 921600 read_flash 0x0 0x800000 capsule_factory_8MB.bin
idf.py -p /dev/cu.usbmodemXXXX flash monitor
```

Разметка сразу поддерживает dual-OTA (`ota_0` и `ota_1` по 3 МиБ). Для сборки без BLE:

```sh
rm -f sdkconfig && idf.py -DSDKCONFIG_DEFAULTS="sdkconfig.defaults;sdkconfig.no_ble" set-target esp32s3 && idf.py build
```

> **Модель угроз BLE (`v0.1.0`):** двойной клик `WAKE` открывает 90-секундное ручное окно сопряжения LE Secure Connections Just Works (без экрана/PIN, с постоянным bonding в NVS до 3 устройств) — открытое ручное окно означает доверие любому устройству рядом (оно может получить `server_url` / `api_key` из `HELLO` и записи). После записи, если Wi-Fi не настроен или недоступен, Capsule автоматически ищет **только уже сопряжённый** телефон первые **2 минуты** (нажатие `WAKE` сразу уступает место новой записи; если телефон не найден, отправка откладывается до следующей записи). При потере Capsule отзовите токен в разделе «Устройства».

#### Краткая шпаргалка по кнопкам и индикации

На закрытом корпусе M5Stack Capsule v1.1 снаружи доступны **`WAKE` (`GPIO42`)** и аппаратная **`RST` (`EN`)**; кнопка `G0` находится внутри на Stamp-S3A (поддерживается как опциональный алиас).

| Действие | Результат |
|---|---|
| Зажать `WAKE` (из выключенного или IDLE, ≥400 мс) | **Быстрая заметка (PTT)** — пишет, пока держишь; отпускание сохраняет и запускает синк |
| `1×` клик `WAKE` (в IDLE) | **Средняя заметка (Hands-Free)** до `max_note_minutes` (по умолчанию 15 мин); повторный клик останавливает |
| `2×` клик `WAKE` *(или `2× G0`)* | **BLE-окно** (90 с idle-таймаут) для **KungurAI Sync** (если BLE включён) |
| `3×` клик `WAKE` *(или `1× G0`)* | Немедленный **Wi-Fi синк** |
| `4×` клик `WAKE` *(или `G0 ≥ 2 с` / USB `M`)* | **USB-MSC** (microSD как том `KUNGUR_AI` для правки `config/config.json`); выход — извлечь диск в ОС и удержать `WAKE ≥ 2 с` (или нажать `RST`) |
| `RST` | Перезагрузка на USB / выключение на батарее |

Полная схема распиновки, LED-цветов, звуковых сигналов и питания: [docs/hardware-capsule-v1.1.md](docs/hardware-capsule-v1.1.md).

### 3. Android-синхронизатор (`KungurAI Sync`)

```sh
cd android_sync
cp local.properties.example local.properties   # укажи путь к Android SDK
./gradlew testDebugUnitTest assembleDebug lintDebug
```

Подробнее о настройке, политике HTTP/HTTPS и подписи release APK: [android_sync/README.md](android_sync/README.md).

## Проверки разработки

```sh
# Облачный backend
cd cloud && .venv/bin/pytest -v

# Веб-интерфейс
cd cloud/web && npx tsc --noEmit && npm run build

# Прошивка (host-тесты без устройства)
python3 firmware/tests/run_host_tests.py

# Android
cd android_sync && ./gradlew testDebugUnitTest assembleDebug lintDebug
```

## Лицензия

[MIT](LICENSE)
