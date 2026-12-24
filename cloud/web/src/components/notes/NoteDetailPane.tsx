import { useEffect, useRef, useState } from 'react';
import {
  AlertTriangle,
  AlignLeft,
  ArrowLeft,
  Check,
  ChevronDown,
  ChevronRight,
  Copy,
  Download,
  ListTodo,
  Loader2,
  MoreHorizontal,
  Pencil,
  RefreshCw,
  Trash2,
} from 'lucide-react';
import { api, ApiError } from '../../api/client';
import type { ActionItem, NoteDetail } from '../../api/types';
import {
  copyToClipboard,
  countWords,
  formatCompactDate,
  formatDuration,
} from '../../utils/format';
import { isProcessingStatus } from '../../utils/presets';
import { StatusBadge } from '../ui/Badge';
import { ConfirmDialog } from '../ui/ConfirmDialog';
import { ActionItemsList } from './ActionItemsList';
import { AudioPlayer } from './AudioPlayer';
import { TagsEditor } from './TagsEditor';

interface NoteDetailPaneProps {
  note: NoteDetail;
  loading?: boolean;
  onBackMobile: () => void;
  onUpdated: (note: NoteDetail) => void;
  onDeleted: (id: string) => void;
  onReprocessStarted: (id: string) => void;
  onToast: (message: string, tone?: 'info' | 'success' | 'error') => void;
}

