package com.cloudvault.jobs.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Content-type detection from the first bytes of an object. The type a client declared is not
 * evidence, and a file name is never looked at; what is not recognised is binary.
 */
class ContentTypesTest {

  @Test
  void recognisesTheSignaturesItClaimsTo() {
    assertThat(ContentTypes.detect(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        .isEqualTo("image/png");
    assertThat(ContentTypes.detect(bytes(0xFF, 0xD8, 0xFF, 0xE0))).isEqualTo("image/jpeg");
    assertThat(ContentTypes.detect(bytes(0x47, 0x49, 0x46, 0x38, 0x39, 0x61)))
        .isEqualTo("image/gif");
    assertThat(ContentTypes.detect(bytes(0x47, 0x49, 0x46, 0x38, 0x37, 0x61)))
        .isEqualTo("image/gif");
    assertThat(ContentTypes.detect(bytes(0x25, 0x50, 0x44, 0x46, 0x2D, 0x31)))
        .isEqualTo("application/pdf");
    assertThat(ContentTypes.detect(bytes(0x50, 0x4B, 0x03, 0x04))).isEqualTo("application/zip");
    assertThat(ContentTypes.detect(bytes(0x1F, 0x8B, 0x08))).isEqualTo("application/gzip");
    assertThat(ContentTypes.detect(bytes(0x49, 0x44, 0x33, 0x04))).isEqualTo("audio/mpeg");
    assertThat(ContentTypes.detect(bytes(0xFF, 0xFB, 0x90))).isEqualTo("audio/mpeg");
  }

  @Test
  void looksPastTheLeadingBytesForContainerFormats() {
    byte[] webp = bytes(0x52, 0x49, 0x46, 0x46, 0x00, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50);
    assertThat(ContentTypes.detect(webp)).isEqualTo("image/webp");
    byte[] mp4 = bytes(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6D, 0x70, 0x34, 0x32);
    assertThat(ContentTypes.detect(mp4)).isEqualTo("video/mp4");
    // RIFF is a container; without WEBP behind it, this is not an image.
    byte[] riff = bytes(0x52, 0x49, 0x46, 0x46, 0x00, 0x00, 0x00, 0x00, 0x57, 0x41, 0x56, 0x45);
    assertThat(ContentTypes.detect(riff)).isEqualTo("application/octet-stream");
  }

  @Test
  void textIsRecognisedInAsciiAndUtf8() {
    assertThat(ContentTypes.detect("hello, world\n".getBytes(StandardCharsets.UTF_8)))
        .isEqualTo("text/plain");
    assertThat(ContentTypes.detect("Grüße, 世界 — café".getBytes(StandardCharsets.UTF_8)))
        .isEqualTo("text/plain");
    assertThat(ContentTypes.detect("tab\tand\r\nnewlines\f".getBytes(StandardCharsets.UTF_8)))
        .isEqualTo("text/plain");
  }

  @Test
  void aHeadCutInTheMiddleOfACharacterIsStillText() {
    // 512 bytes of text whose last character — three bytes in UTF-8 — is cut after two.
    byte[] head = new byte[512];
    byte[] text = "a".repeat(510).getBytes(StandardCharsets.UTF_8);
    System.arraycopy(text, 0, head, 0, text.length);
    head[510] = (byte) 0xE2;
    head[511] = (byte) 0x82;

    assertThat(ContentTypes.detect(head)).isEqualTo("text/plain");
  }

  @Test
  void anythingElseIsBinary() {
    assertThat(ContentTypes.detect(new byte[0])).isEqualTo("application/octet-stream");
    assertThat(ContentTypes.detect(bytes(0x00, 0x01, 0x02)))
        .isEqualTo("application/octet-stream");
    assertThat(ContentTypes.detect(bytes(0x61, 0x00, 0x62)))
        .isEqualTo("application/octet-stream");
    assertThat(ContentTypes.detect(bytes(0x61, 0x07))).isEqualTo("application/octet-stream");
    // An invalid UTF-8 sequence in the middle is not text.
    assertThat(ContentTypes.detect(bytes(0x61, 0xE2, 0x82, 0x41)))
        .isEqualTo("application/octet-stream");
    // A signature that is cut short is not a signature.
    assertThat(ContentTypes.detect(bytes(0x89, 0x50, 0x4E))).isEqualTo("application/octet-stream");
    assertThat(ContentTypes.detect(bytes(0x50, 0x4B, 0x03))).isEqualTo("application/octet-stream");
  }

  private static byte[] bytes(int... values) {
    byte[] result = new byte[values.length];
    for (int index = 0; index < values.length; index++) {
      result[index] = (byte) values[index];
    }
    return result;
  }
}
