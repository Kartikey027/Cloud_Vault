const UNITS = ['B', 'KB', 'MB', 'GB', 'TB'] as const;

/** Formats a number of bytes for display, for example `1.2 GB`. */
export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) {
    return '0 B';
  }
  let value = bytes;
  let unit = 0;
  while (value >= 1000 && unit < UNITS.length - 1) {
    value /= 1000;
    unit += 1;
  }
  // One decimal below 100, and no trailing `.0`: `1.2 GB`, `10 GB`, `850 B`.
  const digits = unit === 0 || value >= 100 ? 0 : 1;
  return `${value.toFixed(digits).replace(/\.0$/, '')} ${UNITS[unit]}`;
}

/** Formats an ISO timestamp for display, for example `6 Dec 2026`. An unparsable value shows as nothing. */
export function formatDate(value: string | null): string {
  if (!value) {
    return '';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return '';
  }
  return new Intl.DateTimeFormat(undefined, { dateStyle: 'medium' }).format(date);
}

/** Formats an ISO timestamp with its time of day, for example `6 Dec 2026, 14:05`. */
export function formatDateTime(value: string | null): string {
  if (!value) {
    return '';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return '';
  }
  return new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' }).format(date);
}

/** The share of `total` that `part` is, as a whole percentage between 0 and 100. */
export function formatPercent(part: number, total: number): string {
  if (!Number.isFinite(total) || total <= 0) {
    return '0%';
  }
  const percent = Math.round((part / total) * 100);
  return `${Math.min(100, Math.max(0, percent))}%`;
}
