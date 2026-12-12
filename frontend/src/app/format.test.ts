import { describe, expect, it } from 'vitest';
import { formatBytes } from './format';

describe('formatBytes', () => {
  it.each([
    [0, '0 B'],
    [-1, '0 B'],
    [999, '999 B'],
    [1_000, '1 KB'],
    [1_200_000_000, '1.2 GB'],
    [10_000_000_000, '10 GB'],
    [850_000_000_000, '850 GB'],
    [1_500_000_000_000, '1.5 TB'],
  ])('formats %i as %j', (bytes, expected) => {
    expect(formatBytes(bytes)).toBe(expected);
  });
});
