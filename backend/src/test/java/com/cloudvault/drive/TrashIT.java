package com.cloudvault.drive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractStorageIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The recycle bin (Phase 8): what deleting means, what the bin shows, and what restoring brings
 * back. Deleting keeps every byte — the sweep removes it after the retention window.
 */
class TrashIT extends AbstractStorageIntegrationTest {

  // ---- Helpers -------------------------------------------------------------------------------

  private ResultActions listTrash(TestUser user, String query) throws Exception {
    return mvc.perform(get("/api/v1/trash" + query)
        .header(HttpHeaders.AUTHORIZATION, user.bearer()));
  }

  private ResultActions restoreFile(TestUser user, UUID fileId) throws Exception {
    return mvc.perform(post("/api/v1/files/" + fileId + "/restore")
        .header(HttpHeaders.AUTHORIZATION, user.bearer()));
  }

  private ResultActions restoreFolder(TestUser user, UUID folderId) throws Exception {
    return mvc.perform(post("/api/v1/folders/" + folderId + "/restore")
        .header(HttpHeaders.AUTHORIZATION, user.bearer()));
  }

  private void deleteFile(TestUser user, UUID fileId) throws Exception {
    mvc.perform(delete("/api/v1/files/" + fileId)
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNoContent());
  }

  private void deleteFolder(TestUser user, UUID folderId) throws Exception {
    mvc.perform(delete("/api/v1/folders/" + folderId)
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNoContent());
  }

  private List<String> trashLabels(String responseBody) {
    List<String> types = JsonPath.read(responseBody, "$.items[*].type");
    List<String> names = JsonPath.read(responseBody, "$.items[*].name");
    List<String> labels = new ArrayList<>();
    for (int index = 0; index < types.size(); index++) {
      labels.add(types.get(index) + ":" + names.get(index));
    }
    return labels;
  }

  private List<String> childLabels(TestUser user, UUID folderId) throws Exception {
    String uri = folderId == null
        ? "/api/v1/folders/root/children"
        : "/api/v1/folders/" + folderId + "/children";
    return itemLabels(getJson(user, uri));
  }

  private byte[] storedBytes(UUID fileId) throws IOException {
    String objectKey = jdbc.queryForObject(
        "SELECT object_key FROM file_versions WHERE file_id = ?", String.class, fileId);
    try (InputStream input = storage.open(objectKey)) {
      return input.readAllBytes();
    }
  }

  private void shareWith(TestUser owner, String type, UUID resourceId, String recipient)
      throws Exception {
    mvc.perform(post("/api/v1/shares")
            .header(HttpHeaders.AUTHORIZATION, owner.bearer())
            .contentType(JSON)
            .content(jsonBody(body(
                "resourceType", type,
                "resourceId", resourceId,
                "recipientEmail", recipient,
                "permission", "DOWNLOAD"))))
        .andExpect(status().isCreated());
  }

  // ---- Delete and restore a file -------------------------------------------------------------

