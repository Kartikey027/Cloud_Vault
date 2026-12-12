package com.cloudvault.jobs.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.jobs.domain.JobType;
import com.cloudvault.jobs.repository.ReconciliationRepository;
import com.cloudvault.storage.MultipartUploadInfo;
import com.cloudvault.storage.ObjectKeys;
import com.cloudvault.storage.StorageException;
import com.cloudvault.storage.StorageProvider;
import com.cloudvault.storage.StoredObject;
import com.cloudvault.storage.StoredObjectInfo;
import com.cloudvault.storage.StoredPart;
import com.cloudvault.support.AbstractIntegrationTest;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Storage reconciliation (ADR-011): what the object store holds and the database no longer refers
 * to is reclaimed — and nothing else is. The references are the real database; the store is a
 * fake so that the age of an object, which a real server will not let a test choose, can be
 * decided.
 */
class StorageReconciliationIT extends AbstractIntegrationTest {

  /** Comfortably older than the configured grace period. */
  private static final Duration OLD = Duration.ofHours(30);

  @Autowired
  private JobService jobs;

  @Autowired
  private CloudVaultProperties properties;

  private final FakeStorage storage = new FakeStorage();

  // ---- Tests ---------------------------------------------------------------------------------

  @Test
  void anObjectNoRowRefersToIsDeletedOnceItIsPastTheGracePeriod() {
    UUID owner = insertUser("reconcile@example.com");
    UUID fileId = insertFile(owner, null, "kept.txt");
    String versionKey = ObjectKeys.random();
    insertVersion(fileId, versionKey);
    String activeKey = ObjectKeys.random();
    insertSession(owner, activeKey, "ACTIVE", "active-upload");
    String finalizingKey = ObjectKeys.random();
    insertSession(owner, finalizingKey, "FINALIZING", "finalizing-upload");
    String endedKey = ObjectKeys.random();
    insertSession(owner, endedKey, "EXPIRED", null);

    String orphan = ObjectKeys.random();
    String young = ObjectKeys.random();
    storage.objects.put(versionKey, object(versionKey, OLD));
    storage.objects.put(activeKey, object(activeKey, OLD));
    storage.objects.put(finalizingKey, object(finalizingKey, OLD));
    storage.objects.put(orphan, object(orphan, OLD));
    storage.objects.put(endedKey, object(endedKey, OLD));
    storage.objects.put(young, object(young, Duration.ZERO));
    storage.objects.put("objects/not-a-uuid", object("objects/not-a-uuid", OLD));
    storage.objects.put("someone-elses/key", object("someone-elses/key", OLD));

    int deleted = reconciliation().deleteUnreferencedObjects(context());

    // The orphan and the object of the session that has ended go; everything else stays.
    assertThat(deleted).isEqualTo(2);
    assertThat(storage.objects.keySet())
        .containsExactlyInAnyOrder(
            versionKey, activeKey, finalizingKey, young, "objects/not-a-uuid", "someone-elses/key");
  }

  @Test
  void aMultipartUploadNoLiveSessionRefersToIsAbortedOnceItIsPastTheGracePeriod() {
    UUID owner = insertUser("uploads@example.com");
    insertSession(owner, ObjectKeys.random(), "ACTIVE", "active-upload");
    insertSession(owner, ObjectKeys.random(), "FINALIZING", "finalizing-upload");
    insertSession(owner, ObjectKeys.random(), "ABORTED", "ended-upload");

    // The fake keeps its uploads under their storage-side id, which is what aborting addresses.
    storage.uploads.put(
        "stray-upload", new MultipartUploadInfo(ObjectKeys.random(), "stray-upload", old()));
    storage.uploads.put(
        "active-upload", new MultipartUploadInfo(ObjectKeys.random(), "active-upload", old()));
    storage.uploads.put(
        "finalizing-upload",
        new MultipartUploadInfo(ObjectKeys.random(), "finalizing-upload", old()));
    storage.uploads.put(
        "ended-upload", new MultipartUploadInfo(ObjectKeys.random(), "ended-upload", old()));
    storage.uploads.put(
        "young-upload",
        new MultipartUploadInfo(ObjectKeys.random(), "young-upload", Instant.now()));
    storage.uploads.put(
        "foreign-upload", new MultipartUploadInfo("objects/not-a-uuid", "foreign-upload", old()));

    int aborted = reconciliation().abortStrayMultipartUploads(context());

    assertThat(aborted).isEqualTo(2);
    assertThat(storage.uploads.keySet())
        .containsExactlyInAnyOrder(
            "active-upload", "finalizing-upload", "young-upload", "foreign-upload");
  }

