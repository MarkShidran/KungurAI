import { useCallback, useEffect, useState } from 'react';
import {
  Check,
  Cpu,
  KeyRound,
  Loader2,
  Pencil,
  Plus,
  RefreshCw,
  ShieldOff,
  X,
} from 'lucide-react';
import { api, ApiError } from '../../api/client';
import type { DeviceItem } from '../../api/types';
import type { ServerOverview } from '../../hooks/useServerOverview';
import { formatShortDate } from '../../utils/format';
import { AndroidApkCard } from '../shared/AndroidApkCard';
import { ConfirmDialog } from '../ui/ConfirmDialog';
import { CreateDeviceModal } from './CreateDeviceModal';

interface DevicesViewProps {
  overview: ServerOverview;
  openCreateSignal?: boolean;
  onConsumeOpenCreate?: () => void;
  onDevicesChanged: () => void;
  onToast: (message: string, tone?: 'info' | 'success' | 'error') => void;
}

export function DevicesView({
  overview,
  openCreateSignal = false,
  onConsumeOpenCreate,
  onDevicesChanged,
  onToast,
}: DevicesViewProps) {
  const [devices, setDevices] = useState<DeviceItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [createOpen, setCreateOpen] = useState(false);

  const [renamingId, setRenamingId] = useState<string | null>(null);
  const [renameDraft, setRenameDraft] = useState('');
  const [renameSaving, setRenameSaving] = useState(false);

  const [revokingDevice, setRevokingDevice] = useState<DeviceItem | null>(null);
  const [revokeSaving, setRevokeSaving] = useState(false);

  useEffect(() => {
    if (openCreateSignal) {
      setCreateOpen(true);
      onConsumeOpenCreate?.();
    }
  }, [openCreateSignal, onConsumeOpenCreate]);

  const loadDevices = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await api.listDevices();
      setDevices(res.items ?? []);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Не удалось загрузить список устройств');
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadDevices();
  }, [loadDevices]);

  function startRename(device: DeviceItem) {
    setRenamingId(device.id);
    setRenameDraft(device.name);
  }

  async function saveRename(device: DeviceItem) {
    const trimmed = renameDraft.trim();
    if (!trimmed || trimmed === device.name) {
      setRenamingId(null);
      return;
    }
    setRenameSaving(true);
    try {
      await api.renameDevice(device.id, trimmed);
      setDevices((prev) =>
        prev.map((d) => (d.id === device.id ? { ...d, name: trimmed } : d)),
      );
      setRenamingId(null);
      onDevicesChanged();
      onToast('Название устройства обновлено', 'success');
    } catch (err) {
      onToast(
        err instanceof ApiError ? err.message : 'Не удалось переименовать устройство',
        'error',
      );
    } finally {
      setRenameSaving(false);
    }
  }

  async function confirmRevoke() {
    if (!revokingDevice) return;
    setRevokeSaving(true);
    try {
      await api.revokeDevice(revokingDevice.id);
      setDevices((prev) =>
        prev.map((d) => (d.id === revokingDevice.id ? { ...d, revoked: true } : d)),
      );
      onDevicesChanged();
      onToast(`Токен устройства «${revokingDevice.name}» отозван`, 'info');
      setRevokingDevice(null);
    } catch (err) {
      onToast(err instanceof ApiError ? err.message : 'Не удалось отозвать устройство', 'error');
    } finally {
      setRevokeSaving(false);
    }
  }

  const activeDevices = devices.filter((d) => !d.revoked);
  const revokedDevices = devices.filter((d) => d.revoked);

  return (
    <div className="mx-auto max-w-5xl space-y-6 px-4 pb-28 pt-5 sm:px-6 md:pb-12">
      {/* Page header */}
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <h1 className="text-[28px] font-semibold tracking-tight text-ink">Устройства</h1>
          <p className="mt-1 text-sm text-ink-secondary">
            Токены доступа <code className="font-mono">arc_pat_*</code>, конфиг для M5Stack
            Capsule и Android-приложение.
          </p>
        </div>

        <button
          type="button"
          onClick={() => {
            void loadDevices();
            void overview.refresh();
          }}
          title="Обновить"
          className="inline-flex h-10 items-center gap-2 rounded-full bg-subtle px-4 text-xs font-semibold text-ink transition hover:bg-hover"
        >
          <RefreshCw className={`h-3.5 w-3.5 text-accent ${loading ? 'animate-spin' : ''}`} />
          <span>Обновить</span>
        </button>
      </div>

      {/* Client tools row: Capsule config.json Hero + Android APK compact card side-by-side */}
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        {/* Capsule token & config.json hero card */}
        <section className="flex flex-col justify-between rounded-[28px] bg-accent-soft p-5 text-on-primary-container sm:p-6">
          <div>
            <span className="inline-flex items-center gap-1.5 rounded-full bg-surface px-3.5 py-1.5 text-xs font-semibold text-ink">
              <Cpu className="h-3.5 w-3.5 text-accent" />
              <span>
                {activeDevices.length > 0
                  ? `Активных токенов: ${activeDevices.length}`
                  : 'M5Stack Capsule v1.1'}
              </span>
            </span>
            <h2 className="mt-4 text-xl font-semibold tracking-tight sm:text-2xl">
              Подключить Capsule
            </h2>
            <p className="mt-1.5 text-xs leading-relaxed opacity-85 sm:text-sm">
              Выпустите персональный токен <code className="font-mono">arc_pat_*</code>, подставьте
              Wi-Fi 2.4 ГГц и скачайте готовый <code className="font-mono">config.json</code> для
              microSD.
            </p>
          </div>

          <div className="mt-5">
            <button
              type="button"
              onClick={() => setCreateOpen(true)}
              className="inline-flex h-12 w-full items-center justify-center gap-2 rounded-full bg-accent px-6 text-sm font-medium text-accent-ink transition hover:bg-accent-hover sm:w-auto"
            >
              <Plus className="h-4.5 w-4.5" />
              <span>Добавить устройство / config.json</span>
            </button>
          </div>
        </section>

        {/* Compact Android APK card right beside Capsule config */}
        <AndroidApkCard
          variant="compact"
          downloads={overview.downloads}
          loading={overview.loading}
          serverUrl={overview.serverUrl}
          onToast={onToast}
        />
      </div>

      {/* Devices list */}
      {loading && devices.length === 0 ? (
        <div className="flex flex-col items-center justify-center rounded-[28px] bg-subtle py-16 text-xs text-ink-secondary">
          <Loader2 className="mb-2.5 h-5 w-5 animate-spin text-accent" />
          <span>Загружаем устройства…</span>
        </div>
      ) : error ? (
        <div className="rounded-[24px] bg-danger-soft p-5 text-sm text-danger">
          <p className="font-medium">{error}</p>
          <button
            type="button"
            onClick={() => void loadDevices()}
            className="mt-3 rounded-full bg-surface px-4 py-2 text-xs font-semibold text-danger transition hover:bg-danger hover:text-white"
          >
            Повторить
          </button>
        </div>
      ) : devices.length === 0 ? (
        <div className="flex flex-col items-center justify-center rounded-[28px] bg-subtle px-6 py-14 text-center">
          <div className="mb-3 flex h-12 w-12 items-center justify-center rounded-full bg-accent-soft text-accent">
            <KeyRound className="h-5 w-5" />
          </div>
          <h2 className="text-base font-semibold text-ink">Подключённых устройств пока нет</h2>
          <p className="mt-1 max-w-md text-xs leading-relaxed text-ink-secondary">
            Выпустите первый токен доступа выше и скопируйте{' '}
            <code className="font-mono">config.json</code> на карту памяти Capsule через режим
            USB-флешки (<code className="font-mono">4× клик WAKE</code>).
          </p>
        </div>
      ) : (
        <div className="space-y-6">
          {/* Active devices */}
          <section className="space-y-3">
            <div className="flex items-center justify-between px-1">
              <h2 className="text-sm font-semibold text-ink">
                Активные устройства ({activeDevices.length})
              </h2>
            </div>

            {activeDevices.length === 0 ? (
              <div className="rounded-[24px] bg-subtle px-5 py-7 text-center text-xs text-ink-secondary">
                Нет активных токенов. Выпустите новый токен, чтобы подключить устройство.
              </div>
            ) : (
              <div className="space-y-2.5">
                {activeDevices.map((device) => {
                  const isEditing = renamingId === device.id;
                  return (
                    <div
                      key={device.id}
                      className="flex flex-col justify-between gap-4 rounded-[24px] bg-subtle p-4 sm:flex-row sm:items-center sm:p-5"
                    >
                      <div className="min-w-0 flex-1 space-y-2">
                        <div className="flex flex-wrap items-center gap-2">
                          {isEditing ? (
                            <div className="flex items-center gap-1.5">
                              <input
                                type="text"
                                value={renameDraft}
                                onChange={(e) => setRenameDraft(e.target.value)}
                                onKeyDown={(e) => {
                                  if (e.key === 'Enter') void saveRename(device);
                                  if (e.key === 'Escape') setRenamingId(null);
                                }}
                                autoFocus
                                className="rounded-[12px] border border-accent bg-surface px-3 py-1.5 text-sm font-medium text-ink focus:outline-none focus:ring-2 focus:ring-accent/20"
                              />
                              <button
                                type="button"
                                disabled={renameSaving}
                                onClick={() => void saveRename(device)}
                                aria-label="Сохранить"
                                className="flex h-8 w-8 items-center justify-center rounded-full bg-accent text-accent-ink hover:bg-accent-hover disabled:opacity-50"
                              >
                                <Check className="h-4 w-4" />
                              </button>
                              <button
                                type="button"
                                onClick={() => setRenamingId(null)}
                                aria-label="Отмена"
                                className="flex h-8 w-8 items-center justify-center rounded-full bg-surface text-ink-secondary hover:bg-hover hover:text-ink"
                              >
                                <X className="h-4 w-4" />
                              </button>
                            </div>
                          ) : (
                            <>
                              <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-accent-soft text-accent">
                                <Cpu className="h-4 w-4" />
                              </span>
                              <span className="truncate text-[15px] font-semibold text-ink">
                                {device.name}
                              </span>
                              <span className="inline-flex items-center gap-1 rounded-full bg-success-soft px-2.5 py-0.5 text-[11px] font-semibold text-success">
                                <Check className="h-3 w-3" />
                                Активно
                              </span>
                            </>
                          )}
                        </div>

                        <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-ink-secondary">
                          <span>Создано: {formatShortDate(device.created_at)}</span>
                          <span className="opacity-45">·</span>
                          <span>
                            Активность:{' '}
                            {device.last_used_at
                              ? formatShortDate(device.last_used_at)
                              : 'не использовалось'}
                          </span>
                          {device.expires_at && (
                            <>
                              <span className="opacity-45">·</span>
                              <span>До: {formatShortDate(device.expires_at)}</span>
                            </>
                          )}
                        </div>

                        {device.scopes.length > 0 && (
                          <div className="flex flex-wrap items-center gap-1.5 pt-0.5">
                            {device.scopes.map((scope) => (
                              <span
                                key={scope}
                                className="rounded-full bg-surface px-2.5 py-0.5 font-mono text-[11px] text-ink-secondary"
                              >
                                {scope}
                              </span>
                            ))}
                          </div>
                        )}
                      </div>

                      {!isEditing && (
                        <div className="flex shrink-0 items-center gap-2">
                          <button
                            type="button"
                            onClick={() => startRename(device)}
                            className="inline-flex items-center gap-1.5 rounded-full bg-surface px-3.5 py-2 text-xs font-medium text-ink transition hover:bg-accent-soft hover:text-on-primary-container"
                          >
                            <Pencil className="h-3.5 w-3.5" />
                            <span>Переименовать</span>
                          </button>
                          <button
                            type="button"
                            onClick={() => setRevokingDevice(device)}
                            className="inline-flex items-center gap-1.5 rounded-full bg-surface px-3.5 py-2 text-xs font-medium text-ink-secondary transition hover:bg-danger-soft hover:text-danger"
                          >
                            <ShieldOff className="h-3.5 w-3.5" />
                            <span>Отозвать</span>
                          </button>
                        </div>
                      )}
                    </div>
                  );
                })}
              </div>
            )}
          </section>

          {/* Revoked devices */}
          {revokedDevices.length > 0 && (
            <section className="space-y-2.5">
              <h2 className="px-1 text-sm font-semibold text-ink-secondary">
                Отозванные ({revokedDevices.length})
              </h2>
              <div className="space-y-2">
                {revokedDevices.map((device) => (
                  <div
                    key={device.id}
                    className="flex flex-wrap items-center justify-between gap-2 rounded-[20px] bg-subtle/65 px-5 py-3.5 opacity-75"
                  >
                    <div className="min-w-0">
                      <div className="flex items-center gap-2">
                        <span className="truncate text-sm font-medium text-ink line-through">
                          {device.name}
                        </span>
                        <span className="rounded-full bg-surface px-2.5 py-0.5 text-[11px] font-medium text-ink-muted">
                          Отозвано
                        </span>
                      </div>
                      <div className="mt-0.5 text-xs text-ink-muted">
                        Создано: {formatShortDate(device.created_at)}
                        {device.last_used_at &&
                          ` · Последняя активность: ${formatShortDate(device.last_used_at)}`}
                      </div>
                    </div>
                    <code className="font-mono text-[11px] text-ink-muted">{device.id}</code>
                  </div>
                ))}
              </div>
            </section>
          )}
        </div>
      )}

      <CreateDeviceModal
        open={createOpen}
        onClose={() => setCreateOpen(false)}
        onCreated={(device) => {
          setDevices((prev) => [device, ...prev]);
          onDevicesChanged();
        }}
        onToast={onToast}
      />

      <ConfirmDialog
        open={Boolean(revokingDevice)}
        onClose={() => setRevokingDevice(null)}
        onConfirm={confirmRevoke}
        title="Отозвать токен устройства?"
        description={
          revokingDevice
            ? `Устройство «${revokingDevice.name}» больше не сможет отправлять заметки и запрашивать их статус. Действие необратимо.`
            : ''
        }
        confirmLabel="Отозвать токен"
        danger
        loading={revokeSaving}
      />
    </div>
  );
}
