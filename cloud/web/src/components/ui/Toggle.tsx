interface ToggleProps {
  checked: boolean;
  onChange: (next: boolean) => void;
  label?: string;
  description?: string;
  disabled?: boolean;
}

export function Toggle({ checked, onChange, label, description, disabled = false }: ToggleProps) {
  return (
    <label
      className={`flex items-center justify-between gap-4 ${disabled ? 'cursor-not-allowed opacity-55' : 'cursor-pointer'}`}
    >
      {(label || description) && (
        <div className="min-w-0">
          {label && <div className="text-sm font-medium text-ink">{label}</div>}
          {description && (
            <div className="mt-0.5 text-xs leading-relaxed text-ink-secondary">{description}</div>
          )}
        </div>
      )}
      {/* Material 3 Switch — matched with KungurAI Sync APK */}
      <button
        type="button"
        role="switch"
        aria-checked={checked}
        disabled={disabled}
        onClick={() => !disabled && onChange(!checked)}
        className={`relative inline-flex h-7 w-12 shrink-0 items-center rounded-full transition-colors duration-150 ${
          checked
            ? 'bg-accent'
            : 'border-2 border-ink-muted/65 bg-hover'
        }`}
      >
        <span
          className={`inline-block rounded-full transition-all duration-150 ${
            checked
              ? 'h-5 w-5 translate-x-6 bg-accent-ink shadow-xs'
              : 'h-3.5 w-3.5 translate-x-1 bg-ink-muted'
          }`}
        />
      </button>
    </label>
  );
}
