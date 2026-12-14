import { useRef, useState } from 'react';
import { formatDate } from '../../app/format';
import { ApiError, asApiError } from '../../api/problem';
import { Alert } from '../../components/Alert';
import { Button } from '../../components/Button';
import { Dialog } from '../../components/Dialog';
import { SelectField } from '../../components/SelectField';
import { Spinner } from '../../components/Spinner';
import { TextField } from '../../components/TextField';
import { validateEmail } from '../auth/validation';
import type { DriveEntry } from '../drive/entries';
import { audienceLabel, permissionLabel } from './labels';
import { useCreateShare, useOwnShares, useRevokeShare } from './queries';
import { shareLinkUrl, type ShareDto, type SharePermission } from './shareApi';
import { STATUS_LABELS, shareStatus } from './shareStatus';

type Audience = 'link' | 'person';
/** `default` leaves the expiry to the server; the others are numbers of days from now. */
type ExpiryChoice = 'default' | '1' | '7' | '30' | '90' | '365';

const DAY_MS = 24 * 60 * 60 * 1000;
const EXPIRY_CHOICES: readonly ExpiryChoice[] = ['1', '7', '30', '90', '365'];

/** The message for a field the server rejected, when the last failure named one. */
function fieldMessage(failure: Error | null, field: string): string | undefined {
  return failure instanceof ApiError ? failure.messageFor(field) : undefined;
}

interface CreatedLink {
  shareId: string;
  url: string;
}

/** The link that was just created. The server shows a token once and never again. */
function CreatedLinkBox({ link }: { link: CreatedLink }) {
  const input = useRef<HTMLInputElement>(null);
  const [copyState, setCopyState] = useState<'idle' | 'copied' | 'manual'>('idle');

  async function copy() {
    try {
      await navigator.clipboard.writeText(link.url);
      setCopyState('copied');
    } catch {
      // The clipboard is not available, for example outside a secure context. The link is still
      // on screen, selected, so that it can be copied by hand.
      input.current?.select();
      setCopyState('manual');
    }
  }

  return (
    <div className="share-link">
      <p className="share-link__note">This link is shown only now. Copy it before you close this dialog.</p>
      <div className="share-link__row">
        <input ref={input} className="share-link__input" type="text" readOnly value={link.url} aria-label="Share link" />
        <Button variant="secondary" onClick={() => void copy()}>
          Copy link
        </Button>
      </div>
      {copyState === 'copied' && <output className="share-link__status">Link copied.</output>}
      {copyState === 'manual' && <output className="share-link__status">The link is selected. Copy it with your keyboard.</output>}
    </div>
  );
}

function ShareRow({
  share,
  now,
  revoking,
  onRevoke,
}: {
  share: ShareDto;
  now: number;
  revoking: boolean;
  onRevoke: (shareId: string) => void;
}) {
  const status = shareStatus(share, now);
  const who = audienceLabel(share);
  return (
    <li className="share-row">
      <div className="share-row__main">
        <span className="share-row__who">{who}</span>
        <span className="share-row__meta">
          {permissionLabel(share.permission)} · {share.expiresAt ? `Expires ${formatDate(share.expiresAt)}` : 'Never expires'} ·{' '}
          <span className={`share-row__status share-row__status--${status}`}>{STATUS_LABELS[status]}</span>
        </span>
      </div>
      {status !== 'revoked' && (
        <Button variant="secondary" aria-label={`Revoke access for ${who}`} loading={revoking} onClick={() => onRevoke(share.id)}>
          Revoke
        </Button>
      )}
    </li>
  );
}

/**
 * Who may see one item: the shares that exist, and the form that adds one. A share is read-only —
 * it never changes who owns the item — and the server checks it on every request, so revoking here
 * takes effect on the recipient's next one.
 */
