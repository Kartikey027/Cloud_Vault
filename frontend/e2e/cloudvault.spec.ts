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
