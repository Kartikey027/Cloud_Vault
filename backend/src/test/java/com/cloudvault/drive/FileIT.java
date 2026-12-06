package com.cloudvault.drive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

/** Phase 3: file metadata rename / move / delete, ownership and IDOR cases. */
class FileIT extends AbstractIntegrationTest {

  private TestUser ada;
  private TestUser bob;

  @BeforeEach
  void signIn() throws Exception {
    ada = registerAndLogin("ada@example.com");
    bob = registerAndLogin("bob@example.com");
  }

  @Test
  void renamesFile() throws Exception {
    UUID file = insertFile(ada.id(), null, "notes.txt");

    patchFile(ada, file, body("displayName", "  Renamed Notes.TXT "))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(file.toString()))
        .andExpect(jsonPath("$.displayName").value("Renamed Notes.TXT"))
        .andExpect(jsonPath("$.folderId").isEmpty())
        .andExpect(jsonPath("$.state").value("ACTIVE"))
        .andExpect(jsonPath("$.currentVersionId").isEmpty());

    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children")))
        .containsExactly("FILE:Renamed Notes.TXT");
  }

  @Test
  void movesFileToFolderAndBackToRoot() throws Exception {
    UUID folder = createFolder(ada, "Docs", null);
    UUID file = insertFile(ada.id(), null, "notes.txt");

    patchFile(ada, file, body("folderId", folder))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.folderId").value(folder.toString()))
        .andExpect(jsonPath("$.displayName").value("notes.txt"));
    assertThat(itemLabels(getJson(ada, "/api/v1/folders/" + folder + "/children")))
        .containsExactly("FILE:notes.txt");
    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children")))
        .containsExactly("FOLDER:Docs");

    patchFile(ada, file, body("folderId", null))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.folderId").isEmpty());
    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children")))
        .containsExactly("FOLDER:Docs", "FILE:notes.txt");
  }

  @Test
  void allowsDuplicateFileNames() throws Exception {
    insertFile(ada.id(), null, "same.txt");
    insertFile(ada.id(), null, "same.txt");

    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children")))
        .containsExactly("FILE:same.txt", "FILE:same.txt");
  }

  @Test
  void rejectsInvalidPatch() throws Exception {
    UUID file = insertFile(ada.id(), null, "notes.txt");

    patchFile(ada, file, body())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"));
    patchFile(ada, file, body("displayName", null))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("displayName"));
    patchFile(ada, file, body("displayName", "a/b"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("displayName"));
    patchFile(ada, file, body("folderId", "not-a-uuid"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("folderId"));
    patchFile(ada, file, body("name", "wrong field"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_json"));

    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children")))
        .containsExactly("FILE:notes.txt");
  }

  @Test
  void deletesFile() throws Exception {
    UUID file = insertFile(ada.id(), null, "notes.txt");

    mvc.perform(delete("/api/v1/files/" + file).header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isNoContent());

    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children"))).isEmpty();
    assertThat(jdbc.queryForObject(
        "SELECT deleted_at IS NOT NULL FROM files WHERE id = ?", Boolean.class, file)).isTrue();

    // A deleted file is gone for every later operation.
    patchFile(ada, file, body("displayName", "again.txt")).andExpect(status().isNotFound());
    mvc.perform(delete("/api/v1/files/" + file).header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isNotFound());
  }

  @Test
  void foreignFilesAreNotFound() throws Exception {
    UUID adaFolder = createFolder(ada, "Ada", null);
    UUID adaFile = insertFile(ada.id(), adaFolder, "secret.txt");
    UUID bobFolder = createFolder(bob, "Bob", null);
    UUID bobFile = insertFile(bob.id(), null, "bob.txt");
    UUID unknown = UUID.randomUUID();

    for (UUID fileId : java.util.List.of(adaFile, unknown)) {
      patchFile(bob, fileId, body("displayName", "hacked.txt")).andExpect(status().isNotFound());
      mvc.perform(delete("/api/v1/files/" + fileId).header(HttpHeaders.AUTHORIZATION, bob.bearer()))
          .andExpect(status().isNotFound());
    }

    // Neither user can move a file into a folder they do not own.
    patchFile(ada, adaFile, body("folderId", bobFolder)).andExpect(status().isNotFound());
    patchFile(bob, bobFile, body("folderId", adaFolder)).andExpect(status().isNotFound());

    assertThat(itemLabels(getJson(ada, "/api/v1/folders/" + adaFolder + "/children")))
        .containsExactly("FILE:secret.txt");
    assertThat(itemLabels(getJson(bob, "/api/v1/folders/root/children")))
        .containsExactly("FOLDER:Bob", "FILE:bob.txt");
  }
}
