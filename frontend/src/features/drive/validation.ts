/**
 * The rules the API applies to folder and file names (`Names.normalize`), mirrored so a mistake is
 * caught before the request.
 */
export const NAME_MAX_LENGTH = 255;

/** Whether the code unit is one of those `String.trim()` removes in Java: U+0000 to U+0020. */
function isJavaWhitespace(code: number): boolean {
  return code <= 0x20;
}

/** Trims what `String.trim()` trims in Java, which is not what `String.prototype.trim` trims. */
function trimAscii(value: string): string {
  let start = 0;
  let end = value.length;
  while (start < end && isJavaWhitespace(value.charCodeAt(start))) {
    start += 1;
  }
  while (end > start && isJavaWhitespace(value.charCodeAt(end - 1))) {
    end -= 1;
  }
  return value.slice(start, end);
}

/** U+0000–U+001F and U+007F–U+009F are the characters `Character.isISOControl` matches in Java. */
function hasControlCharacter(value: string): boolean {
  for (let index = 0; index < value.length; index += 1) {
    const code = value.charCodeAt(index);
    if (code <= 0x1f || (code >= 0x7f && code <= 0x9f)) {
      return true;
    }
  }
  return false;
}

/** The name as the API stores it: trimmed and in NFC. */
export function normalizeItemName(raw: string): string {
  return trimAscii(raw).normalize('NFC');
}

export function validateItemName(raw: string, label = 'Name'): string | undefined {
  const name = normalizeItemName(raw);
  if (!name) {
    return `${label} is required.`;
  }
  if (name.length > NAME_MAX_LENGTH) {
    return `${label} must be at most ${NAME_MAX_LENGTH} characters.`;
  }
  if (name.includes('/') || name.includes('\\')) {
    return `${label} must not contain '/' or '\\'.`;
  }
  if (hasControlCharacter(name)) {
    return `${label} must not contain control characters.`;
  }
  if (/^\.+$/.test(name)) {
    return `${label} must not consist only of dots.`;
  }
  return undefined;
}
