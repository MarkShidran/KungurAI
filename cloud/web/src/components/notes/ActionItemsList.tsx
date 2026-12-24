import { useEffect, useState, type FormEvent } from 'react';
import { Check, Plus, Trash2 } from 'lucide-react';
import type { ActionItem } from '../../api/types';

interface ActionItemsListProps {
  items: ActionItem[];
  disabled?: boolean;
  addTrigger?: number;
  onAddingChange?: (adding: boolean) => void;
  onChange: (nextItems: ActionItem[]) => void;
}

export function ActionItemsList({
  items,
  disabled = false,
  addTrigger = 0,
  onAddingChange,
  onChange,
}: ActionItemsListProps) {
  const [newText, setNewText] = useState('');
  const [adding, setAdding] = useState(addTrigger > 0);

  useEffect(() => {
    if (addTrigger > 0) {
      setAdding(true);
    }
  }, [addTrigger]);

  useEffect(() => {
    onAddingChange?.(adding);
  }, [adding, onAddingChange]);

  const doneCount = items.filter((item) => item.done).length;

  function toggleItem(index: number) {
    if (disabled) return;
    const next = items.map((item, i) => (i === index ? { ...item, done: !item.done } : item));
    onChange(next);
  }

  function removeItem(index: number) {
    if (disabled) return;
    onChange(items.filter((_, i) => i !== index));
  }

  function handleAdd(e: FormEvent) {
    e.preventDefault();
    const text = newText.trim();
    if (!text) return;
    onChange([...items, { text, done: false }]);
    setNewText('');
    setAdding(false);
  }

  function handleCancel() {
    setNewText('');
    setAdding(false);
  }

  return (
    <section className="rounded-[22px] bg-subtle/85 p-5">
      <div className="mb-3 flex items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <h3 className="text-sm font-semibold text-ink">Задачи</h3>
          {items.length > 0 && (
            <span className="rounded-full bg-accent-soft px-2.5 py-0.5 font-mono text-[11px] font-semibold tabular-nums text-on-primary-container">
              {doneCount}/{items.length}
            </span>
          )}
        </div>
        {!disabled && !adding && (
          <button
            type="button"
            onClick={() => setAdding(true)}
            className="inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-xs font-medium text-ink-secondary transition hover:bg-surface hover:text-ink"
          >
            <Plus className="h-3.5 w-3.5" />
            <span>Добавить</span>
          </button>
        )}
      </div>

      {items.length > 0 && (
        <ul className="space-y-2">
          {items.map((item, idx) => (
            <li
              key={`${idx}-${item.text}`}
              className="group flex items-start gap-3 rounded-[16px] bg-surface px-3.5 py-2.5 transition hover:bg-surface/90"
            >
              <button
                type="button"
                role="checkbox"
                aria-checked={item.done}
                disabled={disabled}
                onClick={() => toggleItem(idx)}
                className={`mt-0.5 flex h-5 w-5 shrink-0 items-center justify-center rounded-md border-2 transition ${
                  item.done
                    ? 'border-accent bg-accent text-accent-ink'
                    : 'border-line-strong bg-surface hover:border-accent'
                }`}
              >
                {item.done && <Check className="h-3 w-3 stroke-[2.8]" />}
              </button>
              <span
                onClick={() => toggleItem(idx)}
                className={`flex-1 cursor-pointer text-sm leading-relaxed transition ${
                  item.done ? 'text-ink-muted line-through' : 'text-ink'
                }`}
              >
                {item.text}
              </span>
              {!disabled && (
                <button
                  type="button"
                  onClick={() => removeItem(idx)}
                  aria-label="Удалить задачу"
                  className="rounded-full p-1.5 text-ink-muted opacity-0 transition hover:bg-danger-soft hover:text-danger group-hover:opacity-100 focus:opacity-100"
                >
                  <Trash2 className="h-3.5 w-3.5" />
                </button>
              )}
            </li>
          ))}
        </ul>
      )}

      {adding && (
        <form
          onSubmit={handleAdd}
          className={`${items.length > 0 ? 'mt-2.5' : ''} flex flex-wrap items-center gap-2`}
        >
          <input
            type="text"
            value={newText}
            onChange={(e) => setNewText(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Escape') handleCancel();
            }}
            autoFocus
            placeholder="Новая задача…"
            className="min-w-[200px] flex-1 rounded-[14px] border border-line-strong bg-surface px-3.5 py-2 text-sm text-ink placeholder:text-ink-muted focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20"
          />
          <button
            type="submit"
            disabled={!newText.trim()}
            className="rounded-full bg-accent px-4 py-2 text-xs font-medium text-accent-ink transition hover:bg-accent-hover disabled:opacity-50"
          >
            Добавить
          </button>
          <button
            type="button"
            onClick={handleCancel}
            className="rounded-full bg-surface px-3.5 py-2 text-xs font-medium text-ink-secondary transition hover:bg-hover hover:text-ink"
          >
            Отмена
          </button>
        </form>
      )}
    </section>
  );
}
