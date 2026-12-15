import { randomUUID } from 'node:crypto';
import { createRequire } from 'node:module';
import { expect, test, type Locator, type Page } from '@playwright/test';

// The rule engine of axe-core, injected into the page under test.
const require = createRequire(import.meta.url);
const AXE_SOURCE = require.resolve('axe-core');

const PASSWORD = 'correct horse battery staple';
const NOTES_FILE_NAME = 'notes.txt';

interface AxeViolation {
  id: string;
  impact: string | null;
  help: string;
  nodes: { target: string[] }[];
}

declare global {
  interface Window {
    axe?: { run: (context: Document) => Promise<{ violations: AxeViolation[] }> };
  }
}

/** The violations axe-core finds on the page right now, one line each. */
async function accessibilityProblems(page: Page): Promise<string[]> {
  await page.addScriptTag({ path: AXE_SOURCE });
  return page.evaluate(async () => {
    const axe = window.axe;
    if (!axe) {
      throw new Error('axe-core was not injected into the page.');
    }
    const results = await axe.run(document);
    return results.violations.map(
      (violation) =>
        `${violation.id} (${violation.impact}): ${violation.help} — ${violation.nodes
          .map((node) => node.target.join(' '))
          .join(', ')}`,
    );
  });
}

async function expectNoProblems(page: Page): Promise<void> {
  expect(await accessibilityProblems(page)).toEqual([]);
}

/** Presses Tab until the control has the focus; fails when the keyboard does not get there. */
async function tabTo(page: Page, control: Locator, stops = 60): Promise<void> {
  await control.waitFor({ state: 'attached', timeout: 10_000 });
  /* oxlint-disable no-await-in-loop */
  for (let step = 0; step < stops; step += 1) {
    if (await control.evaluate((element) => element === document.activeElement)) {
      return;
    }
    await page.keyboard.press('Tab');
  }
  /* oxlint-enable no-await-in-loop */
  throw new Error(`Tab did not reach the control within ${stops} stops.`);
}

test('the pages and dialogs of the main flows have no automatically detectable accessibility problems', async ({
  page,
  browser,
}) => {
  const email = `e2e-${randomUUID()}@example.com`;
  await page.goto('/register');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Name').fill('E2E User');
  await page.getByLabel('Password').fill(PASSWORD);
  await page.getByRole('button', { name: 'Create account' }).click();
  await expect(page.getByRole('heading', { name: 'My Drive' })).toBeVisible();
  await expectNoProblems(page);

  // A dialog, and the page behind it.
  await page.getByRole('button', { name: 'New folder' }).click();
  const newFolder = page.getByRole('dialog');
  await expect(newFolder).toBeVisible();
  await expectNoProblems(page);
  await newFolder.getByLabel('Folder name').fill('Reports');
  await newFolder.getByRole('button', { name: 'Create' }).click();
  await expect(newFolder).toBeHidden();
  await expectNoProblems(page);

  // A file, with the upload panel that reports its progress.
  const [chooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    page.getByRole('button', { name: 'Upload' }).click(),
  ]);
  await chooser.setFiles({ name: NOTES_FILE_NAME, mimeType: 'text/plain', buffer: Buffer.from('hello world') });
  await expect(page.getByRole('region', { name: 'Uploads' }).getByText('Uploaded', { exact: true })).toBeVisible();
  await expectNoProblems(page);

  // The share dialog, before and after a link was created.
  await page.getByRole('button', { name: `Share ${NOTES_FILE_NAME}` }).click();
  const share = page.getByRole('dialog');
  await expect(share.getByText('Not shared with anyone yet.')).toBeVisible();
  await expectNoProblems(page);
  await share.getByRole('radio', { name: 'Anyone with the link' }).check();
  await share.getByRole('button', { name: 'Share', exact: true }).click();
  await expect(share.getByLabel('Share link')).toBeVisible();
  await expectNoProblems(page);
  const url = await share.getByLabel('Share link').inputValue();
  await share.getByRole('button', { name: 'Close' }).click();
  await expect(share).toBeHidden();

  // The version history.
  await page.getByRole('button', { name: `Versions of ${NOTES_FILE_NAME}` }).click();
  const versions = page.getByRole('dialog');
  await expect(versions.getByRole('listitem')).toContainText('Version 1');
  await expectNoProblems(page);
  await versions.getByRole('button', { name: 'Close' }).click();
  await expect(versions).toBeHidden();

  await page.getByRole('link', { name: 'Activity' }).click();
  await expect(page.getByRole('list', { name: 'Activity' })).toBeVisible();
  await expectNoProblems(page);

  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByRole('heading', { name: 'Sign in' })).toBeVisible();
  await expectNoProblems(page);

  // The page a link opens for somebody without an account.
  const anonymous = await browser.newContext();
  const visitor = await anonymous.newPage();
  await visitor.goto(url);
  await expect(visitor.getByRole('heading', { name: NOTES_FILE_NAME })).toBeVisible();
  await expectNoProblems(visitor);
  await anonymous.close();
});

