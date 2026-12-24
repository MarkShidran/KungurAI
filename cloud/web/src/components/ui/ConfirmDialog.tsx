import { Modal } from './Modal';

interface ConfirmDialogProps {
  open: boolean;
  onClose: () => void;
  onConfirm: () => void | Promise<void>;
  title: string;
  description: string;
  confirmLabel?: string;
  danger?: boolean;
  loading?: boolean;
}

export function ConfirmDialog({
  open,
  onClose,
  onConfirm,
  title,
  description,
  confirmLabel = 'Подтвердить',
  danger = false,
  loading = false,
}: ConfirmDialogProps) {
  return (
    <Modal open={open} onClose={onClose} title={title} maxWidthClass="max-w-md">
      <p className="text-sm leading-relaxed text-ink-secondary">{description}</p>
      <div className="mt-6 flex items-center justify-end gap-2.5">
        <button
          type="button"
          onClick={onClose}
          disabled={loading}
          className="rounded-full bg-subtle px-5 py-2.5 text-sm font-medium text-ink transition hover:bg-hover disabled:opacity-50"
        >
          Отмена
        </button>
        <button
          type="button"
          onClick={onConfirm}
          disabled={loading}
          className={`rounded-full px-5 py-2.5 text-sm font-medium transition disabled:opacity-50 ${
            danger
              ? 'bg-danger text-white hover:opacity-90'
              : 'bg-accent text-accent-ink hover:bg-accent-hover'
          }`}
        >
          {loading ? 'Выполняется…' : confirmLabel}
        </button>
      </div>
    </Modal>
  );
}
