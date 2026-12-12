package com.cloudvault.jobs.service;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Guesses a content type from the first bytes of an object. The type a client declared is not
 * evidence; this is what the server can tell for itself (PROJECT_SPEC §4). Unknown bytes are
 * {@code application/octet-stream}; nothing is ever trusted to a file name.
 */
public final class ContentTypes {

  private ContentTypes() {}

  public static String detect(byte[] head) {
    if (startsWith(head, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
      return "image/png";
    }
    if (startsWith(head, 0xFF, 0xD8, 0xFF)) {
      return "image/jpeg";
    }
    if (startsWith(head, 0x47, 0x49, 0x46, 0x38, 0x37, 0x61)
        || startsWith(head, 0x47, 0x49, 0x46, 0x38, 0x39, 0x61)) {
      return "image/gif";
    }
    if (startsWith(head, 0x25, 0x50, 0x44, 0x46, 0x2D)) {
      return "application/pdf";
    }
    if (startsWith(head, 0x50, 0x4B, 0x03, 0x04)) {
      return "application/zip";
    }
    if (startsWith(head, 0x1F, 0x8B)) {
      return "application/gzip";
    }
    if (startsWith(head, 0x52, 0x49, 0x46, 0x46) && matchesAt(head, 8, 0x57, 0x45, 0x42, 0x50)) {
      return "image/webp";
    }
    if (matchesAt(head, 4, 0x66, 0x74, 0x79, 0x70)) {
      return "video/mp4";
    }
    if (startsWith(head, 0x49, 0x44, 0x33)
        || startsWith(head, 0xFF, 0xFB)
        || startsWith(head, 0xFF, 0xF3)) {
      return "audio/mpeg";
    }
    return isText(head) ? "text/plain" : "application/octet-stream";
  }

  private static boolean startsWith(byte[] head, int... prefix) {
    return matchesAt(head, 0, prefix);
  }

  private static boolean matchesAt(byte[] head, int offset, int... expected) {
    if (head.length < offset + expected.length) {
      return false;
    }
    for (int index = 0; index < expected.length; index++) {
      if ((head[offset + index] & 0xFF) != expected[index]) {
        return false;
      }
    }
    return true;
  }

  /**
   * Text is valid UTF-8 without control characters other than tab, line feed, carriage return and
   * form feed.
   */
  private static boolean isText(byte[] head) {
    int end = completeUtf8Prefix(head);
    if (end == 0) {
      return false;
    }
    String text;
    try {
      text = StandardCharsets.UTF_8.newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(head, 0, end))
          .toString();
    } catch (CharacterCodingException exception) {
      return false;
    }
    for (int index = 0; index < text.length(); index++) {
      char character = text.charAt(index);
      if (character == '\t' || character == '\n' || character == '\r' || character == '\f') {
        continue;
      }
      if (Character.isISOControl(character)) {
        return false;
      }
    }
    return true;
  }

  /** The length of the longest prefix that does not end in the middle of a UTF-8 sequence. */
  private static int completeUtf8Prefix(byte[] head) {
    int end = head.length;
    while (end > 0 && (head[end - 1] & 0xC0) == 0x80) {
      end--;
    }
    if (end > 0 && (head[end - 1] & 0x80) != 0) {
      end--;
    }
    return end;
  }
}
