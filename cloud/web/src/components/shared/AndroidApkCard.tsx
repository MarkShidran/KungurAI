import { useState } from 'react';
import {
  AlertTriangle,
  Bluetooth,
  Check,
  Copy,
  Download,
  Loader2,
  Server,
  Smartphone,
} from 'lucide-react';
import type { DownloadsResponse } from '../../api/types';
import { copyToClipboard, formatBytes } from '../../utils/format';

interface AndroidApkCardProps {
  variant?: 'full' | 'compact';
  downloads: DownloadsResponse | null;
  loading?: boolean;
  serverUrl: string;
  onToast: (message: string, tone?: 'info' | 'success' | 'error') => void;
}

const PAIRING_STEPS = [
  {
    num: '1',
    title: 'Установите KungurAI-Sync.apk',
    text: 'Скачайте APK кнопкой выше и откройте на телефоне (если Android попросит, разрешите установку из браузера).',
  },
  {
    num: '2',
    title: 'Нажмите 2× клик WAKE на Capsule',
    text: 'Загорится голубой LED — откроется BLE-окно на 90 с (продлевается во время передачи).',
  },
  {
    num: '3',
    title: 'Нажмите «Подключить Capsule»',
    text: 'Откройте вкладку «Связь» в приложении. Адрес сервера и токен прилетят сами в первом же пакете (HELLO) — отдельный токен телефону не нужен.',
  },
] as const;

