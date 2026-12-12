package com.cloudvault.storage;

import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateBucketConfiguration;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsRequest;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.ListPartsRequest;
import software.amazon.awssdk.services.s3.model.ListPartsResponse;
import software.amazon.awssdk.services.s3.model.MultipartUpload;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.model.Part;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.UploadPartPresignRequest;

/**
 * {@link StorageProvider} over the S3 API. The endpoint is configuration, so the same class serves
 * AWS S3, a MinIO deployment, an S3 emulator in tests, or any other S3-compatible service.
 */
public class S3StorageProvider implements StorageProvider {

  private static final Logger log = LoggerFactory.getLogger(S3StorageProvider.class);

  private final S3Client client;
  private final S3Presigner presigner;
  private final String bucket;
  private final String region;

  public S3StorageProvider(S3Client client, S3Presigner presigner, String bucket, String region) {
    this.client = client;
    this.presigner = presigner;
    this.bucket = bucket;
    this.region = region;
  }

  @Override
  public void ensureBucket() {
    try {
      client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
      return;
    } catch (NoSuchBucketException exception) {
      log.info("Bucket '{}' does not exist yet; creating it", bucket);
    } catch (S3Exception exception) {
      if (exception.statusCode() != 404) {
        throw unavailable("verify the bucket", exception);
      }
    } catch (SdkException exception) {
      throw unavailable("verify the bucket", exception);
    }
    createBucket();
  }

  private void createBucket() {
    CreateBucketRequest.Builder request = CreateBucketRequest.builder().bucket(bucket);
    if (!Region.US_EAST_1.id().equals(region)) {
      request.createBucketConfiguration(
          CreateBucketConfiguration.builder().locationConstraint(region).build());
    }
    try {
      client.createBucket(request.build());
      log.info("Created bucket '{}' in region {}", bucket, region);
    } catch (BucketAlreadyOwnedByYouException | BucketAlreadyExistsException exception) {
      log.info("Bucket '{}' was created concurrently", bucket);
    } catch (SdkException exception) {
      throw unavailable("create the bucket", exception);
    }
  }

  @Override
  public StoredObject put(String key, Path file, String contentType) {
    try {
      PutObjectResponse response = client.putObject(
          PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build(),
          RequestBody.fromFile(file));
      return new StoredObject(key, size(file), contentType, response.eTag());
    } catch (SdkException exception) {
      throw unavailable("store an object", exception);
    }
  }

  @Override
  public StoredObject stat(String key) {
    try {
      HeadObjectResponse head = client.headObject(
          HeadObjectRequest.builder().bucket(bucket).key(key).build());
      return new StoredObject(key, head.contentLength(), head.contentType(), head.eTag());
    } catch (NoSuchKeyException exception) {
      throw new ObjectNotFoundException(key);
    } catch (S3Exception exception) {
      if (exception.statusCode() == 404) {
        throw new ObjectNotFoundException(key);
      }
      throw unavailable("read object metadata", exception);
    } catch (SdkException exception) {
      throw unavailable("read object metadata", exception);
    }
  }

