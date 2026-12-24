import type {
  AuthActionResponse,
  AuthStatus,
  CreateDeviceRequest,
  CreateDeviceResponse,
  DevicesListResponse,
  DownloadsResponse,
  NoteDetail,
  NotePatchRequest,
  NotesListResponse,
  NotesQuery,
  ReprocessResponse,
  SettingsResponse,
  SettingsUpdateRequest,
  TestLlmResponse,
  TestServiceResponse,
} from './types';

export class ApiError extends Error {
  status: number;
  payload: unknown;

  constructor(message: string, status: number, payload?: unknown) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.payload = payload;
  }
}

let unauthorizedHandler: (() => void) | null = null;

export function setUnauthorizedHandler(handler: (() => void) | null): void {
  unauthorizedHandler = handler;
}

function extractErrorMessage(payload: unknown, fallback: string): string {
  if (!payload || typeof payload !== 'object') {
    return fallback;
  }
  const obj = payload as Record<string, unknown>;
  if (typeof obj.error === 'string' && obj.error.trim()) {
    return obj.error;
  }
  if (typeof obj.detail === 'string' && obj.detail.trim()) {
    return obj.detail;
  }
  if (Array.isArray(obj.detail) && obj.detail.length > 0) {
    const first = obj.detail[0] as Record<string, unknown> | undefined;
    if (first && typeof first.msg === 'string') {
      return first.msg;
    }
  }
  if (typeof obj.message === 'string' && obj.message.trim()) {
    return obj.message;
  }
  return fallback;
}

const MUTATING_METHODS = new Set(['POST', 'PUT', 'PATCH', 'DELETE']);

interface RequestOptions {
  method?: string;
  body?: unknown;
  formData?: FormData;
  signal?: AbortSignal;
  suppressUnauthorizedEvent?: boolean;
}

async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const method = (options.method ?? 'GET').toUpperCase();
  const headers: Record<string, string> = {
    Accept: 'application/json',
  };

  if (MUTATING_METHODS.has(method)) {
    headers['X-Requested-With'] = 'KungurUI';
  }

  let body: BodyInit | undefined;
  if (options.formData) {
    body = options.formData;
  } else if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(options.body);
  }

  let res: Response;
  try {
    res = await fetch(path, {
      method,
      headers,
      body,
      credentials: 'same-origin',
      signal: options.signal,
    });
  } catch (err) {
    if (err instanceof DOMException && err.name === 'AbortError') {
      throw err;
    }
    throw new ApiError('Не удалось подключиться к серверу KungurAI', 0);
  }

  const contentType = res.headers.get('content-type') ?? '';
  let payload: unknown = null;
  if (contentType.includes('application/json')) {
    try {
      payload = await res.json();
    } catch {
      payload = null;
    }
  } else {
    try {
      const text = await res.text();
      payload = text ? { detail: text } : null;
    } catch {
      payload = null;
    }
  }

  if (!res.ok) {
    if (res.status === 401 && !options.suppressUnauthorizedEvent && unauthorizedHandler) {
      unauthorizedHandler();
    }
    const fallback =
      res.status === 401
        ? 'Сессия истекла. Войдите снова.'
        : res.status === 413
          ? 'Файл превышает максимальный размер 32 МБ.'
          : `Ошибка сервера (${res.status})`;
    const rawMessage = extractErrorMessage(payload, fallback);
    const localized =
      res.status === 409 && rawMessage.toLowerCase() === 'busy'
        ? 'Заметка сейчас обрабатывается — попробуйте через пару секунд.'
        : rawMessage;
    throw new ApiError(localized, res.status, payload);
  }

  return payload as T;
}

