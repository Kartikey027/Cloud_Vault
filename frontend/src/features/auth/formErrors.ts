import { ApiError } from '../../api/problem';

export type FieldErrors<Field extends string> = Partial<Record<Field, string>>;

export function hasFieldErrors<Field extends string>(errors: FieldErrors<Field>): boolean {
  return Object.values(errors).some((message) => message !== undefined);
}

/** The messages the server returned for the given form fields. */
export function serverFieldErrors<Field extends string>(
  error: unknown,
  fields: readonly Field[],
): FieldErrors<Field> {
  const errors: FieldErrors<Field> = {};
  if (error instanceof ApiError) {
    for (const field of fields) {
      const message = error.messageFor(field);
      if (message) {
        errors[field] = message;
      }
    }
  }
  return errors;
}