export function AndroidApkCard({
  variant = 'full',
  downloads,
  loading = false,
  serverUrl,
  onToast,
}: AndroidApkCardProps) {
  const [copiedUrl, setCopiedUrl] = useState(false);

  const apk = downloads?.android_apk ?? null;
  const available = Boolean(apk?.available);
  const downloadHref = apk?.download_url || '/api/ui/downloads/android.apk';
  const filename = apk?.filename || 'KungurAI-Sync.apk';

  async function handleCopyServerUrl() {
    const ok = await copyToClipboard(serverUrl);
    if (ok) {
      setCopiedUrl(true);
      onToast('Адрес сервера скопирован', 'success');
      window.setTimeout(() => setCopiedUrl(false), 2200);
    } else {
      onToast('Не удалось скопировать адрес сервера', 'error');
    }
  }

  const isCompact = variant === 'compact';

  return (
    <section
      className={`rounded-[28px] bg-subtle ${isCompact ? 'flex flex-col justify-between p-5 sm:p-6' : 'p-5 sm:p-7'}`}
    >
      <div>
        {/* Header & status chip */}
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="flex items-start gap-3">
            <div className="flex h-11 w-11 shrink-0 items-center justify-center rounded-2xl bg-accent-soft text-accent">
              <Smartphone className="h-5 w-5" />
            </div>
            <div>
              <h2 className="text-lg font-semibold tracking-tight text-ink">
                {isCompact ? 'Android KungurAI Sync' : 'Первичное спаривание с Android'}
              </h2>
              <p className="mt-0.5 text-xs leading-relaxed text-ink-secondary">
                Телефон работает курьером: забирает записи с Capsule по Bluetooth в дороге и
                отправляет на этот сервер.
              </p>
            </div>
          </div>

          {/* Availability & metadata chips */}
          <div className="flex flex-wrap items-center gap-1.5">
            {loading && !apk ? (
              <span className="inline-flex items-center gap-1.5 rounded-full bg-surface px-3 py-1 text-xs font-medium text-ink-secondary">
                <Loader2 className="h-3.5 w-3.5 animate-spin text-accent" />
                Проверяем…
              </span>
            ) : available ? (
              <>
                <span className="inline-flex items-center gap-1 rounded-full bg-accent-soft px-3 py-1 text-xs font-semibold text-on-primary-container">
                  <Check className="h-3.5 w-3.5" />
                  APK готов
                </span>
                {apk?.version && (
                  <span className="rounded-full bg-surface px-3 py-1 font-mono text-xs font-medium text-ink">
                    v{apk.version}
                  </span>
                )}
                {apk?.size_bytes !== null && apk?.size_bytes !== undefined && (
                  <span className="rounded-full bg-surface px-3 py-1 font-mono text-xs text-ink-secondary">
                    {formatBytes(apk.size_bytes)}
                  </span>
                )}
              </>
            ) : (
              <span className="inline-flex items-center gap-1.5 rounded-full bg-amber-soft px-3 py-1 text-xs font-semibold text-amber">
                <AlertTriangle className="h-3.5 w-3.5" />
                APK не загружен
              </span>
            )}
          </div>
        </div>

        {/* Download CTA or missing instructions */}
        <div className="mt-5">
          {available ? (
            <div className="flex flex-wrap items-center gap-2.5">
              <a
                href={downloadHref}
                download={filename}
                className="inline-flex h-11 items-center justify-center gap-2 rounded-full bg-accent px-5 text-xs font-medium text-accent-ink transition hover:bg-accent-hover sm:text-sm"
              >
                <Download className="h-4 w-4" />
                <span>Скачать {filename}</span>
              </a>

              <button
                type="button"
                onClick={() => void handleCopyServerUrl()}
                className="inline-flex h-11 items-center justify-center gap-2 rounded-full bg-accent-soft px-4 text-xs font-semibold text-on-primary-container transition hover:bg-accent-soft-hover"
              >
                {copiedUrl ? (
                  <>
                    <Check className="h-3.5 w-3.5 text-success" />
                    <span>Адрес скопирован</span>
                  </>
                ) : (
                  <>
                    <Copy className="h-3.5 w-3.5" />
                    <span>Скопировать URL сервера</span>
                  </>
                )}
              </button>
            </div>
          ) : (
            <div className="space-y-3">
              <div className="rounded-[20px] bg-surface p-4 text-xs leading-relaxed text-ink-secondary">
                <p className="font-semibold text-ink">
                  Файл <code className="font-mono">KungurAI-Sync.apk</code> сейчас отсутствует на сервере
                </p>
                <p className="mt-1.5">
                  Положите готовый APK в{' '}
                  <code className="rounded-md bg-subtle px-1.5 py-0.5 font-mono text-ink">
                    cloud/downloads/KungurAI-Sync.apk
                  </code>{' '}
                  — и кнопка скачивания появится здесь автоматически.
                </p>
              </div>

              <button
                type="button"
                onClick={() => void handleCopyServerUrl()}
                className="inline-flex h-10 items-center justify-center gap-2 rounded-full bg-accent-soft px-4 text-xs font-semibold text-on-primary-container transition hover:bg-accent-soft-hover"
              >
                {copiedUrl ? (
                  <>
                    <Check className="h-3.5 w-3.5 text-success" />
                    <span>Адрес скопирован</span>
                  </>
                ) : (
                  <>
                    <Copy className="h-3.5 w-3.5" />
                    <span>Скопировать URL сервера</span>
                  </>
                )}
              </button>
            </div>
          )}
        </div>

        {/* Server address preview pill */}
        <div className="mt-4 flex flex-wrap items-center justify-between gap-2 rounded-[16px] bg-surface px-4 py-2.5 text-xs">
          <span className="inline-flex items-center gap-2 text-ink-secondary">
            <Server className="h-3.5 w-3.5 text-accent" />
            <span>Адрес сервера (прилетит по BLE сам):</span>
          </span>
          <code className="break-all font-mono font-medium text-ink">{serverUrl}</code>
        </div>
      </div>

      {/* Full variant: 3 crystal-clear pairing steps; Compact variant: 1-line BLE hint */}
      {isCompact ? (
        <div className="mt-4 flex items-start gap-2 text-xs leading-relaxed text-ink-secondary">
          <Bluetooth className="mt-0.5 h-4 w-4 shrink-0 text-accent" />
          <span>
            Нажмите <strong className="text-ink">2× клик WAKE</strong> на Capsule (голубой LED, 90
            с) → в приложении нажмите «Подключить Capsule». URL и токен прилетят сами.
          </span>
        </div>
      ) : (
        <div className="mt-5 grid grid-cols-1 gap-3 md:grid-cols-3">
          {PAIRING_STEPS.map((step) => (
            <div key={step.num} className="rounded-[20px] bg-surface p-4">
              <div className="flex items-center gap-2.5">
                <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-accent-soft text-xs font-bold text-on-primary-container">
                  {step.num}
                </span>
                <h3 className="text-sm font-semibold leading-snug text-ink">{step.title}</h3>
              </div>
              <p className="mt-2 text-xs leading-relaxed text-ink-secondary">{step.text}</p>
            </div>
          ))}
        </div>
      )}
    </section>
  );
}
