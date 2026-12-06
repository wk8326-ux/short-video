import { CloseIcon } from "./Icons";

type Props = {
  open: boolean;
  title: string;
  message: string;
  confirmLabel?: string;
  onConfirm: () => void;
  onCancel: () => void;
};

export function ConfirmModal({
  open,
  title,
  message,
  confirmLabel = "删除",
  onConfirm,
  onCancel,
}: Props) {
  if (!open) return null;

  return (
    <div
      className="drawer-backdrop"
      role="dialog"
      aria-modal="true"
      aria-label="确认操作"
      onClick={(e) => {
        if (e.target === e.currentTarget) onCancel();
      }}
    >
      <div className="drawer-sheet drawer-sheet-confirm">
        <div className="sheet-head">
          <span className="sheet-title">{title}</span>
          <button type="button" className="icon-btn" aria-label="关闭" onClick={onCancel}>
            <CloseIcon />
          </button>
        </div>
        <div className="sheet-body">
          <p className="confirm-copy">{message}</p>
        </div>
        <div className="sheet-foot">
          <button type="button" className="btn-secondary" onClick={onCancel}>
            取消
          </button>
          <button type="button" className="btn-danger" onClick={onConfirm}>
            {confirmLabel}
          </button>
        </div>
      </div>
    </div>
  );
}
