import type { AsrProvider, LlmProvider, NoteInputType, NoteStatus } from '../api/types';

export const PROCESSING_STATUSES: ReadonlySet<NoteStatus> = new Set([
  'queued',
  'transcribing',
  'summarizing',
]);

export function isProcessingStatus(status: NoteStatus): boolean {
  return PROCESSING_STATUSES.has(status);
}

export const STATUS_META: Record<
  NoteStatus,
  { label: string; shortLabel: string; tone: 'neutral' | 'active' | 'success' | 'danger' }
> = {
  queued: { label: 'В очереди', shortLabel: 'В очереди', tone: 'neutral' },
  transcribing: { label: 'Расшифровка', shortLabel: 'Расшифровка', tone: 'active' },
  summarizing: { label: 'Саммари', shortLabel: 'Саммари', tone: 'active' },
  ready: { label: 'Готово', shortLabel: 'Готово', tone: 'success' },
  failed: { label: 'Ошибка', shortLabel: 'Ошибка', tone: 'danger' },
};

export const INPUT_TYPE_LABELS: Record<NoteInputType, string> = {
  note: 'Голосовая',
  text: 'Текст',
  meeting: 'Встреча',
};

export interface AsrPreset {
  id: string;
  label: string;
  hint: string;
  provider: AsrProvider;
  base_url?: string;
  model?: string;
  requiresKey: boolean;
}

export const ASR_PRESETS: AsrPreset[] = [
  {
    id: 'openai',
    label: 'OpenAI Whisper',
    hint: 'Стабильная транскрибация через OpenAI API',
    provider: 'openai_compatible',
    base_url: 'https://api.openai.com/v1',
    model: 'whisper-1',
    requiresKey: true,
  },
  {
    id: 'groq',
    label: 'Groq Whisper',
    hint: 'Очень быстрый Whisper v3 Turbo',
    provider: 'openai_compatible',
    base_url: 'https://api.groq.com/openai/v1',
    model: 'whisper-large-v3-turbo',
    requiresKey: true,
  },
  {
    id: 'openrouter_scribe',
    label: 'OpenRouter · ElevenLabs Scribe v2',
    hint: 'Высокое качество русского через OpenRouter',
    provider: 'openrouter',
    base_url: 'https://openrouter.ai/api/v1',
    model: 'elevenlabs/scribe-v2',
    requiresKey: true,
  },
  {
    id: 'faster_whisper',
    label: 'Local Faster-Whisper',
    hint: 'Локальная модель прямо на сервере без отправки аудио наружу',
    provider: 'faster_whisper',
    model: 'small',
    requiresKey: false,
  },
  {
    id: 'custom',
    label: 'Свой OpenAI-совместимый',
    hint: 'Произвольный endpoint с /audio/transcriptions',
    provider: 'openai_compatible',
    requiresKey: true,
  },
];

export function detectAsrPreset(provider: AsrProvider, baseUrl: string): string {
  const url = baseUrl.trim().toLowerCase();
  if (provider === 'faster_whisper') return 'faster_whisper';
  if (provider === 'openrouter') return 'openrouter_scribe';
  if (url.includes('api.openai.com')) return 'openai';
  if (url.includes('api.groq.com')) return 'groq';
  return 'custom';
}

export interface LlmPreset {
  id: string;
  label: string;
  hint: string;
  provider: LlmProvider;
  base_url?: string;
  model?: string;
  requiresKey: boolean;
}

export const LLM_PRESETS: LlmPreset[] = [
  {
    id: 'disabled',
    label: 'Отключено (только транскрипт)',
    hint: 'Сохранять только расшифровку без вызова LLM',
    provider: 'disabled',
    requiresKey: false,
  },
  {
    id: 'openai',
    label: 'OpenAI',
    hint: 'Модели GPT-4o / GPT-4o-mini',
    provider: 'openai_compatible',
    base_url: 'https://api.openai.com/v1',
    model: 'gpt-4o-mini',
    requiresKey: true,
  },
  {
    id: 'openrouter',
    label: 'OpenRouter',
    hint: 'Единый ключ для десятков моделей',
    provider: 'openai_compatible',
    base_url: 'https://openrouter.ai/api/v1',
    model: 'openai/gpt-4o-mini',
    requiresKey: true,
  },
  {
    id: 'anthropic',
    label: 'Anthropic Claude',
    hint: 'Нативный Messages API Anthropic',
    provider: 'anthropic',
    base_url: 'https://api.anthropic.com/v1',
    model: 'claude-3-5-haiku-latest',
    requiresKey: true,
  },
  {
    id: 'ollama',
    label: 'Ollama (локально)',
    hint: 'Полностью локальная обработка без облачных API',
    provider: 'openai_compatible',
    base_url: 'http://host.docker.internal:11434/v1',
    model: 'qwen2.5:7b',
    requiresKey: false,
  },
  {
    id: 'custom',
    label: 'Свой OpenAI-совместимый',
    hint: 'Произвольный endpoint с /chat/completions',
    provider: 'openai_compatible',
    requiresKey: true,
  },
];

export function detectLlmPreset(provider: LlmProvider, baseUrl: string): string {
  if (provider === 'disabled') return 'disabled';
  if (provider === 'anthropic') return 'anthropic';
  const url = baseUrl.trim().toLowerCase();
  if (url.includes('api.openai.com')) return 'openai';
  if (url.includes('openrouter.ai')) return 'openrouter';
  if (url.includes('11434') || url.includes('ollama')) return 'ollama';
  return 'custom';
}

export const DEVICE_SCOPES = [
  { id: 'ingest:note', label: 'Голосовые заметки', desc: 'Отправка аудио в /ingest и /v1/notes' },
  { id: 'ingest:text', label: 'Текстовые заметки', desc: 'Отправка текста в /ingest' },
  { id: 'ingest:meeting', label: 'Встречи', desc: 'Сегментированная запись встреч' },
  { id: 'status:read', label: 'Чтение статуса', desc: 'Проверка статуса обработки заметок' },
] as const;

export const COMMON_TIMEZONES = [
  'Europe/Moscow',
  'UTC',
  'Europe/Kaliningrad',
  'Europe/Samara',
  'Asia/Yekaterinburg',
  'Asia/Novosibirsk',
  'Asia/Vladivostok',
  'Europe/Berlin',
  'Europe/London',
  'Asia/Dubai',
  'Asia/Tbilisi',
  'Asia/Almaty',
  'America/New_York',
] as const;