  @Test
  void oneObjectThatCannotBeDeletedFailsTheJobAfterTheOthersWereDeleted() {
    String first = ObjectKeys.random();
    String second = ObjectKeys.random();
    String stuck = ObjectKeys.random();
    storage.objects.put(first, object(first, OLD));
    storage.objects.put(second, object(second, OLD));
    storage.objects.put(stuck, object(stuck, OLD));
    storage.failingDeletes.add(stuck);

    assertThatThrownBy(() -> reconciliation().deleteUnreferencedObjects(context()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("1 unreferenced object");

    // The two that could be deleted were; the one that could not is still there for the next run.
    assertThat(storage.objects.keySet()).containsExactly(stuck);
  }

  @Test
  void aLostLeaseStopsTheSweepBeforeAnythingIsDeleted() {
    String key = ObjectKeys.random();
    storage.objects.put(key, object(key, OLD));
    jobs.enqueue(JobType.ORPHAN_RECONCILE, null, Instant.now(), 5).orElseThrow();
    JobClaim claim = jobs.claim().orElseThrow();
    // Another worker took the job over between the claim and the first item.
    jdbc.update("UPDATE background_jobs SET lease_token = 'someone-else' WHERE id = ?", claim.id());

    assertThatThrownBy(
            () -> reconciliation().deleteUnreferencedObjects(new JobContext(claim, jobs)))
        .isInstanceOf(LeaseLostException.class);

    assertThat(storage.objects).containsKey(key);
    assertThat(jdbc.queryForObject(
        "SELECT state FROM background_jobs WHERE id = ?", String.class, claim.id()))
        .isEqualTo("RUNNING");
  }

  // ---- Helpers -------------------------------------------------------------------------------

  private StorageReconciliationService reconciliation() {
    return new StorageReconciliationService(
        storage, new ReconciliationRepository(jdbc), properties, Clock.systemUTC());
  }

  /** The context of a real, claimed job, so that the heartbeats in the service really renew. */
  private JobContext context() {
    jobs.enqueue(JobType.ORPHAN_RECONCILE, null, Instant.now(), 5).orElseThrow();
    return new JobContext(jobs.claim().orElseThrow(), jobs);
  }

  private static Instant old() {
    return Instant.now().minus(OLD);
  }

  private static StoredObjectInfo object(String key, Duration age) {
    return new StoredObjectInfo(key, 10, Instant.now().minus(age));
  }

  private UUID insertUser(String email) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, status) VALUES (?, ?, ?, 'ACTIVE')",
        id, email, "$2a$12$not-a-real-hash-used-only-for-schema-tests");
    jdbc.update("INSERT INTO quota_accounts (user_id, quota_bytes) VALUES (?, ?)", id, 1048576L);
    return id;
  }

  private void insertVersion(UUID fileId, String objectKey) {
    jdbc.update(
        "INSERT INTO file_versions (id, file_id, version_number, object_key, size_bytes) "
            + "VALUES (?, ?, 1, ?, 10)",
        UUID.randomUUID(), fileId, objectKey);
  }

  private void insertSession(UUID owner, String objectKey, String state, String storageUploadId) {
    jdbc.update(
        "INSERT INTO upload_sessions (id, user_id, intended_name, normalized_name, total_size, "
            + "chunk_size, part_count, content_type, state, object_key, storage_upload_id, "
            + "reservation_bytes, expires_at) "
            + "VALUES (?, ?, 'notes.txt', 'notes.txt', 10, 5, 2, 'text/plain', ?, ?, ?, 10, "
            + "now() + interval '1 hour')",
        UUID.randomUUID(), owner, state, objectKey, storageUploadId);
  }

  /** The object store of this test: it lists, deletes and aborts, and remembers what it holds. */
  private static final class FakeStorage implements StorageProvider {

    private final Map<String, StoredObjectInfo> objects = new LinkedHashMap<>();
    private final Map<String, MultipartUploadInfo> uploads = new LinkedHashMap<>();
    private final Set<String> failingDeletes = new HashSet<>();

    @Override
    public List<StoredObjectInfo> listObjects() {
      return List.copyOf(objects.values());
    }

    @Override
    public List<MultipartUploadInfo> listMultipartUploads() {
      return List.copyOf(uploads.values());
    }

    @Override
    public void delete(String key) {
      if (failingDeletes.contains(key)) {
        throw new StorageException("The object store is unavailable");
      }
      objects.remove(key);
    }

    @Override
    public void abortMultipartUpload(String key, String uploadId) {
      uploads.remove(uploadId);
    }

    // Reconciliation lists, deletes and aborts; nothing else is exercised here.
    @Override
    public void ensureBucket() {
      throw new UnsupportedOperationException();
    }

    @Override
    public StoredObject put(String key, Path file, String contentType) {
      throw new UnsupportedOperationException();
    }

    @Override
    public StoredObject stat(String key) {
      throw new UnsupportedOperationException();
    }

    @Override
    public InputStream open(String key) {
      throw new UnsupportedOperationException();
    }

    @Override
    public String createMultipartUpload(String key, String contentType) {
      throw new UnsupportedOperationException();
    }

    @Override
    public StoredPart uploadPart(String key, String uploadId, int partNumber, Path file) {
      throw new UnsupportedOperationException();
    }

    @Override
    public List<StoredPart> listParts(String key, String uploadId) {
      throw new UnsupportedOperationException();
    }

    @Override
    public StoredObject completeMultipartUpload(String key, String uploadId, List<StoredPart> parts) {
      throw new UnsupportedOperationException();
    }

    @Override
    public URI presignUploadPart(String key, String uploadId, int partNumber, Duration ttl) {
      throw new UnsupportedOperationException();
    }

    @Override
    public URI presignGet(String key, Duration ttl, String downloadName) {
      throw new UnsupportedOperationException();
    }
  }
}
