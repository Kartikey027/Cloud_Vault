package com.cloudvault.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

/** Phase 3: drive mutations are audited and the activity feed is paginated (ADR-005). */
class ActivityIT extends AbstractIntegrationTest {

  private TestUser ada;
  private TestUser bob;

  @BeforeEach
  void signIn() throws Exception {
    ada = registerAndLogin("ada@example.com");
    bob = registerAndLogin("bob@example.com");
  }

  private int countEvents(UUID userId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM audit_events WHERE actor_id = ?", Integer.class, userId);
  }

  @Test
  void recordsDriveMutationsNewestFirst() throws Exception {
    UUID folder = createFolder(ada, "Docs", null);
    patchFolder(ada, folder, body("name", "Archive")).andExpect(status().isOk());
    UUID target = createFolder(ada, "Target", null);
    patchFolder(ada, folder, body("parentId", target)).andExpect(status().isOk());
    UUID file = insertFile(ada.id(), null, "notes.txt");
    // Stays inside the folder, so deleting the folder below removes one file with it.
    insertFile(ada.id(), folder, "inner.txt");
    patchFile(ada, file, body("displayName", "renamed.txt")).andExpect(status().isOk());
    patchFile(ada, file, body("folderId", target)).andExpect(status().isOk());
    mvc.perform(delete("/api/v1/files/" + file).header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isNoContent());
    mvc.perform(delete("/api/v1/folders/" + folder).header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isNoContent());

    String activity = getJson(ada, "/api/v1/activity?limit=50");
    List<String> actions = JsonPath.read(activity, "$.items[*].action");

    assertThat(actions).hasSize(10).startsWith("FOLDER_DELETED").endsWith("AUTH_REGISTER");
    assertThat(actions).containsSubsequence(
        "FOLDER_DELETED", "FILE_DELETED", "FILE_MOVED", "FILE_RENAMED",
        "FOLDER_MOVED", "FOLDER_RENAMED", "FOLDER_CREATED", "AUTH_LOGIN", "AUTH_REGISTER");

    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .get("/api/v1/activity?limit=1").header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].action").value("FOLDER_DELETED"))
        .andExpect(jsonPath("$.items[0].resourceType").value("FOLDER"))
        .andExpect(jsonPath("$.items[0].resourceId").value(folder.toString()))
        .andExpect(jsonPath("$.items[0].metadata.name").value("Archive"))
        .andExpect(jsonPath("$.items[0].metadata.folders").value(1))
        .andExpect(jsonPath("$.items[0].metadata.files").value(1))
        .andExpect(jsonPath("$.items[0].createdAt").isNotEmpty());
  }

  @Test
  void paginatesActivityWithoutDuplicates() throws Exception {
    for (int index = 0; index < 5; index++) {
      createFolder(ada, "Folder " + index, null);
    }

    List<String> ids = new ArrayList<>();
    int pages = 0;
    String cursor = null;
    do {
      String response = getJson(ada, "/api/v1/activity?limit=3" + (cursor == null ? "" : "&cursor=" + cursor));
      ids.addAll(JsonPath.read(response, "$.items[*].id"));
      cursor = JsonPath.read(response, "$.nextCursor");
      pages++;
    } while (cursor != null);

    // Five folder creations plus sign-in and registration.
    assertThat(ids).hasSize(7).doesNotHaveDuplicates();
    assertThat(pages).isEqualTo(3);
  }

  @Test
  void showsOnlyTheCallersOwnEvents() throws Exception {
    createFolder(ada, "Ada's folder", null);
    createFolder(bob, "Bob's folder", null);

    List<String> adaNames = JsonPath.read(
        getJson(ada, "/api/v1/activity"),
        "$.items[?(@.action == 'FOLDER_CREATED')].metadata.name");
    List<String> bobNames = JsonPath.read(
        getJson(bob, "/api/v1/activity"),
        "$.items[?(@.action == 'FOLDER_CREATED')].metadata.name");

    assertThat(adaNames).containsExactly("Ada's folder");
    assertThat(bobNames).containsExactly("Bob's folder");
  }

  @Test
  void failedActionsLeaveNoTrace() throws Exception {
    UUID folder = createFolder(ada, "Docs", null);
    UUID bobFolder = createFolder(bob, "Bob", null);
    int before = countEvents(ada.id());

    patchFolder(ada, folder, body("name", "a/b")).andExpect(status().isBadRequest());
    patchFolder(ada, UUID.randomUUID(), body("name", "Ghost")).andExpect(status().isNotFound());
    patchFolder(ada, folder, body("parentId", bobFolder)).andExpect(status().isNotFound());
    mvc.perform(delete("/api/v1/folders/" + bobFolder).header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isNotFound());

    assertThat(countEvents(ada.id())).isEqualTo(before);
  }

  @Test
  void validatesActivityParameters() throws Exception {
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .get("/api/v1/activity?limit=0").header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"));

    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .get("/api/v1/activity?cursor=garbage").header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_cursor"));
  }
}
