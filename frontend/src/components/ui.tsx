import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  type ReactNode,
} from 'react';
import { createPortal } from 'react-dom';
import { basisLabel, cx, STATUS_LABEL } from '../lib';
import type { ItemStatus, ProgressBasis } from '../types';

export type IconName =
  | 'pen'
  | 'list'
  | 'chart'
  | 'lock'
  | 'download'
  | 'plus'
  | 'check'
  | 'x'
  | 'spark'
  | 'merge'
  | 'undo'
  | 'refresh'
  | 'database'
  | 'info'
  | 'chevron'
  | 'bell';

export function Icon({ name, size = 18 }: { name: IconName; size?: number }) {
  const common = {
    width: size,
    height: size,
    viewBox: '0 0 24 24',
    fill: 'none',
    stroke: 'currentColor',
    strokeWidth: 1.7,
    strokeLinecap: 'round' as const,
    strokeLinejoin: 'round' as const,
    'aria-hidden': true,
  };
  switch (name) {
    case 'pen':
      return (
        <svg {...common}>
          <path d="M4 20h4l10.5-10.5a2.1 2.1 0 0 0-3-3L5 17v3Z" />
          <path d="m14 7 3 3" />
        </svg>
      );
    case 'list':
      return (
        <svg {...common}>
          <path d="M9 6h11M9 12h11M9 18h11" />
          <path d="M4 6h.01M4 12h.01M4 18h.01" strokeWidth={2.6} />
        </svg>
      );
    case 'chart':
      return (
        <svg {...common}>
          <path d="M4 20V10M10 20V4M16 20v-7M22 20H2" />
        </svg>
      );
    case 'lock':
      return (
        <svg {...common}>
          <rect x="5" y="10" width="14" height="10" rx="2" />
          <path d="M8 10V7a4 4 0 0 1 8 0v3" />
        </svg>
      );
    case 'download':
      return (
        <svg {...common}>
          <path d="M12 4v11m0 0 4-4m-4 4-4-4M5 20h14" />
        </svg>
      );
    case 'plus':
      return (
        <svg {...common}>
          <path d="M12 5v14M5 12h14" />
        </svg>
      );
    case 'check':
      return (
        <svg {...common}>
          <path d="m5 12 4.5 4.5L19 7" />
        </svg>
      );
    case 'x':
      return (
        <svg {...common}>
          <path d="m6 6 12 12M18 6 6 18" />
        </svg>
      );
    case 'spark':
      return (
        <svg {...common}>
          <path d="M12 3.5 13.7 9l5.3 1.8-5.3 1.8L12 18l-1.7-5.4L5 10.8 10.3 9 12 3.5Z" />
          <path d="M19 16.5v3M17.5 18h3" />
        </svg>
      );
    case 'merge':
      return (
        <svg {...common}>
          <path d="M5 5v4c0 3 2 5 5 5h8m0 0-3-3m3 3-3 3M5 19v-4c0-2 1-3.5 2.5-4.5" />
        </svg>
      );
    case 'undo':
      return (
        <svg {...common}>
          <path d="M8 6 4 10l4 4" />
          <path d="M4 10h9a6 6 0 0 1 0 12h-2" />
        </svg>
      );
    case 'refresh':
      return (
        <svg {...common}>
          <path d="M20 7v5h-5M4 17v-5h5" />
          <path d="M6.1 8.2A7 7 0 0 1 19 12m-1.1 3.8A7 7 0 0 1 5 12" />
        </svg>
      );
    case 'database':
      return (
        <svg {...common}>
          <ellipse cx="12" cy="6" rx="7" ry="3" />
          <path d="M5 6v6c0 1.7 3.1 3 7 3s7-1.3 7-3V6M5 12v6c0 1.7 3.1 3 7 3s7-1.3 7-3v-6" />
        </svg>
      );
    case 'info':
      return (
        <svg {...common}>
          <circle cx="12" cy="12" r="9" />
          <path d="M12 11v6M12 7.5h.01" strokeWidth={2.2} />
        </svg>
      );
    case 'chevron':
      return (
        <svg {...common}>
          <path d="m8 10 4 4 4-4" />
        </svg>
      );
    case 'bell':
      return (
        <svg {...common}>
          <path d="M6 16V11a6 6 0 0 1 12 0v5l1.5 1.5h-15L6 16Z" />
          <path d="M10 20a2 2 0 0 0 4 0" />
          <path d="M12 4V3" />
        </svg>
      );
  }
}

