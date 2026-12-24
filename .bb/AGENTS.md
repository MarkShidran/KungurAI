# Инструкции проекта KungurAI

## Назначение
Монорепозиторий **KungurAI**:
- `firmware/` — headless кнопочный голосовой диктофон на **M5Stack Capsule v1.1** (Stamp-S3A, ESP32-S3FN8, ESP-IDF 5.4, 8 МБ Flash, **0 МБ PSRAM**, 512 КБ SRAM).
- `cloud/` — автономный self-hosted backend (`FastAPI + SQLite WAL + Worker + FFmpeg`, Docker Compose) с полной совместимостью по протоколу Arc Pocket (`POST /ingest`, `POST /v1/notes`, OAuth device flow, `arc_pat_*`).
- `cloud/web/` — лёгкий веб-интерфейс хранилища заметок (`Vite + React + TypeScript + Tailwind CSS`). Фронтенд и визуальное оформление ведёт **Antigravity Gemini Neon**.
- `android_sync/` — автономный Android BLE-синхронизатор (`Java`, minSdk 33, SDK 35, package `com.kungurai.sync`).
- `docs/` — единые контракты проекта: `docs/protocol.md`, `docs/hardware-capsule-v1.1.md`, `docs/deployment.md`.

## Аппаратные инварианты M5Stack Capsule v1.1
- **Первым действием `app_main()`** поднять `GPIO46` (`HOLD`) в `HIGH` для удержания питания от батареи. Для выключения от батареи (35 мкА) сбросить `GPIO46` в `LOW` после настройки таймера пробуждения BM8563 (и сбросить флаги TF/AF при старте).
- **Вторым действием `app_main()`** перевести `GPIO2` (пассивный buzzer) в `LOW` и держать `LOW` в простое. Звуковые сигналы допустимы только до начала и после окончания записи, никогда во время захвата аудио.
- **RGB LED WS2812:** поднять `GPIO38` в `HIGH` (load switch) до отправки данных на `GPIO21`.
- **0 МБ PSRAM (512 КБ SRAM):** запрещено использовать `MALLOC_CAP_SPIRAM`. Режимы (Запись / Wi-Fi / BLE / USB-MSC) строго сериализованы; после Wi-Fi-синхронизации обязателен `esp_wifi_deinit()`.
- **PDM-микрофон SPM1423:** `CLK=GPIO40`, `DATA=GPIO41`, `I2S_PDM_SLOT_RIGHT`, 16 кГц, 16-bit mono.
- **Кнопки:** `WAKE=GPIO42` (единственная внешняя программируемая кнопка; `Hold=PTT`, `1×=Hands-Free`, `2×=BLE`, `3×=Wi-Fi`, `4×=USB-MSC`, `MSC+Hold 2s=exit`), `RST=EN` (вторая внешняя кнопка: перезагрузка на USB / выключение на батарее), `G0=GPIO0` (внутри корпуса на Stamp-S3A, опциональный алиас). `GPIO42` не будит ESP32-S3 из deep sleep — на батарее используется выключение через `HOLD=0` с аппаратным пробуждением от `WAKE` или `BM8563 INT`.
- **microSD (SPI):** `CS=11`, `MOSI=12`, `CLK=14`, `MISO=39`.
- **I2C внутренний:** `SCL=10`, `SDA=8` (`BM8563=0x51`, `BMI270=0x69`).
- **Батарея:** `GPIO6` (`ADC1_CH5`, `ADC_ATTEN_DB_12`, делитель 1/2).
- **Перезагрузка после USB-MSC:** только через безопасный возврат USB Serial/JTAG PHY (`capsule_reboot()`).

## Границы данных и безопасность
- Запрещено добавлять в Git: `.env`, рабочие `config.json`, API-ключи, токены `arc_pat_*`, дампы флеш-памяти, аудиозаписи, базы SQLite, Android keystore, личные домены или адреса частной инфраструктуры.
- Внешние справочные репозитории используются только для чтения.

## Рабочие команды проверки
- **Cloud backend:** `cd cloud && .venv/bin/pytest -v` (создавать venv через `/opt/homebrew/bin/python3.12`, не системный Python 3.8).
- **Cloud web:** `cd cloud/web && npx tsc --noEmit && npm run build`.
- **Firmware:**
  ```sh
  export PATH="$HOME/.espressif/python_env/idf5.4_py3.8_env/bin:$PATH"
  . "$HOME/esp/esp-idf/export.sh"
  cd firmware && idf.py build && idf.py size
  python3 firmware/tests/run_host_tests.py
  ```
- **Android:**
  ```sh
  cd android_sync
  # Укажи путь к установленному JDK 17 (например, Homebrew OpenJDK на macOS или /usr/lib/jvm/java-17-openjdk на Linux)
  JAVA_HOME=/path/to/jdk-17 ./gradlew testDebugUnitTest assembleDebug lintDebug
  ```

## Откат рискованных операций
- Перед **первой** прошивкой M5Stack Capsule v1.1 снять полный 8 МБ дамп заводской флеш-памяти вне репозитория:
  ```sh
  esptool.py --chip esp32s3 -p /dev/cu.usbmodemXXXX flash_id
  esptool.py --chip esp32s3 -p /dev/cu.usbmodemXXXX -b 921600 read_flash 0x0 0x800000 capsule_factory_8MB.bin
  ```
- Восстановление: `esptool.py --chip esp32s3 -p /dev/cu.usbmodemXXXX -b 921600 write_flash 0x0 capsule_factory_8MB.bin`.
- Разметка 8 МБ Flash сразу использует dual-OTA (`ota_0` / `ota_1` по 3 МБ) для безопасного обновления и отката.
- При работе в режиме USB-MSC сначала безопасно извлечь том в ОС, затем выходить из MSC.
