import { useCallback, useEffect, useMemo, useState } from 'react';
import { api } from '../api/client';
import type { DeviceItem, DownloadsResponse, SettingsResponse } from '../api/types';

export interface ServerOverview {
  loaded: boolean;
  loading: boolean;
  settings: SettingsResponse | null;
  devices: DeviceItem[];
  notesTotal: number;
  downloads: DownloadsResponse | null;
  serverUrl: string;
  asrConfigured: boolean;
  llmConfigured: boolean;
  telegramConfigured: boolean;
  activeDevicesCount: number;
  hasDevice: boolean;
  hasNotes: boolean;
  completedCoreSteps: number;
  totalCoreSteps: number;
  needsSetup: boolean;
  refresh: () => Promise<void>;
}

const FALLBACK_DOWNLOADS: DownloadsResponse = {
  android_apk: {
    available: false,
    filename: 'KungurAI-Sync.apk',
    version: null,
    size_bytes: null,
    sha256: null,
    download_url: '/api/ui/downloads/android.apk',
  },
};

export function useServerOverview(enabled: boolean): ServerOverview {
  const [loaded, setLoaded] = useState(false);
  const [loading, setLoading] = useState(false);
  const [settings, setSettings] = useState<SettingsResponse | null>(null);
  const [devices, setDevices] = useState<DeviceItem[]>([]);
  const [notesTotal, setNotesTotal] = useState(0);
  const [downloads, setDownloads] = useState<DownloadsResponse | null>(null);

  const refresh = useCallback(async () => {
    if (!enabled) return;
    setLoading(true);
    try {
      const [settingsRes, devicesRes, notesRes, downloadsRes] = await Promise.allSettled([
        api.getSettings(),
        api.listDevices(),
        api.listNotes({ limit: 1, offset: 0 }),
        api.getDownloads(),
      ]);

      if (settingsRes.status === 'fulfilled') {
        setSettings(settingsRes.value);
      }
      if (devicesRes.status === 'fulfilled') {
        setDevices(devicesRes.value.items ?? []);
      }
      if (notesRes.status === 'fulfilled') {
        setNotesTotal(notesRes.value.total ?? 0);
      }
      if (downloadsRes.status === 'fulfilled') {
        setDownloads(downloadsRes.value);
      } else {
        setDownloads(FALLBACK_DOWNLOADS);
      }
      setLoaded(true);
    } finally {
      setLoading(false);
    }
  }, [enabled]);

  useEffect(() => {
    if (enabled) {
      void refresh();
    } else {
      setLoaded(false);
      setSettings(null);
      setDevices([]);
      setNotesTotal(0);
      setDownloads(null);
    }
  }, [enabled, refresh]);

  return useMemo(() => {
    const rawUrl = settings?.public_url?.trim() || window.location.origin;
    const serverUrl = rawUrl.replace(/\/+$/, '');

    const asrConfigured = Boolean(
      settings &&
        (settings.asr.provider === 'faster_whisper'
          ? settings.asr.model.trim().length > 0
          : settings.asr.has_api_key &&
            settings.asr.base_url.trim().length > 0 &&
            settings.asr.model.trim().length > 0),
    );

    const isLocalLlm = Boolean(
      settings &&
        (settings.llm.base_url.toLowerCase().includes('11434') ||
          settings.llm.base_url.toLowerCase().includes('ollama')),
    );
    const llmConfigured = Boolean(
      settings &&
        settings.llm.provider !== 'disabled' &&
        settings.llm.model.trim().length > 0 &&
        (isLocalLlm || settings.llm.has_api_key),
    );

    const telegramConfigured = Boolean(
      settings &&
        settings.telegram.enabled &&
        settings.telegram.has_bot_token &&
        settings.telegram.chat_id.trim().length > 0,
    );

    const activeDevicesCount = devices.filter((d) => !d.revoked).length;
    const hasDevice = activeDevicesCount > 0;
    const hasNotes = notesTotal > 0;

    // 4 checklist milestones: ASR, LLM/Telegram (optional bonus counted when configured), Device, First Note
    // Core setup banner shows whenever ASR or active device isn't ready yet
    const completedCoreSteps =
      (asrConfigured ? 1 : 0) +
      (llmConfigured || telegramConfigured ? 1 : 0) +
      (hasDevice ? 1 : 0) +
      (hasNotes ? 1 : 0);

    const needsSetup = loaded && (!asrConfigured || !hasDevice);

    return {
      loaded,
      loading,
      settings,
      devices,
      notesTotal,
      downloads,
      serverUrl,
      asrConfigured,
      llmConfigured,
      telegramConfigured,
      activeDevicesCount,
      hasDevice,
      hasNotes,
      completedCoreSteps,
      totalCoreSteps: 4,
      needsSetup,
      refresh,
    };
  }, [loaded, loading, settings, devices, notesTotal, downloads, refresh]);
}
