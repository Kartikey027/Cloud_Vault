import { createHash, randomUUID } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { expect, test, type Page } from '@playwright/test';

const PASSWORD = 'correct horse battery staple';
const LARGE_FILE_NAME = 'report.bin';
/** More than one 8 MiB chunk, so the upload has several parts and can be interrupted. */
const LARGE_FILE_SIZE = Number(process.env.E2E_FILE_SIZE ?? 20 * 1024 * 1024);
const NOTES_FILE_NAME = 'notes.txt';

function content(size: number): Buffer {
  const bytes = Buffer.alloc(size);
  for (let index = 0; index < size; index += 1) {
    bytes[index] = (index * 31 + (index >>> 8)) & 0xff;
  }
  return bytes;
}

function sha256(bytes: Buffer): string {
  return createHash('sha256').update(bytes).digest('hex');
}

function partCountOf(session: unknown): number {
  if (typeof session === 'object' && session !== null && 'partCount' in session && typeof session.partCount === 'number') {
    return session.partCount;
  }
  throw new Error('The upload session that was created has no part count.');
}

function downloadGrantOf(body: unknown): { url: string; expiresAt: string } {
  if (
    typeof body === 'object' &&
    body !== null &&
    'url' in body &&
    typeof body.url === 'string' &&
    'expiresAt' in body &&
    typeof body.expiresAt === 'string'
  ) {
    return { url: body.url, expiresAt: body.expiresAt };
  }
  throw new Error('The download was authorised without a URL or an expiry.');
}

/** Creates an account through the UI and signs in with it. Every test gets its own account. */
async function registerAndSignIn(page: Page): Promise<void> {
  const email = `e2e-${randomUUID()}@example.com`;
  await page.goto('/register');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Name').fill('E2E User');
  await page.getByLabel('Password').fill(PASSWORD);
  await page.getByRole('button', { name: 'Create account' }).click();
  // Creating an account signs the user in.
  await expect(page.getByRole('heading', { name: 'My Drive' })).toBeVisible();
}

// An exception the page did not handle fails the test even when the flow still gets to its end.
const pageErrors: Error[] = [];
test.beforeEach(({ page }) => {
  pageErrors.length = 0;
  page.on('pageerror', (error) => pageErrors.push(error));
});
test.afterEach(() => {
  expect(pageErrors).toEqual([]);
});

test('uploads a file, continues it after a refresh and downloads it', async ({ page }) => {
  const bytes = content(LARGE_FILE_SIZE);
  await registerAndSignIn(page);

  // Every part after the first is held in flight until the page has gone away, so the upload is
  // cut off at a known point whatever the speed of the machine.
  const requestedParts: number[] = [];
  const held = Promise.withResolvers<void>();
  let pageWentAway = false;
  await page.route('**/api/v1/uploads/*/parts/*', async (route) => {
    requestedParts.push(Number(new URL(route.request().url()).pathname.split('/').at(-1)));
    if (requestedParts.at(-1) !== 1 && !pageWentAway) {
      await held.promise;
    }
    // The browser has already given up on a part that was held when the page was reloaded.
    await route.continue().catch(() => undefined);
  });

  const sessionCreated = page.waitForResponse(
    (response) => response.url().endsWith('/api/v1/uploads') && response.request().method() === 'POST',
  );
  const [chooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    page.getByRole('button', { name: 'Upload' }).click(),
  ]);
  await chooser.setFiles({ name: LARGE_FILE_NAME, mimeType: 'application/octet-stream', buffer: bytes });
  const partCount = partCountOf(await (await sessionCreated).json());
  expect(partCount).toBeGreaterThanOrEqual(2);

  const panel = page.getByRole('region', { name: 'Uploads' });
  await expect(panel.getByRole('progressbar', { name: `Upload progress for ${LARGE_FILE_NAME}` })).toBeVisible();
  await expect(panel.getByText('Uploading part 2 of ' + partCount)).toBeVisible();

  // The tab is closed and opened again while the second part is in flight.
  await page.reload();
  pageWentAway = true;
  held.resolve();
  const requestedBeforeResume = [...requestedParts];

  // The upload is remembered, and the browser no longer has the file's bytes.
  const resumed = page.getByRole('region', { name: 'Uploads' });
  await expect(resumed.getByText('Paused. Choose the file again to continue.')).toBeVisible();
  const [resumedChooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    resumed.getByRole('button', { name: `Choose file for upload of ${LARGE_FILE_NAME}` }).click(),
  ]);
  await resumedChooser.setFiles({ name: LARGE_FILE_NAME, mimeType: 'application/octet-stream', buffer: bytes });

  await expect(resumed.getByText('Uploaded', { exact: true })).toBeVisible();
  // Only the parts the server does not hold are sent again.
  expect(requestedParts.slice(requestedBeforeResume.length)).toEqual(
    Array.from({ length: partCount - 1 }, (_, index) => index + 2),
  );
  const contents = page.getByRole('list', { name: 'Folder contents' });
  await expect(contents.getByText(LARGE_FILE_NAME)).toBeVisible();

  const authorised = page.waitForResponse(
    (response) => response.url().includes('/api/v1/files/') && response.url().endsWith('/download'),
  );
  const [download] = await Promise.all([
    page.waitForEvent('download'),
    page.getByRole('button', { name: `Download ${LARGE_FILE_NAME}` }).click(),
  ]);
  const grant = downloadGrantOf(await (await authorised).json());
  // The content comes from a URL of its own, which carries a short-lived authorisation.
  expect(new URL(grant.url).search).not.toBe('');
  const lifetime = new Date(grant.expiresAt).getTime() - Date.now();
  expect(lifetime).toBeGreaterThan(0);
  expect(lifetime).toBeLessThanOrEqual(10 * 60 * 1000);

  expect(download.suggestedFilename()).toBe(LARGE_FILE_NAME);
  const downloaded = await download.path();
  expect(downloaded).not.toBeNull();
  expect(sha256(await readFile(downloaded ?? ''))).toBe(sha256(bytes));
});

