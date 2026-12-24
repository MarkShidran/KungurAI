import { useCallback, useEffect, useRef, useState } from 'react';
import {
  ArrowRight,
  AudioLines,
  Hash,
  Loader2,
  Plus,
  RefreshCw,
  Search,
  X,
} from 'lucide-react';
import { api, ApiError } from '../../api/client';
import type { NoteDetail, NoteStatus, NoteSummary } from '../../api/types';
import { isProcessingStatus, STATUS_META } from '../../utils/presets';
import { NoteDetailPane } from './NoteDetailPane';
import { NoteListItem } from './NoteListItem';

interface NotesVaultProps {
  createdNoteSignal: NoteDetail | null;
  onConsumeCreatedNote: () => void;
  onOpenUpload: () => void;
  onOpenGuide: () => void;
  onNotesChanged: () => void;
  onToast: (message: string, tone?: 'info' | 'success' | 'error') => void;
}

const PAGE_SIZE = 50;

const STATUS_OPTIONS: Array<{ value: NoteStatus | ''; label: string }> = [
  { value: '', label: 'Все статусы' },
  { value: 'ready', label: STATUS_META.ready.label },
  { value: 'queued', label: STATUS_META.queued.label },
  { value: 'transcribing', label: STATUS_META.transcribing.label },
  { value: 'summarizing', label: STATUS_META.summarizing.label },
  { value: 'failed', label: STATUS_META.failed.label },
];

