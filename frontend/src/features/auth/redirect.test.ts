import { describe, expect, it } from 'vitest';
import { safeRedirect } from './redirect';

describe('safeRedirect', () => {
  it.each([
    ['/drive', '/drive'],
    ['/drive?sort=name', '/drive?sort=name'],
    ['/drive#top', '/drive#top'],
    ['/sign-in-again', '/sign-in-again'],
    [null, '/drive'],
    ['', '/drive'],
    ['drive', '/drive'],
    ['https://evil.example/steal', '/drive'],
    ['//evil.example/steal', '/drive'],
    ['/\\evil.example', '/drive'],
    ['/sign-in', '/drive'],
    ['/register?redirect=/drive', '/drive'],
  ])('turns %j into %j', (value, expected) => {
    expect(safeRedirect(value)).toBe(expected);
  });
});
