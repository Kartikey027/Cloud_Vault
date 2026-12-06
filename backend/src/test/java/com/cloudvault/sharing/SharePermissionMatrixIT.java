package com.cloudvault.sharing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractStorageIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Phase 7 exit gate: the permission matrix. Every cell is an HTTP request with a real token, so
 * what is asserted is what a client would get. A share never grants a mutation: only the owner
 * can rename, move, delete, upload into, share or revoke.
 *
 * <pre>
 *                         owner  folder VIEW  folder DOWNLOAD  file DOWNLOAD  stranger  revoked  expired
 * list shared folder        200       200            200             404         404       -         -
 * list folder below it      200       200            200             404         404       -         -
 * download file inside      200       403            200             404         404       -         -
 * download shared file      200       404            404             200         404      404       404
 * any mutation              yes       no             no              no          no       no        no
 * </pre>
 */
class SharePermissionMatrixIT extends AbstractStorageIntegrationTest {

  private TestUser owner;
  private TestUser viewer;
  private TestUser folderDownloader;
  private TestUser fileDownloader;
  private TestUser stranger;
  private TestUser revoked;
  private TestUser expired;
  private TestUser deletedTarget;

  private UUID shared;
  private UUID sub;
  private UUID insideFile;
  private UUID deepFile;
  private UUID directFile;
  private UUID privateFile;
  private UUID shareOnShared;
  private UUID shareOnDirect;

  @BeforeEach
  void setUp() throws Exception {
    owner = registerAndLogin("matrix-owner@example.com");
    viewer = registerAndLogin("matrix-viewer@example.com");
    folderDownloader = registerAndLogin("matrix-folder-downloader@example.com");
    fileDownloader = registerAndLogin("matrix-file-downloader@example.com");
    stranger = registerAndLogin("matrix-stranger@example.com");
    revoked = registerAndLogin("matrix-revoked@example.com");
    expired = registerAndLogin("matrix-expired@example.com");
    deletedTarget = registerAndLogin("matrix-deleted@example.com");

    shared = createFolder(owner, "Shared", null);
    sub = createFolder(owner, "Sub", shared);
    insideFile = uploadFile(owner, "inside.bin", shared, randomContent(1024, 1));
    deepFile = uploadFile(owner, "deep.bin", sub, randomContent(1024, 2));
    directFile = uploadFile(owner, "direct.bin", null, randomContent(1024, 3));
    privateFile = uploadFile(owner, "private.bin", null, randomContent(1024, 4));

    shareOnShared = share(owner, "FOLDER", shared, viewer.email(), "VIEW");
    share(owner, "FOLDER", shared, folderDownloader.email(), "DOWNLOAD");
    shareOnDirect = share(owner, "FILE", directFile, fileDownloader.email(), "DOWNLOAD");
    UUID revokedShare = share(owner, "FILE", directFile, revoked.email(), "DOWNLOAD");
    UUID expiredShare = share(owner, "FILE", directFile, expired.email(), "DOWNLOAD");
    share(owner, "FILE", privateFile, deletedTarget.email(), "DOWNLOAD");

    mvc.perform(delete("/api/v1/shares/" + revokedShare)
            .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isNoContent());
    jdbc.update(
        "UPDATE shares SET created_at = created_at - interval '2 days', "
            + "expires_at = now() - interval '1 hour' WHERE id = ?",
        expiredShare);
    mvc.perform(delete("/api/v1/files/" + privateFile)
            .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isNoContent());
  }

