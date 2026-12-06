package com.cloudvault.drive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;

/** Phase 3: folder create / rename / move / delete, ownership and IDOR cases. */
class FolderIT extends AbstractIntegrationTest {

  private TestUser ada;
  private TestUser bob;

  @BeforeEach
  void signIn() throws Exception {
    ada = registerAndLogin("ada@example.com");
    bob = registerAndLogin("bob@example.com");
  }

  @Test
  void createsFolderInRootAndListsIt() throws Exception {
    mvc.perform(post("/api/v1/folders")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer())
            .contentType(JSON)
            .content(jsonBody(body("name", "  Documents  ", "parentId", null))))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").isNotEmpty())
        .andExpect(jsonPath("$.parentId").isEmpty())
        .andExpect(jsonPath("$.name").value("Documents"))
        .andExpect(jsonPath("$.createdAt").isNotEmpty())
        .andExpect(jsonPath("$.updatedAt").isNotEmpty());

    mvc.perform(get("/api/v1/folders/root/children").header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.folder.id").isEmpty())
        .andExpect(jsonPath("$.folder.name").value("My Drive"))
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].type").value("FOLDER"))
        .andExpect(jsonPath("$.items[0].folder.name").value("Documents"))
        .andExpect(jsonPath("$.items[0].file").isEmpty())
        .andExpect(jsonPath("$.nextCursor").isEmpty());
  }

  @Test
  void createsNestedFolder() throws Exception {
    UUID parent = createFolder(ada, "Projects", null);
    UUID child = createFolder(ada, "Apollo", parent);

    mvc.perform(get("/api/v1/folders/" + parent + "/children")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.folder.id").value(parent.toString()))
        .andExpect(jsonPath("$.folder.parentId").isEmpty())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].folder.id").value(child.toString()))
        .andExpect(jsonPath("$.items[0].folder.parentId").value(parent.toString()));

    // Only direct children are listed.
    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children")))
        .containsExactly("FOLDER:Projects");
  }

  @Test
  void rejectsDuplicateNameInSameParentRegardlessOfCase() throws Exception {
    createFolder(ada, "Docs", null);
    UUID other = createFolder(ada, "Other", null);

    mvc.perform(post("/api/v1/folders")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer())
            .contentType(JSON)
            .content(jsonBody(body("name", "docs", "parentId", null))))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("folder.name.duplicate"));

    // The same name under a different parent is fine.
    createFolder(ada, "Docs", other);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "   ", ".", "..", "a/b", "a\\b", "bad\u0007name"})
  void rejectsInvalidNames(String name) throws Exception {
    mvc.perform(post("/api/v1/folders")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer())
            .contentType(JSON)
            .content(jsonBody(body("name", name))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"))
        .andExpect(jsonPath("$.errors[0].field").value("name"));
  }

  @Test
  void enforcesNameLengthLimit() throws Exception {
    mvc.perform(post("/api/v1/folders")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer())
            .contentType(JSON)
            .content(jsonBody(body("name", "x".repeat(256)))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("name"));

    createFolder(ada, "x".repeat(255), null);
  }

  @Test
  void rejectsCreationUnderMissingOrForeignFolder() throws Exception {
    UUID foreign = createFolder(bob, "Bob's", null);

    for (UUID parentId : java.util.List.of(UUID.randomUUID(), foreign)) {
      mvc.perform(post("/api/v1/folders")
              .header(HttpHeaders.AUTHORIZATION, ada.bearer())
              .contentType(JSON)
              .content(jsonBody(body("name", "Nope", "parentId", parentId))))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("not_found"));
    }
  }

  @Test
  void renamesFolder() throws Exception {
    UUID folder = createFolder(ada, "docs", null);

    patchFolder(ada, folder, body("name", "Archive"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Archive"))
        .andExpect(jsonPath("$.parentId").isEmpty());
    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children")))
        .containsExactly("FOLDER:Archive");

    // A case-only rename still updates the display name.
    patchFolder(ada, folder, body("name", "ARCHIVE"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("ARCHIVE"));
  }

  @Test
  void movesFolderAndKeepsOmittedFields() throws Exception {
    UUID source = createFolder(ada, "Source", null);
    UUID target = createFolder(ada, "Target", null);
    UUID folder = createFolder(ada, "Report", source);

    patchFolder(ada, folder, body("parentId", target))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.parentId").value(target.toString()))
        .andExpect(jsonPath("$.name").value("Report"));
    assertThat(itemLabels(getJson(ada, "/api/v1/folders/" + source + "/children"))).isEmpty();
    assertThat(itemLabels(getJson(ada, "/api/v1/folders/" + target + "/children")))
        .containsExactly("FOLDER:Report");

    // An explicit null moves the folder to the root.
    patchFolder(ada, folder, body("parentId", null))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.parentId").isEmpty());
    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children")))
        .containsExactly("FOLDER:Report", "FOLDER:Source", "FOLDER:Target");
  }

  @Test
  void rejectsInvalidPatch() throws Exception {
    UUID folder = createFolder(ada, "Docs", null);

    patchFolder(ada, folder, body())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"));
    patchFolder(ada, folder, body("name", null))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("name"));
    patchFolder(ada, folder, body("parentId", "not-a-uuid"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("parentId"));
    patchFolder(ada, folder, body("parentId", 42))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("parentId"));
    patchFolder(ada, folder, body("nmae", "Typo"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_json"));

    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children")))
        .containsExactly("FOLDER:Docs");
  }

  @Test
  void rejectsMoveIntoSelfOrDescendant() throws Exception {
    UUID a = createFolder(ada, "A", null);
    UUID b = createFolder(ada, "B", a);
    UUID c = createFolder(ada, "C", b);
    UUID other = createFolder(ada, "Other", null);

    for (UUID destination : java.util.List.of(a, b, c)) {
      patchFolder(ada, a, body("parentId", destination))
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value("folder.invalid_move"));
    }

    patchFolder(ada, a, body("parentId", other))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.parentId").value(other.toString()));
  }

  @Test
  void rejectsMoveOntoAnExistingName() throws Exception {
    UUID target = createFolder(ada, "Target", null);
    createFolder(ada, "Docs", target);
    UUID source = createFolder(ada, "Source", null);
    UUID moving = createFolder(ada, "docs", source);

    patchFolder(ada, moving, body("parentId", target))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("folder.name.duplicate"));

    assertThat(itemLabels(getJson(ada, "/api/v1/folders/" + source + "/children")))
        .containsExactly("FOLDER:docs");
  }

  @Test
  void deletesFolderWithItsWholeSubtree() throws Exception {
    UUID a = createFolder(ada, "A", null);
    UUID b = createFolder(ada, "B", a);
    UUID c = createFolder(ada, "C", b);
    UUID rootFile = insertFile(ada.id(), null, "root.txt");
    UUID deepFile = insertFile(ada.id(), c, "deep.txt");

    mvc.perform(delete("/api/v1/folders/" + a).header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isNoContent());

    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children")))
        .containsExactly("FILE:root.txt");
    mvc.perform(get("/api/v1/folders/" + a + "/children")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isNotFound());
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM folders WHERE owner_id = ? AND deleted_at IS NULL",
        Integer.class, ada.id())).isZero();
    assertThat(jdbc.queryForObject(
        "SELECT deleted_at IS NOT NULL FROM files WHERE id = ?", Boolean.class, deepFile)).isTrue();
    assertThat(jdbc.queryForObject(
        "SELECT deleted_at IS NULL FROM files WHERE id = ?", Boolean.class, rootFile)).isTrue();

    // The name is free again and the deleted subtree cannot be reached.
    createFolder(ada, "A", null);
    patchFolder(ada, c, body("name", "C2")).andExpect(status().isNotFound());
  }

  @Test
  void foreignFoldersAreNotFound() throws Exception {
    UUID adaFolder = createFolder(ada, "Private", null);
    insertFile(ada.id(), adaFolder, "secret.txt");
    UUID bobFolder = createFolder(bob, "Bob", null);
    UUID unknown = UUID.randomUUID();

    for (UUID folderId : java.util.List.of(adaFolder, unknown)) {
      mvc.perform(get("/api/v1/folders/" + folderId + "/children")
              .header(HttpHeaders.AUTHORIZATION, bob.bearer()))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("not_found"));
      patchFolder(bob, folderId, body("name", "Hacked")).andExpect(status().isNotFound());
      mvc.perform(delete("/api/v1/folders/" + folderId).header(HttpHeaders.AUTHORIZATION, bob.bearer()))
          .andExpect(status().isNotFound());
    }

    // Bob cannot move his folder into Ada's, nor Ada's into his, nor create inside hers.
    patchFolder(bob, bobFolder, body("parentId", adaFolder)).andExpect(status().isNotFound());
    patchFolder(bob, adaFolder, body("parentId", bobFolder)).andExpect(status().isNotFound());
    mvc.perform(post("/api/v1/folders")
            .header(HttpHeaders.AUTHORIZATION, bob.bearer())
            .contentType(JSON)
            .content(jsonBody(body("name", "Injected", "parentId", adaFolder))))
        .andExpect(status().isNotFound());

    // Ada's folder is untouched.
    assertThat(itemLabels(getJson(ada, "/api/v1/folders/" + adaFolder + "/children")))
        .containsExactly("FILE:secret.txt");
  }

  @Test
  void rootCannotBeRenamedOrDeleted() throws Exception {
    mvc.perform(patch("/api/v1/folders/root")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer())
            .contentType(JSON)
            .content(jsonBody(body("name", "Renamed"))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_parameter"));

    mvc.perform(delete("/api/v1/folders/root").header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_parameter"));
  }
}
