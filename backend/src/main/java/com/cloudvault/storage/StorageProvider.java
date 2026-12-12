package com.cloudvault.storage;

import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * The only way the application touches object storage. Everything above this interface works with
 * opaque keys and never sees endpoint, bucket or credentials.
 *
 * <p>Binary data is either streamed ({@link #open}, {@link #uploadPart} from a file) or sent by the
 * client straight to the object store through a presigned URL, so the application never holds a
 * whole file in memory.
 */
public interface StorageProvider {

  /** Creates the configured bucket if it does not exist; otherwise verifies that it is reachable. */
  void ensureBucket();

  /** Uploads a small object from a file. */
  StoredObject put(String key, Path file, String contentType);

  /** @throws ObjectNotFoundException when the key does not exist */
  StoredObject stat(String key);

  /** Opens an object for streaming; the caller closes the stream. */
  InputStream open(String key);

  /** Deletes an object. Deleting a key that does not exist is not an error. */
  void delete(String key);

  /**
   * Every object in the bucket, for reconciliation. The whole listing is held in memory; this is
   * a maintenance call, not a request-path one.
   */
  List<StoredObjectInfo> listObjects();

  /** Every multipart upload that has been started and neither completed nor aborted. */
  List<MultipartUploadInfo> listMultipartUploads();

  /** Starts a multipart upload and returns the storage-side upload id. */
  String createMultipartUpload(String key, String contentType);

  /** Uploads one part from a file. Re-uploading the same part number replaces it. */
  StoredPart uploadPart(String key, String uploadId, int partNumber, Path file);

  /** Lists the parts currently stored for a multipart upload, ordered by part number. */
  List<StoredPart> listParts(String key, String uploadId);

  /** Assembles the given parts into the final object. */
  StoredObject completeMultipartUpload(String key, String uploadId, List<StoredPart> parts);

  /** Discards a multipart upload and its parts. Aborting an unknown upload is not an error. */
  void abortMultipartUpload(String key, String uploadId);

  /** A short-lived URL that allows exactly one {@code PUT} of one part of one multipart upload. */
  URI presignUploadPart(String key, String uploadId, int partNumber, Duration ttl);

  /** A short-lived URL that allows exactly one {@code GET} of one object. */
  URI presignGet(String key, Duration ttl, String downloadName);
}