export function NotesVault({
  createdNoteSignal,
  onConsumeCreatedNote,
  onOpenUpload,
  onOpenGuide,
  onNotesChanged,
  onToast,
}: NotesVaultProps) {
  const [searchInput, setSearchInput] = useState('');
  const [debouncedSearch, setDebouncedSearch] = useState('');
  const [selectedTag, setSelectedTag] = useState('');
  const [selectedStatus, setSelectedStatus] = useState<NoteStatus | ''>('');

  const [items, setItems] = useState<NoteSummary[]>([]);
  const [total, setTotal] = useState(0);
  const [availableTags, setAvailableTags] = useState<string[]>([]);
  const [listLoading, setListLoading] = useState(true);
  const [listRefreshing, setListRefreshing] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [listError, setListError] = useState<string | null>(null);

  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [selectedNote, setSelectedNote] = useState<NoteDetail | null>(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [mobileShowDetail, setMobileShowDetail] = useState(false);

  const selectedIdRef = useRef<string | null>(selectedId);
  selectedIdRef.current = selectedId;

  useEffect(() => {
    const timer = window.setTimeout(() => {
      setDebouncedSearch(searchInput.trim());
    }, 240);
    return () => window.clearTimeout(timer);
  }, [searchInput]);

  const fetchList = useCallback(
    async (opts: { silent?: boolean; appendOffset?: number } = {}) => {
      const isAppend = opts.appendOffset !== undefined && opts.appendOffset > 0;
      if (isAppend) {
        setLoadingMore(true);
      } else if (opts.silent) {
        setListRefreshing(true);
      } else {
        setListLoading(true);
      }
      setListError(null);

      try {
        const res = await api.listNotes({
          q: debouncedSearch,
          tag: selectedTag,
          status: selectedStatus,
          limit: PAGE_SIZE,
          offset: opts.appendOffset ?? 0,
        });

        setTotal(res.total);
        setAvailableTags(res.tags ?? []);

        if (isAppend) {
          setItems((prev) => {
            const seen = new Set(prev.map((n) => n.id));
            const next = [...prev];
            for (const item of res.items) {
              if (!seen.has(item.id)) next.push(item);
            }
            return next;
          });
        } else {
          setItems(res.items);
          if (!selectedIdRef.current && res.items.length > 0 && window.innerWidth >= 1024) {
            setSelectedId(res.items[0].id);
          }
        }
      } catch (err) {
        if (err instanceof DOMException && err.name === 'AbortError') return;
        setListError(err instanceof ApiError ? err.message : 'Не удалось загрузить заметки');
      } finally {
        setListLoading(false);
        setListRefreshing(false);
        setLoadingMore(false);
      }
    },
    [debouncedSearch, selectedTag, selectedStatus],
  );

  useEffect(() => {
    void fetchList();
  }, [fetchList]);

  const fetchDetail = useCallback(
    async (id: string, silent = false) => {
      if (!silent) setDetailLoading(true);
      try {
        const detail = await api.getNote(id);
        if (selectedIdRef.current === id) {
          setSelectedNote(detail);
        }
      } catch (err) {
        if (!silent) {
          onToast(err instanceof ApiError ? err.message : 'Не удалось открыть заметку', 'error');
        }
      } finally {
        if (!silent) setDetailLoading(false);
      }
    },
    [onToast],
  );

  useEffect(() => {
    if (!selectedId) {
      setSelectedNote(null);
      return;
    }
    void fetchDetail(selectedId, selectedNote?.id === selectedId);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedId]);

  useEffect(() => {
    if (!createdNoteSignal) return;
    const summaryItem: NoteSummary = {
      ...createdNoteSignal,
      preview:
        createdNoteSignal.preview?.trim() ||
        createdNoteSignal.summary?.trim() ||
        createdNoteSignal.transcript?.trim() ||
        '',
    };
    setSelectedId(createdNoteSignal.id);
    setSelectedNote(createdNoteSignal);
    setMobileShowDetail(true);
    setItems((prev) => {
      const rest = prev.filter((item) => item.id !== createdNoteSignal.id);
      return [summaryItem, ...rest];
    });
    setTotal((prev) => prev + 1);
    onConsumeCreatedNote();
    void fetchList({ silent: true });
  }, [createdNoteSignal, fetchList, onConsumeCreatedNote]);

  const hasProcessing =
    items.some((item) => isProcessingStatus(item.status)) ||
    (selectedNote !== null && isProcessingStatus(selectedNote.status));

  useEffect(() => {
    if (!hasProcessing) return;

    const interval = window.setInterval(() => {
      void fetchList({ silent: true });
      const activeId = selectedIdRef.current;
      if (activeId) {
        void fetchDetail(activeId, true);
      }
    }, 4000);

    return () => window.clearInterval(interval);
  }, [hasProcessing, fetchList, fetchDetail]);

  function handleSelectNote(id: string) {
    setSelectedId(id);
    setMobileShowDetail(true);
  }

  function handleNoteUpdated(updated: NoteDetail) {
    setSelectedNote(updated);
    const nextPreview =
      updated.preview?.trim() ||
      updated.summary?.trim() ||
      updated.transcript?.trim() ||
      '';
    setItems((prev) =>
      prev.map((item) =>
        item.id === updated.id
          ? {
              ...item,
              title: updated.title,
              summary: updated.summary,
              preview: nextPreview,
              tags: updated.tags,
              status: updated.status,
              error_message: updated.error_message,
            }
          : item,
      ),
    );
    setAvailableTags((prev) => Array.from(new Set([...prev, ...updated.tags])).sort());
  }

  function handleNoteDeleted(id: string) {
    setItems((prev) => {
      const next = prev.filter((item) => item.id !== id);
      if (selectedIdRef.current === id) {
        const nextCandidate = next[0]?.id ?? null;
        setSelectedId(nextCandidate);
        if (!nextCandidate) {
          setSelectedNote(null);
          setMobileShowDetail(false);
        }
      }
      return next;
    });
    setTotal((prev) => Math.max(0, prev - 1));
    onNotesChanged();
  }

  function handleReprocessStarted(id: string) {
    setItems((prev) =>
      prev.map((item) =>
        item.id === id ? { ...item, status: 'queued', error_message: null } : item,
      ),
    );
    setSelectedNote((prev) =>
      prev && prev.id === id ? { ...prev, status: 'queued', error_message: null } : prev,
    );
  }

  const hasActiveFilters = Boolean(debouncedSearch || selectedTag || selectedStatus);

  // Initial load without filters — keep canvas calm instead of flashing two columns
  if (listLoading && items.length === 0 && !hasActiveFilters) {
    return (
      <div className="mx-auto flex h-[calc(100dvh-124px-env(safe-area-inset-bottom,0px))] max-w-[1600px] flex-col items-center justify-center bg-paper text-xs text-ink-secondary md:h-[calc(100dvh-64px)]">
        <Loader2 className="mb-2.5 h-5 w-5 animate-spin text-accent" />
        <span>Загружаем заметки…</span>
      </div>
    );
  }

  // Error on initial load without filters
  if (listError && items.length === 0 && !hasActiveFilters) {
    return (
      <div className="mx-auto flex h-[calc(100dvh-124px-env(safe-area-inset-bottom,0px))] max-w-[1600px] items-center justify-center bg-paper px-4 md:h-[calc(100dvh-64px)]">
        <div className="w-full max-w-sm rounded-[28px] bg-danger-soft p-7 text-center text-xs text-danger">
          <p className="font-medium">{listError}</p>
          <button
            type="button"
            onClick={() => void fetchList()}
            className="mt-4 rounded-full bg-surface px-5 py-2 text-xs font-semibold text-danger transition hover:bg-danger hover:text-white"
          >
            Повторить
          </button>
        </div>
      </div>
    );
  }

  // Clean single-card empty state when there are 0 notes and no active filters
  if (!listLoading && total === 0 && items.length === 0 && !hasActiveFilters) {
    return (
      <div className="mx-auto flex min-h-[calc(100dvh-124px-env(safe-area-inset-bottom,0px))] max-w-[1600px] items-center justify-center bg-paper px-4 py-10 md:min-h-[calc(100dvh-64px)]">
        <div className="w-full max-w-md rounded-[28px] bg-subtle px-7 py-10 text-center sm:px-9 sm:py-11">
          <div className="mx-auto mb-5 flex h-14 w-14 items-center justify-center rounded-full bg-accent-soft text-accent">
            <AudioLines className="h-6 w-6" />
          </div>
          <h1 className="text-xl font-semibold tracking-tight text-ink">
            Пока нет заметок
          </h1>
          <p className="mt-2 text-sm leading-relaxed text-ink-secondary">
            Запиши голосом на Capsule или создай заметку здесь
          </p>
          <div className="mt-7 flex flex-col items-center justify-center gap-2.5 sm:flex-row">
            <button
              type="button"
              onClick={onOpenUpload}
              className="inline-flex h-11 w-full items-center justify-center gap-1.5 rounded-full bg-accent px-5 text-xs font-medium text-accent-ink transition hover:bg-accent-hover sm:w-auto"
            >
              <Plus className="h-4 w-4" />
              <span>Новая заметка</span>
            </button>
            <button
              type="button"
              onClick={onOpenGuide}
              className="inline-flex h-11 w-full items-center justify-center gap-1.5 rounded-full bg-accent-soft px-5 text-xs font-semibold text-on-primary-container transition hover:bg-accent-soft-hover sm:w-auto"
            >
              <span>Открыть «Старт и гид»</span>
              <ArrowRight className="h-3.5 w-3.5" />
            </button>
          </div>
        </div>
      </div>
    );
  }

  return (
    <div className="mx-auto flex h-[calc(100dvh-124px-env(safe-area-inset-bottom,0px))] max-w-[1600px] overflow-hidden bg-paper md:h-[calc(100dvh-64px)]">
      {/* Left column: Search, filters & notes cards */}
      <aside
        className={`${
          mobileShowDetail ? 'hidden lg:flex' : 'flex'
        } w-full shrink-0 flex-col bg-paper lg:w-[376px] xl:w-[412px]`}
      >
        {/* Filter controls */}
        <div className="space-y-2.5 px-4 pb-2 pt-2">
          <div className="flex items-center gap-2">
            <div className="relative flex-1">
              <Search className="pointer-events-none absolute left-3.5 top-1/2 h-4 w-4 -translate-y-1/2 text-ink-muted" />
              <input
                type="search"
                value={searchInput}
                onChange={(e) => setSearchInput(e.target.value)}
                placeholder="Поиск по заметкам…"
                className="w-full rounded-full bg-subtle py-2.5 pl-10 pr-8 text-xs text-ink placeholder:text-ink-muted transition focus:bg-surface focus:outline-none focus:ring-2 focus:ring-accent/25"
              />
              {searchInput && (
                <button
                  type="button"
                  onClick={() => setSearchInput('')}
                  aria-label="Очистить поиск"
                  className="absolute right-2.5 top-1/2 -translate-y-1/2 rounded-full p-1 text-ink-muted hover:bg-hover hover:text-ink"
                >
                  <X className="h-3.5 w-3.5" />
                </button>
              )}
            </div>

            <button
              type="button"
              onClick={() => {
                void fetchList({ silent: true });
                if (selectedId) void fetchDetail(selectedId, true);
              }}
              title="Обновить список"
              aria-label="Обновить список заметок"
              className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full bg-subtle text-ink-secondary transition hover:bg-hover hover:text-ink"
            >
              <RefreshCw
                className={`h-4 w-4 ${listRefreshing ? 'animate-spin text-accent' : ''}`}
              />
            </button>
          </div>

          <div className="flex items-center justify-between gap-2">
            <select
              aria-label="Фильтр по статусу"
              value={selectedStatus}
              onChange={(e) => setSelectedStatus(e.target.value as NoteStatus | '')}
              className="rounded-full bg-subtle px-3.5 py-1.5 text-xs font-medium text-ink transition hover:bg-hover focus:outline-none focus:ring-2 focus:ring-accent/25"
            >
              {STATUS_OPTIONS.map((opt) => (
                <option key={opt.value || 'all'} value={opt.value}>
                  {opt.label}
                </option>
              ))}
            </select>

            <div className="flex items-center gap-2 text-xs text-ink-secondary">
              {hasProcessing && (
                <span
                  title="Автообновление каждые 4 секунды"
                  className="inline-flex items-center gap-1.5 rounded-full bg-accent-soft px-2.5 py-0.5 text-[11px] font-medium text-on-primary-container"
                >
                  <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-accent" />
                  В работе
                </span>
              )}
              <span className="rounded-full bg-subtle px-2.5 py-0.5 font-mono text-[11px] font-medium tabular-nums">
                {total}
              </span>
            </div>
          </div>

          {/* Tag pills */}
          {availableTags.length > 0 && (
            <div className="flex items-center gap-1.5 overflow-x-auto pb-1">
              {selectedTag && (
                <button
                  type="button"
                  onClick={() => setSelectedTag('')}
                  className="inline-flex shrink-0 items-center gap-1 rounded-full bg-accent px-3 py-1 text-[11px] font-medium text-accent-ink"
                >
                  <Hash className="h-3 w-3" />
                  <span>{selectedTag}</span>
                  <X className="h-3 w-3" />
                </button>
              )}
              {availableTags
                .filter((tag) => tag !== selectedTag)
                .map((tag) => (
                  <button
                    key={tag}
                    type="button"
                    onClick={() => setSelectedTag(tag)}
                    className="inline-flex shrink-0 items-center gap-0.5 rounded-full bg-subtle px-3 py-1 text-[11px] font-medium text-ink-secondary transition hover:bg-accent-soft hover:text-on-primary-container"
                  >
                    <span className="opacity-65">#</span>
                    <span>{tag}</span>
                  </button>
                ))}
            </div>
          )}
        </div>

        {/* Notes list */}
        <div className="flex-1 overflow-y-auto px-4 pb-5 pt-1">
          {listLoading ? (
            <div className="flex flex-col items-center justify-center rounded-[24px] bg-subtle py-16 text-xs text-ink-secondary">
              <Loader2 className="mb-2.5 h-5 w-5 animate-spin text-accent" />
              <span>Загружаем заметки…</span>
            </div>
          ) : listError ? (
            <div className="rounded-[24px] bg-danger-soft p-5 text-center text-xs text-danger">
              <p className="font-medium">{listError}</p>
              <button
                type="button"
                onClick={() => void fetchList()}
                className="mt-3 rounded-full bg-surface px-4 py-2 text-xs font-semibold text-danger transition hover:bg-danger hover:text-white"
              >
                Повторить
              </button>
            </div>
          ) : items.length === 0 ? (
            <div className="flex flex-col items-center justify-center rounded-[24px] bg-subtle px-5 py-12 text-center">
              <div className="mb-3 flex h-12 w-12 items-center justify-center rounded-full bg-surface text-ink-secondary">
                <Search className="h-5 w-5" />
              </div>
              <p className="text-sm font-semibold text-ink">Ничего не найдено</p>
              <p className="mt-1 max-w-[240px] text-xs leading-relaxed text-ink-secondary">
                Попробуйте изменить запрос или сбросить активные фильтры.
              </p>
              <button
                type="button"
                onClick={() => {
                  setSearchInput('');
                  setDebouncedSearch('');
                  setSelectedTag('');
                  setSelectedStatus('');
                }}
                className="mt-4 rounded-full bg-accent-soft px-4 py-2 text-xs font-semibold text-on-primary-container transition hover:bg-accent-soft-hover"
              >
                Сбросить фильтры
              </button>
            </div>
          ) : (
            <div className="space-y-2.5">
              {items.map((note) => (
                <NoteListItem
                  key={note.id}
                  note={note}
                  selected={note.id === selectedId}
                  onSelect={() => handleSelectNote(note.id)}
                />
              ))}

              {items.length < total && (
                <div className="pt-2 text-center">
                  <button
                    type="button"
                    disabled={loadingMore}
                    onClick={() => void fetchList({ appendOffset: items.length })}
                    className="inline-flex items-center gap-2 rounded-full bg-accent-soft px-5 py-2.5 text-xs font-semibold text-on-primary-container transition hover:bg-accent-soft-hover disabled:opacity-50"
                  >
                    {loadingMore && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                    <span>Показать ещё ({total - items.length})</span>
                  </button>
                </div>
              )}
            </div>
          )}
        </div>
      </aside>

      {/* Right column: Detail & reading/editing pane */}
      <main
        className={`${
          mobileShowDetail ? 'flex' : 'hidden lg:flex'
        } min-w-0 flex-1 flex-col bg-paper`}
      >
        {selectedNote ? (
          <NoteDetailPane
            note={selectedNote}
            loading={detailLoading}
            onBackMobile={() => setMobileShowDetail(false)}
            onUpdated={handleNoteUpdated}
            onDeleted={handleNoteDeleted}
            onReprocessStarted={handleReprocessStarted}
            onToast={onToast}
          />
        ) : detailLoading ? (
          <div className="flex flex-1 flex-col items-center justify-center text-xs text-ink-secondary">
            <Loader2 className="mb-2.5 h-5 w-5 animate-spin text-accent" />
            <span>Открываем заметку…</span>
          </div>
        ) : (
          <div className="flex flex-1 flex-col items-center justify-center px-8 text-center">
            <div className="flex h-12 w-12 items-center justify-center rounded-full bg-subtle text-ink-muted">
              <AudioLines className="h-5 w-5" />
            </div>
            <p className="mt-3 text-sm font-medium text-ink-secondary">
              {items.length > 0 ? 'Выберите заметку слева' : 'Нет заметок по этому фильтру'}
            </p>
          </div>
        )}
      </main>
    </div>
  );
}
