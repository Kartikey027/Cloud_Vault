import { describe, expect, it } from 'vitest';
import { validateDisplayName, validateEmail, validateNewPassword } from './validation';

describe('validateEmail', () => {
  it.each(['  ada@example.com ', 'ada+tag@example.co.uk', 'ada@münchen.de', `${'a'.repeat(64)}@example.com`])(
    'accepts %j',
    (value) => {
      expect(validateEmail(value)).toBeUndefined();
    },
  );

  it.each([
    '',
    '   ',
    'ada',
    'ada@',
    '@example.com',
    'ada@example',
    'ada @example.com',
    'ada@-example.com',
    'ada@example..com',
    `${'a'.repeat(65)}@example.com`,
    `${'a'.repeat(250)}@example.com`,
  ])('rejects %j', (value) => {
    expect(validateEmail(value)).toBeDefined();
  });
});

describe('validateNewPassword', () => {
  it('accepts a password of at least 12 characters and at most 72 bytes', () => {
    expect(validateNewPassword('correct horse')).toBeUndefined();
    expect(validateNewPassword('é'.repeat(36))).toBeUndefined();
  });

  it('rejects a short password', () => {
    expect(validateNewPassword('elevenchars')).toBe('Use at least 12 characters.');
    expect(validateNewPassword('')).toBe('Enter a password.');
  });

  it('rejects a password of more than 72 bytes', () => {
    expect(validateNewPassword('é'.repeat(37))).toMatch(/at most 72 bytes/);
    expect(validateNewPassword('😀'.repeat(19))).toMatch(/at most 72 bytes/);
  });
});

describe('validateDisplayName', () => {
  it('accepts an empty or short name', () => {
    expect(validateDisplayName('')).toBeUndefined();
    expect(validateDisplayName('Ada')).toBeUndefined();
  });

  it('rejects a name of more than 120 characters', () => {
    expect(validateDisplayName('a'.repeat(121))).toBe('Use at most 120 characters.');
  });
});
