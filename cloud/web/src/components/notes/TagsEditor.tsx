import { useState, type KeyboardEvent } from 'react';
import { Plus, X } from 'lucide-react';

interface TagsEditorProps {
  tags: string[];
  disabled?: boolean;
  onChange: (nextTags: string[]) => void;
}

export function TagsEditor({ tags, disabled = false, onChange }: TagsEditorProps) {
  const [adding, setAdding] = useState(false);
  const [draft, setDraft] = useState('');

  function commitDraft() {
    const cleaned = draft
      .split(',')
      .map((t) => t.trim().replace(/^#+/, ''))
      .filter(Boolean);

    if (cleaned.length > 0) {
      const merged = Array.from(new Set([...tags, ...cleaned]));
      if (merged.length !== tags.length) {
        onChange(merged);
      }
    }
    setDraft('');
    setAdding(false);
  }

  function handleKeyDown(e: KeyboardEvent<HTMLInputElement>) {
    if (e.key === 'Enter' || e.key === ',') {
      e.preventDefault();
      commitDraft();
    } else if (e.key === 'Escape') {
      setDraft('');
      setAdding(false);
    }
  }

  function removeTag(tag: string) {
    onChange(tags.filter((t) => t !== tag));
  }

  return (
    <span className="inline-flex flex-wrap items-center gap-1.5">
      {tags.map((tag) => (
        <span
          key={tag}
          className="group inline-flex items-center gap-0.5 rounded-full bg-accent-soft/65 px-2.5 py-0.5 text-xs font-medium text-on-primary-container"
        >
          <span className="opacity-65">#</span>
          <span>{tag}</span>
          {!disabled && (
            <button
              type="button"
              onClick={() => removeTag(tag)}
              aria-label={`Удалить тег ${tag}`}
              className="ml-0.5 rounded-full p-0.5 opacity-60 transition hover:bg-surface/75 hover:text-danger hover:opacity-100"
            >
              <X className="h-3 w-3" />
            </button>
          )}
        </span>
      ))}

      {!disabled &&
        (adding ? (
          <input
            type="text"
            value={draft}
            onChange={(e) => setDraft(e.target.value)}
            onBlur={commitDraft}
            onKeyDown={handleKeyDown}
            autoFocus
            placeholder="тег…"
            className="w-28 rounded-full bg-subtle px-2.5 py-0.5 text-xs text-ink placeholder:text-ink-muted focus:bg-surface focus:outline-none focus:ring-2 focus:ring-accent/25"
          />
        ) : (
          <button
            type="button"
            onClick={() => setAdding(true)}
            className="inline-flex items-center gap-0.5 rounded-full px-2 py-0.5 text-xs text-ink-muted transition hover:bg-subtle hover:text-ink"
          >
            <Plus className="h-3 w-3" />
            <span>Тег</span>
          </button>
        ))}
    </span>
  );
}