  @Test
  void aDeletedFileLeavesEveryListingAndEntersTheBin() throws Exception {
    TestUser user = registerAndLogin("trash-file@example.com");
    UUID folderId = createFolder(user, "Reports", null);
    UUID fileId = uploadFile(user, "notes.txt", folderId, randomContent(1024, 1));

    Instant before = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    deleteFile(user, fileId);

    assertThat(childLabels(user, folderId)).isEmpty();
    assertThat(itemLabels(getJson(user, "/api/v1/search?q=notes"))).isEmpty();
    mvc.perform(get("/api/v1/files/" + fileId + "/download")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/files/" + fileId + "/versions")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNotFound());
    patchFile(user, fileId, body("displayName", "renamed.txt")).andExpect(status().isNotFound());

    String trash = listTrash(user, "").andExpect(status().isOk()).andReturn().getResponse()
        .getContentAsString();
    assertThat(trashLabels(trash)).containsExactly("FILE:notes.txt");
    assertThat((String) JsonPath.read(trash, "$.items[0].id")).isEqualTo(fileId.toString());
    assertThat((String) JsonPath.read(trash, "$.items[0].parentId"))
        .isEqualTo(folderId.toString());
    Instant deletedAt = Instant.parse(JsonPath.read(trash, "$.items[0].deletedAt"));
    Instant purgeAt = Instant.parse(JsonPath.read(trash, "$.items[0].purgeAt"));
    assertThat(deletedAt).isBetween(before, Instant.now());
    // The retention window is 30 days by default.
    assertThat(purgeAt).isEqualTo(deletedAt.plusSeconds(30L * 24 * 60 * 60));
    assertThat((Object) JsonPath.read(trash, "$.nextCursor")).isNull();
  }

  @Test
  void aRestoredFileComesBackWithItsContent() throws Exception {
    TestUser user = registerAndLogin("trash-restore@example.com");
    byte[] content = randomContent(2048, 2);
    UUID fileId = uploadFile(user, "notes.txt", null, content);
    deleteFile(user, fileId);

    restoreFile(user, fileId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(fileId.toString()))
        .andExpect(jsonPath("$.displayName").value("notes.txt"));

    assertThat(childLabels(user, null)).containsExactly("FILE:notes.txt");
    assertThat(trashLabels(listTrash(user, "").andReturn().getResponse().getContentAsString()))
        .isEmpty();
    assertThat(storedBytes(fileId)).isEqualTo(content);
    mvc.perform(get("/api/v1/files/" + fileId + "/download")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.size").value(2048));
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM audit_events WHERE action = 'FILE_RESTORED' AND resource_id = ?",
        Integer.class, fileId)).isEqualTo(1);

    // Only what is in the bin can be restored.
    restoreFile(user, fileId).andExpect(status().isNotFound());
    restoreFile(user, UUID.randomUUID()).andExpect(status().isNotFound());
  }

  // ---- Delete and restore a folder -----------------------------------------------------------

