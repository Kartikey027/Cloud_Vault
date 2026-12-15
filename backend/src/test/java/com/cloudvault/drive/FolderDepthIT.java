package com.cloudvault.drive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;

/**
 * The folder tree has a maximum depth (ADR-002 deferred the number to Phase 13). A folder in the
 * root is level 1; this test is given a tree of four levels so the limit is quick to reach.
 */
@TestPropertySource(properties = "cloudvault.drive.max-depth=4")
class FolderDepthIT extends AbstractIntegrationTest {

  private TestUser ada;

  @BeforeEach
  void signIn() throws Exception {
    ada = registerAndLogin("ada@example.com");
  }

  @Test
  void aFolderCannotBeCreatedBelowTheLimit() throws Exception {
    UUID level1 = createFolder(ada, "One", null);
    UUID level2 = createFolder(ada, "Two", level1);
    UUID level3 = createFolder(ada, "Three", level2);
    UUID level4 = createFolder(ada, "Four", level3);

    // "Four" is the fourth level, so a folder under it would be the fifth.
    mvc.perform(post("/api/v1/folders")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer())
            .contentType(JSON)
            .content(jsonBody(body("name", "Five", "parentId", level4))))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("folder.too_deep"))
        .andExpect(jsonPath("$.detail").value("Folders cannot be nested more than 4 levels deep."));

    // A sibling at the deepest allowed level is still fine, and so is the root.
    createFolder(ada, "Four again", level3);
    createFolder(ada, "Another root", null);
    assertThat(itemLabels(getJson(ada, "/api/v1/folders/" + level3 + "/children")))
        .containsExactly("FOLDER:Four", "FOLDER:Four again");
  }

  @Test
  void aMoveThatWouldPushTheSubtreeBelowTheLimitIsRefused() throws Exception {
    UUID one = createFolder(ada, "One", null);
    UUID two = createFolder(ada, "Two", one);
    UUID three = createFolder(ada, "Three", two);
    UUID four = createFolder(ada, "Four", three);

    UUID branch = createFolder(ada, "Branch", null);
    UUID branchChild = createFolder(ada, "Branch child", branch);
    UUID branchGrandchild = createFolder(ada, "Branch grandchild", branchChild);

    // Level 3 plus a subtree of three levels would end at level 6; of two levels, at level 5.
    patchFolder(ada, branch, body("parentId", three))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("folder.too_deep"));
    patchFolder(ada, branchChild, body("parentId", three))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("folder.too_deep"));
    // Nothing moved.
    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children")))
        .containsExactly("FOLDER:Branch", "FOLDER:One");
    assertThat(itemLabels(getJson(ada, "/api/v1/folders/" + three + "/children")))
        .containsExactly("FOLDER:Four");

    // Level 2 plus two levels ends exactly at the limit.
    patchFolder(ada, branchChild, body("parentId", two)).andExpect(status().isOk());
    // So does level 3 plus one level.
    patchFolder(ada, branchGrandchild, body("parentId", three)).andExpect(status().isOk());
    // The root is always available, whatever the height of the subtree.
    patchFolder(ada, four, body("parentId", null)).andExpect(status().isOk());
  }

  @Test
  void aRenameIsNotAffectedByTheLimit() throws Exception {
    UUID one = createFolder(ada, "One", null);
    UUID two = createFolder(ada, "Two", one);
    UUID three = createFolder(ada, "Three", two);
    UUID four = createFolder(ada, "Four", three);

    patchFolder(ada, four, body("name", "Renamed")).andExpect(status().isOk());
    // Naming the parent it already has is not a move either.
    patchFolder(ada, four, body("name", "Renamed again", "parentId", three))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Renamed again"));
    mvc.perform(get("/api/v1/folders/" + three + "/children")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].folder.name").value("Renamed again"));
  }
}
