package com.cloudvault.hardening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractStorageIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Phase 13 security gate: another user's id is never a key. The endpoints are taken from the live
 * OpenAPI document, so a new controller is covered automatically, and each is called with an id
 * that really belongs to somebody else. The answer has to be {@code 404}, exactly as for an id
 * that does not exist, so that ids cannot be probed.
 */
class IdorIT extends AbstractStorageIntegrationTest {

  private static final Set<String> HTTP_METHODS =
      Set.of("get", "put", "post", "delete", "patch", "head", "options", "trace");
  private static final Pattern VARIABLE = Pattern.compile("\\{([^}]+)}");
  /** A valid rename body per PATCH path; the fields are the ones the OpenAPI document lists. */
  private static final Map<String, Map<String, Object>> PATCH_BODIES = Map.of(
      "/api/v1/files/{fileId}", Map.of("displayName", "taken"),
      "/api/v1/folders/{folderId}", Map.of("name", "taken"));

  private TestUser owner;
  private TestUser stranger;
  private UUID folderId;
  private UUID fileId;
  private UUID versionId;
  private UUID uploadId;
  private UUID shareId;

  @BeforeEach
  void setUp() throws Exception {
    owner = registerAndLogin("owner@example.com");
    stranger = registerAndLogin("stranger@example.com");

    folderId = createFolder(owner, "Private", null);
    fileId = uploadFile(owner, "secret.txt", folderId, randomContent(1024, 1));
    UUID secondVersion = createSession(owner, body("fileId", fileId, "size", 512));
    putPart(owner, secondVersion, 1, randomContent(512, 2)).andExpect(status().isOk());
    completeUpload(owner, secondVersion).andExpect(status().isOk());
    versionId = jdbc.queryForObject(
        "SELECT id FROM file_versions WHERE file_id = ? AND version_number = 1", UUID.class, fileId);

    uploadId = createSession(owner, "pending.bin", folderId, 2048);

    String share = mvc.perform(post("/api/v1/shares")
            .header(HttpHeaders.AUTHORIZATION, owner.bearer())
            .contentType(JSON)
            .content(jsonBody(body(
                "resourceType", "FILE",
                "resourceId", fileId,
                "recipientEmail", "friend@example.com",
                "permission", "DOWNLOAD"))))
        .andExpect(status().isCreated())
        .andReturn()
        .getResponse()
        .getContentAsString();
    shareId = UUID.fromString(JsonPath.read(share, "$.share.id"));
  }