export function ShareDialog({ entry, onClose }: { entry: DriveEntry; onClose: () => void }) {
  const resourceType = entry.kind === 'folder' ? 'FOLDER' : 'FILE';
  const shares = useOwnShares(resourceType, entry.id);
  const create = useCreateShare(resourceType, entry.id);
  const revoke = useRevokeShare(resourceType, entry.id);

  const [audience, setAudience] = useState<Audience>('person');
  const [email, setEmail] = useState('');
  const [permission, setPermission] = useState<SharePermission>('VIEW');
  const [expiry, setExpiry] = useState<ExpiryChoice>('default');
  const [emailError, setEmailError] = useState<string | undefined>(undefined);
  const [failure, setFailure] = useState<Error | null>(null);
  const [failureTitle, setFailureTitle] = useState('Could not share');
  const [createdLink, setCreatedLink] = useState<CreatedLink | null>(null);
  const [added, setAdded] = useState<string | null>(null);

  async function submit() {
    const problem = audience === 'person' ? validateEmail(email) : undefined;
    setEmailError(problem);
    setFailure(null);
    setFailureTitle('Could not share');
    setAdded(null);
    if (problem) {
      return;
    }
    try {
      const created = await create.mutateAsync({
        recipientEmail: audience === 'person' ? email.trim() : null,
        permission,
        expiresAt: expiry === 'default' ? null : new Date(Date.now() + Number(expiry) * DAY_MS).toISOString(),
      });
      // The token exists in this response only; it is kept here until the dialog is closed.
      setCreatedLink(created.token ? { shareId: created.share.id, url: shareLinkUrl(created.token) } : null);
      setAdded(audienceLabel(created.share));
      setEmail('');
    } catch (error) {
      setFailure(asApiError(error));
    }
  }

  async function handleRevoke(shareId: string) {
    setFailure(null);
    setFailureTitle('Could not revoke the share');
    try {
      await revoke.mutateAsync(shareId);
      if (createdLink?.shareId === shareId) {
        setCreatedLink(null);
      }
    } catch (error) {
      setFailure(asApiError(error));
    }
  }

  // A share is judged at the moment the list was read from the server. One that expires while
  // the dialog is open is marked when the list is read again.
  const now = shares.dataUpdatedAt;
  const busy = create.isPending || revoke.isPending;

  return (
    <Dialog
      title={`Share “${entry.name}”`}
      description={
        entry.kind === 'folder'
          ? 'A share on a folder covers everything in it, now and after it is moved.'
          : 'A share lets someone read this file. It does not change who owns it.'
      }
      submitLabel="Share"
      cancelLabel="Close"
      wide
      busy={busy}
      onSubmit={() => void submit()}
      onClose={onClose}
    >
      {createdLink && <CreatedLinkBox link={createdLink} />}
      <section className="share-list" aria-labelledby="share-list-heading">
        <h3 className="share-list__title" id="share-list-heading">
          Who has access
        </h3>
        {shares.isPending ? (
          <Spinner label="Loading shares" />
        ) : shares.isError ? (
          <Alert
            tone="error"
            title="Could not load the shares"
            requestId={shares.error instanceof ApiError ? shares.error.requestId : null}
          >
            {asApiError(shares.error).message}
          </Alert>
        ) : shares.data.length === 0 ? (
          <p className="share-list__empty">Not shared with anyone yet.</p>
        ) : (
          <ul className="share-list__items">
            {shares.data.map((share) => (
              <ShareRow
                key={share.id}
                share={share}
                now={now}
                revoking={revoke.isPending && revoke.variables === share.id}
                onRevoke={(shareId) => void handleRevoke(shareId)}
              />
            ))}
          </ul>
        )}
      </section>
      <fieldset className="share-form">
        <legend className="share-form__legend">Add access</legend>
        <div className="share-form__audience">
          <label className="share-form__option">
            <input
              type="radio"
              name="audience"
              value="person"
              checked={audience === 'person'}
              onChange={() => setAudience('person')}
            />
            A specific person
          </label>
          <label className="share-form__option">
            <input
              type="radio"
              name="audience"
              value="link"
              checked={audience === 'link'}
              onChange={() => setAudience('link')}
            />
            Anyone with the link
          </label>
        </div>
        {audience === 'person' && (
          <TextField
            label="Recipient email"
            type="email"
            autoComplete="off"
            value={email}
            onChange={(event) => setEmail(event.target.value)}
            error={emailError ?? fieldMessage(failure, 'recipientEmail')}
          />
        )}
        <SelectField
          label="Permission"
          value={permission}
          onChange={(event) => setPermission(event.target.value === 'DOWNLOAD' ? 'DOWNLOAD' : 'VIEW')}
          hint="View reads the item and lists a folder. Download also fetches the content. Neither can change anything."
        >
          <option value="VIEW">Can view</option>
          <option value="DOWNLOAD">Can download</option>
        </SelectField>
        <SelectField
          label="Expires"
          value={expiry}
          onChange={(event) => {
            if (isExpiryChoice(event.target.value)) {
              setExpiry(event.target.value);
            }
          }}
          error={fieldMessage(failure, 'expiresAt')}
          hint={
            audience === 'link'
              ? 'A link always ends. The default is the limit the server sets for links.'
              : 'A share with a person lasts until you revoke it, unless you choose an end.'
          }
        >
          <option value="default">Default</option>
          {EXPIRY_CHOICES.map((choice) => (
            <option key={choice} value={choice}>
              {choice === '1' ? 'In 1 day' : `In ${choice} days`}
            </option>
          ))}
        </SelectField>
      </fieldset>
      {added && (
        <output className="share-form__status">
          {added} can now access this {entry.kind}.
        </output>
      )}
      {failure && (
        <Alert tone="error" title={failureTitle} requestId={failure instanceof ApiError ? failure.requestId : null}>
          {failure.message}
        </Alert>
      )}
    </Dialog>
  );
}

function isExpiryChoice(value: string): value is ExpiryChoice {
  return value === 'default' || (EXPIRY_CHOICES as readonly string[]).includes(value);
}