export function StatusPill({ status, small }: { status: ItemStatus; small?: boolean }) {
  return (
    <span className={cx('status-pill', `status-${status}`, small && 'status-small')}>
      <span className="status-dot" />
      {STATUS_LABEL[status]}
    </span>
  );
}

export function ProgressDisplay({
  progress,
  basis,
  status,
  compact,
}: {
  progress: number | null;
  basis: ProgressBasis | null;
  status?: ItemStatus;
  compact?: boolean;
}) {
  if (progress === null) {
    return <span className="progress-empty">进度未评估</span>;
  }
  if (status === 'done') {
    return (
      <span className="progress-done">
        <Icon name="check" size={14} /> 已完成
      </span>
    );
  }
  return (
    <div className={cx('progress-wrap', compact && 'progress-compact')}>
      <div className="progress-track" aria-hidden>
        <span
          className={cx('progress-fill', basis === 'confirmed_estimate' && 'progress-estimated')}
          style={{ width: `${Math.min(100, Math.max(0, progress))}%` }}
        />
      </div>
      <span className="progress-number">{progress}%</span>
      {basis === 'confirmed_estimate' ? <span className="estimate-tag">估算</span> : null}
    </div>
  );
}

type ToastTone = 'ok' | 'error' | 'info';
interface ToastItem {
  id: number;
  message: string;
  tone: ToastTone;
}
const ToastContext = createContext<(message: string, tone?: ToastTone) => void>(() => {});
export function useToast() {
  return useContext(ToastContext);
}

export function ToastProvider({ children }: { children: ReactNode }) {
  const [items, setItems] = useState<ToastItem[]>([]);
  const notify = useCallback((message: string, tone: ToastTone = 'ok') => {
    const id = Date.now() + Math.random();
    setItems((current) => [...current.slice(-2), { id, message, tone }]);
    window.setTimeout(() => {
      setItems((current) => current.filter((item) => item.id !== id));
    }, 4200);
  }, []);
  const value = useMemo(() => notify, [notify]);
  return (
    <ToastContext.Provider value={value}>
      {children}
      <div className="toast-stack" aria-live="polite">
        {items.map((item) => (
          <div key={item.id} className={cx('toast', `toast-${item.tone}`)}>
            <span className="toast-mark" />
            {item.message}
          </div>
        ))}
      </div>
    </ToastContext.Provider>
  );
}

export function Modal({
  open,
  onClose,
  title,
  children,
  footer,
  wide,
}: {
  open: boolean;
  onClose: () => void;
  title: string;
  children: ReactNode;
  footer?: ReactNode;
  wide?: boolean;
}) {
  useEffect(() => {
    if (!open) return;
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, onClose]);
  if (!open) return null;
  return createPortal(
    <div className="modal-backdrop" role="presentation" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <div className={cx('modal-card', wide && 'modal-wide')} role="dialog" aria-modal="true" aria-label={title}>
        <header className="modal-head">
          <h2>{title}</h2>
          <button className="icon-btn" type="button" onClick={onClose} aria-label="关闭">
            <Icon name="x" />
          </button>
        </header>
        <div className="modal-body">{children}</div>
        {footer ? <footer className="modal-foot">{footer}</footer> : null}
      </div>
    </div>,
    document.body,
  );
}

export function Spinner({ label }: { label?: string }) {
  return (
    <span className="spinner-wrap">
      <span className="spinner" aria-hidden />
      {label ? <span>{label}</span> : null}
    </span>
  );
}

export function BasisTag({ basis }: { basis: ProgressBasis | null }) {
  return <span className={cx('basis-tag', basis === 'confirmed_estimate' && 'basis-estimate')}>{basisLabel(basis)}</span>;
}
