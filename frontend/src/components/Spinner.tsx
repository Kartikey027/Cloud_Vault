export interface SpinnerProps {
  /** What is being waited for. Announced to screen readers. */
  label: string;
}

export function Spinner({ label }: SpinnerProps) {
  return (
    <output className="spinner">
      <span className="spinner__ring" aria-hidden="true" />
      <span className="spinner__label">{label}</span>
    </output>
  );
}