test('creates a folder, uploads a file into it, renames, moves and deletes the file', async ({ page }) => {
  await registerAndSignIn(page);
  const folderName = 'Reports';
  const contents = page.getByRole('list', { name: 'Folder contents' });

  await page.getByRole('button', { name: 'New folder' }).click();
  const newFolder = page.getByRole('dialog');
  await newFolder.getByLabel('Folder name').fill(folderName);
  await newFolder.getByRole('button', { name: 'Create' }).click();
  await expect(page.getByRole('dialog')).toBeHidden();
  await contents.getByRole('link', { name: folderName }).click();
  await expect(page.getByRole('heading', { name: folderName })).toBeVisible();

  const [chooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    page.getByRole('button', { name: 'Upload' }).click(),
  ]);
  await chooser.setFiles({ name: NOTES_FILE_NAME, mimeType: 'text/plain', buffer: Buffer.from('hello world') });
  await expect(page.getByRole('region', { name: 'Uploads' }).getByText('Uploaded', { exact: true })).toBeVisible();
  await expect(contents.getByText(NOTES_FILE_NAME)).toBeVisible();

  // Escape closes the dialog and changes nothing.
  await page.getByRole('button', { name: `Rename ${NOTES_FILE_NAME}` }).click();
  const cancelled = page.getByRole('dialog');
  await cancelled.getByLabel('File name').fill('discarded.txt');
  await cancelled.press('Escape');
  await expect(page.getByRole('dialog')).toBeHidden();
  await expect(contents.getByText(NOTES_FILE_NAME)).toBeVisible();

  await page.getByRole('button', { name: `Rename ${NOTES_FILE_NAME}` }).click();
  const rename = page.getByRole('dialog');
  await rename.getByLabel('File name').fill('renamed.txt');
  await rename.getByRole('button', { name: 'Save' }).click();
  await expect(page.getByRole('dialog')).toBeHidden();
  await expect(contents.getByText('renamed.txt')).toBeVisible();

  await page.getByRole('button', { name: 'Move renamed.txt' }).click();
  const move = page.getByRole('dialog');
  // The folder the file is already in is not a destination.
  await expect(move.getByRole('button', { name: folderName, exact: true })).toBeDisabled();
  await move.getByRole('button', { name: 'My Drive', exact: true }).click();
  await move.getByRole('button', { name: 'Move' }).click();
  await expect(page.getByRole('dialog')).toBeHidden();
  await expect(contents.getByText('renamed.txt')).toBeHidden();

  await page.getByRole('navigation', { name: 'Breadcrumb' }).getByRole('link', { name: 'My Drive' }).click();
  await expect(contents.getByText('renamed.txt')).toBeVisible();

  await page.getByRole('button', { name: 'Delete renamed.txt' }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Delete' }).click();
  await expect(page.getByRole('dialog')).toBeHidden();
  await expect(contents.getByText('renamed.txt')).toBeHidden();
});

