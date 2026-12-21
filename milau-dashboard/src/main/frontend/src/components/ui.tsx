import { useEffect, useState, type ReactNode } from "react";
import { formatDateTime, formatNumber, formatRelative, STATE_LABELS } from "../format";
import { CheckIcon, ChevronLeftIcon, ChevronRightIcon, CopyIcon, STATE_ICONS } from "./Icons";

/** A job state: icon, label and colour together, so colour never carries the meaning alone. */
export function StateBadge({ state }: { state: string }) {
  const StateIcon = STATE_ICONS[state];
  return (
    <span className={`badge state-${state.toLowerCase()}`}>
      {StateIcon && <StateIcon size={14} />}
      {STATE_LABELS[state] ?? state}
    </span>
  );
}

/** A time shown relative to now, with the exact time on hover; re-renders every 15 seconds. */
export function When({ at, className }: { at: string; className?: string }) {
  const [, tick] = useState(0);
  useEffect(() => {
    const timer = window.setInterval(() => tick((n) => n + 1), 15_000);
    return () => window.clearInterval(timer);
  }, []);
  return (
    <time dateTime={at} title={formatDateTime(at)} className={className}>
      {formatRelative(at)}
    </time>
  );
}

export function Labels({ labels }: { labels: string[] }) {
  if (labels.length === 0) return null;
  return (
    <span className="labels">
      {labels.map((label) => (
        <span key={label} className="chip">
          {label}
        </span>
      ))}
    </span>
  );
}

export function CopyButton({ text, label = "Copy" }: { text: string; label?: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <button
      type="button"
      className="icon-button"
      title={copied ? "Copied" : label}
      aria-label={label}
      onClick={() => {
        void navigator.clipboard?.writeText(text).then(() => {
          setCopied(true);
          window.setTimeout(() => setCopied(false), 1500);
        });
      }}
    >
      {copied ? <CheckIcon size={15} /> : <CopyIcon size={15} />}
    </button>
  );
}

export function Pagination({
  offset,
  limit,
  total,
  onPage,
  onLimit,
}: {
  offset: number;
  limit: number;
  total: number;
  onPage: (offset: number) => void;
  onLimit?: (limit: number) => void;
}) {
  const from = total === 0 ? 0 : offset + 1;
  const to = Math.min(offset + limit, total);
  const page = Math.floor(offset / limit) + 1;
  const pages = Math.max(1, Math.ceil(total / limit));
  return (
    <nav className="pagination" aria-label="Pages">
      <span className="muted">
        {formatNumber(from)}–{formatNumber(to)} of {formatNumber(total)}
      </span>
      {onLimit && (
        <label className="page-size">
          <span className="muted">Rows</span>
          <select value={limit} onChange={(event) => onLimit(Number(event.target.value))}>
            {[20, 50, 100].map((size) => (
              <option key={size} value={size}>
                {size}
              </option>
            ))}
          </select>
        </label>
      )}
      <span className="pager">
        <button
          type="button"
          className="icon-button"
          aria-label="Previous page"
          disabled={offset === 0}
          onClick={() => onPage(Math.max(0, offset - limit))}
        >
          <ChevronLeftIcon />
        </button>
        <span className="muted tabular">
          {page} / {pages}
        </span>
        <button
          type="button"
          className="icon-button"
          aria-label="Next page"
          disabled={offset + limit >= total}
          onClick={() => onPage(offset + limit)}
        >
          <ChevronRightIcon />
        </button>
      </span>
    </nav>
  );
}

export function Empty({ icon, title, children }: { icon?: ReactNode; title: string; children?: ReactNode }) {
  return (
    <div className="empty">
      {icon && <div className="empty-icon">{icon}</div>}
      <p className="empty-title">{title}</p>
      {children && <p className="muted">{children}</p>}
    </div>
  );
}

export function ErrorNote({ error }: { error: unknown }) {
  return (
    <div className="error-note" role="alert">
      {error instanceof Error ? error.message : String(error)}
    </div>
  );
}

export function Loading() {
  return (
    <div className="loading" aria-busy="true">
      <span className="spinner" />
      Loading…
    </div>
  );
}

export function PageHeader({ title, subtitle, actions }: { title: ReactNode; subtitle?: ReactNode; actions?: ReactNode }) {
  return (
    <header className="page-header">
      <div className="page-title">
        <h1>{title}</h1>
        {subtitle && <p className="muted">{subtitle}</p>}
      </div>
      {actions && <div className="page-actions">{actions}</div>}
    </header>
  );
}
