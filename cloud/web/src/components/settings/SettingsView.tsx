import { useCallback, useEffect, useState } from 'react';
import {
  AlertTriangle,
  Check,
  Download,
  FileArchive,
  FolderOpen,
  Globe,
  HelpCircle,
  Loader2,
  Mic,
  RotateCcw,
  Save,
  Send,
  Sparkles,
  Zap,
} from 'lucide-react';
import { api, ApiError } from '../../api/client';
import type {
  AsrProvider,
  LlmProvider,
  SettingsResponse,
  SettingsUpdateRequest,
} from '../../api/types';
import {
  ASR_PRESETS,
  COMMON_TIMEZONES,
  detectAsrPreset,
  detectLlmPreset,
  LLM_PRESETS,
} from '../../utils/presets';
import type { SettingsAnchor } from '../guide/SetupGuideView';
import { SecretInput } from '../ui/SecretInput';
import { Toggle } from '../ui/Toggle';

interface SettingsViewProps {
  focusAnchor?: SettingsAnchor | null;
  onConsumeFocusAnchor?: () => void;
  onSettingsSaved: () => void;
  onToast: (message: string, tone?: 'info' | 'success' | 'error') => void;
}

interface SettingsFormState {
  public_url: string;
  timezone: string;
  asr: {
    provider: AsrProvider;
    base_url: string;
    model: string;
    language: string;
    api_key: string;
    clear_api_key: boolean;
  };
  llm: {
    provider: LlmProvider;
    base_url: string;
    model: string;
    system_prompt: string;
    api_key: string;
    clear_api_key: boolean;
  };
  telegram: {
    enabled: boolean;
    chat_id: string;
    include_transcript: boolean;
    bot_token: string;
    clear_bot_token: boolean;
  };
  markdown_export: {
    enabled: boolean;
    export_dir: string;
  };
}

interface TestBanner {
  ok: boolean;
  detail: string;
  reply?: string | null;
}

function toFormState(data: SettingsResponse): SettingsFormState {
  return {
    public_url: data.public_url ?? '',
    timezone: data.timezone ?? 'UTC',
    asr: {
      provider: data.asr.provider,
      base_url: data.asr.base_url ?? '',
      model: data.asr.model ?? '',
      language: data.asr.language ?? '',
      api_key: '',
      clear_api_key: false,
    },
    llm: {
      provider: data.llm.provider,
      base_url: data.llm.base_url ?? '',
      model: data.llm.model ?? '',
      system_prompt: data.llm.system_prompt ?? '',
      api_key: '',
      clear_api_key: false,
    },
    telegram: {
      enabled: data.telegram.enabled,
      chat_id: data.telegram.chat_id ?? '',
      include_transcript: data.telegram.include_transcript,
      bot_token: '',
      clear_bot_token: false,
    },
    markdown_export: {
      enabled: data.markdown_export.enabled,
      export_dir: data.markdown_export.export_dir ?? '',
    },
  };
}

function buildUpdatePayload(form: SettingsFormState): SettingsUpdateRequest {
  return {
    public_url: form.public_url.trim().replace(/\/+$/, ''),
    timezone: form.timezone.trim() || 'UTC',
    asr: {
      provider: form.asr.provider,
      base_url: form.asr.base_url.trim(),
      model: form.asr.model.trim(),
      language: form.asr.language.trim(),
      ...(form.asr.api_key ? { api_key: form.asr.api_key } : {}),
      ...(form.asr.clear_api_key ? { clear_api_key: true } : {}),
    },
    llm: {
      provider: form.llm.provider,
      base_url: form.llm.base_url.trim(),
      model: form.llm.model.trim(),
      system_prompt: form.llm.system_prompt,
      ...(form.llm.api_key ? { api_key: form.llm.api_key } : {}),
      ...(form.llm.clear_api_key ? { clear_api_key: true } : {}),
    },
    telegram: {
      enabled: form.telegram.enabled,
      chat_id: form.telegram.chat_id.trim(),
      include_transcript: form.telegram.include_transcript,
      ...(form.telegram.bot_token ? { bot_token: form.telegram.bot_token } : {}),
      ...(form.telegram.clear_bot_token ? { clear_bot_token: true } : {}),
    },
    markdown_export: {
      enabled: form.markdown_export.enabled,
    },
  };
}

