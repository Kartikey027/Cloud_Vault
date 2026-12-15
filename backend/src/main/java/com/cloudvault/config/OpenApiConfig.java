package com.cloudvault.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;

/**
 * Describes the API for the OpenAPI document served at {@code /v3/api-docs}.
 *
 * <p>springdoc derives most of the document from the controllers and the DTO records. Three things
 * it cannot derive are added here, because the frontend generates its typed client from this
 * document:
 *
 * <ul>
 *   <li><b>Which response properties are always present.</b> Jackson writes every component of a
 *       record, so a schema that is only ever a response has all of its properties. A schema that
 *       is also a request body keeps the requiredness of its validation annotations, where an
 *       omitted field means "unchanged" (ADR-003).
 *   <li><b>Which response properties can be null</b> — see {@link #NULLABLE_PROPERTIES}.
 *   <li><b>That every error is a problem document</b> (ADR-003).
 * </ul>
 */
@Configuration
public class OpenApiConfig {

  public static final String BEARER_SCHEME = "bearerAuth";

  /** Name of the problem-document schema in the OpenAPI document. */
  public static final String PROBLEM_SCHEMA = "Problem";

  private static final String SCHEMA_PREFIX = "#/components/schemas/";
  private static final String PROBLEM_JSON = "application/problem+json";

  /**
   * The status each operation answers with when it succeeds, where it is not {@code 200}. The
   * handlers build a {@code ResponseEntity} and carry no {@code @ResponseStatus}, so springdoc
   * documents the default for all of them; this table is the single place that says what the API
   * really does. A new handler that answers {@code 201} or {@code 204} has to be added here, and
   * {@code OpenApiDocumentIT} fails until the committed document matches.
   */
  static final Map<String, String> SUCCESS_STATUS = Map.ofEntries(
      Map.entry("POST /api/v1/auth/register", "201"),
      Map.entry("POST /api/v1/auth/logout", "204"),
      Map.entry("POST /api/v1/folders", "201"),
      Map.entry("DELETE /api/v1/folders/{folderId}", "204"),
      Map.entry("DELETE /api/v1/files/{fileId}", "204"),
      Map.entry("POST /api/v1/shares", "201"),
      Map.entry("DELETE /api/v1/shares/{shareId}", "204"),
      Map.entry("POST /api/v1/uploads", "201"),
      Map.entry("POST /api/v1/uploads/{uploadId}/abort", "204"));

  /**
   * Response properties that can be null. Every other property of a response schema is always
   * present and never null. The list is kept here rather than on the records because the records
   * carry no nullability annotations; a property that is added to a response DTO and can be null
   * has to be added here as well.
   */
  static final Map<String, List<String>> NULLABLE_PROPERTIES = Map.ofEntries(
      Map.entry("ActivityDto", List.of("resourceId")),
      Map.entry("ActivityPage", List.of("nextCursor")),
      Map.entry("CreateShareResponse", List.of("token")),
      Map.entry("DownloadDto", List.of("contentType")),
      Map.entry("DriveItemDto", List.of("folder", "file")),
      Map.entry("FileDto", List.of("folderId", "currentVersionId")),
      Map.entry("FileVersionDto", List.of("sha256", "contentType")),
      Map.entry("FolderChildrenResponse", List.of("nextCursor")),
      // The virtual root has no id, no parent and no timestamps (ADR-002).
      Map.entry("FolderDto", List.of("id", "parentId", "createdAt", "updatedAt")),
      Map.entry("ItemPageResponse", List.of("nextCursor")),
      Map.entry("MeResponse", List.of("displayName")),
      Map.entry("ReceivedShareDto", List.of("expiresAt", "ownerDisplayName")),
      Map.entry("ShareDto", List.of("recipientEmail", "expiresAt", "revokedAt")),
      Map.entry("SharedResourceDto", List.of("expiresAt", "ownerDisplayName", "size", "contentType")),
      Map.entry("SharedWithMeResponse", List.of("nextCursor")),
      Map.entry("TrashItemDto", List.of("parentId")),
      Map.entry("TrashResponse", List.of("nextCursor")),
      Map.entry("UploadPartDto", List.of("checksum", "eTag")),
      Map.entry("UploadSessionDto",
          List.of("folderId", "targetFileId", "checksumSha256", "fileId", "lastActivityAt")),
      Map.entry("UserSummary", List.of("displayName")),
      Map.entry("VersionPageResponse", List.of("nextCursor")));

