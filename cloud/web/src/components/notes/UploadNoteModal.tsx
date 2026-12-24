import { useRef, useState, type DragEvent, type FormEvent } from 'react';
import { AlertTriangle, AudioLines, FileText, Loader2, Upload, X } from 'lucide-react';
import { api, ApiError } from '../../api/client';
import type { NoteDetail } from '../../api/types';
import { formatBytes } from '../../utils/format';
import { Modal } from '../ui/Modal';

const MAX_UPLOAD_BYTES = 33554432; // 32 MiB per docs/protocol.md

interface UploadNoteModalProps {
  open: boolean;
  onClose: () => void;
  onCreated: (note: NoteDetail) => void;
}

export function UploadNoteModal({ open, onClose, onCreated }: UploadNoteModalProps) {
  const [mode, setMode] = useState<'audio' | 'text'>('audio');
  const [title, setTitle] = useState('');
  const [file, setFile] = useState<File | null>(null);
  const [text, setText] = useState('');
  const [dragging, setDragging] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  function reset() {
    setTitle('');
    setFile(null);
    setText('');
    setError(null);
    setDragging(false);
  }

  function handleClose() {
    if (submitting) return;
    reset();
    onClose();
  }

  function selectFile(candidate: File | null) {
    setError(null);
    if (!candidate) {
      setFile(null);
      return;
    }
    if (candidate.size === 0) {
      setError('Выбранный файл пуст.');
      return;
    }
    if (candidate.size > MAX_UPLOAD_BYTES) {
      setError(`Файл слишком большой (${formatBytes(candidate.size)}). Максимум — 32 МБ.`);
      return;
    }
    setFile(candidate);
  }

  function handleDrop(e: DragEvent<HTMLDivElement>) {
    e.preventDefault();
    setDragging(false);
    const dropped = e.dataTransfer.files?.[0] ?? null;
    selectFile(dropped);
  }

  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    setError(null);

    if (mode === 'audio' && !file) {
      setError('Выберите аудиофайл для загрузки.');
      return;
    }
    if (mode === 'text' && !text.trim()) {
      setError('Введите текст заметки.');
      return;
    }

    setSubmitting(true);
    try {
      const created = await api.uploadNote(
        mode === 'audio'
          ? { file: file ?? undefined, title }
          : { text: text.trim(), title },
      );
      reset();
      onCreated(created);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Не удалось загрузить заметку.');
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <Modal
      open={open}
      onClose={handleClose}
      title="Новая заметка"
      subtitle="Загрузите аудиозапись на расшифровку или добавьте текст напрямую"
    >
      <form onSubmit={handleSubmit} className="space-y-4">
        {/* M3 Segmented Pill Switcher */}
        <div className="grid grid-cols-2 gap-1.5 rounded-full bg-subtle p-1">
          <button
            type="button"
            onClick={() => {
              setMode('audio');
              setError(null);
            }}
            className={`inline-flex items-center justify-center gap-2 rounded-full py-2.5 text-xs font-semibold transition ${
              mode === 'audio'
                ? 'bg-accent-soft text-on-primary-container'
                : 'text-ink-secondary hover:text-ink'
            }`}
          >
            <AudioLines className="h-4 w-4" />
            <span>Аудиофайл</span>
          </button>
          <button
            type="button"
            onClick={() => {
              setMode('text');
              setError(null);
            }}
            className={`inline-flex items-center justify-center gap-2 rounded-full py-2.5 text-xs font-semibold transition ${
              mode === 'text'
                ? 'bg-accent-soft text-on-primary-container'
                : 'text-ink-secondary hover:text-ink'
            }`}
          >
            <FileText className="h-4 w-4" />
            <span>Текст</span>
          </button>
        </div>

        {/* Optional title */}
        <div className="space-y-1.5">
          <label htmlFor="upload-title" className="block text-xs font-semibold text-ink">
            Заголовок <span className="font-normal text-ink-muted">(необязательно)</span>
          </label>
          <input
            id="upload-title"
            type="text"
            value={title}
            onChange={(e) => setTitle(e.target.value)}
            placeholder="Если оставить пустым — сгенерируется автоматически"
            className="w-full rounded-[14px] border border-line-strong bg-surface px-4 py-2.5 text-sm text-ink placeholder:text-ink-muted focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20"
          />
        </div>

        {mode === 'audio' ? (
          <div>
            <input
              ref={fileInputRef}
              type="file"
              accept=".wav,.ogg,.opus,.mp3,.m4a,.aac,.webm,.flac,audio/*"
              onChange={(e) => selectFile(e.target.files?.[0] ?? null)}
              className="hidden"
            />

            {file ? (
              <div className="flex items-center justify-between gap-3 rounded-[20px] bg-accent-soft px-4 py-3.5 text-on-primary-container">
                <div className="flex min-w-0 items-center gap-3">
                  <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full bg-surface text-accent">
                    <AudioLines className="h-5 w-5" />
                  </div>
                  <div className="min-w-0">
                    <div className="truncate text-sm font-semibold">{file.name}</div>
                    <div className="font-mono text-xs opacity-75">{formatBytes(file.size)}</div>
                  </div>
                </div>
                <button
                  type="button"
                  onClick={() => {
                    setFile(null);
                    if (fileInputRef.current) fileInputRef.current.value = '';
                  }}
                  aria-label="Убрать файл"
                  className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-surface/80 text-ink transition hover:bg-surface"
                >
                  <X className="h-4 w-4" />
                </button>
              </div>
            ) : (
              <div
                onDragOver={(e) => {
                  e.preventDefault();
                  setDragging(true);
                }}
                onDragLeave={() => setDragging(false)}
                onDrop={handleDrop}
                onClick={() => fileInputRef.current?.click()}
                className={`flex cursor-pointer flex-col items-center justify-center rounded-[24px] border-2 border-dashed px-5 py-9 text-center transition ${
                  dragging
                    ? 'border-accent bg-accent-soft/75'
                    : 'border-line-strong bg-subtle hover:border-accent/60 hover:bg-hover/70'
                }`}
              >
                <div className="mb-3 flex h-12 w-12 items-center justify-center rounded-full bg-accent-soft text-accent">
                  <Upload className="h-5 w-5" />
                </div>
                <p className="text-sm font-semibold text-ink">
                  Перетащите аудиофайл сюда или нажмите для выбора
                </p>
                <p className="mt-1 text-xs text-ink-secondary">
                  WAV, OGG, Opus, MP3, M4A, WebM, FLAC · до 32 МБ
                </p>
              </div>
            )}
          </div>
        ) : (
          <div className="space-y-1.5">
            <label htmlFor="upload-text" className="block text-xs font-semibold text-ink">
              Текст заметки
            </label>
            <textarea
              id="upload-text"
              rows={7}
              value={text}
              onChange={(e) => setText(e.target.value)}
              placeholder="Напишите или вставьте текст — если подключён LLM, облако сделает краткую выжимку, теги и список задач…"
              className="w-full resize-y rounded-[16px] border border-line-strong bg-surface px-4 py-3 text-sm leading-relaxed text-ink placeholder:text-ink-muted focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20"
            />
          </div>
        )}

        {error && (
          <div className="flex items-start gap-2.5 rounded-[18px] bg-danger-soft px-4 py-3 text-xs font-medium text-danger">
            <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
            <span>{error}</span>
          </div>
        )}

        <div className="flex items-center justify-end gap-2 pt-2">
          <button
            type="button"
            onClick={handleClose}
            disabled={submitting}
            className="rounded-full bg-subtle px-5 py-2.5 text-xs font-medium text-ink transition hover:bg-hover disabled:opacity-50"
          >
            Отмена
          </button>
          <button
            type="submit"
            disabled={submitting}
            className="inline-flex items-center gap-2 rounded-full bg-accent px-5 py-2.5 text-xs font-medium text-accent-ink transition hover:bg-accent-hover disabled:opacity-60"
          >
            {submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <span>{submitting ? 'Отправляем…' : 'Отправить в обработку'}</span>
          </button>
        </div>
      </form>
    </Modal>
  );
}
