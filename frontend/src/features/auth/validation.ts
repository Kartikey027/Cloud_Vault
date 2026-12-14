/** The rules the API enforces on registration, mirrored so a mistake is caught before the request. */
export const EMAIL_MAX_LENGTH = 254;
export const PASSWORD_MIN_LENGTH = 12;
export const PASSWORD_MAX_BYTES = 72;
export const DISPLAY_NAME_MAX_LENGTH = 120;

/** The local part may hold anything but whitespace, control characters and `@`. */
const LOCAL_PART = /^[^\s@]+$/;
/** At least two labels, each alphanumeric with hyphens allowed inside. */
const DOMAIN = /^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$/;
const LOCAL_PART_MAX_LENGTH = 64;

export function validateEmail(email: string): string | undefined {
  const value = email.trim();
  if (!value) {
    return 'Enter your email address.';
  }
  if (value.length > EMAIL_MAX_LENGTH) {
    return `Use at most ${EMAIL_MAX_LENGTH} characters.`;
  }
  const at = value.lastIndexOf('@');
  const localPart = value.slice(0, at);
  if (at <= 0 || localPart.length > LOCAL_PART_MAX_LENGTH || !LOCAL_PART.test(localPart)) {
    return 'Enter a valid email address.';
  }
  return isDomain(value.slice(at + 1)) ? undefined : 'Enter a valid email address.';
}

/** Applies the domain rule to the ASCII form, so an internationalised domain is judged like the API judges it. */
function isDomain(domain: string): boolean {
  let ascii = domain;
  try {
    ascii = new URL(`http://${domain}`).hostname;
  } catch {
    return false;
  }
  return DOMAIN.test(ascii);
}

export function validateNewPassword(password: string): string | undefined {
  if (!password) {
    return 'Enter a password.';
  }
  if (password.length < PASSWORD_MIN_LENGTH) {
    return `Use at least ${PASSWORD_MIN_LENGTH} characters.`;
  }
  // The server hashes the password with BCrypt, which ignores everything past 72 bytes.
  if (new TextEncoder().encode(password).length > PASSWORD_MAX_BYTES) {
    return `Use at most ${PASSWORD_MAX_BYTES} bytes. Characters outside ASCII, such as emoji, count for more than one.`;
  }
  return undefined;
}

export function validateDisplayName(displayName: string): string | undefined {
  if (displayName.trim().length > DISPLAY_NAME_MAX_LENGTH) {
    return `Use at most ${DISPLAY_NAME_MAX_LENGTH} characters.`;
  }
  return undefined;
}