  @Test
  void aDeletedFolderIsOneBinEntryAndRestoringItRestoresTheSubtree() throws Exception {
    TestUser user = registerAndLogin("trash-folder@example.com");
    UUID outer = createFolder(user, "Outer", null);
    UUID inner = createFolder(user, "Inner", outer);
    UUID outerFile = uploadFile(user, "outer.txt", outer, randomContent(512, 3));
    UUID innerFile = uploadFile(user, "inner.txt", inner, randomContent(512, 4));

    deleteFolder(user, outer);

    assertThat(childLabels(user, null)).isEmpty();
    // The bin shows the folder once, not once per descendant.
    String trash = listTrash(user, "").andExpect(status().isOk()).andReturn().getResponse()
        .getContentAsString();
    assertThat(trashLabels(trash)).containsExactly("FOLDER:Outer");
    // Nothing below a deleted folder can be restored on its own.
    restoreFile(user, outerFile)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("restore.parent_deleted"));
    restoreFolder(user, inner)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("restore.parent_deleted"));

    restoreFolder(user, outer)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(outer.toString()))
        .andExpect(jsonPath("$.name").value("Outer"));

    assertThat(childLabels(user, null)).containsExactly("FOLDER:Outer");
    assertThat(childLabels(user, outer))
        .containsExactlyInAnyOrder("FOLDER:Inner", "FILE:outer.txt");
    assertThat(childLabels(user, inner)).containsExactly("FILE:inner.txt");
    assertThat(trashLabels(listTrash(user, "").andReturn().getResponse().getContentAsString()))
        .isEmpty();
    assertThat(storedBytes(innerFile)).isEqualTo(randomContent(512, 4));
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM audit_events WHERE action = 'FOLDER_RESTORED' AND resource_id = ?",
        Integer.class, outer)).isEqualTo(1);
    restoreFolder(user, outer).andExpect(status().isNotFound());
  }

  @Test
  void restoreRefusesWhenTheNameWasTakenByALiveSibling() throws Exception {
    TestUser user = registerAndLogin("trash-name@example.com");
    UUID folderId = createFolder(user, "Docs", null);
    deleteFolder(user, folderId);
    // The name is free while the folder is deleted, so a new one can take it.
    UUID replacement = createFolder(user, "docs", null);

    restoreFolder(user, folderId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("folder.name.duplicate"));
    assertThat(childLabels(user, null)).containsExactly("FOLDER:docs");

    // Once the live sibling is out of the way the folder can come back.
    deleteFolder(user, replacement);
    restoreFolder(user, folderId).andExpect(status().isOk());
    assertThat(childLabels(user, null)).containsExactly("FOLDER:Docs");
  }

  @Test
  void twoDeletedSiblingsWithOneNameComeBackOneAtATime() throws Exception {
    TestUser user = registerAndLogin("trash-siblings@example.com");
    UUID parent = createFolder(user, "Parent", null);
    UUID first = createFolder(user, "Notes", parent);
    deleteFolder(user, first);
    UUID second = createFolder(user, "notes", parent);
    deleteFolder(user, second);
    deleteFolder(user, parent);

    // The parent comes back; the two same-named children cannot both be live, so one stays behind
    // instead of the whole restore failing.
    restoreFolder(user, parent).andExpect(status().isOk());
    List<String> children = childLabels(user, parent);
    assertThat(children).hasSize(1);
    UUID restored = "FOLDER:Notes".equals(children.get(0)) ? first : second;
    UUID leftBehind = restored.equals(first) ? second : first;
    assertThat(trashLabels(listTrash(user, "").andReturn().getResponse().getContentAsString()))
        .containsExactly("FOLDER:" + ("FOLDER:Notes".equals(children.get(0)) ? "notes" : "Notes"));

    // The one left behind stays blocked until the other has been renamed.
    restoreFolder(user, leftBehind)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("folder.name.duplicate"));
    patchFolder(user, restored, body("name", "Renamed")).andExpect(status().isOk());
    restoreFolder(user, leftBehind).andExpect(status().isOk());
    assertThat(childLabels(user, parent))
        .containsExactlyInAnyOrder("FOLDER:Renamed", "FOLDER:" + (restored.equals(first)
            ? "notes" : "Notes"));
  }

  // ---- Listing the bin -----------------------------------------------------------------------

  @Test
  void theBinIsFilteredByTypeAndPagedWithAnOpaqueCursor() throws Exception {
    TestUser user = registerAndLogin("trash-list@example.com");
    UUID folderId = createFolder(user, "Archive", null);
    UUID firstFile = uploadFile(user, "a.txt", null, randomContent(256, 5));
    UUID secondFile = uploadFile(user, "b.txt", folderId, randomContent(256, 6));
    UUID thirdFile = uploadFile(user, "c.txt", null, randomContent(256, 7));
    deleteFile(user, firstFile);
    deleteFile(user, secondFile);
    deleteFile(user, thirdFile);
    deleteFolder(user, folderId);

    // Only roots are listed: the file inside the deleted folder is not a separate entry.
    assertThat(trashLabels(listTrash(user, "").andReturn().getResponse().getContentAsString()))
        .containsExactlyInAnyOrder("FILE:a.txt", "FILE:c.txt", "FOLDER:Archive");
    assertThat(trashLabels(listTrash(user, "?type=FOLDER").andReturn().getResponse()
        .getContentAsString())).containsExactly("FOLDER:Archive");
    assertThat(trashLabels(listTrash(user, "?type=FILE").andReturn().getResponse()
        .getContentAsString())).containsExactlyInAnyOrder("FILE:a.txt", "FILE:c.txt");
    listTrash(user, "?type=DOCUMENT")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_parameter"));
    listTrash(user, "?limit=0")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"));

    // One item per page: the cursor walks the whole bin without repeating or skipping an item.
    List<String> walked = new ArrayList<>();
    String cursor = null;
    do {
      String query = "?limit=1" + (cursor == null ? "" : "&cursor=" + cursor);
      String page = listTrash(user, query).andExpect(status().isOk()).andReturn().getResponse()
          .getContentAsString();
      walked.addAll(trashLabels(page));
      cursor = JsonPath.read(page, "$.nextCursor");
    } while (cursor != null);
    assertThat(walked)
        .containsExactlyInAnyOrder("FILE:a.txt", "FILE:c.txt", "FOLDER:Archive");

    // A cursor from another listing is refused.
    String fileCursor = JsonPath.read(
        listTrash(user, "?type=FILE&limit=1").andReturn().getResponse().getContentAsString(),
        "$.nextCursor");
    assertThat(fileCursor).isNotBlank();
    listTrash(user, "?type=FOLDER&cursor=" + fileCursor)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_cursor"));
    listTrash(user, "?cursor=not-a-cursor")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_cursor"));
  }

  @Test
  void theBinIsPrivateToItsOwner() throws Exception {
    TestUser owner = registerAndLogin("trash-owner@example.com");
    TestUser stranger = registerAndLogin("trash-stranger@example.com");
    UUID folderId = createFolder(owner, "Private", null);
    UUID fileId = uploadFile(owner, "secret.txt", null, randomContent(256, 7));
    deleteFolder(owner, folderId);
    deleteFile(owner, fileId);

    assertThat(trashLabels(listTrash(stranger, "").andReturn().getResponse().getContentAsString()))
        .isEmpty();
    restoreFile(stranger, fileId).andExpect(status().isNotFound());
    restoreFolder(stranger, folderId).andExpect(status().isNotFound());
    // The owner's bin is untouched by the attempts.
    assertThat(trashLabels(listTrash(owner, "").andReturn().getResponse().getContentAsString()))
        .containsExactlyInAnyOrder("FOLDER:Private", "FILE:secret.txt");
  }

  // ---- Shares and quota ----------------------------------------------------------------------

  @Test
  void aSharePausesWhileTheItemIsInTheBinAndResumesAfterRestore() throws Exception {
    TestUser owner = registerAndLogin("trash-share-owner@example.com");
    TestUser recipient = registerAndLogin("trash-share-recipient@example.com");
    UUID fileId = uploadFile(owner, "shared.txt", null, randomContent(512, 8));
    shareWith(owner, "FILE", fileId, recipient.email());
    mvc.perform(get("/api/v1/files/" + fileId + "/download")
            .header(HttpHeaders.AUTHORIZATION, recipient.bearer()))
        .andExpect(status().isOk());

    deleteFile(owner, fileId);
    mvc.perform(get("/api/v1/files/" + fileId + "/download")
            .header(HttpHeaders.AUTHORIZATION, recipient.bearer()))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/files/" + fileId + "/versions")
            .header(HttpHeaders.AUTHORIZATION, recipient.bearer()))
        .andExpect(status().isNotFound());
    // A recipient cannot restore what was shared with them.
    restoreFile(recipient, fileId).andExpect(status().isNotFound());

    restoreFile(owner, fileId).andExpect(status().isOk());
    mvc.perform(get("/api/v1/files/" + fileId + "/download")
            .header(HttpHeaders.AUTHORIZATION, recipient.bearer()))
        .andExpect(status().isOk());
  }

  @Test
  void deletingAndRestoringNeverChangeQuota() throws Exception {
    TestUser user = registerAndLogin("trash-quota@example.com");
    UUID folderId = createFolder(user, "Reports", null);
    UUID fileId = uploadFile(user, "notes.txt", folderId, randomContent(4096, 9));
    long used = usedBytes(user.id());
    assertThat(used).isEqualTo(4096);

    deleteFile(user, fileId);
    assertThat(usedBytes(user.id())).isEqualTo(used);
    deleteFolder(user, folderId);
    assertThat(usedBytes(user.id())).isEqualTo(used);

    restoreFolder(user, folderId).andExpect(status().isOk());
    assertThat(usedBytes(user.id())).isEqualTo(used);
    assertThat(reservedBytes(user.id())).isZero();
    assertThat(jdbc.queryForObject(
        "SELECT coalesce(sum(v.size_bytes), 0) FROM file_versions v"
            + " JOIN files f ON f.id = v.file_id WHERE f.owner_id = ?",
        Long.class, user.id())).isEqualTo(used);
  }
}
