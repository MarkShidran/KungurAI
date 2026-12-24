import { useState } from 'react';
import {
  ArrowRight,
  AudioLines,
  Check,
  ChevronDown,
  Cloud,
  Copy,
  Cpu,
  HardDrive,
  Lightbulb,
  Mic,
  Plus,
  RefreshCw,
  RotateCcw,
  Send,
  ShieldAlert,
  Sliders,
  Smartphone,
  Sparkles,
  Usb,
  Wifi,
} from 'lucide-react';
import type { ServerOverview } from '../../hooks/useServerOverview';
import { copyToClipboard } from '../../utils/format';
import { AndroidApkCard } from '../shared/AndroidApkCard';

export type SettingsAnchor = 'asr' | 'llm' | 'telegram';

interface SetupGuideViewProps {
  overview: ServerOverview;
  onOpenSettings: (anchor?: SettingsAnchor) => void;
  onOpenDevices: (openCreateModal?: boolean) => void;
  onOpenUpload: () => void;
  onToast: (message: string, tone?: 'info' | 'success' | 'error') => void;
}

const FLOW_STEPS = [
  {
    num: '1',
    title: 'Голос на Capsule',
    icon: Mic,
    desc: 'Удержал WAKE — быстрая заметка (PTT). 1× клик — запись до 15 мин.',
  },
  {
    num: '2',
    title: 'Доставка на сервер',
    icon: Wifi,
    desc: 'Сама по Wi-Fi 2.4 ГГц или через телефон-курьер по Bluetooth (BLE).',
  },
  {
    num: '3',
    title: 'Расшифровка и LLM',
    icon: Sparkles,
    desc: 'ASR переводит речь в текст, а LLM при желании добавляет саммари и задачи.',
  },
  {
    num: '4',
    title: 'Заметка готова',
    icon: Send,
    desc: 'Появляется здесь, сохраняется в Markdown и отправляется в Telegram.',
  },
] as const;

const BUTTON_GESTURES = [
  {
    button: 'WAKE',
    gesture: 'Удержать (≥ 400 мс)',
    result: 'Быстрая заметка (PTT). Отпускание сохраняет (≥ 1 с) и запускает Wi-Fi синк.',
  },
  {
    button: 'WAKE',
    gesture: '1× клик',
    result: 'Средняя заметка (Hands-Free до 15 мин). Повторный клик WAKE останавливает и отправляет.',
  },
  {
    button: 'WAKE',
    gesture: '2× клик',
    result: 'BLE-окно на 90 с (продлевается во время передачи, голубой LED) для Android KungurAI Sync.',
  },
  {
    button: 'WAKE',
    gesture: '3× клик',
    result: 'Ручной Wi-Fi синк очереди прямо сейчас (синий LED).',
  },
  {
    button: 'WAKE',
    gesture: '4× клик',
    result:
      'USB-MSC — диск KUNGUR_AI для /config/config.json (фиолетовый LED). Выход после безопасного извлечения диска: удержать WAKE ≥ 2 с или нажать RST.',
  },
  {
    button: 'RST',
    gesture: 'Нажатие',
    result:
      'Перезагрузка на USB или мгновенное выключение на батарее. microSD, записи и config.json не стираются.',
  },
] as const;

const LED_STATES = [
  {
    name: 'Зелёный',
    dotClass: 'bg-emerald-500 shadow-[0_0_10px_rgba(16,185,129,0.55)]',
    desc: 'Ожидание, все заметки уже отправлены на сервер.',
  },
  {
    name: 'Жёлтый',
    dotClass: 'bg-amber-400 shadow-[0_0_10px_rgba(251,191,36,0.55)]',
    desc: 'Есть неотправленные записи в очереди (или запись короче 1 с).',
  },
  {
    name: 'Красный',
    dotClass: 'bg-red-500 shadow-[0_0_10px_rgba(239,68,68,0.55)]',
    desc: 'Идёт запись голоса (ровный — Push-to-Talk, пульс — Hands-Free).',
  },
  {
    name: 'Синий',
    dotClass: 'bg-blue-500 shadow-[0_0_10px_rgba(59,130,246,0.55)]',
    desc: 'Wi-Fi синхронизация и отправка аудио на сервер.',
  },
  {
    name: 'Голубой (cyan)',
    dotClass: 'bg-cyan-400 shadow-[0_0_10px_rgba(34,211,238,0.6)]',
    desc: 'Открыто BLE-окно на 90 с (продлевается во время передачи) для Android KungurAI Sync.',
  },
  {
    name: 'Фиолетовый',
    dotClass: 'bg-purple-500 shadow-[0_0_10px_rgba(168,85,247,0.55)]',
    desc: 'Режим USB-флешки — microSD смонтирована как том KUNGUR_AI.',
  },
  {
    name: 'Мигающий красный',
    dotClass: 'animate-pulse bg-red-600 shadow-[0_0_12px_rgba(220,38,38,0.75)]',
    desc: 'Ошибка карты microSD, Wi-Fi или отправки на сервер (3 низких бипа).',
  },
] as const;

