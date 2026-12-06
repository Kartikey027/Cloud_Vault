package com.cloudvault.drive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractStorageIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;

/** Downloads: authorised first, then a short-lived URL for exactly one object. */
class DownloadIT extends AbstractStorageIntegrationTest {

  @Test
  void issuesAShortLivedUrlThatReturnsTheExactBytes() throws Exception {
    TestUser user = registerAndLogin("download@example.com");
    byte[] content = randomContent(2048, 1);
    UUID fileId = uploadFile(user, "report.txt", null, content);

    Instant before = Instant.now();
    MvcResult result = mvc.perform(get("/api/v1/files/" + fileId + "/download")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.fileId").value(fileId.toString()))
        .andExpect(jsonPath("$.fileName").value("report.txt"))
        .andExpect(jsonPath("$.size").value(2048))
        .andExpect(jsonPath("$.contentType").value("application/octet-stream"))
        .andReturn();
    String body = result.getResponse().getContentAsString();
    String url = JsonPath.read(body, "$.url");

    assertThat(url).contains("X-Amz-Signature=").contains("X-Amz-Expires=300");
    // The file name travels as a response header override, never as part of the object path.
    assertThat(URI.create(url).getQuery()).contains("response-content-disposition=");
    assertThat(URI.create(url).getPath()).doesNotContain("report.txt");
    assertThat(Instant.parse(JsonPath.read(body, "$.expiresAt")))
        .isBetween(before.plusSeconds(240), Instant.now().plusSeconds(360));

    HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder(URI.create(url)).GET().build(),
        HttpResponse.BodyHandlers.ofByteArray());
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo(content);
  }

  @Test
  void refusesDownloadsFromOtherUsersAndMissingFiles() throws Exception {
    TestUser owner = registerAndLogin("download-owner@example.com");
    TestUser stranger = registerAndLogin("download-stranger@example.com");
    UUID fileId = uploadFile(owner, "private.bin", null, randomContent(512, 2));

    mvc.perform(get("/api/v1/files/" + fileId + "/download")
            .header(HttpHeaders.AUTHORIZATION, stranger.bearer()))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/files/" + UUID.randomUUID() + "/download")
            .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isNotFound());
  }

  @Test
  void refusesDeletedFilesAndFilesWithoutContent() throws Exception {
    TestUser user = registerAndLogin("download-state@example.com");
    UUID fileId = uploadFile(user, "removed.bin", null, randomContent(512, 3));
    UUID empty = insertFile(user.id(), null, "placeholder.txt");

    mvc.perform(get("/api/v1/files/" + empty + "/download")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("file.no_content"));

    mvc.perform(delete("/api/v1/files/" + fileId).header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNoContent());
    mvc.perform(get("/api/v1/files/" + fileId + "/download")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNotFound());
  }

  @Test
  void requiresAuthenticationAndLeaksNoCredentials() throws Exception {
    TestUser user = registerAndLogin("download-auth@example.com");
    UUID fileId = uploadFile(user, "secret.bin", null, randomContent(256, 4));

    mvc.perform(get("/api/v1/files/" + fileId + "/download"))
        .andExpect(status().isUnauthorized());

    String body = mvc.perform(get("/api/v1/files/" + fileId + "/download")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    // The URL addresses an opaque object and never carries the secret key. The file name appears
    // only where it is meant to: in the DTO and as the download-name hint on the URL.
    assertThat(body).doesNotContain("secretKey");
    assertThat(URI.create(JsonPath.read(body, "$.url")).getPath())
        .contains("objects/")
        .doesNotContain("secret.bin");
  }
}
