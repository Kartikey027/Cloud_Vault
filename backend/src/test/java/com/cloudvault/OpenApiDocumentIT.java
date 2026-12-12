package com.cloudvault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractIntegrationTest;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The OpenAPI document is a contract artifact. {@code openapi/cloudvault-v1.json} at the repository
 * root is the copy the frontend generates its typed client from, so it must be what the running
 * application serves at {@code /v3/api-docs}. This test exports the live document to
 * {@code backend/target/openapi.json} and fails when the committed copy is not the same.
 */
class OpenApiDocumentIT extends AbstractIntegrationTest {

  private static final Path EXPORT = Path.of("target", "openapi.json");
  private static final Path SNAPSHOT = Path.of("..", "openapi", "cloudvault-v1.json");

  @Test
  void theCommittedDocumentIsWhatTheApiServes() throws Exception {
    String body = mvc.perform(get("/v3/api-docs").accept(MediaType.APPLICATION_JSON))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();

    JsonNode document = json.readTree(body);
    // The server list is derived from the address the request arrived on and says nothing about
    // the API itself, so it is left out of the exported document.
    ((ObjectNode) document).remove("servers");

    String exported = json.writerWithDefaultPrettyPrinter().writeValueAsString(document) + "\n";
    Files.createDirectories(EXPORT.getParent());
    Files.writeString(EXPORT, exported);

    if (!Files.exists(SNAPSHOT)) {
      // First export: the document has just been created for a developer to commit.
      Files.createDirectories(SNAPSHOT.getParent());
      Files.writeString(SNAPSHOT, exported);
      return;
    }

    assertThat(json.readTree(Files.readString(SNAPSHOT)))
        .as("openapi/cloudvault-v1.json is stale. Copy backend/target/openapi.json over it and run "
            + "`npm run gen:api` in frontend/.")
        .isEqualTo(document);
  }
}