  @Test
  @SuppressWarnings("unchecked")
  void everyEndpointThatTakesAnIdRefusesAnotherUsersId() throws Exception {
    Map<String, String> ids = new LinkedHashMap<>();
    ids.put("fileId", fileId.toString());
    ids.put("folderId", folderId.toString());
    ids.put("uploadId", uploadId.toString());
    ids.put("shareId", shareId.toString());
    ids.put("versionId", versionId.toString());
    ids.put("partNumber", "1");

    String document = mvc.perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
    Map<String, Object> paths = JsonPath.read(document, "$.paths");

    List<String> checked = new ArrayList<>();
    for (Map.Entry<String, Object> pathEntry : paths.entrySet()) {
      String path = pathEntry.getKey();
      // A link token is a capability of its own; LinkShareIT covers those routes.
      if (path.contains("{token}")) {
        continue;
      }
      List<String> variables = variablesIn(path);
      if (variables.isEmpty()) {
        continue;
      }
      String uri = path;
      for (String variable : variables) {
        String id = ids.get(variable);
        assertThat(id).as("no fixture for {%s} in %s", variable, path).isNotNull();
        uri = uri.replace("{" + variable + "}", id);
      }
      Map<String, Object> operations = (Map<String, Object>) pathEntry.getValue();
      for (String method : operations.keySet()) {
        if (!HTTP_METHODS.contains(method.toLowerCase())) {
          continue;
        }
        MockHttpServletRequestBuilder call = request(HttpMethod.valueOf(method.toUpperCase()), uri)
            .header(HttpHeaders.AUTHORIZATION, stranger.bearer());
        if ("patch".equals(method)) {
          Map<String, Object> patchBody = PATCH_BODIES.get(path);
          assertThat(patchBody).as("no body for PATCH %s", path).isNotNull();
          call.contentType(JSON).content(jsonBody(patchBody));
        } else if ("put".equals(method)) {
          call.contentType(MediaType.APPLICATION_OCTET_STREAM).content(randomContent(16, 3));
        }
        int responseStatus = mvc.perform(call).andReturn().getResponse().getStatus();
        assertThat(responseStatus)
            .as("%s %s must look like an id that does not exist", method.toUpperCase(), path)
            .isEqualTo(404);
        checked.add(method.toUpperCase() + " " + path);
      }
    }

    // The sweep is only worth something if it really covered the endpoints that take an id.
    assertThat(checked).contains(
        "GET /api/v1/files/{fileId}/download",
        "GET /api/v1/files/{fileId}/versions",
        "POST /api/v1/files/{fileId}/versions/{versionId}/restore",
        "PATCH /api/v1/files/{fileId}",
        "DELETE /api/v1/files/{fileId}",
        "POST /api/v1/files/{fileId}/restore",
        "GET /api/v1/folders/{folderId}/children",
        "PATCH /api/v1/folders/{folderId}",
        "DELETE /api/v1/folders/{folderId}",
        "POST /api/v1/folders/{folderId}/restore",
        "GET /api/v1/uploads/{uploadId}",
        "PUT /api/v1/uploads/{uploadId}/parts/{partNumber}",
        "POST /api/v1/uploads/{uploadId}/parts/{partNumber}/presign",
        "POST /api/v1/uploads/{uploadId}/complete",
        "POST /api/v1/uploads/{uploadId}/abort",
        "DELETE /api/v1/shares/{shareId}");

    // And nothing the stranger tried changed anything.
    assertThat(itemLabels(getJson(owner, "/api/v1/folders/" + folderId + "/children")))
        .containsExactly("FILE:secret.txt");
    assertThat(sessionState(uploadId)).isEqualTo("ACTIVE");
    assertThat(jdbc.queryForObject(
        "SELECT revoked_at IS NULL FROM shares WHERE id = ?", Boolean.class, shareId)).isTrue();
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM file_versions WHERE file_id = ?", Integer.class, fileId)).isEqualTo(2);
  }

  @Test
  void anotherUsersItemsNeverAppearInAnyListing() throws Exception {
    assertThat(itemLabels(getJson(stranger, "/api/v1/folders/root/children"))).isEmpty();
    assertThat(itemLabels(getJson(stranger, "/api/v1/search?q=secret"))).isEmpty();
    List<Object> trash = JsonPath.read(getJson(stranger, "/api/v1/trash"), "$.items");
    List<Object> received = JsonPath.read(getJson(stranger, "/api/v1/shares/received"), "$.items");
    List<String> actions = JsonPath.read(getJson(stranger, "/api/v1/activity"), "$.items[*].action");
    assertThat(trash).isEmpty();
    assertThat(received).isEmpty();
    // The owner's upload and share are the only file and share events in the system.
    assertThat(actions).noneMatch(action -> action.startsWith("FILE_") || action.startsWith("SHARE_"));

    // The shares of an item belong to its owner; a stranger is told the item does not exist.
    mvc.perform(get("/api/v1/shares")
            .param("resourceType", "FILE")
            .param("resourceId", fileId.toString())
            .header(HttpHeaders.AUTHORIZATION, stranger.bearer()))
        .andExpect(status().isNotFound());
  }

  @Test
  void anUploadCannotBeStartedIntoAnotherUsersFolderOrOntoAnotherUsersFile() throws Exception {
    startUpload(stranger, body("fileName", "planted.txt", "folderId", folderId, "size", 16))
        .andExpect(status().isNotFound());
    startUpload(stranger, body("fileId", fileId, "size", 16))
        .andExpect(status().isNotFound());

    assertThat(reservedBytes(stranger.id())).isZero();
    assertThat(itemLabels(getJson(owner, "/api/v1/folders/" + folderId + "/children")))
        .containsExactly("FILE:secret.txt");
  }

  private static List<String> variablesIn(String path) {
    List<String> variables = new ArrayList<>();
    Matcher matcher = VARIABLE.matcher(path);
    while (matcher.find()) {
      variables.add(matcher.group(1));
    }
    return variables;
  }
}
