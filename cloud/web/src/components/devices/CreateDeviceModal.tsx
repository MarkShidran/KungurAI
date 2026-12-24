import { useMemo, useState, type FormEvent } from 'react';
import {
  AlertTriangle,
  Bluetooth,
  Check,
  Copy,
  Download,
  KeyRound,
  Loader2,
  Wifi,
} from 'lucide-react';
import { api, ApiError } from '../../api/client';
import type { CreateDeviceResponse, DeviceItem } from '../../api/types';
import { copyToClipboard, downloadTextFile } from '../../utils/format';
import { DEVICE_SCOPES } from '../../utils/presets';
import { Modal } from '../ui/Modal';

interface CreateDeviceModalProps {
  open: boolean;
  onClose: () => void;
  onCreated: (device: DeviceItem) => void;
  onToast: (message: string, tone?: 'info' | 'success' | 'error') => void;
}

const EXPIRY_OPTIONS = [
  { value: '365', label: '1 год (365 дней)' },
  { value: '90', label: '90 дней' },
  { value: '30', label: '30 дней' },
  { value: '', label: 'Бессрочно' },
] as const;

export function CreateDeviceModal({
  open,
  onClose,
  onCreated,
  onToast,
}: CreateDeviceModalProps) {
  const [name, setName] = useState('');
  const [scopes, setScopes] = useState<string[]>(DEVICE_SCOPES.map((s) => s.id));
  const [expiresDays, setExpiresDays] = useState('365');
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const [created, setCreated] = useState<CreateDeviceResponse | null>(null);
  const [wifiSsid, setWifiSsid] = useState('');
  const [wifiPassword, setWifiPassword] = useState('');
  const [copiedToken, setCopiedToken] = useState(false);
  const [copiedConfig, setCopiedConfig] = useState(false);

  function resetAndClose() {
    if (submitting) return;
    setName('');
    setScopes(DEVICE_SCOPES.map((s) => s.id));
    setExpiresDays('365');
    setError(null);
    setCreated(null);
    setWifiSsid('');
    setWifiPassword('');
    setCopiedToken(false);
    setCopiedConfig(false);
    onClose();
  }

  function toggleScope(scopeId: string) {
    setScopes((prev) =>
      prev.includes(scopeId) ? prev.filter((s) => s !== scopeId) : [...prev, scopeId],
    );
  }

  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    setError(null);

    const trimmed = name.trim();
    if (!trimmed) {
      setError('Укажите название устройства.');
      return;
    }
    if (scopes.length === 0) {
      setError('Выберите хотя бы одно право доступа.');
      return;
    }

    setSubmitting(true);
    try {
      const res = await api.createDevice({
        name: trimmed,
        scopes,
        ...(expiresDays ? { expires_days: Number(expiresDays) } : {}),
      });
      setCreated(res);
      onCreated(res.device);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Не удалось создать устройство.');
    } finally {
      setSubmitting(false);
    }
  }

  const effectiveConfigJson = useMemo(() => {
    if (!created) return '';
    const base = structuredClone(created.config_snippet);
    if (wifiSsid.trim() || wifiPassword) {
      const existing =
        Array.isArray(base.wifi) && base.wifi[0] ? base.wifi[0] : { ssid: '', password: '' };
      base.wifi = [
        {
          ssid: wifiSsid.trim() || existing.ssid,
          password: wifiPassword || existing.password,
        },
        ...(Array.isArray(base.wifi) ? base.wifi.slice(1) : []),
      ];
    }
    return JSON.stringify(base, null, 2);
  }, [created, wifiSsid, wifiPassword]);

  async function handleCopyToken() {
    if (!created) return;
    const ok = await copyToClipboard(created.token);
    if (ok) {
      setCopiedToken(true);
      onToast('Токен скопирован в буфер обмена', 'success');
      window.setTimeout(() => setCopiedToken(false), 2000);
    }
  }

  async function handleCopyConfig() {
    if (!effectiveConfigJson) return;
    const ok = await copyToClipboard(effectiveConfigJson);
    if (ok) {
      setCopiedConfig(true);
      onToast('config.json скопирован', 'success');
      window.setTimeout(() => setCopiedConfig(false), 2000);
    }
  }

  function handleDownloadConfig() {
    if (!effectiveConfigJson) return;
    downloadTextFile('config.json', `${effectiveConfigJson}\n`);
    onToast('Файл config.json скачан', 'success');
  }

  return (
    <Modal
      open={open}
      onClose={resetAndClose}
      title={created ? 'Токен устройства выпущен' : 'Добавить устройство'}
      subtitle={
        created
          ? `Устройство «${created.device.name}» готово к подключению`
          : 'Один токен arc_pat_* для M5Stack Capsule и телефона'
      }
      maxWidthClass={created ? 'max-w-2xl' : 'max-w-lg'}
    >
      {created ? (
        <div className="space-y-5">
          {/* One-time warning */}
          <div className="flex items-start gap-2.5 rounded-[20px] bg-amber-soft px-4 py-3.5 text-xs text-amber">
            <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
            <p className="leading-relaxed">
              Токен показывается <strong>только один раз</strong>. На сервере хранится его SHA-256
              хэш — сохраните токен или скачайте <code className="font-mono">config.json</code>{' '}
              прямо сейчас.
            </p>
          </div>

          {/* Token display + shared token explanation */}
          <div className="space-y-2">
            <label className="inline-flex items-center gap-1.5 text-xs font-semibold text-ink">
              <KeyRound className="h-3.5 w-3.5 text-accent" />
              <span>Токен устройства (API Key)</span>
            </label>
            <div className="flex flex-wrap items-center gap-2 rounded-[18px] bg-subtle px-4 py-3">
              <code className="min-w-0 flex-1 break-all font-mono text-xs text-ink select-all">
                {created.token}
              </code>
              <button
                type="button"
                onClick={() => void handleCopyToken()}
                className="inline-flex shrink-0 items-center gap-1.5 rounded-full bg-surface px-3.5 py-1.5 text-xs font-semibold text-ink transition hover:bg-accent-soft hover:text-on-primary-container"
              >
                {copiedToken ? (
                  <>
                    <Check className="h-3.5 w-3.5 text-success" />
                    <span className="text-success">Скопировано</span>
                  </>
                ) : (
                  <>
                    <Copy className="h-3.5 w-3.5" />
                    <span>Копировать</span>
                  </>
                )}
              </button>
            </div>
            <p className="flex items-start gap-2 px-1 text-xs leading-relaxed text-ink-secondary">
              <Bluetooth className="mt-0.5 h-3.5 w-3.5 shrink-0 text-accent" />
              <span>
                Токен общий для M5Stack Capsule и телефона (телефон работает курьером и подхватит
                URL + токен сам по Bluetooth при первом подключении).
              </span>
            </p>
          </div>

          {/* Ready config.json for microSD */}
          <div className="space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div>
                <h3 className="text-sm font-semibold text-ink">
                  Конфигурация для microSD M5Stack Capsule
                </h3>
                <p className="text-xs text-ink-secondary">
                  Скопируйте в <code className="font-mono">/config/config.json</code> на диске{' '}
                  <code className="font-mono">KUNGUR_AI</code> (режим USB-флешки:{' '}
                  <code className="font-mono">4× клик WAKE</code>)
                </p>
              </div>
              <div className="flex flex-wrap items-center gap-2">
                <button
                  type="button"
                  onClick={() => void handleCopyConfig()}
                  className="inline-flex items-center gap-1.5 rounded-full bg-subtle px-3.5 py-2 text-xs font-semibold text-ink transition hover:bg-hover"
                >
                  {copiedConfig ? (
                    <>
                      <Check className="h-3.5 w-3.5 text-success" />
                      <span className="text-success">Скопировано</span>
                    </>
                  ) : (
                    <>
                      <Copy className="h-3.5 w-3.5" />
                      <span>Копировать</span>
                    </>
                  )}
                </button>
                <button
                  type="button"
                  onClick={handleDownloadConfig}
                  className="inline-flex items-center gap-1.5 rounded-full bg-accent px-4 py-2 text-xs font-medium text-accent-ink transition hover:bg-accent-hover"
                >
                  <Download className="h-3.5 w-3.5" />
                  <span>Скачать config.json</span>
                </button>
              </div>
            </div>

            {/* Optional local Wi-Fi 2.4 GHz fill helper */}
            <div className="rounded-[20px] bg-subtle p-4">
              <div className="flex items-center gap-1.5 text-xs font-semibold text-ink">
                <Wifi className="h-3.5 w-3.5 text-accent" />
                <span>Wi-Fi 2.4 ГГц (необязательно, подставляется локально)</span>
              </div>
              <p className="mt-1 mb-3 text-xs leading-relaxed text-ink-secondary">
                Только для microSD M5Stack Capsule — чтобы коробочка без экрана могла сама выходить
                в Wi-Fi. На сервер пароль не отправляется.
              </p>
              <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                <input
                  type="text"
                  value={wifiSsid}
                  onChange={(e) => setWifiSsid(e.target.value)}
                  placeholder="Имя сети Wi-Fi (только 2.4 ГГц)"
                  className="rounded-[12px] border border-line-strong bg-surface px-3.5 py-2 text-xs text-ink placeholder:text-ink-muted focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20"
                />
                <input
                  type="text"
                  value={wifiPassword}
                  onChange={(e) => setWifiPassword(e.target.value)}
                  placeholder="Пароль Wi-Fi"
                  className="rounded-[12px] border border-line-strong bg-surface px-3.5 py-2 text-xs text-ink placeholder:text-ink-muted focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20"
                />
              </div>
            </div>

            <pre className="max-h-60 overflow-auto rounded-[20px] bg-subtle p-4 font-mono text-[11.5px] leading-relaxed text-ink-secondary">
              {effectiveConfigJson}
            </pre>
          </div>

          <div className="flex justify-end pt-1">
            <button
              type="button"
              onClick={resetAndClose}
              className="rounded-full bg-accent px-6 py-2.5 text-xs font-medium text-accent-ink transition hover:bg-accent-hover"
            >
              Готово, токен сохранён
            </button>
          </div>
        </div>
      ) : (
        <form onSubmit={handleSubmit} className="space-y-4">
          <div className="flex items-start gap-2.5 rounded-[18px] bg-accent-soft/75 px-4 py-3 text-xs leading-relaxed text-on-primary-container">
            <Bluetooth className="mt-0.5 h-4 w-4 shrink-0 text-accent" />
            <p>
              Токен общий для M5Stack Capsule и телефона (телефон работает курьером и подхватит URL
              + токен сам по Bluetooth при первом подключении).
            </p>
          </div>

          <div className="space-y-1.5">
            <label htmlFor="device-name" className="block text-xs font-semibold text-ink">
              Название устройства
            </label>
            <input
              id="device-name"
              type="text"
              value={name}
              onChange={(e) => setName(e.target.value)}
              autoFocus
              placeholder="Например: Моя Capsule"
              className="w-full rounded-[14px] border border-line-strong bg-surface px-4 py-2.5 text-sm text-ink placeholder:text-ink-muted focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20"
            />
          </div>

          <div className="space-y-1.5">
            <label htmlFor="device-expiry" className="block text-xs font-semibold text-ink">
              Срок действия токена
            </label>
            <select
              id="device-expiry"
              value={expiresDays}
              onChange={(e) => setExpiresDays(e.target.value)}
              className="w-full rounded-[14px] border border-line-strong bg-surface px-4 py-2.5 text-sm text-ink focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20"
            >
              {EXPIRY_OPTIONS.map((opt) => (
                <option key={opt.value || 'never'} value={opt.value}>
                  {opt.label}
                </option>
              ))}
            </select>
          </div>

          <div className="space-y-2">
            <span className="block text-xs font-semibold text-ink">Права доступа (scopes)</span>
            <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
              {DEVICE_SCOPES.map((scope) => {
                const checked = scopes.includes(scope.id);
                return (
                  <label
                    key={scope.id}
                    className={`flex cursor-pointer items-start gap-2.5 rounded-[18px] p-3 transition ${
                      checked
                        ? 'bg-accent-soft text-on-primary-container'
                        : 'bg-subtle text-ink hover:bg-hover'
                    }`}
                  >
                    <input
                      type="checkbox"
                      checked={checked}
                      onChange={() => toggleScope(scope.id)}
                      className="mt-0.5 h-4 w-4 rounded accent-[var(--color-accent)]"
                    />
                    <div className="min-w-0">
                      <div className="text-xs font-semibold">{scope.label}</div>
                      <div className="font-mono text-[10.5px] opacity-75">{scope.id}</div>
                    </div>
                  </label>
                );
              })}
            </div>
          </div>

          {error && (
            <div className="flex items-start gap-2.5 rounded-[18px] bg-danger-soft px-4 py-3 text-xs font-medium text-danger">
              <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
              <span>{error}</span>
            </div>
          )}

          <div className="flex items-center justify-end gap-2 pt-2">
            <button
              type="button"
              onClick={resetAndClose}
              disabled={submitting}
              className="rounded-full bg-subtle px-5 py-2.5 text-xs font-medium text-ink transition hover:bg-hover"
            >
              Отмена
            </button>
            <button
              type="submit"
              disabled={submitting}
              className="inline-flex items-center gap-2 rounded-full bg-accent px-5 py-2.5 text-xs font-medium text-accent-ink transition hover:bg-accent-hover disabled:opacity-60"
            >
              {submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>Выпустить токен</span>
            </button>
          </div>
        </form>
      )}
    </Modal>
  );
}
