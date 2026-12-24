import { AudioLines, FileText, Users } from 'lucide-react';
import type { NoteSummary } from '../../api/types';
import { formatDuration, formatShortDate } from '../../utils/format';
import { StatusBadge } from '../ui/Badge';

interface NoteListItemProps {
  note: NoteSummary;
  selected: boolean;
  onSelect: () => void;
}

export function NoteListItem({ note, selected, onSelect }: NoteListItemProps) {
  const durationLabel =
    note.has_audio && note.duration_sec !== null && note.duration_sec > 0
      ? formatDuration(note.duration_sec)
      : '';
  const dateLabel = formatShortDate(note.recorded_at || note.created_at);
  const previewText =
    note.status === 'failed' && note.error_message
      ? note.error_message
      : (note.preview || note.summary || '').trim();

  const showStatusBadge = note.status !== 'ready';
  const showFooter = showStatusBadge || note.tags.length > 0;

  return (
    <button
      type="button"
      onClick={onSelect}
      className={`group w-full rounded-[24px] border-0 p-4 text-left outline-none transition focus:outline-none focus-visible:ring-2 focus-visible:ring-accent/35 ${
        selected
          ? 'bg-accent-soft text-on-primary-container'
          : 'bg-subtle text-ink hover:bg-hover/75'
      }`}
    >
      <div className="flex items-start justify-between gap-2.5">
        <div className="flex min-w-0 items-center gap-2">
          <span
            className={`shrink-0 ${
              selected ? 'text-on-primary-container' : 'text-ink-secondary'
            }`}
          >
            {note.input_type === 'text' ? (
              <FileText className="h-4 w-4" />
            ) : note.input_type === 'meeting' ? (
              <Users className="h-4 w-4" />
            ) : (
              <AudioLines className="h-4 w-4" />
            )}
          </span>
          <h3 className="line-clamp-1 text-[15px] font-semibold leading-snug">
            {note.title?.trim() || 'Без названия'}
          </h3>
        </div>
        {durationLabel && (
          <span
            className={`shrink-0 font-mono text-xs font-medium tabular-nums ${
              selected ? 'text-on-primary-container/80' : 'text-ink-secondary'
            }`}
          >
            {durationLabel}
          </span>
        )}
      </div>

      <div
        className={`mt-1 text-xs ${
          selected ? 'text-on-primary-container/75' : 'text-ink-secondary'
        }`}
      >
        {dateLabel}
        {note.device_name ? ` · ${note.device_name}` : ''}
      </div>

      {previewText ? (
        <p
          className={`mt-2 line-clamp-2 text-[13px] leading-relaxed ${
            note.status === 'failed'
              ? 'text-danger'
              : selected
                ? 'text-on-primary-container/85'
                : 'text-ink-secondary'
          }`}
        >
          {previewText}
        </p>
      ) : note.status !== 'ready' ? (
        <p
          className={`mt-2 text-xs ${
            selected ? 'text-on-primary-container/65' : 'text-ink-muted'
          }`}
        >
          Обрабатывается…
        </p>
      ) : null}

      {showFooter && (
        <div className="mt-3 flex flex-wrap items-center gap-1.5">
          {showStatusBadge && (
            <StatusBadge status={note.status} compact onPrimary={selected} />
          )}

          {note.tags.length > 0 && (
            <div className="flex max-w-full flex-wrap items-center gap-1">
              {note.tags.slice(0, 2).map((tag) => (
                <span
                  key={tag}
                  className={`rounded-full px-2.5 py-0.5 text-[11px] font-medium ${
                    selected
                      ? 'bg-surface/80 text-ink'
                      : 'bg-surface text-ink-secondary'
                  }`}
                >
                  #{tag}
                </span>
              ))}
              {note.tags.length > 2 && (
                <span
                  className={`text-[11px] ${
                    selected ? 'text-on-primary-container/75' : 'text-ink-muted'
                  }`}
                >
                  +{note.tags.length - 2}
                </span>
              )}
            </div>
          )}
        </div>
      )}
    </button>
  );
}
