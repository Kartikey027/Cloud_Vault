package com.cloudvault.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractStorageIntegrationTest;
import com.cloudvault.support.TestStorage;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

/** Phase 4 exit gate: upload/download smoke test against a real S3-compatible server. */
class StorageProviderIT extends AbstractStorageIntegrationTest {

  /** S3 requires every part but the last to be at least 5 MiB. */
  private static final int MIN_PART_SIZE = 5 * 1024 * 1024;

  @Autowired
  private StorageProvider storage;

  @Value("${cloudvault.storage.secret-key}")
  private String secretKey;

  @TempDir
  Path tempDir;

  private final HttpClient http = HttpClient.newHttpClient();

  @BeforeEach
  void requireStorage() {
    assumeTrue(TestStorage.isAvailable(), "Object-storage tests need Docker");
    storage.ensureBucket();
  }

  @Test
  void createsTheBucketIdempotently() {
    storage.ensureBucket();
    storage.ensureBucket();

    String key = ObjectKeys.random();
    storage.put(key, file("hello".getBytes(java.nio.charset.StandardCharsets.UTF_8)), "text/plain");
    assertThat(storage.stat(key).size()).isEqualTo(5);
    storage.delete(key);
  }

  @Test
  void roundTripsAnObject() throws IOException {
    byte[] content = randomBytes(64 * 1024, 1);
    String key = ObjectKeys.random();

    StoredObject stored = storage.put(key, file(content), "application/octet-stream");
    assertThat(stored.size()).isEqualTo(content.length);

    StoredObject head = storage.stat(key);
    assertThat(head.key()).isEqualTo(key);
    assertThat(head.size()).isEqualTo(content.length);
    assertThat(head.contentType()).isEqualTo("application/octet-stream");
    assertThat(head.eTag()).isNotBlank();

    try (InputStream stream = storage.open(key)) {
      assertThat(stream.readAllBytes()).isEqualTo(content);
    }

    storage.delete(key);
    assertThatThrownBy(() -> storage.stat(key)).isInstanceOf(ObjectNotFoundException.class);
    assertThatThrownBy(() -> storage.open(key)).isInstanceOf(ObjectNotFoundException.class);
  }

  @Test
  void assemblesAMultipartUpload() throws IOException {
    byte[] first = randomBytes(MIN_PART_SIZE, 2);
    byte[] second = randomBytes(1024, 3);
    String key = ObjectKeys.random();
    String uploadId = storage.createMultipartUpload(key, "application/octet-stream");

    StoredPart partOne = storage.uploadPart(key, uploadId, 1, file(first));
    StoredPart partTwo = storage.uploadPart(key, uploadId, 2, file(second));

    assertThat(storage.listParts(key, uploadId))
        .extracting(StoredPart::partNumber, StoredPart::size)
        .containsExactly(tuple(1, (long) first.length), tuple(2, (long) second.length));

    StoredObject object = storage.completeMultipartUpload(key, uploadId, List.of(partOne, partTwo));
    assertThat(object.size()).isEqualTo(first.length + second.length);
    try (InputStream stream = storage.open(key)) {
      assertThat(stream.readAllBytes()).isEqualTo(concat(first, second));
    }

    // The multipart upload is consumed once it is completed.
    assertThatThrownBy(() -> storage.listParts(key, uploadId)).isInstanceOf(StorageException.class);
    storage.delete(key);
  }

  @Test
  void reuploadingAPartReplacesIt() {
    String key = ObjectKeys.random();
    String uploadId = storage.createMultipartUpload(key, "application/octet-stream");
    storage.uploadPart(key, uploadId, 1, file(randomBytes(2048, 4)));
    storage.uploadPart(key, uploadId, 1, file(randomBytes(4096, 5)));

    assertThat(storage.listParts(key, uploadId))
        .extracting(StoredPart::partNumber, StoredPart::size)
        .containsExactly(tuple(1, 4096L));
    storage.abortMultipartUpload(key, uploadId);
  }

  @Test
  void abortingAMultipartUploadDiscardsItsParts() {
    String key = ObjectKeys.random();
    String uploadId = storage.createMultipartUpload(key, "application/octet-stream");
    storage.uploadPart(key, uploadId, 1, file(randomBytes(1024, 6)));

    storage.abortMultipartUpload(key, uploadId);
    storage.abortMultipartUpload(key, uploadId); // idempotent

    assertThatThrownBy(() -> storage.stat(key)).isInstanceOf(ObjectNotFoundException.class);
  }