test('shares a file with a link, downloads it without an account and revokes the link', async ({ page, context, browser }) => {
  await registerAndSignIn(page);
  await context.grantPermissions(['clipboard-read', 'clipboard-write']);
  const bytes = Buffer.from('shared with whoever holds the link');
  const [chooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    page.getByRole('button', { name: 'Upload' }).click(),
  ]);
  await chooser.setFiles({ name: NOTES_FILE_NAME, mimeType: 'text/plain', buffer: bytes });
  await expect(page.getByRole('region', { name: 'Uploads' }).getByText('Uploaded', { exact: true })).toBeVisible();
  await expect(page.getByRole('list', { name: 'Folder contents' }).getByText(NOTES_FILE_NAME)).toBeVisible();

  await page.getByRole('button', { name: `Share ${NOTES_FILE_NAME}` }).click();
  const share = page.getByRole('dialog');
  await expect(share.getByText('Not shared with anyone yet.')).toBeVisible();
  await share.getByRole('radio', { name: 'Anyone with the link' }).check();
  await share.getByLabel('Permission').selectOption('DOWNLOAD');
  await share.getByRole('button', { name: 'Share', exact: true }).click();

  // The token exists in this one response and is shown once.
  const link = share.getByLabel('Share link');
  await expect(link).toBeVisible();
  const url = await link.inputValue();
  expect(url).toMatch(/\/s\/[A-Za-z0-9_-]{43}$/);
  await share.getByRole('button', { name: 'Copy link' }).click();
  await expect(share.getByText('Link copied.')).toBeVisible();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(url);
  await expect(share.getByRole('listitem')).toContainText('Can download');
  await expect(share.getByRole('listitem')).toContainText('Active');

  // Whoever holds the link opens it in a browser that has no account and no cookie.
  const anonymous = await browser.newContext({ acceptDownloads: true });
  const visitor = await anonymous.newPage();
  const visitorErrors: Error[] = [];
  visitor.on('pageerror', (error) => visitorErrors.push(error));
  await visitor.goto(url);
  await expect(visitor.getByRole('heading', { name: NOTES_FILE_NAME })).toBeVisible();
  await expect(visitor.getByText('This link allows downloads.')).toBeVisible();
  await expect(visitor.getByRole('link', { name: 'Sign in' })).toBeVisible();
  const [download] = await Promise.all([
    visitor.waitForEvent('download'),
    visitor.getByRole('button', { name: 'Download', exact: true }).click(),
  ]);
  expect(download.suggestedFilename()).toBe(NOTES_FILE_NAME);
  expect(await readFile((await download.path()) ?? '')).toEqual(bytes);

  // Revoking ends it for the next request.
  await share.getByRole('button', { name: 'Revoke access for Anyone with the link' }).click();
  await expect(share.getByText('Revoked', { exact: true })).toBeVisible();
  await expect(share.getByLabel('Share link')).toBeHidden();
  await visitor.reload();
  await expect(visitor.getByRole('heading', { name: 'This link is not available' })).toBeVisible();
  expect(visitorErrors).toEqual([]);
  await anonymous.close();
});

test('uploads a new version, restores an earlier one and finds both in the activity', async ({ page }) => {
  await registerAndSignIn(page);
  const first = Buffer.from('first draft');
  const second = Buffer.from('second draft, a little longer');
  const [chooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    page.getByRole('button', { name: 'Upload' }).click(),
  ]);
  await chooser.setFiles({ name: NOTES_FILE_NAME, mimeType: 'text/plain', buffer: first });
  const uploads = page.getByRole('region', { name: 'Uploads' });
  await expect(uploads.getByText('Uploaded', { exact: true })).toBeVisible();

  await page.getByRole('button', { name: `Versions of ${NOTES_FILE_NAME}` }).click();
  const versions = page.getByRole('dialog');
  await expect(versions.getByRole('listitem')).toContainText('Version 1');
  await expect(versions.getByRole('listitem')).toContainText('Current');

  // A new version is an upload that names the file it extends; the dialog hands it to the panel.
  const [versionChooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    versions.getByRole('button', { name: 'Upload new version' }).click(),
  ]);
  await versionChooser.setFiles({ name: 'notes-v2.txt', mimeType: 'text/plain', buffer: second });
  await expect(page.getByRole('dialog')).toBeHidden();
  const versionUpload = uploads.getByRole('listitem').filter({ hasText: `New version of ${NOTES_FILE_NAME}` });
  await expect(versionUpload.getByText('Uploaded', { exact: true })).toBeVisible();
  // The file keeps its name: the version was uploaded under another one.
  await expect(page.getByRole('list', { name: 'Folder contents' }).getByText(NOTES_FILE_NAME)).toBeVisible();

  await page.getByRole('button', { name: `Versions of ${NOTES_FILE_NAME}` }).click();
  const history = page.getByRole('dialog');
  await expect(history.getByRole('listitem')).toHaveCount(2);
  await expect(history.getByRole('listitem').first()).toContainText('Version 2');
  await expect(history.getByRole('listitem').first()).toContainText('Current');
  await history.getByRole('button', { name: 'Restore version 1' }).click();
  await expect(history.getByText('Version 1 is the current version again.')).toBeVisible();
  await expect(history.getByRole('listitem').nth(1)).toContainText('Current');
  await history.getByRole('button', { name: 'Close' }).click();
  await expect(page.getByRole('dialog')).toBeHidden();

  const [download] = await Promise.all([
    page.waitForEvent('download'),
    page.getByRole('button', { name: `Download ${NOTES_FILE_NAME}` }).click(),
  ]);
  expect(await readFile((await download.path()) ?? '')).toEqual(first);

  await page.getByRole('link', { name: 'Activity' }).click();
  const activity = page.getByRole('list', { name: 'Activity' });
  await expect(activity.getByText('Version 1 restored')).toBeVisible();
  await expect(activity.getByText(`Version 2 of “${NOTES_FILE_NAME}” uploaded`)).toBeVisible();
  await expect(activity.getByText(`File “${NOTES_FILE_NAME}” uploaded`)).toBeVisible();
});
