package com.cloudvault.common;

/**
 * A PATCH field that distinguishes "omitted" from "explicitly null" (ADR-003).
 *
 * <p>{@code absent()} means the client left the field out, so the value is unchanged;
 * {@code of(null)} means the client sent {@code null} on purpose, e.g. to move an item to the
 * drive root.
 */
public record PatchField<T>(boolean present, T value) {

  private static final PatchField<?> ABSENT = new PatchField<>(false, null);

  @SuppressWarnings("unchecked")
  public static <T> PatchField<T> absent() {
    return (PatchField<T>) ABSENT;
  }

  public static <T> PatchField<T> of(T value) {
    return new PatchField<>(true, value);
  }

  public boolean isPresent() {
    return present;
  }
}