export function SetupGuideView({
  overview,
  onOpenSettings,
  onOpenDevices,
  onOpenUpload,
  onToast,
}: SetupGuideViewProps) {
  const [copiedCmd, setCopiedCmd] = useState(false);

  const progressPercent = Math.round(
    (overview.completedCoreSteps / Math.max(1, overview.totalCoreSteps)) * 100,
  );
  const allCoreReady = overview.asrConfigured && overview.hasDevice && overview.hasNotes;

  async function handleCopyFlashCmd() {
    const ok = await copyToClipboard('idf.py flash');
    if (ok) {
      setCopiedCmd(true);
      onToast('Команда idf.py flash скопирована', 'success');
      window.setTimeout(() => setCopiedCmd(false), 1800);
    }
  }

  return (
    <div className="mx-auto max-w-5xl space-y-6 px-4 pb-28 pt-5 sm:px-6 md:pb-12">
      {/* Page Title */}
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-[28px] font-semibold tracking-tight text-ink">Старт и гид</h1>
          <p className="mt-1 text-sm text-ink-secondary">
            Статус сервера, настройка Wi-Fi на Capsule, спаривание с Android и правила сброса.
          </p>
        </div>

        <button
          type="button"
          onClick={() => void overview.refresh()}
          disabled={overview.loading}
          className="inline-flex h-10 items-center gap-2 rounded-full bg-subtle px-4 text-xs font-semibold text-ink transition hover:bg-hover disabled:opacity-60"
        >
          <RefreshCw className={`h-3.5 w-3.5 text-accent ${overview.loading ? 'animate-spin' : ''}`} />
          <span>Обновить статус</span>
        </button>
      </div>

      {/* 1. Hero: Как работает KungurAI */}
      <section className="rounded-[28px] bg-accent-soft p-5 text-on-primary-container sm:p-7">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <span className="inline-flex items-center gap-1.5 rounded-full bg-surface px-3.5 py-1.5 text-xs font-semibold text-ink">
            {allCoreReady ? (
              <>
                <Check className="h-3.5 w-3.5 text-success" />
                <span>Система готова к работе</span>
              </>
            ) : (
              <>
                <AudioLines className="h-3.5 w-3.5 text-accent" />
                <span>
                  Готовность сервера: {overview.completedCoreSteps} из {overview.totalCoreSteps}
                </span>
              </>
            )}
          </span>
          <span className="inline-flex items-center gap-1.5 rounded-full bg-surface/75 px-3 py-1 text-[11px] font-medium text-ink">
            <Cloud className="h-3.5 w-3.5 text-accent" />
            <span>Self-hosted · Offline-first</span>
          </span>
        </div>

        <h2 className="mt-4 text-2xl font-semibold tracking-tight sm:text-[26px]">
          Как работает KungurAI
        </h2>

        <div className="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-4">
          {FLOW_STEPS.map(({ num, title, icon: Icon, desc }) => (
            <div key={num} className="flex flex-col rounded-[20px] bg-surface p-4 text-ink">
              <div className="flex items-center justify-between gap-2">
                <span className="flex h-7 w-7 items-center justify-center rounded-full bg-accent-soft text-xs font-bold text-on-primary-container">
                  {num}
                </span>
                <span className="flex h-8 w-8 items-center justify-center rounded-full bg-subtle text-accent">
                  <Icon className="h-4 w-4" />
                </span>
              </div>
              <h3 className="mt-3 text-sm font-semibold text-ink">{title}</h3>
              <p className="mt-1 text-xs leading-relaxed text-ink-secondary">{desc}</p>
            </div>
          ))}
        </div>
      </section>

      {/* 2. Живой чеклист готовности сервера */}
      <section className="rounded-[28px] bg-subtle p-5 sm:p-7">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="text-lg font-semibold tracking-tight text-ink">
              Готовность сервера
            </h2>
            <p className="mt-0.5 text-xs text-ink-secondary">
              Живой статус по текущим настройкам, устройствам и хранилищу заметок.
            </p>
          </div>
          <span className="rounded-full bg-accent-soft px-3.5 py-1.5 text-xs font-semibold text-on-primary-container">
            {overview.completedCoreSteps} из {overview.totalCoreSteps} выполнено
          </span>
        </div>

        <div className="mt-4 h-2 w-full overflow-hidden rounded-full bg-hover">
          <div
            className="h-full rounded-full bg-accent transition-all duration-300"
            style={{ width: `${progressPercent}%` }}
          />
        </div>

        <div className="mt-5 grid grid-cols-1 gap-3 md:grid-cols-2">
          {/* ASR */}
          <div className="flex flex-col justify-between gap-3 rounded-[22px] bg-surface p-4 sm:p-5">
            <div>
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="inline-flex items-center gap-2 text-sm font-semibold text-ink">
                  <Mic className="h-4 w-4 text-accent" />
                  <span>Транскрибация (ASR)</span>
                </span>
                <span
                  className={`inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-[11px] font-semibold ${
                    overview.asrConfigured
                      ? 'bg-success-soft text-success'
                      : 'bg-danger-soft text-danger'
                  }`}
                >
                  {overview.asrConfigured && <Check className="h-3 w-3" />}
                  {overview.asrConfigured ? 'Настроен' : 'Нужна настройка'}
                </span>
              </div>
              <p className="mt-2 text-xs leading-relaxed text-ink-secondary">
                {overview.asrConfigured && overview.settings
                  ? `Активен: ${overview.settings.asr.provider} · ${overview.settings.asr.model}.`
                  : 'Подключите OpenAI, Groq, OpenRouter или локальный Faster-Whisper.'}
              </p>
            </div>
            <div>
              <button
                type="button"
                onClick={() => onOpenSettings('asr')}
                className={`inline-flex items-center gap-1.5 rounded-full px-4 py-2 text-xs font-semibold transition ${
                  overview.asrConfigured
                    ? 'bg-subtle text-ink hover:bg-hover'
                    : 'bg-accent text-accent-ink hover:bg-accent-hover'
                }`}
              >
                <span>Настройки ASR</span>
                <ArrowRight className="h-3.5 w-3.5" />
              </button>
            </div>
          </div>

          {/* LLM & Telegram */}
          <div className="flex flex-col justify-between gap-3 rounded-[22px] bg-surface p-4 sm:p-5">
            <div>
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="inline-flex items-center gap-2 text-sm font-semibold text-ink">
                  <Sparkles className="h-4 w-4 text-accent" />
                  <span>LLM и Telegram</span>
                </span>
                <span
                  className={`inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-[11px] font-semibold ${
                    overview.llmConfigured || overview.telegramConfigured
                      ? 'bg-success-soft text-success'
                      : 'bg-subtle text-ink-secondary'
                  }`}
                >
                  {(overview.llmConfigured || overview.telegramConfigured) && (
                    <Check className="h-3 w-3" />
                  )}
                  {overview.llmConfigured || overview.telegramConfigured
                    ? 'Подключено'
                    : 'Опционально'}
                </span>
              </div>
              <p className="mt-2 text-xs leading-relaxed text-ink-secondary">
                LLM: {overview.llmConfigured && overview.settings ? overview.settings.llm.model : 'выключен'} ·
                Telegram: {overview.telegramConfigured ? 'включён' : 'выключен'}.
              </p>
            </div>
            <div>
              <button
                type="button"
                onClick={() => onOpenSettings('llm')}
                className="inline-flex items-center gap-1.5 rounded-full bg-subtle px-4 py-2 text-xs font-semibold text-ink transition hover:bg-accent-soft hover:text-on-primary-container"
              >
                <Sliders className="h-3.5 w-3.5" />
                <span>Настроить</span>
              </button>
            </div>
          </div>

          {/* Device token */}
          <div className="flex flex-col justify-between gap-3 rounded-[22px] bg-surface p-4 sm:p-5">
            <div>
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="inline-flex items-center gap-2 text-sm font-semibold text-ink">
                  <Cpu className="h-4 w-4 text-accent" />
                  <span>Устройство и токен</span>
                </span>
                <span
                  className={`inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-[11px] font-semibold ${
                    overview.hasDevice
                      ? 'bg-success-soft text-success'
                      : 'bg-amber-soft text-amber'
                  }`}
                >
                  {overview.hasDevice && <Check className="h-3 w-3" />}
                  {overview.hasDevice
                    ? `Активных: ${overview.activeDevicesCount}`
                    : 'Не добавлено'}
                </span>
              </div>
              <p className="mt-2 text-xs leading-relaxed text-ink-secondary">
                Один общий токен <code className="font-mono">arc_pat_…</code> и готовый{' '}
                <code className="font-mono">config.json</code> для Capsule и телефона.
              </p>
            </div>
            <div>
              <button
                type="button"
                onClick={() => onOpenDevices(true)}
                className={`inline-flex items-center gap-1.5 rounded-full px-4 py-2 text-xs font-semibold transition ${
                  overview.hasDevice
                    ? 'bg-subtle text-ink hover:bg-hover'
                    : 'bg-accent text-accent-ink hover:bg-accent-hover'
                }`}
              >
                <Plus className="h-3.5 w-3.5" />
                <span>Добавить устройство</span>
              </button>
            </div>
          </div>

          {/* First note */}
          <div className="flex flex-col justify-between gap-3 rounded-[22px] bg-surface p-4 sm:p-5">
            <div>
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="inline-flex items-center gap-2 text-sm font-semibold text-ink">
                  <AudioLines className="h-4 w-4 text-accent" />
                  <span>Первая заметка</span>
                </span>
                <span
                  className={`inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-[11px] font-semibold ${
                    overview.hasNotes
                      ? 'bg-success-soft text-success'
                      : 'bg-subtle text-ink-secondary'
                  }`}
                >
                  {overview.hasNotes && <Check className="h-3 w-3" />}
                  {overview.hasNotes ? `Заметок: ${overview.notesTotal}` : 'Пока пусто'}
                </span>
              </div>
              <p className="mt-2 text-xs leading-relaxed text-ink-secondary">
                {overview.hasNotes
                  ? 'Хранилище принимает и обрабатывает заметки.'
                  : 'Проверьте пайплайн в браузере: загрузите короткое аудио или текст.'}
              </p>
            </div>
            <div>
              <button
                type="button"
                onClick={onOpenUpload}
                className="inline-flex items-center gap-1.5 rounded-full bg-accent-soft px-4 py-2 text-xs font-semibold text-on-primary-container transition hover:bg-accent-soft-hover"
              >
                <Plus className="h-3.5 w-3.5" />
                <span>Новая заметка</span>
              </button>
            </div>
          </div>
        </div>
      </section>

      {/* 3. Настройка Wi-Fi на Capsule (microSD) */}
      <section className="rounded-[28px] bg-subtle p-5 sm:p-7">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="flex items-start gap-3">
            <div className="flex h-11 w-11 shrink-0 items-center justify-center rounded-2xl bg-accent-soft text-accent">
              <Wifi className="h-5 w-5" />
            </div>
            <div>
              <h2 className="text-lg font-semibold tracking-tight text-ink">
                Настройка Wi-Fi на M5Stack Capsule
              </h2>
              <p className="mt-0.5 text-xs leading-relaxed text-ink-secondary">
                У Capsule нет экрана, поэтому Wi-Fi 2.4 ГГц и токен записываются в{' '}
                <code className="font-mono text-ink">/config/config.json</code> на карте microSD.
                Пароль Wi-Fi на сервер не отправляется.
              </p>
            </div>
          </div>

          <button
            type="button"
            onClick={() => onOpenDevices(true)}
            className="inline-flex h-10 items-center gap-1.5 rounded-full bg-accent px-4 text-xs font-medium text-accent-ink transition hover:bg-accent-hover"
          >
            <span>Создать config.json</span>
            <ArrowRight className="h-3.5 w-3.5" />
          </button>
        </div>

        <div className="mt-5 grid grid-cols-1 gap-3 md:grid-cols-3">
          <div className="rounded-[20px] bg-surface p-4">
            <div className="flex items-center gap-2.5">
              <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-accent-soft text-xs font-bold text-on-primary-container">
                1
              </span>
              <h3 className="text-sm font-semibold text-ink">Скачайте config.json</h3>
            </div>
            <p className="mt-2 text-xs leading-relaxed text-ink-secondary">
              Выпустите общий токен в «Устройствах», введите сеть{' '}
              <strong className="text-ink">Wi-Fi 2.4 ГГц</strong> (5 ГГц ESP32-S3 не поддерживает) и
              скачайте файл.
            </p>
          </div>

          <div className="rounded-[20px] bg-surface p-4">
            <div className="flex items-center gap-2.5">
              <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-accent-soft text-xs font-bold text-on-primary-container">
                2
              </span>
              <h3 className="text-sm font-semibold text-ink">Включите USB-флешку</h3>
            </div>
            <p className="mt-2 text-xs leading-relaxed text-ink-secondary">
              Подключите Capsule к ПК по USB-C и нажмите{' '}
              <code className="rounded bg-subtle px-1.5 py-0.5 font-mono text-ink">
                4× клик WAKE
              </code>{' '}
              — загорится фиолетовый LED и появится диск{' '}
              <code className="rounded bg-subtle px-1.5 py-0.5 font-mono text-ink">KUNGUR_AI</code>.
            </p>
          </div>

          <div className="rounded-[20px] bg-surface p-4">
            <div className="flex items-center gap-2.5">
              <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-accent-soft text-xs font-bold text-on-primary-container">
                3
              </span>
              <h3 className="text-sm font-semibold text-ink">Скопируйте и извлеките</h3>
            </div>
            <p className="mt-2 text-xs leading-relaxed text-ink-secondary">
              Положите файл в{' '}
              <code className="rounded bg-subtle px-1.5 py-0.5 font-mono text-ink">
                /config/config.json
              </code>
              , безопасно извлеките диск в ОС и выйдите из режима: удерживайте{' '}
              <code className="rounded bg-subtle px-1.5 py-0.5 font-mono text-ink">
                WAKE ≥ 2 с
              </code>{' '}
              или нажмите{' '}
              <code className="rounded bg-subtle px-1.5 py-0.5 font-mono text-ink">RST</code>.
            </p>
          </div>
        </div>

        {/* Collapsible initial firmware flashing note — out of the way for daily setup */}
        <details className="group mt-4 rounded-[18px] bg-surface px-4 py-3 text-xs text-ink-secondary">
          <summary className="flex cursor-pointer list-none items-center justify-between gap-2 font-medium text-ink">
            <span className="inline-flex items-center gap-2">
              <Usb className="h-3.5 w-3.5 text-accent" />
              <span>Новая Capsule из коробки? Первичная прошивка (ESP-IDF)</span>
            </span>
            <ChevronDown className="h-4 w-4 text-ink-muted transition group-open:rotate-180" />
          </summary>
          <div className="mt-3 space-y-2 border-t border-line/60 pt-3 leading-relaxed">
            <p>
              Отформатируйте microSD в <strong className="text-ink">FAT32</strong> и вставьте в
              Capsule. Обычно <code className="font-mono text-ink">idf.py flash</code> переводит
              устройство в режим прошивки автоматически по USB-C. Если USB-автопереход не сработал,
              для ручного Download Mode откройте корпус, зажмите внутреннюю кнопку{' '}
              <code className="rounded bg-subtle px-1.5 py-0.5 font-mono text-ink">G0</code> на
              модуле Stamp-S3A, подключите USB-C и отпустите кнопку. Перед первой прошивкой снимите
              8 МБ бэкап заводской флеш-памяти.
            </p>
            <div className="flex items-center justify-between gap-2 rounded-[12px] bg-subtle px-3 py-2">
              <code className="font-mono text-xs font-semibold text-ink">idf.py flash</code>
              <button
                type="button"
                onClick={() => void handleCopyFlashCmd()}
                className="inline-flex items-center gap-1 rounded-full bg-surface px-2.5 py-1 text-[11px] font-medium text-ink transition hover:bg-accent-soft hover:text-on-primary-container"
              >
                {copiedCmd ? (
                  <>
                    <Check className="h-3 w-3 text-success" />
                    <span>Ок</span>
                  </>
                ) : (
                  <>
                    <Copy className="h-3 w-3" />
                    <span>Копировать</span>
                  </>
                )}
              </button>
            </div>
          </div>
        </details>
      </section>

      {/* 4. Первичное спаривание с Android + прямое скачивание APK */}
      <AndroidApkCard
        variant="full"
        downloads={overview.downloads}
        loading={overview.loading}
        serverUrl={overview.serverUrl}
        onToast={onToast}
      />

      {/* 5. Сброс, смена телефона и потеря устройства (честно по прошивке v0.1.0) */}
      <section className="rounded-[28px] bg-subtle p-5 sm:p-7">
        <div className="mb-5">
          <h2 className="text-lg font-semibold tracking-tight text-ink">
            Сброс, смена телефона и потеря Capsule
          </h2>
          <p className="mt-0.5 text-xs text-ink-secondary">
            Честные правила поведения прошивки <code className="font-mono">v0.1.0</code>.
          </p>
        </div>

        <div className="grid grid-cols-1 gap-3 md:grid-cols-2">
          {/* No factory reset via buttons */}
          <div className="rounded-[22px] bg-surface p-4 sm:p-5">
            <div className="flex items-center gap-2.5">
              <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-subtle text-accent">
                <RotateCcw className="h-4 w-4" />
              </span>
              <h3 className="text-sm font-semibold text-ink">
                Кнопками сбросить «в ноль» нельзя
              </h3>
            </div>
            <p className="mt-2.5 text-xs leading-relaxed text-ink-secondary">
              Нажатие{' '}
              <code className="rounded bg-subtle px-1.5 py-0.5 font-mono text-ink">RST</code>{' '}
              делает <strong className="text-ink">только перезагрузку</strong> на USB или мгновенное
              выключение на батарее. Карта microSD, записи и{' '}
              <code className="font-mono text-ink">config.json</code> при этом не стираются.
            </p>
          </div>

          {/* Switching phones */}
          <div className="rounded-[22px] bg-surface p-4 sm:p-5">
            <div className="flex items-center gap-2.5">
              <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-subtle text-accent">
                <Smartphone className="h-4 w-4" />
              </span>
              <h3 className="text-sm font-semibold text-ink">Смена телефона</h3>
            </div>
            <p className="mt-2.5 text-xs leading-relaxed text-ink-secondary">
              На Capsule нет постоянной BLE-привязки к одному телефону. Достаточно открыть окно{' '}
              <code className="rounded bg-subtle px-1.5 py-0.5 font-mono text-ink">
                2× клик WAKE
              </code>{' '}
              и подключиться новым телефоном — URL и токен прилетят сами.
            </p>
          </div>

          {/* Wipe / hand over */}
          <div className="rounded-[22px] bg-surface p-4 sm:p-5">
            <div className="flex items-center gap-2.5">
              <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-subtle text-accent">
                <HardDrive className="h-4 w-4" />
              </span>
              <h3 className="text-sm font-semibold text-ink">
                Очистка или передача другому человеку
              </h3>
            </div>
            <p className="mt-2.5 text-xs leading-relaxed text-ink-secondary">
              Откройте microSD через USB-флешку (
              <code className="rounded bg-subtle px-1.5 py-0.5 font-mono text-ink">
                4× клик WAKE
              </code>
              ) и удалите{' '}
              <code className="rounded bg-subtle px-1.5 py-0.5 font-mono text-ink">
                /config/config.json
              </code>{' '}
              (и при желании{' '}
              <code className="rounded bg-subtle px-1.5 py-0.5 font-mono text-ink">
                /recordings/
              </code>
              ). При следующем включении создастся пустой шаблон.
            </p>
          </div>

          {/* Lost device */}
          <div className="flex flex-col justify-between gap-3 rounded-[22px] bg-danger-soft/55 p-4 sm:p-5">
            <div>
              <div className="flex items-center gap-2.5">
                <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-surface text-danger">
                  <ShieldAlert className="h-4 w-4" />
                </span>
                <h3 className="text-sm font-semibold text-ink">Если Capsule потеряна</h3>
              </div>
              <p className="mt-2.5 text-xs leading-relaxed text-ink-secondary">
                Нажмите <strong className="text-ink">«Отозвать»</strong> в разделе «Устройства» —
                токен мгновенно перестанет работать на сервере. Учитывайте: сама microSD физически
                не шифруется, поэтому пароль Wi-Fi и файлы на карте остаются читаемыми — при потере
                стоит сменить пароль Wi-Fi.
              </p>
            </div>
            <div>
              <button
                type="button"
                onClick={() => onOpenDevices(false)}
                className="inline-flex items-center gap-1.5 rounded-full bg-surface px-4 py-2 text-xs font-semibold text-danger transition hover:bg-danger hover:text-white"
              >
                <span>Открыть «Устройства»</span>
                <ArrowRight className="h-3.5 w-3.5" />
              </button>
            </div>
          </div>
        </div>
      </section>

      {/* 6. Шпаргалка по кнопкам и светодиоду Capsule v1.1 */}
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-2">
        <section className="rounded-[28px] bg-subtle p-5 sm:p-6">
          <div className="mb-4 flex items-center justify-between gap-2">
            <div>
              <h2 className="text-base font-semibold text-ink">Кнопки WAKE и RST</h2>
              <p className="mt-0.5 text-xs text-ink-secondary">
                Снаружи корпуса доступны <code className="font-mono">WAKE</code> (все жесты) и{' '}
                <code className="font-mono">RST</code> (перезагрузка / выключение)
              </p>
            </div>
            <span className="flex h-9 w-9 items-center justify-center rounded-full bg-accent-soft text-accent">
              <Cpu className="h-4.5 w-4.5" />
            </span>
          </div>

          <div className="space-y-2">
            {BUTTON_GESTURES.map((item) => (
              <div
                key={`${item.button}-${item.gesture}`}
                className="rounded-[18px] bg-surface px-4 py-3"
              >
                <div className="flex flex-wrap items-center gap-2">
                  <span className="rounded-full bg-accent-soft px-2.5 py-0.5 font-mono text-[11px] font-bold text-on-primary-container">
                    {item.button}
                  </span>
                  <span className="text-xs font-semibold text-ink">{item.gesture}</span>
                </div>
                <p className="mt-1 text-xs leading-relaxed text-ink-secondary">{item.result}</p>
              </div>
            ))}
          </div>
        </section>

        <section className="rounded-[28px] bg-subtle p-5 sm:p-6">
          <div className="mb-4 flex items-center justify-between gap-2">
            <div>
              <h2 className="text-base font-semibold text-ink">Светодиод около USB-C</h2>
              <p className="mt-0.5 text-xs text-ink-secondary">
                Управляемый RGB LED (WS2812), виден сквозь корпус
              </p>
            </div>
            <span className="flex h-9 w-9 items-center justify-center rounded-full bg-accent-soft text-accent">
              <Lightbulb className="h-4.5 w-4.5" />
            </span>
          </div>

          <div className="space-y-2">
            {LED_STATES.map((led) => (
              <div
                key={led.name}
                className="flex items-start gap-3 rounded-[18px] bg-surface px-4 py-3"
              >
                <span
                  aria-hidden="true"
                  className={`mt-1 h-3.5 w-3.5 shrink-0 rounded-full ${led.dotClass}`}
                />
                <div className="min-w-0">
                  <div className="text-xs font-semibold text-ink">{led.name}</div>
                  <p className="mt-0.5 text-xs leading-relaxed text-ink-secondary">{led.desc}</p>
                </div>
              </div>
            ))}
          </div>

          <p className="mt-3.5 rounded-[16px] bg-surface/80 px-3.5 py-2.5 text-[11px] leading-relaxed text-ink-secondary">
            Маленький красный диод под кнопкой питания — аппаратный индикатор питания (
            <code className="font-mono">D2</code>), он горит постоянно, пока Capsule включён.
          </p>
        </section>
      </div>
    </div>
  );
}
