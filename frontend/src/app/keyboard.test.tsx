import { screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { createFakeApi, type FakeApi } from '../test/fakeApi';
import { renderApp, type RenderedApp } from '../test/render';
import { makeFile, makeFolder, type TestUser } from '../test/seed';

const ADA: TestUser = { email: 'ada@example.com', password: 'correct horse battery', displayName: 'Ada Lovelace' };

async function signedInApi(): Promise<FakeApi> {
  const api = createFakeApi([ADA], { usedBytes: 0 });
  await api.signIn(ADA.email, ADA.password);
  return api;
}

/** Presses Tab until the control has the focus; fails when the keyboard does not get there. */
async function tabUntil(user: RenderedApp['user'], control: HTMLElement, stops = 40): Promise<void> {
  /* oxlint-disable no-await-in-loop */
  for (let stop = 0; stop < stops && document.activeElement !== control; stop += 1) {
    await user.tab();
  }
  /* oxlint-enable no-await-in-loop */
  expect(control, `Tab did not reach the control within ${stops} stops`).toHaveFocus();
}

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

describe('the keyboard', () => {
  it('signs in without a pointer', async () => {
    const { user, router } = renderApp({ initialEntries: ['/sign-in'], api: createFakeApi([ADA]) });
    await screen.findByRole('heading', { name: 'Sign in' });

    await user.tab();
    expect(screen.getByRole('link', { name: 'CloudVault' })).toHaveFocus();
    await user.tab();
    expect(screen.getByLabelText('Email')).toHaveFocus();
    await user.keyboard(ADA.email);
    await user.tab();
    expect(screen.getByLabelText('Password')).toHaveFocus();
    await user.keyboard(ADA.password);
    await user.tab();
    expect(screen.getByRole('button', { name: 'Sign in' })).toHaveFocus();

    await user.keyboard('{Enter}');

    expect(await screen.findByRole('heading', { name: 'My Drive' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/drive');
  });

  it('offers the main content as the first stop of the signed-in app', async () => {
    const { user } = renderApp({ initialEntries: ['/drive'], api: await signedInApi() });
    await screen.findByRole('heading', { name: 'My Drive' });

    await user.tab();

    const skip = screen.getByRole('link', { name: 'Skip to main content' });
    expect(skip).toHaveFocus();
    expect(skip).toHaveAttribute('href', '#main');
    // The target can take the focus when the browser follows the link.
    const main = screen.getByRole('main');
    expect(main).toHaveAttribute('id', 'main');
    expect(main).toHaveAttribute('tabindex', '-1');
  });

  it('opens a folder with Enter', async () => {
    const api = await signedInApi();
    const folderId = await makeFolder(api, ADA, 'Reports');
    const { user, router } = renderApp({ initialEntries: ['/drive'], api });
    const contents = await screen.findByRole('list', { name: 'Folder contents' });

    await tabUntil(user, within(contents).getByRole('link', { name: 'Reports' }));
    await user.keyboard('{Enter}');

    expect(await screen.findByRole('heading', { name: 'Reports' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe(`/drive/${folderId}`);
  });

  it('creates a folder without a pointer', async () => {
    const { user } = renderApp({ initialEntries: ['/drive'], api: await signedInApi() });
    await screen.findByRole('heading', { name: 'My Drive' });

    await tabUntil(user, screen.getByRole('button', { name: 'New folder' }));
    await user.keyboard('{Enter}');
    const dialog = await screen.findByRole('dialog');

    await tabUntil(user, within(dialog).getByLabelText('Folder name'));
    await user.keyboard('Reports{Enter}');

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    const contents = await screen.findByRole('list', { name: 'Folder contents' });
    expect(within(contents).getByRole('link', { name: 'Reports' })).toBeInTheDocument();
  });

  it('opens the share dialog with Enter and closes it with Escape', async () => {
    const api = await signedInApi();
    await makeFile(api, ADA, 'notes.txt', 'hello');
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('list', { name: 'Folder contents' });

    await tabUntil(user, screen.getByRole('button', { name: 'Share notes.txt' }));
    await user.keyboard('{Enter}');
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(within(dialog).queryByText('Loading shares')).not.toBeInTheDocument());

    await tabUntil(user, within(dialog).getByRole('button', { name: 'Close' }));
    await user.keyboard('{Escape}');

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });

  it('reaches every action of an item, and the sort and view controls, with Tab', async () => {
    const api = await signedInApi();
    await makeFile(api, ADA, 'notes.txt', 'hello');
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    const contents = await screen.findByRole('list', { name: 'Folder contents' });

    // The toolbar comes before the items, in the order it is drawn.
    await tabUntil(user, screen.getByRole('button', { name: 'New folder' }));
    await user.tab();
    expect(screen.getByRole('button', { name: 'Upload' })).toHaveFocus();
    await user.tab();
    expect(screen.getByRole('combobox', { name: 'Sort' })).toHaveFocus();
    await user.tab();
    expect(screen.getByRole('button', { name: 'Grid' })).toHaveFocus();
    expect(screen.getByRole('button', { name: 'Grid' })).toHaveAttribute('aria-pressed', 'true');
    await user.tab();
    expect(screen.getByRole('button', { name: 'List' })).toHaveFocus();

    // Then the item itself and its actions, each named after the item.
    await tabUntil(user, within(contents).getByRole('button', { name: 'Download notes.txt' }));
    await user.tab();
    expect(within(contents).getByRole('button', { name: 'Versions of notes.txt' })).toHaveFocus();
    await user.tab();
    expect(within(contents).getByRole('button', { name: 'Share notes.txt' })).toHaveFocus();
    await user.tab();
    expect(within(contents).getByRole('button', { name: 'Rename notes.txt' })).toHaveFocus();
    await user.tab();
    expect(within(contents).getByRole('button', { name: 'Move notes.txt' })).toHaveFocus();
    await user.tab();
    expect(within(contents).getByRole('button', { name: 'Delete notes.txt' })).toHaveFocus();
  });

  it('changes the sort order with the keyboard', async () => {
    const api = await signedInApi();
    await makeFile(api, ADA, 'b.txt', 'b');
    await makeFile(api, ADA, 'a.txt', 'a');
    const { user, router } = renderApp({ initialEntries: ['/drive'], api });
    const contents = await screen.findByRole('list', { name: 'Folder contents' });
    expect(within(contents).getAllByRole('listitem').map((item) => item.textContent?.slice(0, 5))).toEqual([
      'a.txt',
      'b.txt',
    ]);

    await tabUntil(user, screen.getByRole('combobox', { name: 'Sort' }));
    await user.selectOptions(screen.getByRole('combobox', { name: 'Sort' }), 'name:desc');

    await waitFor(() => expect(router.state.location.search).toContain('sort=name'));
    await waitFor(() =>
      expect(within(screen.getByRole('list', { name: 'Folder contents' })).getAllByRole('listitem')[0]).toHaveTextContent(
        'b.txt',
      ),
    );
  });
});