function TestResultAlert({ result }: { result: TestBanner | null }) {
  if (!result) return null;
  return (
    <div
      className={`mt-4 rounded-[20px] px-4 py-3 text-xs ${
        result.ok ? 'bg-success-soft text-success' : 'bg-danger-soft text-danger'
      }`}
    >
      <div className="flex items-start gap-2.5">
        {result.ok ? (
          <Check className="mt-0.5 h-4 w-4 shrink-0" />
        ) : (
          <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
        )}
        <div className="min-w-0 space-y-1.5">
          <div className="font-semibold leading-relaxed">{result.detail}</div>
          {result.reply && (
            <div className="rounded-[12px] bg-surface px-3 py-2 font-mono text-[11px] text-ink">
              Ответ модели: {result.reply}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

const INPUT_CLASS =
  'w-full rounded-[14px] border border-line-strong bg-surface px-3.5 py-2.5 text-xs text-ink placeholder:text-ink-muted focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20';

export function SettingsView({
  focusAnchor = null,
  onConsumeFocusAnchor,
  onSettingsSaved,
  onToast,
}: SettingsViewProps) {
  const [serverData, setServerData] = useState<SettingsResponse | null>(null);
  const [form, setForm] = useState<SettingsFormState | null>(null);
  const [dirty, setDirty] = useState(false);

  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  const [testingAsr, setTestingAsr] = useState(false);
  const [asrTestResult, setAsrTestResult] = useState<TestBanner | null>(null);

  const [testingLlm, setTestingLlm] = useState(false);
  const [llmTestResult, setLlmTestResult] = useState<TestBanner | null>(null);

  const [testingTg, setTestingTg] = useState(false);
  const [tgTestResult, setTgTestResult] = useState<TestBanner | null>(null);

  const [showTgHelp, setShowTgHelp] = useState(false);

  const loadSettings = useCallback(async () => {
    setLoading(true);
    setLoadError(null);
    try {
      const data = await api.getSettings();
      setServerData(data);
      setForm(toFormState(data));
      setDirty(false);
    } catch (err) {
      setLoadError(err instanceof ApiError ? err.message : 'Не удалось загрузить настройки');
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadSettings();
  }, [loadSettings]);

  // Smooth-scroll to anchored section when navigating from «Старт и гид»
  useEffect(() => {
    if (!focusAnchor || loading) return;
    const target = document.getElementById(`settings-${focusAnchor}`);
    if (target) {
      target.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }
    onConsumeFocusAnchor?.();
  }, [focusAnchor, loading, onConsumeFocusAnchor]);

  function updateForm(updater: (prev: SettingsFormState) => SettingsFormState) {
    setForm((prev) => (prev ? updater(prev) : prev));
    setDirty(true);
  }

  async function saveSettings(silentToast = false): Promise<boolean> {
    if (!form) return false;
    setSaving(true);
    try {
      const updated = await api.updateSettings(buildUpdatePayload(form));
      setServerData(updated);
      setForm(toFormState(updated));
      setDirty(false);
      onSettingsSaved();
      if (!silentToast) {
        onToast('Настройки сохранены', 'success');
      }
      return true;
    } catch (err) {
      onToast(err instanceof ApiError ? err.message : 'Не удалось сохранить настройки', 'error');
      return false;
    } finally {
      setSaving(false);
    }
  }

  async function runTest(kind: 'asr' | 'llm' | 'telegram') {
    if (dirty) {
      const saved = await saveSettings(true);
      if (!saved) return;
    }

    if (kind === 'asr') {
      setTestingAsr(true);
      setAsrTestResult(null);
      try {
        const res = await api.testAsr();
        setAsrTestResult({ ok: res.ok, detail: res.detail });
      } catch (err) {
        setAsrTestResult({
          ok: false,
          detail: err instanceof ApiError ? err.message : 'Ошибка проверки ASR',
        });
      } finally {
        setTestingAsr(false);
      }
    } else if (kind === 'llm') {
      setTestingLlm(true);
      setLlmTestResult(null);
      try {
        const res = await api.testLlm();
        setLlmTestResult({ ok: res.ok, detail: res.detail, reply: res.reply });
      } catch (err) {
        setLlmTestResult({
          ok: false,
          detail: err instanceof ApiError ? err.message : 'Ошибка проверки LLM',
        });
      } finally {
        setTestingLlm(false);
      }
    } else {
      setTestingTg(true);
      setTgTestResult(null);
      try {
        const res = await api.testTelegram();
        setTgTestResult({ ok: res.ok, detail: res.detail });
      } catch (err) {
        setTgTestResult({
          ok: false,
          detail: err instanceof ApiError ? err.message : 'Ошибка отправки в Telegram',
        });
      } finally {
        setTestingTg(false);
      }
    }
  }

  if (loading && !form) {
    return (
      <div className="mx-auto max-w-4xl px-4 py-10 sm:px-6">
        <div className="flex flex-col items-center justify-center rounded-[28px] bg-subtle py-16 text-xs text-ink-secondary">
          <Loader2 className="mb-2.5 h-5 w-5 animate-spin text-accent" />
          <span>Загружаем настройки…</span>
        </div>
      </div>
    );
  }

  if (loadError || !form || !serverData) {
    return (
      <div className="mx-auto max-w-4xl px-4 py-10 sm:px-6">
        <div className="rounded-[24px] bg-danger-soft p-5 text-sm text-danger">
          <p className="font-medium">{loadError || 'Настройки недоступны.'}</p>
          <button
            type="button"
            onClick={() => void loadSettings()}
            className="mt-3 rounded-full bg-surface px-4 py-2 text-xs font-semibold text-danger transition hover:bg-danger hover:text-white"
          >
            Повторить
          </button>
        </div>
      </div>
    );
  }

  const activeAsrPreset = detectAsrPreset(form.asr.provider, form.asr.base_url);
  const activeLlmPreset = detectLlmPreset(form.llm.provider, form.llm.base_url);

  return (
    <div className="mx-auto max-w-4xl px-4 pb-32 pt-5 sm:px-6 md:pb-24">
      {/* Header */}
      <div className="mb-6 flex flex-wrap items-start justify-between gap-4">
        <div>
          <h1 className="text-[28px] font-semibold tracking-tight text-ink">Настройки</h1>
          <p className="mt-1 text-sm text-ink-secondary">
            Провайдеры транскрибации и саммаризации, доставка в Telegram и экспорт заметок.
          </p>
        </div>

        <button
          type="button"
          disabled={!dirty || saving}
          onClick={() => void saveSettings()}
          className="inline-flex h-11 items-center gap-2 rounded-full bg-accent px-5 text-xs font-medium text-accent-ink transition hover:bg-accent-hover disabled:opacity-45"
        >
          {saving ? (
            <Loader2 className="h-4 w-4 animate-spin" />
          ) : (
            <Save className="h-4 w-4" />
          )}
          <span>{saving ? 'Сохраняем…' : 'Сохранить изменения'}</span>
        </button>
      </div>

      <div className="space-y-5">
        {/* 1. ASR */}
        <section id="settings-asr" className="scroll-mt-20 rounded-[28px] bg-subtle p-5 sm:p-6">
          <div className="mb-4 flex flex-wrap items-start justify-between gap-3">
            <div className="flex items-start gap-3">
              <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-2xl bg-accent-soft text-accent">
                <Mic className="h-5 w-5" />
              </div>
              <div>
                <h2 className="text-base font-semibold text-ink">Транскрибация (ASR)</h2>
                <p className="text-xs text-ink-secondary">
                  Преобразование аудиозаписей в текст. Выберите пресет или свой API.
                </p>
              </div>
            </div>
            <button
              type="button"
              disabled={testingAsr || saving}
              onClick={() => void runTest('asr')}
              className="inline-flex items-center gap-1.5 rounded-full bg-surface px-4 py-2 text-xs font-semibold text-ink transition hover:bg-accent-soft hover:text-on-primary-container disabled:opacity-50"
            >
              {testingAsr ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Zap className="h-3.5 w-3.5 text-accent" />
              )}
              <span>Проверить ASR</span>
            </button>
          </div>

          {/* Presets */}
          <div className="mb-4 flex flex-wrap gap-2">
            {ASR_PRESETS.map((preset) => {
              const selected = activeAsrPreset === preset.id;
              return (
                <button
                  key={preset.id}
                  type="button"
                  title={preset.hint}
                  onClick={() => {
                    setAsrTestResult(null);
                    updateForm((prev) => ({
                      ...prev,
                      asr: {
                        ...prev.asr,
                        provider: preset.provider,
                        base_url: preset.base_url ?? prev.asr.base_url,
                        model: preset.model ?? prev.asr.model,
                      },
                    }));
                  }}
                  className={`rounded-full px-3.5 py-1.5 text-xs font-medium transition ${
                    selected
                      ? 'bg-accent text-accent-ink'
                      : 'bg-surface text-ink-secondary hover:bg-accent-soft hover:text-on-primary-container'
                  }`}
                >
                  {preset.label}
                </button>
              );
            })}
          </div>

          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
            {form.asr.provider === 'faster_whisper' ? (
              <div className="rounded-[18px] bg-surface px-4 py-3 text-xs leading-relaxed text-ink-secondary sm:col-span-2">
                Локальный Faster-Whisper выполняется на самом сервере (
                <code className="font-mono text-ink">int8</code>) — внешний URL и API Key не
                требуются. Размеры моделей: <code className="font-mono text-ink">tiny</code>,{' '}
                <code className="font-mono text-ink">base</code>,{' '}
                <code className="font-mono text-ink">small</code>,{' '}
                <code className="font-mono text-ink">medium</code>,{' '}
                <code className="font-mono text-ink">large-v3</code>.
              </div>
            ) : (
              <div className="space-y-1.5 sm:col-span-2">
                <label className="block text-xs font-semibold text-ink">Base URL</label>
                <input
                  type="url"
                  value={form.asr.base_url}
                  onChange={(e) =>
                    updateForm((prev) => ({
                      ...prev,
                      asr: { ...prev.asr, base_url: e.target.value },
                    }))
                  }
                  placeholder="https://api.openai.com/v1"
                  className={`${INPUT_CLASS} font-mono`}
                />
              </div>
            )}

            <div className="space-y-1.5">
              <label className="block text-xs font-semibold text-ink">Модель</label>
              <input
                type="text"
                value={form.asr.model}
                onChange={(e) =>
                  updateForm((prev) => ({
                    ...prev,
                    asr: { ...prev.asr, model: e.target.value },
                  }))
                }
                placeholder={form.asr.provider === 'faster_whisper' ? 'small' : 'whisper-1'}
                className={`${INPUT_CLASS} font-mono`}
              />
            </div>

            <div className="space-y-1.5">
              <label className="block text-xs font-semibold text-ink">
                Язык <span className="font-normal text-ink-muted">(ISO-код, например ru)</span>
              </label>
              <input
                type="text"
                value={form.asr.language}
                onChange={(e) =>
                  updateForm((prev) => ({
                    ...prev,
                    asr: { ...prev.asr, language: e.target.value },
                  }))
                }
                placeholder="ru (пусто — автоопределение)"
                className={INPUT_CLASS}
              />
            </div>

            {form.asr.provider !== 'faster_whisper' && (
              <div className="sm:col-span-2">
                <SecretInput
                  label="API Key"
                  hasSecret={serverData.asr.has_api_key}
                  preview={serverData.asr.api_key_preview}
                  value={form.asr.api_key}
                  cleared={form.asr.clear_api_key}
                  placeholder="sk-..."
                  onChange={(val) =>
                    updateForm((prev) => ({
                      ...prev,
                      asr: { ...prev.asr, api_key: val, clear_api_key: false },
                    }))
                  }
                  onToggleClear={(clear) =>
                    updateForm((prev) => ({
                      ...prev,
                      asr: { ...prev.asr, clear_api_key: clear, api_key: '' },
                    }))
                  }
                />
              </div>
            )}
          </div>

          <TestResultAlert result={asrTestResult} />
        </section>

        {/* 2. LLM */}
        <section id="settings-llm" className="scroll-mt-20 rounded-[28px] bg-subtle p-5 sm:p-6">
          <div className="mb-4 flex flex-wrap items-start justify-between gap-3">
            <div className="flex items-start gap-3">
              <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-2xl bg-accent-soft text-accent">
                <Sparkles className="h-5 w-5" />
              </div>
              <div>
                <h2 className="text-base font-semibold text-ink">LLM-обработка</h2>
                <p className="text-xs text-ink-secondary">
                  Заголовок, краткая выжимка, теги и список задач поверх расшифровки.
                </p>
              </div>
            </div>
            {form.llm.provider !== 'disabled' && (
              <button
                type="button"
                disabled={testingLlm || saving}
                onClick={() => void runTest('llm')}
                className="inline-flex items-center gap-1.5 rounded-full bg-surface px-4 py-2 text-xs font-semibold text-ink transition hover:bg-accent-soft hover:text-on-primary-container disabled:opacity-50"
              >
                {testingLlm ? (
                  <Loader2 className="h-3.5 w-3.5 animate-spin" />
                ) : (
                  <Zap className="h-3.5 w-3.5 text-accent" />
                )}
                <span>Проверить LLM</span>
              </button>
            )}
          </div>

          {/* LLM presets */}
          <div className="mb-4 flex flex-wrap gap-2">
            {LLM_PRESETS.map((preset) => {
              const selected = activeLlmPreset === preset.id;
              return (
                <button
                  key={preset.id}
                  type="button"
                  title={preset.hint}
                  onClick={() => {
                    setLlmTestResult(null);
                    updateForm((prev) => ({
                      ...prev,
                      llm: {
                        ...prev.llm,
                        provider: preset.provider,
                        base_url: preset.base_url ?? prev.llm.base_url,
                        model: preset.model ?? prev.llm.model,
                      },
                    }));
                  }}
                  className={`rounded-full px-3.5 py-1.5 text-xs font-medium transition ${
                    selected
                      ? 'bg-accent text-accent-ink'
                      : 'bg-surface text-ink-secondary hover:bg-accent-soft hover:text-on-primary-container'
                  }`}
                >
                  {preset.label}
                </button>
              );
            })}
          </div>

          {form.llm.provider === 'disabled' ? (
            <p className="rounded-[18px] bg-surface px-4 py-3 text-xs text-ink-secondary">
              LLM-обработка отключена — заметки сохраняются сразу после транскрибации без вызова
              языковой модели.
            </p>
          ) : (
            <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
              <div className="space-y-1.5">
                <label className="block text-xs font-semibold text-ink">Base URL</label>
                <input
                  type="url"
                  value={form.llm.base_url}
                  onChange={(e) =>
                    updateForm((prev) => ({
                      ...prev,
                      llm: { ...prev.llm, base_url: e.target.value },
                    }))
                  }
                  placeholder="https://api.openai.com/v1"
                  className={`${INPUT_CLASS} font-mono`}
                />
              </div>

              <div className="space-y-1.5">
                <label className="block text-xs font-semibold text-ink">Модель</label>
                <input
                  type="text"
                  value={form.llm.model}
                  onChange={(e) =>
                    updateForm((prev) => ({
                      ...prev,
                      llm: { ...prev.llm, model: e.target.value },
                    }))
                  }
                  placeholder="gpt-4o-mini"
                  className={`${INPUT_CLASS} font-mono`}
                />
              </div>

              <div className="sm:col-span-2">
                <SecretInput
                  label="API Key"
                  hasSecret={serverData.llm.has_api_key}
                  preview={serverData.llm.api_key_preview}
                  value={form.llm.api_key}
                  cleared={form.llm.clear_api_key}
                  placeholder={
                    activeLlmPreset === 'ollama'
                      ? 'Не обязателен для локальной Ollama'
                      : 'sk-...'
                  }
                  onChange={(val) =>
                    updateForm((prev) => ({
                      ...prev,
                      llm: { ...prev.llm, api_key: val, clear_api_key: false },
                    }))
                  }
                  onToggleClear={(clear) =>
                    updateForm((prev) => ({
                      ...prev,
                      llm: { ...prev.llm, clear_api_key: clear, api_key: '' },
                    }))
                  }
                />
              </div>

              <div className="space-y-1.5 sm:col-span-2">
                <div className="flex items-center justify-between">
                  <label className="block text-xs font-semibold text-ink">Системный промпт</label>
                  <span className="font-mono text-[11px] text-ink-muted">
                    {form.llm.system_prompt.length} симв.
                  </span>
                </div>
                <textarea
                  rows={5}
                  value={form.llm.system_prompt}
                  onChange={(e) =>
                    updateForm((prev) => ({
                      ...prev,
                      llm: { ...prev.llm, system_prompt: e.target.value },
                    }))
                  }
                  placeholder="Инструкция для генерации заголовка, выжимки, тегов и списка задач…"
                  className="w-full resize-y rounded-[16px] border border-line-strong bg-surface px-4 py-3 text-xs leading-relaxed text-ink placeholder:text-ink-muted focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20"
                />
              </div>
            </div>
          )}

          <TestResultAlert result={llmTestResult} />
        </section>

        {/* 3. Telegram */}
        <section id="settings-telegram" className="scroll-mt-20 rounded-[28px] bg-subtle p-5 sm:p-6">
          <div className="mb-4 flex flex-wrap items-start justify-between gap-3">
            <div className="flex items-start gap-3">
              <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-2xl bg-accent-soft text-accent">
                <Send className="h-5 w-5" />
              </div>
              <div>
                <h2 className="text-base font-semibold text-ink">Telegram-уведомления</h2>
                <p className="text-xs text-ink-secondary">
                  Мгновенная отправка готовых заметок в личный чат или канал.
                </p>
              </div>
            </div>
            <button
              type="button"
              disabled={testingTg || saving}
              onClick={() => void runTest('telegram')}
              className="inline-flex items-center gap-1.5 rounded-full bg-surface px-4 py-2 text-xs font-semibold text-ink transition hover:bg-accent-soft hover:text-on-primary-container disabled:opacity-50"
            >
              {testingTg ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Send className="h-3.5 w-3.5 text-accent" />
              )}
              <span>Отправить тест в Telegram</span>
            </button>
          </div>

          <div className="space-y-4">
            <div className="rounded-[20px] bg-surface p-4">
              <Toggle
                checked={form.telegram.enabled}
                onChange={(checked) =>
                  updateForm((prev) => ({
                    ...prev,
                    telegram: { ...prev.telegram, enabled: checked },
                  }))
                }
                label="Включить отправку в Telegram"
                description="После завершения обработки бот пришлёт заголовок, краткую выжимку и задачи."
              />
            </div>

            <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
              <div className="sm:col-span-2">
                <SecretInput
                  label="Bot Token"
                  hasSecret={serverData.telegram.has_bot_token}
                  preview={serverData.telegram.bot_token_preview}
                  value={form.telegram.bot_token}
                  cleared={form.telegram.clear_bot_token}
                  placeholder="123456789:AAH..."
                  onChange={(val) =>
                    updateForm((prev) => ({
                      ...prev,
                      telegram: { ...prev.telegram, bot_token: val, clear_bot_token: false },
                    }))
                  }
                  onToggleClear={(clear) =>
                    updateForm((prev) => ({
                      ...prev,
                      telegram: { ...prev.telegram, clear_bot_token: clear, bot_token: '' },
                    }))
                  }
                />
              </div>

              <div className="space-y-1.5">
                <label className="block text-xs font-semibold text-ink">Chat ID</label>
                <input
                  type="text"
                  value={form.telegram.chat_id}
                  onChange={(e) =>
                    updateForm((prev) => ({
                      ...prev,
                      telegram: { ...prev.telegram, chat_id: e.target.value },
                    }))
                  }
                  placeholder="Например: 123456789 или -100..."
                  className={`${INPUT_CLASS} font-mono placeholder:font-sans`}
                />
              </div>

              <div className="flex items-end">
                <div className="w-full rounded-[16px] bg-surface px-4 py-2.5">
                  <Toggle
                    checked={form.telegram.include_transcript}
                    onChange={(checked) =>
                      updateForm((prev) => ({
                        ...prev,
                        telegram: { ...prev.telegram, include_transcript: checked },
                      }))
                    }
                    label="Полная расшифровка"
                  />
                </div>
              </div>
            </div>

            {/* BotFather mini-guide */}
            <div className="rounded-[20px] bg-surface px-4 py-3">
              <button
                type="button"
                onClick={() => setShowTgHelp((v) => !v)}
                className="flex w-full items-center justify-between text-left text-xs font-semibold text-ink"
              >
                <span className="inline-flex items-center gap-2">
                  <HelpCircle className="h-4 w-4 text-accent" />
                  Как создать бота в @BotFather и узнать Chat ID
                </span>
                <span className="rounded-full bg-subtle px-2.5 py-0.5 text-[11px] font-medium text-ink-secondary">
                  {showTgHelp ? 'Скрыть' : 'Показать'}
                </span>
              </button>
              {showTgHelp && (
                <ol className="mt-3 list-decimal space-y-1.5 pl-4 text-xs leading-relaxed text-ink-secondary">
                  <li>
                    Откройте <code className="font-mono text-ink">@BotFather</code> в Telegram,
                    отправьте <code className="font-mono text-ink">/newbot</code> и скопируйте
                    полученный Bot Token.
                  </li>
                  <li>
                    Найдите созданного бота по его username и нажмите <strong>Start</strong> (иначе
                    бот не сможет писать вам первым).
                  </li>
                  <li>
                    Узнайте свой <code className="font-mono text-ink">Chat ID</code> через{' '}
                    <code className="font-mono text-ink">@userinfobot</code> или добавив бота в
                    приватный канал и указав ID вида <code className="font-mono text-ink">-100…</code>.
                  </li>
                </ol>
              )}
            </div>
          </div>

          <TestResultAlert result={tgTestResult} />
        </section>

        {/* 4. Markdown Export */}
        <section id="settings-export" className="scroll-mt-20 rounded-[28px] bg-subtle p-5 sm:p-6">
          <div className="mb-4 flex flex-wrap items-start justify-between gap-3">
            <div className="flex items-start gap-3">
              <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-2xl bg-accent-soft text-accent">
                <FileArchive className="h-5 w-5" />
              </div>
              <div>
                <h2 className="text-base font-semibold text-ink">Экспорт в Markdown</h2>
                <p className="text-xs text-ink-secondary">
                  Совместимый с Obsidian формат с YAML frontmatter (дата, теги, устройство).
                </p>
              </div>
            </div>
            <a
              href="/api/ui/export.zip"
              download
              className="inline-flex items-center gap-1.5 rounded-full bg-accent-soft px-4 py-2 text-xs font-semibold text-on-primary-container transition hover:bg-accent-soft-hover"
            >
              <Download className="h-3.5 w-3.5" />
              <span>Скачать архив (.zip)</span>
            </a>
          </div>

          <div className="space-y-3">
            <div className="rounded-[20px] bg-surface p-4">
              <Toggle
                checked={form.markdown_export.enabled}
                onChange={(checked) =>
                  updateForm((prev) => ({
                    ...prev,
                    markdown_export: { ...prev.markdown_export, enabled: checked },
                  }))
                }
                label="Автоматически экспортировать заметки в .md"
                description="Каждая обработанная заметка дублируется в виде Markdown-файла на сервере."
              />
            </div>

            <div className="flex flex-wrap items-center justify-between gap-2 rounded-[18px] bg-surface px-4 py-3 text-xs">
              <span className="inline-flex items-center gap-2 text-ink-secondary">
                <FolderOpen className="h-4 w-4 text-accent" />
                Каталог экспорта на сервере
              </span>
              <code className="font-mono font-medium text-ink">
                {form.markdown_export.export_dir || '/data/exports'}
              </code>
            </div>
          </div>
        </section>

        {/* 5. Server */}
        <section id="settings-server" className="scroll-mt-20 rounded-[28px] bg-subtle p-5 sm:p-6">
          <div className="mb-4 flex items-start gap-3">
            <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-2xl bg-accent-soft text-accent">
              <Globe className="h-5 w-5" />
            </div>
            <div>
              <h2 className="text-base font-semibold text-ink">Параметры сервера</h2>
              <p className="text-xs text-ink-secondary">
                Внешний адрес для генерации <code className="font-mono">config.json</code> и
                часовой пояс для дат экспорта.
              </p>
            </div>
          </div>

          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
            <div className="space-y-1.5">
              <label className="block text-xs font-semibold text-ink">
                Публичный URL (<code className="font-mono font-normal">public_url</code>)
              </label>
              <input
                type="url"
                value={form.public_url}
                onChange={(e) =>
                  updateForm((prev) => ({ ...prev, public_url: e.target.value }))
                }
                placeholder="https://notes.example.org"
                className={`${INPUT_CLASS} font-mono`}
              />
            </div>

            <div className="space-y-1.5">
              <label className="block text-xs font-semibold text-ink">
                Часовой пояс (<code className="font-mono font-normal">timezone</code>)
              </label>
              <input
                type="text"
                list="common-timezones"
                value={form.timezone}
                onChange={(e) =>
                  updateForm((prev) => ({ ...prev, timezone: e.target.value }))
                }
                placeholder="Europe/Moscow"
                className={`${INPUT_CLASS} font-mono`}
              />
              <datalist id="common-timezones">
                {COMMON_TIMEZONES.map((tz) => (
                  <option key={tz} value={tz} />
                ))}
              </datalist>
            </div>
          </div>
        </section>
      </div>

      {/* Floating M3 unsaved changes pill bar */}
      {dirty && (
        <div className="fixed bottom-20 left-1/2 z-30 flex w-[calc(100%-2rem)] max-w-xl -translate-x-1/2 items-center justify-between gap-3 rounded-full bg-accent-soft px-5 py-2.5 text-on-primary-container shadow-xl md:bottom-5">
          <span className="text-xs font-semibold">Есть несохранённые изменения</span>
          <div className="flex items-center gap-2">
            <button
              type="button"
              disabled={saving}
              onClick={() => {
                setForm(toFormState(serverData));
                setDirty(false);
              }}
              className="inline-flex items-center gap-1 rounded-full bg-surface px-3.5 py-2 text-xs font-medium text-ink transition hover:bg-hover"
            >
              <RotateCcw className="h-3.5 w-3.5" />
              <span>Сбросить</span>
            </button>
            <button
              type="button"
              disabled={saving}
              onClick={() => void saveSettings()}
              className="inline-flex items-center gap-1.5 rounded-full bg-accent px-4 py-2 text-xs font-medium text-accent-ink transition hover:bg-accent-hover disabled:opacity-60"
            >
              {saving ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Save className="h-3.5 w-3.5" />
              )}
              <span>Сохранить</span>
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
