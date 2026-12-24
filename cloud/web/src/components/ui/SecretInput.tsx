import { useState } from 'react';
import { Check, Eye, EyeOff, KeyRound, RotateCcw, Trash2 } from 'lucide-react';

interface SecretInputProps {
  label: string;
  hasSecret: boolean;
  preview: string;
  value: string;
  cleared: boolean;
  placeholder?: string;
  hint?: string;
  onChange: (value: string) => void;
  onToggleClear: (clear: boolean) => void;
}

export function SecretInput({
  label,
  hasSecret,
  preview,
  value,
  cleared,
  placeholder = 'Вставьте ключ',
  hint,
  onChange,
  onToggleClear,
}: SecretInputProps) {
  const [editing, setEditing] = useState(false);
  const [visible, setVisible] = useState(false);

  const showExistingMask = hasSecret && !editing && !cleared && !value;

  return (
    <div className="space-y-2">
      <div className="flex items-center justify-between gap-2">
        <label className="inline-flex items-center gap-1.5 text-xs font-semibold text-ink">
          <KeyRound className="h-3.5 w-3.5 text-ink-secondary" />
          <span>{label}</span>
        </label>
        {cleared && (
          <span className="rounded-full bg-danger-soft px-2.5 py-0.5 text-[11px] font-medium text-danger">
            Будет удалён при сохранении
          </span>
        )}
      </div>

      {showExistingMask ? (
        <div className="flex flex-wrap items-center justify-between gap-2.5 rounded-[16px] border border-line-strong bg-surface px-3.5 py-2.5">
          <div className="flex min-w-0 items-center gap-2 text-xs text-ink">
            <code className="truncate font-mono text-xs text-ink-secondary">
              {preview || '••••••••••••'}
            </code>
            <span className="inline-flex items-center gap-1 rounded-full bg-success-soft px-2.5 py-0.5 text-[11px] font-medium text-success">
              <Check className="h-3 w-3" />
              Сохранён
            </span>
          </div>
          <div className="flex items-center gap-1.5">
            <button
              type="button"
              onClick={() => {
                setEditing(true);
                onToggleClear(false);
              }}
              className="rounded-full bg-accent-soft px-3.5 py-1.5 text-xs font-medium text-on-primary-container transition hover:bg-accent-soft-hover"
            >
              Заменить
            </button>
            <button
              type="button"
              onClick={() => {
                onChange('');
                onToggleClear(true);
              }}
              title="Очистить сохранённый ключ"
              className="inline-flex items-center gap-1 rounded-full bg-subtle px-3 py-1.5 text-xs font-medium text-ink-secondary transition hover:bg-danger-soft hover:text-danger"
            >
              <Trash2 className="h-3.5 w-3.5" />
              <span>Очистить</span>
            </button>
          </div>
        </div>
      ) : cleared ? (
        <div className="flex flex-wrap items-center justify-between gap-2 rounded-[16px] bg-danger-soft px-4 py-3">
          <span className="text-xs font-medium text-danger">
            Ключ будет очищен после сохранения настроек.
          </span>
          <button
            type="button"
            onClick={() => onToggleClear(false)}
            className="inline-flex items-center gap-1.5 rounded-full bg-surface px-3.5 py-1.5 text-xs font-medium text-ink transition hover:bg-hover"
          >
            <RotateCcw className="h-3.5 w-3.5" />
            <span>Отменить</span>
          </button>
        </div>
      ) : (
        <div className="flex items-center gap-2">
          <div className="relative flex-1">
            <input
              type={visible ? 'text' : 'password'}
              value={value}
              onChange={(e) => onChange(e.target.value)}
              placeholder={placeholder}
              autoComplete="off"
              spellCheck={false}
              className="w-full rounded-[14px] border border-line-strong bg-surface px-3.5 py-2.5 pr-10 font-mono text-xs text-ink placeholder:font-sans placeholder:text-ink-muted focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20"
            />
            <button
              type="button"
              onClick={() => setVisible((v) => !v)}
              aria-label={visible ? 'Скрыть' : 'Показать'}
              className="absolute right-2.5 top-1/2 -translate-y-1/2 rounded-full p-1.5 text-ink-muted transition hover:bg-subtle hover:text-ink"
            >
              {visible ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
            </button>
          </div>
          {hasSecret && editing && (
            <button
              type="button"
              onClick={() => {
                onChange('');
                setEditing(false);
              }}
              className="rounded-full bg-hover px-3.5 py-2.5 text-xs font-medium text-ink-secondary transition hover:text-ink"
            >
              Отмена
            </button>
          )}
        </div>
      )}

      {hint && <p className="text-[11px] leading-relaxed text-ink-muted">{hint}</p>}
    </div>
  );
}
