package com.cloudvault.sharing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.sharing.service.ShareTokens;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Link shares are reached without signing in: the token in the path is the only credential. Every
 * way a link can stop being valid — revoked, expired, unknown, malformed, deleted item, item
 * moved out of the linked folder — must produce the same {@code 404 share.not_found}.
 */
class LinkShareIT extends AbstractStorageIntegrationTest {

  private TestUser owner;
  private UUID folder;
  private UUID sub;
  private UUID insideFile;
  private UUID deepFile;
  private UUID outsideFile;
  private UUID directFile;

  @BeforeEach
  void setUp() throws Exception {
    owner = registerAndLogin("link-owner@example.com");
    jdbc.update("UPDATE users SET display_name = 'Link Owner' WHERE id = ?", owner.id());
    folder = createFolder(owner, "Shared", null);
    sub = createFolder(owner, "Sub", folder);
    insideFile = uploadFile(owner, "inside.bin", folder, randomContent(2048, 11));
    deepFile = uploadFile(owner, "deep.bin", sub, randomContent(1024, 12));
    outsideFile = uploadFile(owner, "outside.bin", null, randomContent(1024, 13));
    directFile = uploadFile(owner, "direct.bin", null, randomContent(4096, 14));
  }

  @Test
  void resolvesAFileLinkAndDownloadsTheExactBytes() throws Exception {
    String token = link("FILE", directFile, "DOWNLOAD");

    mvc.perform(get("/api/v1/shares/" + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.resourceType").value("FILE"))
        .andExpect(jsonPath("$.resourceId").value(directFile.toString()))
        .andExpect(jsonPath("$.name").value("direct.bin"))
        .andExpect(jsonPath("$.permission").value("DOWNLOAD"))
        .andExpect(jsonPath("$.size").value(4096))
        .andExpect(jsonPath("$.contentType").value("application/octet-stream"))
        .andExpect(jsonPath("$.ownerDisplayName").value("Link Owner"))
        .andExpect(jsonPath("$.expiresAt").isNotEmpty());

    MvcResult result = mvc.perform(get("/api/v1/shares/" + token + "/download"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.fileId").value(directFile.toString()))
        .andExpect(jsonPath("$.fileName").value("direct.bin"))
        .andReturn();
    String body = result.getResponse().getContentAsString();
    assertThat(body).doesNotContain("secretKey");
    assertThat(URI.create(JsonPath.read(body, "$.url")).getPath()).doesNotContain("direct.bin");

    HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder(URI.create(JsonPath.read(body, "$.url"))).GET().build(),
        HttpResponse.BodyHandlers.ofByteArray());
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo(randomContent(4096, 14));
  }

  @Test
  void aViewOnlyLinkCannotDownload() throws Exception {
    String fileToken = link("FILE", directFile, "VIEW");
    String folderToken = link("FOLDER", folder, "VIEW");

    mvc.perform(get("/api/v1/shares/" + fileToken)).andExpect(status().isOk());
    mvc.perform(get("/api/v1/shares/" + fileToken + "/download"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("share.download_not_allowed"));
    mvc.perform(get("/api/v1/shares/" + folderToken + "/files/" + insideFile + "/download"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("share.download_not_allowed"));
    // A folder link has no file to hand over directly.
    mvc.perform(get("/api/v1/shares/" + folderToken + "/download"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("share.not_found"));
  }

  @Test
  void aFolderLinkListsAndDownloadsOnlyWhatIsInside() throws Exception {
    String token = link("FOLDER", folder, "DOWNLOAD");

    mvc.perform(get("/api/v1/shares/" + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.resourceType").value("FOLDER"))
        .andExpect(jsonPath("$.name").value("Shared"))
        .andExpect(jsonPath("$.size").doesNotExist());
    String children = mvc.perform(get("/api/v1/shares/" + token + "/children"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.folder.name").value("Shared"))
        .andReturn().getResponse().getContentAsString();
    assertThat(itemLabels(children)).containsExactly("FOLDER:Sub", "FILE:inside.bin");
    String subChildren = mvc.perform(get("/api/v1/shares/" + token + "/children?limit=1"))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    assertThat(itemLabels(subChildren)).containsExactly("FOLDER:Sub");

    for (UUID fileId : List.of(insideFile, deepFile)) {
      mvc.perform(get("/api/v1/shares/" + token + "/files/" + fileId + "/download"))
          .andExpect(status().isOk());
    }
    // Outside the linked folder, or not a file at all: indistinguishable from a bad link.
    for (String path : List.of(
        "/files/" + outsideFile + "/download",
        "/files/" + directFile + "/download",
        "/files/" + folder + "/download",
        "/files/" + UUID.randomUUID() + "/download")) {
      mvc.perform(get("/api/v1/shares/" + token + path))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("share.not_found"));
    }
    // A file link never reaches another file.
    String fileToken = link("FILE", directFile, "DOWNLOAD");
    mvc.perform(get("/api/v1/shares/" + fileToken + "/files/" + outsideFile + "/download"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("share.not_found"));
  }

  @Test
  void aFolderLinkFollowsTheFolderNotASnapshot() throws Exception {
    String token = link("FOLDER", folder, "DOWNLOAD");
    mvc.perform(get("/api/v1/shares/" + token + "/files/" + outsideFile + "/download"))
        .andExpect(status().isNotFound());

    // Moved in: reachable. Moved out: not.
    patchFile(owner, outsideFile, body("folderId", folder)).andExpect(status().isOk());
    mvc.perform(get("/api/v1/shares/" + token + "/files/" + outsideFile + "/download"))
        .andExpect(status().isOk());
    patchFile(owner, insideFile, body("folderId", null)).andExpect(status().isOk());
    mvc.perform(get("/api/v1/shares/" + token + "/files/" + insideFile + "/download"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("share.not_found"));

    // Deleting the linked folder ends the link and every path below it.
    mvc.perform(delete("/api/v1/folders/" + folder)
            .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isNoContent());
    for (String path : List.of("", "/children", "/files/" + deepFile + "/download")) {
      mvc.perform(get("/api/v1/shares/" + token + path))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("share.not_found"));
    }
  }

  @Test
  void revokedExpiredUnknownAndDeletedLinksFailClosed() throws Exception {
    String revokedToken = link("FILE", directFile, "DOWNLOAD");
    String expiredToken = link("FILE", directFile, "DOWNLOAD");
    String deletedToken = link("FILE", outsideFile, "DOWNLOAD");
    String revokedFolderToken = link("FOLDER", folder, "DOWNLOAD");
    UUID shareId = shareIdOf(revokedToken);
    UUID expiredShareId = shareIdOf(expiredToken);

    mvc.perform(delete("/api/v1/shares/" + shareId).header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isNoContent());
    revokeFolderLink(revokedFolderToken);
    jdbc.update(
        "UPDATE shares SET created_at = created_at - interval '2 days', "
            + "expires_at = now() - interval '1 hour' WHERE id = ?",
        expiredShareId);
    mvc.perform(delete("/api/v1/files/" + outsideFile)
            .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isNoContent());

    List<String> dead = List.of(
        revokedToken, expiredToken, deletedToken, revokedFolderToken,
        "a".repeat(43), "a".repeat(42), "short", UUID.randomUUID().toString());
    for (String token : dead) {
      for (String path : List.of("", "/download", "/children")) {
        mvc.perform(get("/api/v1/shares/" + token + path))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("share.not_found"));
      }
    }
    // The answer is identical for every dead link, so a token cannot be probed for existence.
    assertThat(stableProblem(get("/api/v1/shares/" + revokedToken)))
        .isEqualTo(stableProblem(get("/api/v1/shares/" + expiredToken)))
        .isEqualTo(stableProblem(get("/api/v1/shares/" + deletedToken)))
        .isEqualTo(stableProblem(get("/api/v1/shares/" + "b".repeat(43))));
  }

  @Test
  void aTokenIsNotACredentialForAnythingElse() throws Exception {
    String token = link("FILE", directFile, "DOWNLOAD");

    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/files/" + directFile + "/download")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/files/" + directFile + "/download")
            .header("X-Share-Token", token))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/files/" + directFile + "/download").param("token", token))
        .andExpect(status().isUnauthorized());

    // The management endpoints stay behind the access token.
    mvc.perform(get("/api/v1/shares")
            .param("resourceType", "FILE")
            .param("resourceId", directFile.toString()))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/shares/received")).andExpect(status().isUnauthorized());
    mvc.perform(delete("/api/v1/shares/" + shareIdOf(token))).andExpect(status().isUnauthorized());
    mvc.perform(post("/api/v1/shares")
            .contentType(JSON)
            .content(jsonBody(body(
                "resourceType", "FILE", "resourceId", directFile, "permission", "DOWNLOAD"))))
        .andExpect(status().isUnauthorized());
  }

  // ---- helpers -------------------------------------------------------------------------------

  private ResultActions createShare(Map<String, Object> body) throws Exception {
    return mvc.perform(post("/api/v1/shares")
        .header(HttpHeaders.AUTHORIZATION, owner.bearer())
        .contentType(JSON)
        .content(jsonBody(body)));
  }

  private String link(String type, UUID resourceId, String permission) throws Exception {
    MvcResult result = createShare(body(
            "resourceType", type, "resourceId", resourceId, "permission", permission))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.share.kind").value("LINK"))
        .andReturn();
    return JsonPath.read(result.getResponse().getContentAsString(), "$.token");
  }

  private UUID shareIdOf(String token) {
    return jdbc.queryForObject(
        "SELECT id FROM shares WHERE token_hash = ?", UUID.class, ShareTokens.hash(token));
  }

  private void revokeFolderLink(String token) {
    jdbc.update("UPDATE shares SET revoked_at = now() WHERE token_hash = ?", ShareTokens.hash(token));
  }

  /** The parts of a problem document that do not change between requests. */
  private List<Object> stableProblem(MockHttpServletRequestBuilder request) throws Exception {
    String body = mvc.perform(request).andReturn().getResponse().getContentAsString();
    return List.of(
        JsonPath.read(body, "$.status"),
        JsonPath.read(body, "$.code"),
        JsonPath.read(body, "$.title"),
        JsonPath.read(body, "$.detail"));
  }
}
