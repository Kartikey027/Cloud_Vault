package com.cloudvault.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The parts of the OpenAPI document that {@link OpenApiConfig} adds to what springdoc derives.
 * The whole document is pinned by {@code OpenApiDocumentIT}; this test pins the rules.
 */
class OpenApiConfigTest {

  private static final String REF = "#/components/schemas/";

  @Test
  void aResponseSchemaListsEveryProperty() {
    OpenAPI openApi = document();
    OpenApiConfig.describeResponses(openApi);

    // The model sorts `required`, so the assertion does not depend on the order.
    assertThat(openApi.getComponents().getSchemas().get("MeResponse").getRequired())
        .containsExactlyInAnyOrder("id", "displayName");
    assertThat(openApi.getComponents().getSchemas().get("FolderDto").getRequired())
        .containsExactlyInAnyOrder("id", "parentId");
  }

  @Test
  void aRequestSchemaKeepsTheRequirednessOfItsValidation() {
    OpenAPI openApi = document();
    OpenApiConfig.describeResponses(openApi);

    assertThat(openApi.getComponents().getSchemas().get("RegisterRequest").getRequired())
        .containsExactly("email");
    // `Part` is only reachable through the `CompleteUploadRequest` body.
    assertThat(openApi.getComponents().getSchemas().get("Part").getRequired()).isNull();
  }

  @Test
  void aSchemaThatIsBothRequestAndResponseIsLeftAlone() {
    OpenAPI openApi = document();
    OpenApiConfig.describeResponses(openApi);

    assertThat(openApi.getComponents().getSchemas().get("BothDto").getRequired()).isNull();
  }

  @Test
  void aNullablePropertyAcceptsNull() {
    OpenAPI openApi = document();
    OpenApiConfig.describeResponses(openApi);

    assertThat(property(openApi, "MeResponse", "displayName").getTypes())
        .containsExactlyInAnyOrder("string", "null");
    assertThat(property(openApi, "FolderDto", "parentId").getTypes())
        .containsExactlyInAnyOrder("string", "null");
    assertThat(property(openApi, "MeResponse", "id").getTypes())
        .containsExactly("string");
  }

  @Test
  void aNullableReferenceGetsANullBranchBesideIt() {
    OpenAPI openApi = document();
    OpenApiConfig.describeResponses(openApi);

    Schema<?> folder = property(openApi, "DriveItemDto", "folder");
    assertThat(folder.get$ref()).isNull();
    assertThat(folder.getAnyOf()).hasSize(2);
    Schema<?> reference = folder.getAnyOf().get(0);
    Schema<?> nullBranch = folder.getAnyOf().get(1);
    assertThat(reference.get$ref()).isEqualTo(REF + "FolderDto");
    assertThat(nullBranch.getTypes()).containsExactly("null");
  }

  @Test
  void everyOperationDocumentsProblemResponses() {
    OpenAPI openApi = document();
    OpenApiConfig.describeResponses(openApi);

    for (PathItem path : openApi.getPaths().values()) {
      for (Operation operation : path.readOperations()) {
        ApiResponse problem = operation.getResponses().get("default");
        assertThat(problem).as("default response of %s", operation.getOperationId()).isNotNull();
        Schema<?> schema = problem.getContent().get("application/problem+json").getSchema();
        assertThat(schema.get$ref()).isEqualTo(REF + OpenApiConfig.PROBLEM_SCHEMA);
      }
    }

    Schema<?> problem = openApi.getComponents().getSchemas().get(OpenApiConfig.PROBLEM_SCHEMA);
    assertThat(problem.getRequired())
        .containsExactlyInAnyOrder(
            "type", "title", "status", "detail", "instance", "code", "requestId", "timestamp");
    Schema<?> errors = problem.getProperties().get("errors");
    assertThat(errors.getItems().getRequired()).containsExactly("field", "message");
  }

  @Test
  void anOperationThatAnswers201Or204IsDocumentedWithThatStatus() {
    OpenAPI openApi = document();
    OpenApiConfig.describeResponses(openApi);

    ApiResponses register = openApi.getPaths().get("/api/v1/auth/register").getPost().getResponses();
    assertThat(register).containsOnlyKeys("201", "default");
    assertThat(register.get("201").getDescription()).isEqualTo("Created");
    assertThat(register.get("201").getContent().get("*/*").getSchema().get$ref())
        .isEqualTo(REF + "MeResponse");

    ApiResponses revoke =
        openApi.getPaths().get("/api/v1/shares/{shareId}").getDelete().getResponses();
    assertThat(revoke).containsOnlyKeys("204", "default");
    assertThat(revoke.get("204").getDescription()).isEqualTo("No Content");
    assertThat(revoke.get("204").getContent()).isNull();

    // An operation that answers 200 is left alone.
    assertThat(openApi.getPaths().get("/api/v1/me").getGet().getResponses())
        .containsOnlyKeys("200", "default");
  }