export const api = {
  // Auth
  getAuthStatus(): Promise<AuthStatus> {
    return request<AuthStatus>('/api/ui/auth/status', {
      suppressUnauthorizedEvent: true,
    });
  },

  setup(username: string, password: string): Promise<AuthActionResponse> {
    return request<AuthActionResponse>('/api/ui/auth/setup', {
      method: 'POST',
      body: { username, password },
      suppressUnauthorizedEvent: true,
    });
  },

  login(username: string, password: string): Promise<AuthActionResponse> {
    return request<AuthActionResponse>('/api/ui/auth/login', {
      method: 'POST',
      body: { username, password },
      suppressUnauthorizedEvent: true,
    });
  },

  logout(): Promise<{ ok: boolean }> {
    return request<{ ok: boolean }>('/api/ui/auth/logout', {
      method: 'POST',
      suppressUnauthorizedEvent: true,
    });
  },

  // Notes
  listNotes(query: NotesQuery = {}, signal?: AbortSignal): Promise<NotesListResponse> {
    const params = new URLSearchParams();
    if (query.q && query.q.trim()) params.set('q', query.q.trim());
    if (query.tag && query.tag.trim()) params.set('tag', query.tag.trim());
    if (query.status) params.set('status', query.status);
    if (query.limit !== undefined) params.set('limit', String(query.limit));
    if (query.offset !== undefined) params.set('offset', String(query.offset));
    const qs = params.toString();
    return request<NotesListResponse>(`/api/ui/notes${qs ? `?${qs}` : ''}`, { signal });
  },

  getNote(id: string, signal?: AbortSignal): Promise<NoteDetail> {
    return request<NoteDetail>(`/api/ui/notes/${encodeURIComponent(id)}`, { signal });
  },

  uploadNote(payload: { file?: File; text?: string; title?: string }): Promise<NoteDetail> {
    const formData = new FormData();
    if (payload.file) {
      formData.append('file', payload.file);
    }
    if (payload.text !== undefined) {
      formData.append('text', payload.text);
    }
    if (payload.title && payload.title.trim()) {
      formData.append('title', payload.title.trim());
    }
    return request<NoteDetail>('/api/ui/notes/upload', {
      method: 'POST',
      formData,
    });
  },

  patchNote(id: string, patch: NotePatchRequest): Promise<NoteDetail> {
    return request<NoteDetail>(`/api/ui/notes/${encodeURIComponent(id)}`, {
      method: 'PATCH',
      body: patch,
    });
  },

  deleteNote(id: string): Promise<{ ok: boolean }> {
    return request<{ ok: boolean }>(`/api/ui/notes/${encodeURIComponent(id)}`, {
      method: 'DELETE',
    });
  },

  reprocessNote(id: string, stage: 'all' | 'llm'): Promise<ReprocessResponse> {
    return request<ReprocessResponse>(`/api/ui/notes/${encodeURIComponent(id)}/reprocess`, {
      method: 'POST',
      body: { stage },
    });
  },

  // Devices
  listDevices(): Promise<DevicesListResponse> {
    return request<DevicesListResponse>('/api/ui/devices');
  },

  createDevice(payload: CreateDeviceRequest): Promise<CreateDeviceResponse> {
    return request<CreateDeviceResponse>('/api/ui/devices', {
      method: 'POST',
      body: payload,
    });
  },

  renameDevice(id: string, name: string): Promise<{ ok: boolean }> {
    return request<{ ok: boolean }>(`/api/ui/devices/${encodeURIComponent(id)}`, {
      method: 'PATCH',
      body: { name },
    });
  },

  revokeDevice(id: string): Promise<{ ok: boolean }> {
    return request<{ ok: boolean }>(`/api/ui/devices/${encodeURIComponent(id)}`, {
      method: 'DELETE',
    });
  },

  // Settings
  getSettings(): Promise<SettingsResponse> {
    return request<SettingsResponse>('/api/ui/settings');
  },

  updateSettings(payload: SettingsUpdateRequest): Promise<SettingsResponse> {
    return request<SettingsResponse>('/api/ui/settings', {
      method: 'PUT',
      body: payload,
    });
  },

  testAsr(): Promise<TestServiceResponse> {
    return request<TestServiceResponse>('/api/ui/settings/test-asr', {
      method: 'POST',
    });
  },

  testLlm(): Promise<TestLlmResponse> {
    return request<TestLlmResponse>('/api/ui/settings/test-llm', {
      method: 'POST',
    });
  },

  testTelegram(): Promise<TestServiceResponse> {
    return request<TestServiceResponse>('/api/ui/settings/test-telegram', {
      method: 'POST',
    });
  },

  // Downloads
  getDownloads(): Promise<DownloadsResponse> {
    return request<DownloadsResponse>('/api/ui/downloads');
  },
};
