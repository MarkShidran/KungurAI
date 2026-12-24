import { AlertTriangle, Check, Clock, Loader2 } from 'lucide-react';
import type { NoteStatus } from '../../api/types';
import { STATUS_META } from '../../utils/presets';

interface StatusBadgeProps {
  status: NoteStatus;
  compact?: boolean;
  onPrimary?: boolean;
}

export function StatusBadge({ status, compact = false, onPrimary = false }: StatusBadgeProps) {
  const meta = STATUS_META[status] ?? {
    label: status,
    shortLabel: status,
    tone: 'neutral' as const,
  };

  let toneClasses: string;
  if (meta.tone === 'danger') {
    toneClasses = 'bg-danger-soft text-danger';
  } else if (onPrimary) {
    // Crisp pure-white chip inside lavender-blue primary container cards (matching Android APK)
    toneClasses = 'bg-surface text-ink';
  } else {
    toneClasses = {
      neutral: 'bg-surface text-ink-secondary',
      active: 'bg-accent-soft text-on-primary-container',
      success: 'bg-accent-soft text-on-primary-container',
      danger: 'bg-danger-soft text-danger',
    }[meta.tone];
  }

  return (
    <span
      className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-[11px] font-medium leading-none whitespace-nowrap ${toneClasses}`}
    >
      {status === 'queued' && <Clock className="h-3 w-3 shrink-0" />}
      {(status === 'transcribing' || status === 'summarizing') && (
        <Loader2 className="h-3 w-3 shrink-0 animate-spin" />
      )}
      {status === 'ready' && <Check className="h-3 w-3 shrink-0 stroke-[2.4]" />}
      {status === 'failed' && <AlertTriangle className="h-3 w-3 shrink-0" />}
      <span>{compact ? meta.shortLabel : meta.label}</span>
    </span>
  );
}