  @Test
  void anExistingDefaultResponseIsNotReplaced() {
    OpenAPI openApi = document();
    openApi.getPaths().get("/api/v1/me").getGet().getResponses()
        .addApiResponse("default", new ApiResponse().description("Already documented."));

    OpenApiConfig.describeResponses(openApi);

    assertThat(openApi.getPaths().get("/api/v1/me").getGet().getResponses().get("default")
        .getDescription()).isEqualTo("Already documented.");
  }

  private static Schema<?> property(OpenAPI openApi, String schemaName, String propertyName) {
    Schema<?> schema = openApi.getComponents().getSchemas().get(schemaName);
    return schema.getProperties().get(propertyName);
  }

  // ---- Fixture --------------------------------------------------------------------------------

  private static OpenAPI document() {
    Map<String, Schema> schemas = new LinkedHashMap<>();
    schemas.put("MeResponse", object("id", string(), "displayName", string()));
    schemas.put("FolderDto", object("id", string(), "parentId", string()));
    schemas.put("DriveItemDto", object("type", string(), "folder", reference("FolderDto")));
    schemas.put("RegisterRequest", object("email", string(), "displayName", string()));
    schemas.get("RegisterRequest").setRequired(List.of("email"));
    schemas.put("CompleteUploadRequest", object("parts", arrayOf(reference("Part"))));
    schemas.put("Part", object("partNumber", integer(), "eTag", string()));
    schemas.put("BothDto", object("value", string()));

    Operation me = new Operation()
        .operationId("me")
        .responses(ok(reference("MeResponse")));
    Operation register = new Operation()
        .operationId("register")
        .requestBody(new RequestBody().content(
            new Content().addMediaType("application/json", new MediaType().schema(reference("RegisterRequest")))))
        .responses(ok(reference("MeResponse")));
    Operation complete = new Operation()
        .operationId("complete")
        .requestBody(new RequestBody().content(new Content().addMediaType("application/json",
            new MediaType().schema(reference("CompleteUploadRequest")))))
        .responses(ok(null));
    Operation echo = new Operation()
        .operationId("echo")
        .requestBody(new RequestBody().content(
            new Content().addMediaType("application/json", new MediaType().schema(reference("BothDto")))))
        .responses(ok(reference("BothDto")));
    Operation revokeShare = new Operation()
        .operationId("revokeShare")
        .responses(ok(null));

    return new OpenAPI()
        .components(new Components().schemas(schemas))
        .paths(new Paths()
            .addPathItem("/api/v1/me", new PathItem().get(me))
            .addPathItem("/api/v1/auth/register", new PathItem().post(register))
            .addPathItem("/api/v1/uploads/{uploadId}/complete", new PathItem().post(complete))
            .addPathItem("/api/v1/echo", new PathItem().post(echo))
            .addPathItem("/api/v1/shares/{shareId}", new PathItem().delete(revokeShare)));
  }

  private static ApiResponses ok(Schema<?> body) {
    ApiResponse response = new ApiResponse().description("OK");
    if (body != null) {
      response.content(new Content().addMediaType("*/*", new MediaType().schema(body)));
    }
    return new ApiResponses().addApiResponse("200", response);
  }

  private static Schema<?> object(Object... namesAndSchemas) {
    Schema<?> schema = typed("object");
    Map<String, Schema> properties = new LinkedHashMap<>();
    for (int index = 0; index < namesAndSchemas.length; index += 2) {
      properties.put((String) namesAndSchemas[index], (Schema) namesAndSchemas[index + 1]);
    }
    schema.setProperties(properties);
    return schema;
  }

  private static Schema<?> arrayOf(Schema<?> items) {
    Schema<?> schema = typed("array");
    schema.setItems(items);
    return schema;
  }

  private static Schema<?> string() {
    return typed("string");
  }

  private static Schema<?> integer() {
    Schema<?> schema = typed("integer");
    schema.setFormat("int32");
    return schema;
  }

  private static Schema<?> reference(String name) {
    return new Schema<>().$ref(REF + name);
  }

  private static Schema<?> typed(String type) {
    Schema<?> schema = new Schema<>();
    schema.addType(type);
    return schema;
  }
}