test('signing in, creating a folder, opening it and sharing it work with the keyboard alone', async ({ page }) => {
  const email = `e2e-${randomUUID()}@example.com`;
  await page.goto('/register');

  await tabTo(page, page.getByLabel('Email'));
  await page.keyboard.type(email);
  await page.keyboard.press('Tab');
  await expect(page.getByLabel('Name')).toBeFocused();
  await page.keyboard.type('E2E User');
  await page.keyboard.press('Tab');
  await expect(page.getByLabel('Password')).toBeFocused();
  await page.keyboard.type(PASSWORD);
  // Enter in a field sends the form.
  await page.keyboard.press('Enter');
  await expect(page.getByRole('heading', { name: 'My Drive' })).toBeVisible();

  // The first stop is the way past the navigation, and it moves the focus to the content.
  await page.keyboard.press('Tab');
  await expect(page.getByRole('link', { name: 'Skip to main content' })).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(page.getByRole('main')).toBeFocused();

  const newFolderButton = page.getByRole('button', { name: 'New folder' });
  await tabTo(page, newFolderButton);
  await page.keyboard.press('Enter');
  const newFolder = page.getByRole('dialog');
  await expect(newFolder).toBeVisible();
  // The browser puts the focus on the first control of a modal dialog.
  await expect(newFolder.getByLabel('Folder name')).toBeFocused();
  await page.keyboard.type('Reports');
  await page.keyboard.press('Enter');
  await expect(newFolder).toBeHidden();
  // Closing a dialog gives the focus back to what opened it.
  await expect(newFolderButton).toBeFocused();

  // The share dialog of the new folder, opened and closed from the keyboard.
  const contents = page.getByRole('list', { name: 'Folder contents' });
  const shareButton = contents.getByRole('button', { name: 'Share Reports' });
  await tabTo(page, shareButton);
  await page.keyboard.press('Enter');
  const share = page.getByRole('dialog');
  await expect(share).toBeVisible();
  // Tab keeps cycling inside the dialog: the page behind it is inert, so the focus never lands
  // on one of its controls. Between the last and the first control of a modal dialog the browser
  // passes through its own interface, which the page sees as the body.
  /* oxlint-disable no-await-in-loop */
  for (let step = 0; step < 15; step += 1) {
    await page.keyboard.press('Tab');
    const inside = await page.evaluate(() => {
      const active = document.activeElement;
      return document.querySelector('dialog')?.contains(active) === true || active === document.body;
    });
    expect(inside).toBe(true);
  }
  /* oxlint-enable no-await-in-loop */
  await page.keyboard.press('Escape');
  await expect(share).toBeHidden();
  await expect(shareButton).toBeFocused();

  // A folder is a link, and Enter follows it.
  await tabTo(page, contents.getByRole('link', { name: 'Reports' }));
  await page.keyboard.press('Enter');
  await expect(page.getByRole('heading', { name: 'Reports' })).toBeVisible();
});