  @Bean
  public OpenAPI cloudVaultOpenApi() {
    return new OpenAPI()
        .info(new Info()
            .title("CloudVault API")
            .version("v1")
            .description("Secure multi-user file storage and sharing. "
                + "Errors are RFC 9457 problem documents with a stable `code` and `requestId`."))
        .components(new Components()
            .addSecuritySchemes(BEARER_SCHEME, new SecurityScheme()
                .type(SecurityScheme.Type.HTTP)
                .scheme("bearer")
                .bearerFormat("JWT")
                .description("Short-lived access token obtained from /api/v1/auth/login.")))
        .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
  }

  @Bean
  public GlobalOpenApiCustomizer responseShape() {
    return OpenApiConfig::describeResponses;
  }

  static void describeResponses(OpenAPI openApi) {
    Components components = openApi.getComponents();
    if (components == null || components.getSchemas() == null || openApi.getPaths() == null) {
      return;
    }
    Map<String, Schema> schemas = components.getSchemas();
    Set<String> requestSchemas = requestSchemaNames(openApi, schemas);

    for (Map.Entry<String, Schema> entry : schemas.entrySet()) {
      if (requestSchemas.contains(entry.getKey())) {
        continue;
      }
      Schema<?> schema = entry.getValue();
      Map<String, Schema> properties = schema.getProperties();
      if (properties == null || properties.isEmpty()) {
        continue;
      }
      List<String> required = schema.getRequired() == null
          ? new ArrayList<>()
          : new ArrayList<>(schema.getRequired());
      List<String> nullable = NULLABLE_PROPERTIES.getOrDefault(entry.getKey(), List.of());
      for (Map.Entry<String, Schema> property : properties.entrySet()) {
        if (!required.contains(property.getKey())) {
          required.add(property.getKey());
        }
        if (nullable.contains(property.getKey())) {
          allowNull(property.getValue());
        }
      }
      schema.setRequired(required);
    }

    components.addSchemas(PROBLEM_SCHEMA, problemSchema());
    for (Map.Entry<String, PathItem> path : openApi.getPaths().entrySet()) {
      for (Map.Entry<PathItem.HttpMethod, Operation> entry
          : path.getValue().readOperationsMap().entrySet()) {
        ApiResponses responses = entry.getValue().getResponses();
        if (responses == null) {
          continue;
        }
        applySuccessStatus(entry.getKey().name() + " " + path.getKey(), responses);
        if (!responses.containsKey("default")) {
          responses.addApiResponse("default", new ApiResponse()
              .description("Error. Every error is a problem document (RFC 9457).")
              .content(new Content().addMediaType(PROBLEM_JSON, new MediaType()
                  .schema(new Schema<>().$ref(SCHEMA_PREFIX + PROBLEM_SCHEMA)))));
        }
      }
    }
  }

  /**
   * Moves the documented success response of one operation from {@code 200} to the status it
   * answers with. {@code 204} carries no body; anything else keeps the body springdoc derived.
   */
  static void applySuccessStatus(String operation, ApiResponses responses) {
    String status = SUCCESS_STATUS.get(operation);
    ApiResponse success = responses.get("200");
    if (status == null || success == null) {
      return;
    }
    responses.remove("200");
    if ("204".equals(status)) {
      success.setDescription(HttpStatus.NO_CONTENT.getReasonPhrase());
      success.setContent(null);
    } else {
      success.setDescription(HttpStatus.CREATED.getReasonPhrase());
    }
    responses.addApiResponse(status, success);
  }