  @Override
  public InputStream open(String key) {
    try {
      return client.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build());
    } catch (NoSuchKeyException exception) {
      throw new ObjectNotFoundException(key);
    } catch (SdkException exception) {
      throw unavailable("open an object", exception);
    }
  }

  @Override
  public void delete(String key) {
    try {
      client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
    } catch (SdkException exception) {
      throw unavailable("delete an object", exception);
    }
  }

  @Override
  public List<StoredObjectInfo> listObjects() {
    List<StoredObjectInfo> objects = new ArrayList<>();
    String token = null;
    try {
      do {
        ListObjectsV2Request.Builder request = ListObjectsV2Request.builder().bucket(bucket);
        if (token != null) {
          request.continuationToken(token);
        }
        ListObjectsV2Response response = client.listObjectsV2(request.build());
        for (S3Object object : response.contents()) {
          objects.add(new StoredObjectInfo(object.key(), object.size(), object.lastModified()));
        }
        token = Boolean.TRUE.equals(response.isTruncated()) ? response.nextContinuationToken() : null;
      } while (token != null);
    } catch (SdkException exception) {
      throw unavailable("list objects", exception);
    }
    return List.copyOf(objects);
  }

  @Override
  public List<MultipartUploadInfo> listMultipartUploads() {
    List<MultipartUploadInfo> uploads = new ArrayList<>();
    String keyMarker = null;
    String uploadIdMarker = null;
    try {
      do {
        ListMultipartUploadsRequest.Builder request =
            ListMultipartUploadsRequest.builder().bucket(bucket);
        if (keyMarker != null) {
          request.keyMarker(keyMarker).uploadIdMarker(uploadIdMarker);
        }
        ListMultipartUploadsResponse response = client.listMultipartUploads(request.build());
        for (MultipartUpload upload : response.uploads()) {
          uploads.add(new MultipartUploadInfo(upload.key(), upload.uploadId(), upload.initiated()));
        }
        if (Boolean.TRUE.equals(response.isTruncated())) {
          keyMarker = response.nextKeyMarker();
          uploadIdMarker = response.nextUploadIdMarker();
        } else {
          keyMarker = null;
          uploadIdMarker = null;
        }
      } while (keyMarker != null);
    } catch (SdkException exception) {
      throw unavailable("list multipart uploads", exception);
    }
    return List.copyOf(uploads);
  }

  @Override
  public String createMultipartUpload(String key, String contentType) {
    try {
      return client.createMultipartUpload(
              CreateMultipartUploadRequest.builder()
                  .bucket(bucket)
                  .key(key)
                  .contentType(contentType)
                  .build())
          .uploadId();
    } catch (SdkException exception) {
      throw unavailable("start a multipart upload", exception);
    }
  }

  @Override
  public StoredPart uploadPart(String key, String uploadId, int partNumber, Path file) {
    long size = size(file);
    try {
      UploadPartResponse response = client.uploadPart(
          UploadPartRequest.builder()
              .bucket(bucket)
              .key(key)
              .uploadId(uploadId)
              .partNumber(partNumber)
              .contentLength(size)
              .build(),
          RequestBody.fromFile(file));
      return new StoredPart(partNumber, size, response.eTag());
    } catch (SdkException exception) {
      throw unavailable("upload a part", exception);
    }
  }

  @Override
  public List<StoredPart> listParts(String key, String uploadId) {
    List<StoredPart> parts = new ArrayList<>();
    Integer marker = null;
    try {
      do {
        ListPartsRequest.Builder request = ListPartsRequest.builder()
            .bucket(bucket)
            .key(key)
            .uploadId(uploadId);
        if (marker != null) {
          request.partNumberMarker(marker);
        }
        ListPartsResponse response = client.listParts(request.build());
        for (Part part : response.parts()) {
          parts.add(new StoredPart(part.partNumber(), part.size(), part.eTag()));
        }
        marker = Boolean.TRUE.equals(response.isTruncated())
            ? response.nextPartNumberMarker()
            : null;
      } while (marker != null);
    } catch (NoSuchUploadException exception) {
      throw new ObjectNotFoundException(key);
    } catch (S3Exception exception) {
      // Some S3-compatible servers answer an unknown upload id with a bare 404.
      if (exception.statusCode() == 404) {
        throw new ObjectNotFoundException(key);
      }
      throw unavailable("list the uploaded parts", exception);
    } catch (SdkException exception) {
      throw unavailable("list the uploaded parts", exception);
    }
    return List.copyOf(parts);
  }

  @Override
  public StoredObject completeMultipartUpload(String key, String uploadId, List<StoredPart> parts) {
    List<CompletedPart> completedParts = parts.stream()
        .map(part -> CompletedPart.builder()
            .partNumber(part.partNumber())
            .eTag(part.eTag())
            .build())
        .toList();
    try {
      client.completeMultipartUpload(
          CompleteMultipartUploadRequest.builder()
              .bucket(bucket)
              .key(key)
              .uploadId(uploadId)
              .multipartUpload(CompletedMultipartUpload.builder()
                  .parts(completedParts)
                  .build())
              .build());
    } catch (SdkException exception) {
      throw unavailable("complete a multipart upload", exception);
    }
    return stat(key);
  }

  @Override
  public void abortMultipartUpload(String key, String uploadId) {
    try {
      client.abortMultipartUpload(
          AbortMultipartUploadRequest.builder().bucket(bucket).key(key).uploadId(uploadId).build());
    } catch (NoSuchUploadException exception) {
      log.debug("Multipart upload {} for {} was already gone", uploadId, key);
    } catch (SdkException exception) {
      throw unavailable("abort a multipart upload", exception);
    }
  }

  @Override
  public URI presignUploadPart(String key, String uploadId, int partNumber, Duration ttl) {
    try {
      return toUri(presigner.presignUploadPart(
              UploadPartPresignRequest.builder()
                  .signatureDuration(ttl)
                  .uploadPartRequest(UploadPartRequest.builder()
                      .bucket(bucket)
                      .key(key)
                      .uploadId(uploadId)
                      .partNumber(partNumber)
                      .build())
                  .build())
          .url());
    } catch (SdkException exception) {
      throw unavailable("sign a part upload URL", exception);
    }
  }

  @Override
  public URI presignGet(String key, Duration ttl, String downloadName) {
    GetObjectRequest.Builder request = GetObjectRequest.builder().bucket(bucket).key(key);
    if (downloadName != null && !downloadName.isBlank()) {
      request.responseContentDisposition(contentDisposition(downloadName));
    }
    try {
      return toUri(presigner.presignGetObject(
              GetObjectPresignRequest.builder()
                  .signatureDuration(ttl)
                  .getObjectRequest(request.build())
                  .build())
          .url());
    } catch (SdkException exception) {
      throw unavailable("sign a download URL", exception);
    }
  }

  /** RFC 6266 / RFC 5987: an ASCII fallback plus the UTF-8 name, so any client shows the right name. */
  static String contentDisposition(String downloadName) {
    StringBuilder header = new StringBuilder("attachment; filename=\"");
    downloadName.codePoints()
        .filter(codePoint -> codePoint >= 0x20 && codePoint != '"' && codePoint != '\\' && codePoint < 0x7F)
        .forEach(header::appendCodePoint);
    header.append("\"; filename*=UTF-8''")
        .append(URLEncoder.encode(downloadName, StandardCharsets.UTF_8).replace("+", "%20"));
    return header.toString();
  }

  private static URI toUri(java.net.URL url) {
    try {
      return url.toURI();
    } catch (java.net.URISyntaxException exception) {
      throw new StorageException("The object store returned a URL that is not a valid URI", exception);
    }
  }

  private static long size(Path file) {
    try {
      return Files.size(file);
    } catch (java.io.IOException exception) {
      throw new StorageException("Could not read the temporary upload file", exception);
    }
  }

  private static StorageException unavailable(String action, SdkException cause) {
    // The cause is logged, never returned: it can contain endpoint and bucket details.
    log.error("Object storage failed to {}", action, cause);
    return new StorageException("Object storage failed to " + action, cause);
  }
}
