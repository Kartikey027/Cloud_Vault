import type { ReactNode } from 'react';

export interface AlertProps {
  tone?: 'error' | 'info';
  title?: string;
  /** The value of the `X-Request-Id` header, shown so a failure can be traced in the server logs. */
  requestId?: string | null;
  children: ReactNode;
}

function Body({ title, requestId, children }: Omit<AlertProps, 'tone'>) {
  return (
    <>
      {title && <span className="alert__title">{title}</span>}
      <span className="alert__body">{children}</span>
      {requestId && (
        <span className="alert__meta">
          Request ID: <code>{requestId}</code>
        </span>
      )}
    </>
  );
}

/**
 * A message about the outcome of what the user just did. An error interrupts with `role="alert"`;
 * anything else is announced politely through the native status region, `<output>`.
 */
export function Alert({ tone = 'info', title, requestId, children }: AlertProps) {
  const body = (
    <Body title={title} requestId={requestId}>
      {children}
    </Body>
  );
  return tone === 'error' ? (
    <div className="alert alert--error" role="alert">
      {body}
    </div>
  ) : (
    <output className="alert alert--info">{body}</output>
  );
}