  /** Names of the component schemas that a request body uses, directly or through another one. */
  private static Set<String> requestSchemaNames(OpenAPI openApi, Map<String, Schema> schemas) {
    Set<String> names = new HashSet<>();
    for (PathItem path : openApi.getPaths().values()) {
      for (Operation operation : path.readOperations()) {
        if (operation.getRequestBody() == null || operation.getRequestBody().getContent() == null) {
          continue;
        }
        for (MediaType media : operation.getRequestBody().getContent().values()) {
          collectReferences(media.getSchema(), schemas, names);
        }
      }
    }
    return names;
  }

  private static void collectReferences(Schema<?> schema, Map<String, Schema> schemas, Set<String> names) {
    if (schema == null) {
      return;
    }
    String reference = schema.get$ref();
    if (reference != null && reference.startsWith(SCHEMA_PREFIX)) {
      String name = reference.substring(SCHEMA_PREFIX.length());
      if (names.add(name)) {
        collectReferences(schemas.get(name), schemas, names);
      }
      return;
    }
    if (schema.getProperties() != null) {
      for (Object property : schema.getProperties().values()) {
        collectReferences((Schema<?>) property, schemas, names);
      }
    }
    collectReferences(schema.getItems(), schemas, names);
    collectMembers(schema.getAllOf(), schemas, names);
    collectMembers(schema.getAnyOf(), schemas, names);
    collectMembers(schema.getOneOf(), schemas, names);
    if (schema.getAdditionalProperties() instanceof Schema<?> additional) {
      collectReferences(additional, schemas, names);
    }
  }

  private static void collectMembers(List<Schema> members, Map<String, Schema> schemas, Set<String> names) {
    if (members == null) {
      return;
    }
    for (Object member : members) {
      collectReferences((Schema<?>) member, schemas, names);
    }
  }

  /** Makes a property accept null, in the OpenAPI 3.1 way. */
  private static void allowNull(Schema<?> property) {
    String reference = property.get$ref();
    if (reference != null) {
      // A reference carries no type of its own, so the null branch goes beside it.
      property.set$ref(null);
      property.setAnyOf(List.of(new Schema<>().$ref(reference), typed("null", null)));
      return;
    }
    Set<String> types = property.getTypes();
    if ((types == null || types.isEmpty()) && property.getType() != null) {
      property.addType(property.getType());
    }
    property.addType("null");
  }

  private static Schema<?> problemSchema() {
    Schema<?> fieldError = typed("object", null);
    fieldError.setProperties(ordered(
        "field", typed("string", null),
        "message", typed("string", null)));
    fieldError.setRequired(List.of("field", "message"));

    Schema<?> errors = typed("array", null);
    errors.setItems(fieldError);
    errors.setDescription("The offending fields. Present on a validation failure.");

    Schema<?> problem = typed("object", null);
    problem.setDescription("An RFC 9457 problem document. This is the body of every error response.");
    problem.setProperties(ordered(
        "type", described(typed("string", "uri"), "A URI that identifies the problem type."),
        "title", described(typed("string", null), "A short summary of the problem type."),
        "status", described(typed("integer", "int32"), "The HTTP status code."),
        "detail", described(typed("string", null), "An explanation specific to this occurrence."),
        "instance", described(typed("string", "uri"), "The path of the request that failed."),
        "code", described(typed("string", null),
            "The stable machine-readable code, for example auth.invalid_credentials."),
        "requestId", described(typed("string", null), "The value of the X-Request-Id header."),
        "timestamp", described(typed("string", "date-time"), "When the problem was created, in UTC."),
        "errors", errors));
    problem.setRequired(
        List.of("type", "title", "status", "detail", "instance", "code", "requestId", "timestamp"));
    return problem;
  }

  private static Schema<?> typed(String type, String format) {
    Schema<?> schema = new Schema<>();
    schema.addType(type);
    if (format != null) {
      schema.setFormat(format);
    }
    return schema;
  }

  private static Schema<?> described(Schema<?> schema, String description) {
    schema.setDescription(description);
    return schema;
  }

  private static Map<String, Schema> ordered(Object... namesAndSchemas) {
    Map<String, Schema> map = new LinkedHashMap<>();
    for (int index = 0; index < namesAndSchemas.length; index += 2) {
      map.put((String) namesAndSchemas[index], (Schema) namesAndSchemas[index + 1]);
    }
    return map;
  }
}