  @Test
  void theOwnerKeepsEveryRight() throws Exception {
    assertThat(itemLabels(getJson(owner, "/api/v1/folders/" + shared + "/children")))
        .containsExactly("FOLDER:Sub", "FILE:inside.bin");
    assertThat(itemLabels(getJson(owner, "/api/v1/folders/" + sub + "/children")))
        .containsExactly("FILE:deep.bin");
    for (UUID fileId : List.of(insideFile, deepFile, directFile)) {
      mvc.perform(get("/api/v1/files/" + fileId + "/download")
              .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
          .andExpect(status().isOk());
    }
    patchFile(owner, directFile, body("displayName", "renamed.bin")).andExpect(status().isOk());
    patchFolder(owner, shared, body("name", "Renamed")).andExpect(status().isOk());
    createFolder(owner, "New", shared);
    share(owner, "FILE", directFile, "matrix-stranger@example.com", "VIEW");

    String shares = mvc.perform(get("/api/v1/shares")
            .param("resourceType", "FILE")
            .param("resourceId", directFile.toString())
            .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    assertThat(JsonPath.<List<String>>read(shares, "$[*].recipientEmail")).contains(
        "matrix-file-downloader@example.com",
        "matrix-revoked@example.com",
        "matrix-expired@example.com",
        "matrix-stranger@example.com");

    mvc.perform(delete("/api/v1/shares/" + shareOnDirect)
            .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isNoContent());
    mvc.perform(delete("/api/v1/files/" + directFile)
            .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isNoContent());
  }

  @Test
  void aFolderViewerCanListButNotDownload() throws Exception {
    assertThat(itemLabels(getJson(viewer, "/api/v1/folders/" + shared + "/children")))
        .containsExactly("FOLDER:Sub", "FILE:inside.bin");
    assertThat(itemLabels(getJson(viewer, "/api/v1/folders/" + sub + "/children")))
        .containsExactly("FILE:deep.bin");
    // The folder the share is on is not the caller's own folder: a mutation is still refused.
    assertThat(itemLabels(getJson(viewer, ROOT))).isEmpty();

    for (UUID fileId : List.of(insideFile, deepFile)) {
      mvc.perform(get("/api/v1/files/" + fileId + "/download")
              .header(HttpHeaders.AUTHORIZATION, viewer.bearer()))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.code").value("share.download_not_allowed"));
    }
    // No share on these at all: reported like a file that does not exist.
    assertThat(download(viewer, directFile)).isEqualTo(404);
    assertThat(download(viewer, privateFile)).isEqualTo(404);

    // Search follows the folder share, including the folder below it.
    assertThat(itemLabels(getJson(viewer, "/api/v1/search?q=deep")))
        .containsExactly("FILE:deep.bin");
    assertThat(itemLabels(getJson(viewer, "/api/v1/search?q=direct"))).isEmpty();

    assertThat(JsonPath.<List<String>>read(
        getJson(viewer, "/api/v1/shares/received"), "$.items[*].name")).containsExactly("Shared");
    assertMutationsAreRefused(viewer);
  }

  @Test
  void aFolderDownloaderCanDownloadEverythingInside() throws Exception {
    assertThat(itemLabels(getJson(folderDownloader, "/api/v1/folders/" + shared + "/children")))
        .containsExactly("FOLDER:Sub", "FILE:inside.bin");
    for (UUID fileId : List.of(insideFile, deepFile)) {
      mvc.perform(get("/api/v1/files/" + fileId + "/download")
              .header(HttpHeaders.AUTHORIZATION, folderDownloader.bearer()))
          .andExpect(status().isOk());
    }
    assertThat(download(folderDownloader, directFile)).isEqualTo(404);
    assertThat(download(folderDownloader, privateFile)).isEqualTo(404);
    assertMutationsAreRefused(folderDownloader);
  }

  @Test
  void aFileDownloaderGetsExactlyThatFile() throws Exception {
    byte[] expected = randomContent(1024, 3);
    MvcResult result = mvc.perform(get("/api/v1/files/" + directFile + "/download")
            .header(HttpHeaders.AUTHORIZATION, fileDownloader.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.fileName").value("direct.bin"))
        .andReturn();
    HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder(URI.create(JsonPath.read(
            result.getResponse().getContentAsString(), "$.url"))).GET().build(),
        HttpResponse.BodyHandlers.ofByteArray());
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo(expected);

    assertThat(download(fileDownloader, insideFile)).isEqualTo(404);
    assertThat(download(fileDownloader, deepFile)).isEqualTo(404);
    assertThat(download(fileDownloader, privateFile)).isEqualTo(404);
    assertThat(statusOf(fileDownloader, HttpMethod.GET, "/api/v1/folders/" + shared + "/children"))
        .isEqualTo(404);
    assertThat(statusOf(fileDownloader, HttpMethod.GET, "/api/v1/folders/" + sub + "/children"))
        .isEqualTo(404);
    assertThat(itemLabels(getJson(fileDownloader, "/api/v1/search?q=direct")))
        .containsExactly("FILE:direct.bin");
    assertThat(JsonPath.<List<String>>read(
        getJson(fileDownloader, "/api/v1/shares/received"), "$.items[*].name"))
        .containsExactly("direct.bin");
    assertMutationsAreRefused(fileDownloader);
  }

  @Test
  void strangersSeeNothing() throws Exception {
    assertThat(download(stranger, insideFile)).isEqualTo(404);
    assertThat(download(stranger, deepFile)).isEqualTo(404);
    assertThat(download(stranger, directFile)).isEqualTo(404);
    assertThat(download(stranger, privateFile)).isEqualTo(404);
    assertThat(statusOf(stranger, HttpMethod.GET, "/api/v1/folders/" + shared + "/children"))
        .isEqualTo(404);
    assertThat(statusOf(stranger, HttpMethod.GET, "/api/v1/folders/" + sub + "/children"))
        .isEqualTo(404);
    assertThat(itemLabels(getJson(stranger, "/api/v1/search?q=bin"))).isEmpty();
    assertThat(JsonPath.<List<String>>read(
        getJson(stranger, "/api/v1/shares/received"), "$.items[*].name")).isEmpty();
    assertMutationsAreRefused(stranger);
  }

  @Test
  void revokedExpiredAndDeletedSharesGrantNothing() throws Exception {
    // The share was valid a moment ago; revoking it takes effect on the very next request.
    assertThat(download(revoked, directFile)).isEqualTo(404);
    assertThat(download(expired, directFile)).isEqualTo(404);
    // The file itself is gone, so the share is unusable even though it was never revoked.
    assertThat(download(deletedTarget, privateFile)).isEqualTo(404);

    assertThat(itemLabels(getJson(revoked, "/api/v1/search?q=direct"))).isEmpty();
    assertThat(itemLabels(getJson(expired, "/api/v1/search?q=direct"))).isEmpty();
    assertThat(JsonPath.<List<String>>read(
        getJson(revoked, "/api/v1/shares/received"), "$.items[*].name")).isEmpty();
    assertThat(JsonPath.<List<String>>read(
        getJson(expired, "/api/v1/shares/received"), "$.items[*].name")).isEmpty();
    assertThat(JsonPath.<List<String>>read(
        getJson(deletedTarget, "/api/v1/shares/received"), "$.items[*].name")).isEmpty();
  }

  // ---- helpers -------------------------------------------------------------------------------

  private static final String ROOT = "/api/v1/folders/root/children";

  private UUID share(TestUser creator, String type, UUID resourceId, String recipient,
      String permission) throws Exception {
    MvcResult result = createShare(creator, body(
            "resourceType", type,
            "resourceId", resourceId,
            "recipientEmail", recipient,
            "permission", permission))
        .andExpect(status().isCreated())
        .andReturn();
    return UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.share.id"));
  }

  private ResultActions createShare(TestUser user, Map<String, Object> body) throws Exception {
    return mvc.perform(post("/api/v1/shares")
        .header(HttpHeaders.AUTHORIZATION, user.bearer())
        .contentType(JSON)
        .content(jsonBody(body)));
  }

  private int statusOf(TestUser actor, HttpMethod method, String uri) throws Exception {
    MockHttpServletRequestBuilder request = request(method, uri)
        .header(HttpHeaders.AUTHORIZATION, actor.bearer());
    return mvc.perform(request).andReturn().getResponse().getStatus();
  }

  private int download(TestUser actor, UUID fileId) throws Exception {
    return statusOf(actor, HttpMethod.GET, "/api/v1/files/" + fileId + "/download");
  }

  /** A recipient may not change, re-share or administer anything that was shared with them. */
  private void assertMutationsAreRefused(TestUser actor) throws Exception {
    patchFile(actor, directFile, body("displayName", "hijacked.bin")).andExpect(status().isNotFound());
    patchFile(actor, insideFile, body("folderId", null)).andExpect(status().isNotFound());
    patchFolder(actor, shared, body("name", "hijacked")).andExpect(status().isNotFound());
    mvc.perform(delete("/api/v1/files/" + directFile)
            .header(HttpHeaders.AUTHORIZATION, actor.bearer()))
        .andExpect(status().isNotFound());
    mvc.perform(delete("/api/v1/folders/" + shared)
            .header(HttpHeaders.AUTHORIZATION, actor.bearer()))
        .andExpect(status().isNotFound());
    mvc.perform(post("/api/v1/folders")
            .header(HttpHeaders.AUTHORIZATION, actor.bearer())
            .contentType(JSON)
            .content(jsonBody(body("name", "Injected", "parentId", shared))))
        .andExpect(status().isNotFound());
    // Uploading into somebody else's folder is refused by the folder check before any quota is touched.
    startUpload(actor, body("fileName", "injected.bin", "folderId", shared, "size", 1024L))
        .andExpect(status().isNotFound());
    assertThat(reservedBytes(actor.id())).isZero();

    for (UUID target : List.of(shared, directFile)) {
      String type = target.equals(shared) ? "FOLDER" : "FILE";
      createShare(actor, body(
              "resourceType", type,
              "resourceId", target,
              "recipientEmail", "matrix-stranger@example.com",
              "permission", "DOWNLOAD"))
          .andExpect(status().isNotFound());
      mvc.perform(get("/api/v1/shares")
              .param("resourceType", type)
              .param("resourceId", target.toString())
              .header(HttpHeaders.AUTHORIZATION, actor.bearer()))
          .andExpect(status().isNotFound());
    }
    for (UUID shareId : List.of(shareOnShared, shareOnDirect)) {
      mvc.perform(delete("/api/v1/shares/" + shareId)
              .header(HttpHeaders.AUTHORIZATION, actor.bearer()))
          .andExpect(status().isNotFound());
    }
  }
}