export function NoteDetailPane({
  note,
  loading = false,
  onBackMobile,
  onUpdated,
  onDeleted,
  onReprocessStarted,
  onToast,
}: NoteDetailPaneProps) {
  const [titleDraft, setTitleDraft] = useState(note.title ?? '');
  const [saving, setSaving] = useState(false);
  const [savedFlag, setSavedFlag] = useState(false);

  const [editingSummary, setEditingSummary] = useState(false);
  const [summaryDraft, setSummaryDraft] = useState(note.summary ?? '');

  const [showTasksEditor, setShowTasksEditor] = useState(false);
  const [taskAddTrigger, setTaskAddTrigger] = useState(0);

  const [transcriptOpen, setTranscriptOpen] = useState(true);
  const [editingTranscript, setEditingTranscript] = useState(false);
  const [transcriptDraft, setTranscriptDraft] = useState(note.transcript ?? '');
  const [copiedText, setCopiedText] = useState(false);

  const [menuOpen, setMenuOpen] = useState(false);
  const [reprocessing, setReprocessing] = useState(false);
  const [deleteOpen, setDeleteOpen] = useState(false);
  const [deleting, setDeleting] = useState(false);

  const prevNoteIdRef = useRef<string>(note.id);
  const menuRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    setTitleDraft(note.title ?? '');
    setSummaryDraft(note.summary ?? '');
    setTranscriptDraft(note.transcript ?? '');

    if (prevNoteIdRef.current !== note.id) {
      prevNoteIdRef.current = note.id;
      setEditingSummary(false);
      setEditingTranscript(false);
      setShowTasksEditor(false);
      setTaskAddTrigger(0);
      setTranscriptOpen(true);
      setMenuOpen(false);
      setSavedFlag(false);
    }
  }, [note]);

  useEffect(() => {
    if (!menuOpen) return;
    const onDocClick = (e: MouseEvent) => {
      if (menuRef.current && !menuRef.current.contains(e.target as Node)) {
        setMenuOpen(false);
      }
    };
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setMenuOpen(false);
    };
    document.addEventListener('mousedown', onDocClick);
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('mousedown', onDocClick);
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [menuOpen]);

  async function applyPatch(
    patch: Parameters<typeof api.patchNote>[1],
    silent = false,
  ): Promise<boolean> {
    setSaving(true);
    try {
      const updated = await api.patchNote(note.id, patch);
      onUpdated(updated);
      setSavedFlag(true);
      window.setTimeout(() => setSavedFlag(false), 1800);
      return true;
    } catch (err) {
      if (!silent) {
        onToast(err instanceof ApiError ? err.message : 'Не удалось сохранить изменения', 'error');
      }
      return false;
    } finally {
      setSaving(false);
    }
  }

  async function commitTitle() {
    const trimmed = titleDraft.trim();
    if (trimmed === (note.title ?? '').trim()) {
      setTitleDraft(note.title ?? '');
      return;
    }
    await applyPatch({ title: trimmed || 'Без названия' });
  }

  async function commitSummary() {
    const next = summaryDraft.trim();
    setEditingSummary(false);
    if (next === (note.summary ?? '').trim()) return;
    await applyPatch({ summary: next });
  }

  async function commitTranscript() {
    const next = transcriptDraft.trim();
    setEditingTranscript(false);
    if (next === (note.transcript ?? '').trim()) return;
    await applyPatch({ transcript: next });
  }

  async function handleTagsChange(nextTags: string[]) {
    await applyPatch({ tags: nextTags });
  }

  async function handleActionItemsChange(nextItems: ActionItem[]) {
    onUpdated({ ...note, action_items: nextItems });
    const ok = await applyPatch({ action_items: nextItems });
    if (!ok) {
      onUpdated(note);
    }
  }

  async function handleReprocess(stage: 'all' | 'llm') {
    setMenuOpen(false);
    setReprocessing(true);
    try {
      await api.reprocessNote(note.id, stage);
      onReprocessStarted(note.id);
      onToast(
        stage === 'all'
          ? 'Заметка поставлена в очередь на полную переобработку'
          : 'Запущено повторное создание саммари (LLM)',
        'info',
      );
    } catch (err) {
      onToast(err instanceof ApiError ? err.message : 'Не удалось запустить переобработку', 'error');
    } finally {
      setReprocessing(false);
    }
  }

  async function handleDelete() {
    setDeleting(true);
    try {
      await api.deleteNote(note.id);
      setDeleteOpen(false);
      onDeleted(note.id);
      onToast('Заметка удалена', 'info');
    } catch (err) {
      onToast(err instanceof ApiError ? err.message : 'Не удалось удалить заметку', 'error');
    } finally {
      setDeleting(false);
    }
  }

  async function handleCopyNote() {
    const textToCopy = (note.transcript || note.summary || '').trim();
    if (!textToCopy) return;
    const ok = await copyToClipboard(textToCopy);
    if (ok) {
      setCopiedText(true);
      onToast('Текст скопирован', 'success');
      window.setTimeout(() => setCopiedText(false), 1800);
    } else {
      onToast('Не удалось скопировать текст', 'error');
    }
  }

  function openAddSummary() {
    setMenuOpen(false);
    setSummaryDraft(note.summary || '');
    setEditingSummary(true);
  }

  function openAddTask() {
    setMenuOpen(false);
    setShowTasksEditor(true);
    setTaskAddTrigger((n) => n + 1);
  }

  const processing = isProcessingStatus(note.status);
  const audioSrc = note.audio_url || `/api/ui/notes/${encodeURIComponent(note.id)}/audio`;
  const markdownHref = note.markdown_url || `/api/ui/notes/${encodeURIComponent(note.id)}/markdown`;
  const durationStr =
    note.has_audio && note.duration_sec !== null && note.duration_sec > 0
      ? formatDuration(note.duration_sec)
      : '';
  const hasSummary = Boolean(note.summary?.trim());
  const hasActionItems = (note.action_items?.length ?? 0) > 0;
  const showSummarySection = hasSummary || editingSummary;
  const showTasksSection = hasActionItems || showTasksEditor;
  const words = countWords(note.transcript || '');
  const copyableText = (note.transcript || note.summary || '').trim();

  // Compact metadata segments joined with middot
  const metaParts: string[] = [formatCompactDate(note.recorded_at || note.created_at)];
  if (durationStr) metaParts.push(durationStr);
  if (note.device_name) metaParts.push(note.device_name);
  if (note.input_type === 'meeting') metaParts.push('Встреча');
  if (note.telegram_sent) metaParts.push('Telegram');

  // Show provenance footer ONLY for actually enabled/executed ASR or LLM
  const activeAsrModel =
    note.has_audio && note.asr_model && note.asr_provider !== 'disabled'
      ? note.asr_model
      : null;
  const activeLlmModel =
    note.llm_model && note.llm_provider && note.llm_provider !== 'disabled'
      ? note.llm_model
      : null;

  return (
    <div className="flex h-full flex-col bg-paper">
      {/* Top sticky toolbar — light and unobtrusive */}
      <div className="sticky top-0 z-10 flex items-center justify-between gap-2 bg-paper/94 px-4 py-2.5 backdrop-blur-md sm:px-6">
        <div className="flex min-h-9 items-center gap-2">
          <button
            type="button"
            onClick={onBackMobile}
            className="inline-flex items-center gap-1.5 rounded-full bg-subtle px-3.5 py-1.5 text-xs font-medium text-ink transition hover:bg-hover lg:hidden"
          >
            <ArrowLeft className="h-3.5 w-3.5" />
            <span>Список</span>
          </button>

          {saving && (
            <span className="inline-flex items-center gap-1 text-xs text-ink-muted">
              <Loader2 className="h-3.5 w-3.5 animate-spin" />
              Сохранение…
            </span>
          )}
          {!saving && savedFlag && (
            <span className="inline-flex items-center gap-1 rounded-full bg-success-soft px-2.5 py-0.5 text-xs font-medium text-success">
              <Check className="h-3 w-3" />
              Сохранено
            </span>
          )}
          {loading && !saving && (
            <Loader2 className="h-3.5 w-3.5 animate-spin text-ink-muted" />
          )}
        </div>

        {/* Compact quiet icon actions: Copy, Download .md, and ••• menu */}
        <div className="flex items-center gap-1">
          <button
            type="button"
            disabled={!copyableText}
            onClick={() => void handleCopyNote()}
            title={copiedText ? 'Скопировано' : 'Копировать текст'}
            aria-label="Копировать текст заметки"
            className="flex h-9 w-9 items-center justify-center rounded-full text-ink-secondary transition hover:bg-subtle hover:text-ink disabled:opacity-35"
          >
            {copiedText ? (
              <Check className="h-4 w-4 text-success" />
            ) : (
              <Copy className="h-4 w-4" />
            )}
          </button>

          <a
            href={markdownHref}
            download
            title="Скачать .md"
            aria-label="Скачать Markdown"
            className="flex h-9 w-9 items-center justify-center rounded-full text-ink-secondary transition hover:bg-subtle hover:text-ink"
          >
            <Download className="h-4 w-4" />
          </a>

          <div className="relative" ref={menuRef}>
            <button
              type="button"
              onClick={() => setMenuOpen((v) => !v)}
              title="Действия"
              aria-label="Дополнительные действия"
              aria-expanded={menuOpen}
              className={`flex h-9 w-9 items-center justify-center rounded-full transition ${
                menuOpen
                  ? 'bg-accent-soft text-on-primary-container'
                  : 'text-ink-secondary hover:bg-subtle hover:text-ink'
              }`}
            >
              {reprocessing ? (
                <Loader2 className="h-4 w-4 animate-spin text-accent" />
              ) : (
                <MoreHorizontal className="h-4 w-4" />
              )}
            </button>

            {menuOpen && (
              <div className="absolute right-0 mt-1.5 w-56 overflow-hidden rounded-[20px] bg-surface p-1.5 shadow-xl ring-1 ring-line">
                <button
                  type="button"
                  onClick={openAddSummary}
                  className="flex w-full items-center gap-2.5 rounded-[14px] px-3 py-2 text-left text-xs font-medium text-ink transition hover:bg-subtle"
                >
                  <AlignLeft className="h-3.5 w-3.5 text-ink-secondary" />
                  <span>{hasSummary ? 'Править краткое' : 'Добавить краткое'}</span>
                </button>

                <button
                  type="button"
                  onClick={openAddTask}
                  className="flex w-full items-center gap-2.5 rounded-[14px] px-3 py-2 text-left text-xs font-medium text-ink transition hover:bg-subtle"
                >
                  <ListTodo className="h-3.5 w-3.5 text-ink-secondary" />
                  <span>Добавить задачу</span>
                </button>

                <div className="my-1 h-px bg-line/70" />

                {note.has_audio ? (
                  <>
                    <button
                      type="button"
                      disabled={reprocessing}
                      onClick={() => void handleReprocess('all')}
                      className="flex w-full items-center gap-2.5 rounded-[14px] px-3 py-2 text-left text-xs font-medium text-ink transition hover:bg-subtle disabled:opacity-45"
                    >
                      <RefreshCw className="h-3.5 w-3.5 text-ink-secondary" />
                      <span>Переобработать (ASR + LLM)</span>
                    </button>
                    <button
                      type="button"
                      disabled={reprocessing || !note.transcript}
                      onClick={() => void handleReprocess('llm')}
                      className="flex w-full items-center gap-2.5 rounded-[14px] px-3 py-2 text-left text-xs font-medium text-ink transition hover:bg-subtle disabled:opacity-45"
                    >
                      <RefreshCw className="h-3.5 w-3.5 text-ink-secondary" />
                      <span>Обновить саммари (LLM)</span>
                    </button>
                  </>
                ) : (
                  <button
                    type="button"
                    disabled={reprocessing}
                    onClick={() => void handleReprocess('llm')}
                    className="flex w-full items-center gap-2.5 rounded-[14px] px-3 py-2 text-left text-xs font-medium text-ink transition hover:bg-subtle disabled:opacity-45"
                  >
                    <RefreshCw className="h-3.5 w-3.5 text-ink-secondary" />
                    <span>Переобработать</span>
                  </button>
                )}

                <div className="my-1 h-px bg-line/70" />

                <button
                  type="button"
                  onClick={() => {
                    setMenuOpen(false);
                    setDeleteOpen(true);
                  }}
                  className="flex w-full items-center gap-2.5 rounded-[14px] px-3 py-2 text-left text-xs font-medium text-danger transition hover:bg-danger-soft"
                >
                  <Trash2 className="h-3.5 w-3.5" />
                  <span>Удалить</span>
                </button>
              </div>
            )}
          </div>
        </div>
      </div>

      {/* Main readable canvas */}
      <div className="flex-1 overflow-y-auto">
        <article className="mx-auto max-w-3xl space-y-6 px-4 pb-14 pt-2 sm:px-8">
          {/* Editable title + single calm metadata row with status (if non-ready) and inline tags */}
          <header className="space-y-2.5">
            <input
              type="text"
              value={titleDraft}
              onChange={(e) => setTitleDraft(e.target.value)}
              onBlur={() => void commitTitle()}
              onKeyDown={(e) => {
                if (e.key === 'Enter') {
                  e.currentTarget.blur();
                } else if (e.key === 'Escape') {
                  setTitleDraft(note.title);
                  e.currentTarget.blur();
                }
              }}
              aria-label="Заголовок заметки"
              placeholder="Без названия"
              className="-mx-2 w-[calc(100%+1rem)] rounded-[14px] bg-transparent px-2 py-1 text-2xl font-semibold tracking-tight text-ink placeholder:text-ink-muted transition hover:bg-subtle/70 focus:bg-surface focus:outline-none focus:ring-2 focus:ring-accent/25 sm:text-[28px]"
            />

            <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1.5 text-xs text-ink-muted">
              <span>{metaParts.join(' · ')}</span>

              {note.status !== 'ready' && (
                <StatusBadge status={note.status} compact />
              )}

              <TagsEditor tags={note.tags} onChange={(next) => void handleTagsChange(next)} />
            </div>
          </header>

          {/* Error state banner */}
          {note.status === 'failed' && (
            <div className="flex flex-wrap items-center justify-between gap-3 rounded-[22px] bg-danger-soft px-5 py-4 text-xs text-danger">
              <div className="flex items-start gap-3">
                <AlertTriangle className="mt-0.5 h-4.5 w-4.5 shrink-0" />
                <div>
                  <div className="text-sm font-semibold">Ошибка обработки заметки</div>
                  <p className="mt-0.5 leading-relaxed opacity-90">
                    {note.error_message ||
                      'Не удалось завершить обработку. Проверьте настройки ASR/LLM.'}
                  </p>
                </div>
              </div>
              <button
                type="button"
                onClick={() => void handleReprocess(note.has_audio ? 'all' : 'llm')}
                className="rounded-full bg-surface px-4 py-2 text-xs font-semibold text-danger transition hover:bg-danger hover:text-white"
              >
                Повторить
              </button>
            </div>
          )}

          {/* Audio Player (only for audio notes) */}
          {note.has_audio && (
            <AudioPlayer src={audioSrc} initialDuration={note.duration_sec} />
          )}

          {/* Summary card — shown ONLY when non-empty or user explicitly chose "Добавить краткое" */}
          {showSummarySection && (
            <section className="rounded-[22px] bg-subtle/85 p-5">
              <div className="mb-2.5 flex items-center justify-between gap-2">
                <h2 className="text-sm font-semibold text-ink">Кратко</h2>
                {!editingSummary && (
                  <button
                    type="button"
                    onClick={() => {
                      setSummaryDraft(note.summary || '');
                      setEditingSummary(true);
                    }}
                    className="inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-xs font-medium text-ink-secondary transition hover:bg-surface hover:text-ink"
                  >
                    <Pencil className="h-3 w-3" />
                    <span>Править</span>
                  </button>
                )}
              </div>

              {editingSummary ? (
                <div className="space-y-3">
                  <textarea
                    rows={4}
                    value={summaryDraft}
                    onChange={(e) => setSummaryDraft(e.target.value)}
                    autoFocus
                    placeholder="Краткая суть заметки…"
                    className="w-full resize-y rounded-[16px] border border-accent bg-surface px-4 py-3 text-sm leading-relaxed text-ink placeholder:text-ink-muted focus:outline-none focus:ring-2 focus:ring-accent/20"
                  />
                  <div className="flex items-center justify-end gap-2">
                    <button
                      type="button"
                      onClick={() => {
                        setSummaryDraft(note.summary || '');
                        setEditingSummary(false);
                      }}
                      className="rounded-full bg-surface px-4 py-2 text-xs font-medium text-ink-secondary hover:bg-hover hover:text-ink"
                    >
                      Отмена
                    </button>
                    <button
                      type="button"
                      onClick={() => void commitSummary()}
                      className="rounded-full bg-accent px-4 py-2 text-xs font-medium text-accent-ink hover:bg-accent-hover"
                    >
                      Сохранить
                    </button>
                  </div>
                </div>
              ) : (
                <div className="whitespace-pre-wrap text-[14.5px] leading-relaxed text-ink">
                  {note.summary}
                </div>
              )}
            </section>
          )}

          {/* Main note body — clean readable text directly on paper, no nested boxes */}
          <section className="border-t border-line/60 pt-5">
            {note.has_audio ? (
              <div className="mb-3 flex items-center justify-between gap-2">
                <button
                  type="button"
                  onClick={() => setTranscriptOpen((v) => !v)}
                  className="inline-flex items-center gap-1.5 text-left text-xs font-semibold uppercase tracking-wider text-ink-muted transition hover:text-ink"
                >
                  {transcriptOpen ? (
                    <ChevronDown className="h-3.5 w-3.5" />
                  ) : (
                    <ChevronRight className="h-3.5 w-3.5" />
                  )}
                  <span>Расшифровка</span>
                  {words > 0 && (
                    <span className="font-normal normal-case tracking-normal opacity-80">
                      · {words} сл.
                    </span>
                  )}
                </button>

                {transcriptOpen && !editingTranscript && (
                  <button
                    type="button"
                    onClick={() => {
                      setTranscriptDraft(note.transcript || '');
                      setEditingTranscript(true);
                    }}
                    className="inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-xs font-medium text-ink-muted transition hover:bg-subtle hover:text-ink"
                  >
                    <Pencil className="h-3 w-3" />
                    <span>Править</span>
                  </button>
                )}
              </div>
            ) : !editingTranscript ? (
              <div className="mb-2 flex items-center justify-end">
                <button
                  type="button"
                  onClick={() => {
                    setTranscriptDraft(note.transcript || '');
                    setEditingTranscript(true);
                  }}
                  className="inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-xs font-medium text-ink-muted transition hover:bg-subtle hover:text-ink"
                >
                  <Pencil className="h-3 w-3" />
                  <span>Править</span>
                </button>
              </div>
            ) : null}

            {(!note.has_audio || transcriptOpen) && (
              editingTranscript ? (
                <div className="space-y-3">
                  <textarea
                    rows={10}
                    value={transcriptDraft}
                    onChange={(e) => setTranscriptDraft(e.target.value)}
                    autoFocus
                    placeholder="Текст заметки…"
                    className="w-full resize-y rounded-[16px] border border-accent bg-surface px-4 py-3 text-[15px] leading-relaxed text-ink placeholder:text-ink-muted focus:outline-none focus:ring-2 focus:ring-accent/20"
                  />
                  <div className="flex items-center justify-end gap-2">
                    <button
                      type="button"
                      onClick={() => {
                        setTranscriptDraft(note.transcript || '');
                        setEditingTranscript(false);
                      }}
                      className="rounded-full bg-subtle px-4 py-2 text-xs font-medium text-ink-secondary hover:bg-hover hover:text-ink"
                    >
                      Отмена
                    </button>
                    <button
                      type="button"
                      onClick={() => void commitTranscript()}
                      className="rounded-full bg-accent px-4 py-2 text-xs font-medium text-accent-ink hover:bg-accent-hover"
                    >
                      Сохранить
                    </button>
                  </div>
                </div>
              ) : note.transcript ? (
                <div className="whitespace-pre-wrap text-[15.5px] leading-[1.78] text-ink">
                  {note.transcript}
                </div>
              ) : processing ? (
                <div className="flex items-center gap-2.5 py-2 text-sm text-ink-secondary">
                  <Loader2 className="h-4 w-4 animate-spin text-accent" />
                  <span>
                    {note.status === 'queued'
                      ? 'Заметка в очереди на обработку…'
                      : note.status === 'transcribing'
                        ? 'Идёт расшифровка аудио…'
                        : 'Завершаем обработку…'}
                  </span>
                </div>
              ) : (
                <p className="text-sm text-ink-muted">
                  {note.has_audio ? 'Расшифровка пока пуста.' : 'Текст заметки пуст.'}
                </p>
              )
            )}
          </section>

          {/* Action Items — shown ONLY when non-empty or user clicked "Добавить задачу" */}
          {showTasksSection && (
            <ActionItemsList
              items={note.action_items ?? []}
              addTrigger={taskAddTrigger}
              onAddingChange={(isAdding) => {
                if (!isAdding && !hasActionItems) {
                  setShowTasksEditor(false);
                }
              }}
              onChange={(next) => void handleActionItemsChange(next)}
            />
          )}

          {/* Quiet provenance note ONLY when ASR or LLM actually ran (never when disabled) */}
          {(activeAsrModel || activeLlmModel) && (
            <footer className="pt-2 text-[11px] text-ink-muted/80">
              {[
                activeAsrModel ? `Расшифровка: ${activeAsrModel}` : null,
                activeLlmModel ? `Саммари: ${activeLlmModel}` : null,
              ]
                .filter(Boolean)
                .join(' · ')}
            </footer>
          )}
        </article>
      </div>

      <ConfirmDialog
        open={deleteOpen}
        onClose={() => setDeleteOpen(false)}
        onConfirm={handleDelete}
        title="Удалить заметку?"
        description={`Заметка «${note.title || 'Без названия'}», её расшифровка и аудиофайл будут удалены без возможности восстановления.`}
        confirmLabel="Удалить заметку"
        danger
        loading={deleting}
      />
    </div>
  );
}
