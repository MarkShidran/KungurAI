export interface AuthStatus {
  initialized: boolean;
  authenticated: boolean;
  username: string | null;
}

export interface AuthActionResponse {
  ok: boolean;
  username?: string;
}

export type NoteStatus =
  | 'queued'
  | 'transcribing'
  | 'summarizing'
  | 'ready'
  | 'failed';

export type NoteInputType = 'note' | 'text' | 'meeting';

export interface ActionItem {
  text: string;
  done: boolean;
}

export interface NoteSummary {
  id: string;
  title: string;
  summary: string;
  preview?: string;
  tags: string[];
  status: NoteStatus;
  input_type: NoteInputType;
  duration_sec: number | null;
  created_at: string;
  recorded_at: string | null;
  device_name: string | null;
  has_audio: boolean;
  error_message: string | null;
}

export interface NoteDetail extends NoteSummary {
  transcript: string | null;
  action_items: ActionItem[];
  audio_url: string | null;
  markdown_url: string;
  asr_provider: string | null;
  asr_model: string | null;
  llm_provider: string | null;
  llm_model: string | null;
  telegram_sent: boolean;
  markdown_exported: boolean;
}

export interface NotesListResponse {
  total: number;
  tags: string[];
  items: NoteSummary[];
}

export interface NotesQuery {
  q?: string;
  tag?: string;
  status?: NoteStatus | '';
  limit?: number;
  offset?: number;
}

export interface NotePatchRequest {
  title?: string;
  summary?: string;
  tags?: string[];
  action_items?: ActionItem[];
  transcript?: string;
}

export interface ReprocessResponse {
  ok: boolean;
  status: NoteStatus;
}

export interface DeviceItem {
  id: string;
  name: string;
  scopes: string[];
  created_at: string;
  last_used_at: string | null;
  expires_at: string | null;
  revoked: boolean;
}

export interface DevicesListResponse {
  items: DeviceItem[];
}

export interface CreateDeviceRequest {
  name: string;
  scopes?: string[];
  expires_days?: number;
}

export interface CapsuleConfigSnippet {
  wifi: Array<{ ssid: string; password: string }>;
  server_url: string;
  api_key: string;
  tz_offset_min: number;
  max_note_minutes: number;
  sound: boolean;
  led_brightness: number;
  sync_after_record: boolean;
  sync_hours: number[];
  ble_enabled: boolean;
  [key: string]: unknown;
}

export interface CreateDeviceResponse {
  device: DeviceItem;
  token: string;
  config_snippet: CapsuleConfigSnippet;
}

export type AsrProvider = 'openai_compatible' | 'openrouter' | 'faster_whisper';
export type LlmProvider = 'disabled' | 'openai_compatible' | 'anthropic';

export interface AsrSettings {
  provider: AsrProvider;
  base_url: string;
  model: string;
  language: string;
  has_api_key: boolean;
  api_key_preview: string;
}

export interface LlmSettings {
  provider: LlmProvider;
  base_url: string;
  model: string;
  system_prompt: string;
  has_api_key: boolean;
  api_key_preview: string;
}

export interface TelegramSettings {
  enabled: boolean;
  chat_id: string;
  include_transcript: boolean;
  has_bot_token: boolean;
  bot_token_preview: string;
}

export interface MarkdownExportSettings {
  enabled: boolean;
  export_dir: string;
}

export interface SettingsResponse {
  public_url: string;
  timezone: string;
  asr: AsrSettings;
  llm: LlmSettings;
  telegram: TelegramSettings;
  markdown_export: MarkdownExportSettings;
}

export interface SettingsUpdateRequest {
  public_url: string;
  timezone: string;
  asr: {
    provider: AsrProvider;
    base_url: string;
    model: string;
    language: string;
    api_key?: string;
    clear_api_key?: boolean;
  };
  llm: {
    provider: LlmProvider;
    base_url: string;
    model: string;
    system_prompt: string;
    api_key?: string;
    clear_api_key?: boolean;
  };
  telegram: {
    enabled: boolean;
    chat_id: string;
    include_transcript: boolean;
    bot_token?: string;
    clear_bot_token?: boolean;
  };
  markdown_export: {
    enabled: boolean;
  };
}

export interface TestServiceResponse {
  ok: boolean;
  detail: string;
}

export interface TestLlmResponse extends TestServiceResponse {
  reply: string | null;
}

export interface AndroidApkInfo {
  available: boolean;
  filename: string;
  version: string | null;
  size_bytes: number | null;
  sha256: string | null;
  download_url: string;
}

export interface DownloadsResponse {
  android_apk: AndroidApkInfo;
}