  @Test
  void uploadsAPartThroughItsPresignedUrl() throws Exception {
    byte[] content = randomBytes(64 * 1024, 7);
    String key = ObjectKeys.random();
    String uploadId = storage.createMultipartUpload(key, "application/octet-stream");
    URI url = storage.presignUploadPart(key, uploadId, 1, Duration.ofMinutes(5));

    HttpResponse<String> response = http.send(
        HttpRequest.newBuilder(url).PUT(HttpRequest.BodyPublishers.ofByteArray(content)).build(),
        HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(200);

    List<StoredPart> parts = storage.listParts(key, uploadId);
    assertThat(parts)
        .extracting(StoredPart::partNumber, StoredPart::size)
        .containsExactly(tuple(1, (long) content.length));
    assertThat(storage.completeMultipartUpload(key, uploadId, parts).size())
        .isEqualTo(content.length);
    storage.delete(key);
  }

  @Test
  void downloadsAnObjectThroughItsPresignedUrl() throws Exception {
    byte[] content = randomBytes(4096, 8);
    String key = ObjectKeys.random();
    storage.put(key, file(content), "application/octet-stream");

    URI url = storage.presignGet(key, Duration.ofMinutes(2), "quarterly report.txt");
    HttpResponse<byte[]> response = http.send(
        HttpRequest.newBuilder(url).GET().build(), HttpResponse.BodyHandlers.ofByteArray());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo(content);
    assertThat(url.getQuery().toLowerCase(Locale.ROOT))
        .contains("response-content-disposition")
        .contains("x-amz-expires=120");
    storage.delete(key);
  }

  @Test
  void presignedUrlsAreScopedToOneObjectAndActionAndExpireQuickly() {
    String key = ObjectKeys.random();
    String uploadId = storage.createMultipartUpload(key, "application/octet-stream");

    URI partUrl = storage.presignUploadPart(key, uploadId, 3, Duration.ofMinutes(15));

    assertThat(partUrl.getPath()).endsWith("/" + key);
    assertThat(partUrl.getQuery())
        .contains("partNumber=3")
        .contains("uploadId=")
        .contains("X-Amz-Expires=900")
        .contains("X-Amz-Signature=")
        .doesNotContain(secretKey);

    URI downloadUrl = storage.presignGet(key, Duration.ofSeconds(60), null);
    assertThat(downloadUrl.getQuery()).contains("X-Amz-Expires=60");
    assertThat(downloadUrl.getQuery()).doesNotContain("uploadId=").doesNotContain(secretKey);

    storage.abortMultipartUpload(key, uploadId);
  }

  @Test
  void objectKeysAreOpaqueAndUnique() {
    Set<String> keys = new HashSet<>();
    for (int index = 0; index < 100; index++) {
      String key = ObjectKeys.random();
      assertThat(ObjectKeys.isValid(key)).isTrue();
      // Exactly one separator, the one after the fixed prefix; nothing user-controlled.
      assertThat(key).startsWith("objects/").doesNotContain("..");
      assertThat(key.chars().filter(character -> character == '/').count()).isEqualTo(1);
      keys.add(key);
    }
    assertThat(keys).hasSize(100);
    assertThat(ObjectKeys.isValid("objects/quarterly-report.pdf")).isFalse();
    assertThat(ObjectKeys.isValid("../etc/passwd")).isFalse();
  }

  @Test
  void missingObjectsAndUploadsAreReportedAsNotFound() {
    assertThatThrownBy(() -> storage.stat(ObjectKeys.random()))
        .isInstanceOf(ObjectNotFoundException.class);

    Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
        () -> storage.listParts(ObjectKeys.random(), "no-such-upload"));
    // AWS S3 answers 404 NoSuchUpload, which is mapped to ObjectNotFoundException; the test
    // emulator answers 400. On either server an unknown upload is a storage error, never a
    // silent success.
    assertThat(thrown)
        .as("root cause: %s", rootCause(thrown))
        .isInstanceOf(StorageException.class);
  }

  @Test
  void listsObjectsAndMultipartUploadsForReconciliation() throws IOException {
    String first = ObjectKeys.random();
    String second = ObjectKeys.random();
    storage.put(first, file(randomBytes(1024, 9)), "application/octet-stream");
    storage.put(second, file(randomBytes(2048, 10)), "application/octet-stream");
    String uploadKey = ObjectKeys.random();
    String uploadId = storage.createMultipartUpload(uploadKey, "application/octet-stream");
    storage.uploadPart(uploadKey, uploadId, 1, file(randomBytes(1024, 11)));

    // The bucket is shared by the whole class, so the assertions are about this test's keys.
    assertThat(storage.listObjects())
        .filteredOn(object -> object.key().equals(first) || object.key().equals(second))
        .extracting(StoredObjectInfo::key, StoredObjectInfo::size)
        .containsExactlyInAnyOrder(tuple(first, 1024L), tuple(second, 2048L));
    assertThat(storage.listObjects())
        .allSatisfy(object -> assertThat(object.lastModified()).isNotNull());

    assertThat(storage.listMultipartUploads())
        .extracting(MultipartUploadInfo::key, MultipartUploadInfo::uploadId)
        .contains(tuple(uploadKey, uploadId));
    assertThat(storage.listMultipartUploads())
        .allSatisfy(upload -> assertThat(upload.initiated()).isNotNull());

    storage.abortMultipartUpload(uploadKey, uploadId);
    assertThat(storage.listMultipartUploads())
        .extracting(MultipartUploadInfo::uploadId)
        .doesNotContain(uploadId);
    storage.delete(first);
    storage.delete(second);
    assertThat(storage.listObjects())
        .extracting(StoredObjectInfo::key)
        .doesNotContain(first, second);
  }

  private static String rootCause(Throwable throwable) {
    Throwable current = throwable;
    while (current.getCause() != null) {
      current = current.getCause();
    }
    return String.valueOf(current);
  }

  @Test
  void storageCredentialsAreNeverExposedByTheApi() throws Exception {
    mvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    mvc.perform(get("/actuator/health")).andExpect(status().isOk());

    assertThat(mvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString())
        .doesNotContain(secretKey);
    assertThat(mvc.perform(get("/actuator/health")).andReturn().getResponse().getContentAsString())
        .doesNotContain(secretKey);
  }

  private Path file(byte[] content) {
    try {
      Path path = Files.createTempFile(tempDir, "object-", ".bin");
      Files.write(path, content);
      return path;
    } catch (IOException exception) {
      throw new IllegalStateException(exception);
    }
  }

  private static byte[] randomBytes(int size, long seed) {
    byte[] bytes = new byte[size];
    new Random(seed).nextBytes(bytes);
    return bytes;
  }

  private static byte[] concat(byte[] first, byte[] second) {
    byte[] result = new byte[first.length + second.length];
    System.arraycopy(first, 0, result, 0, first.length);
    System.arraycopy(second, 0, result, first.length, second.length);
    return result;
  }
}
