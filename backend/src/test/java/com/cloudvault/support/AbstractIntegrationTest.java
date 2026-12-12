package com.cloudvault.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base class for integration tests: full application context, real security filter chain, real
 * PostgreSQL. Every test starts from an empty database.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

  protected static final String PASSWORD = "correct horse battery staple";
  protected static final String REFRESH_COOKIE = "cv_refresh";
  protected static final String JSON = MediaType.APPLICATION_JSON_VALUE;

  @Autowired
  protected MockMvc mvc;

  @Autowired
  protected JsonMapper json;

  @Autowired
  protected JdbcTemplate jdbc;

  @DynamicPropertySource
  static void registerTestDatabase(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry);
  }

  @BeforeEach
  void resetDatabase() {
    Boolean hasUsers = jdbc.queryForObject("SELECT to_regclass('public.users') IS NOT NULL", Boolean.class);
    if (Boolean.TRUE.equals(hasUsers)) {
      // Every table references users, so this truncates the whole schema.
      jdbc.execute("TRUNCATE TABLE users CASCADE");
    }
    // The job queue and the audit rollups belong to nobody, so they are truncated by name.
    Boolean hasJobs = jdbc.queryForObject(
        "SELECT to_regclass('public.background_jobs') IS NOT NULL", Boolean.class);
    if (Boolean.TRUE.equals(hasJobs)) {
      jdbc.execute("TRUNCATE TABLE background_jobs, audit_daily_rollups");
    }
  }

  /** A signed-in test user: id, bearer token and the refresh cookie. */
  protected record TestUser(UUID id, String email, String accessToken, Cookie refreshCookie) {
    public String bearer() {
      return "Bearer " + accessToken;
    }
  }

  protected String jsonBody(Object value) {
    return json.writeValueAsString(value);
  }

  /** Builds a JSON body from key/value pairs; unlike {@code Map.of} it accepts null values. */
  protected static Map<String, Object> body(Object... keyValues) {
    Map<String, Object> map = new LinkedHashMap<>();
    for (int index = 0; index < keyValues.length; index += 2) {
      map.put((String) keyValues[index], keyValues[index + 1]);
    }
    return map;
  }

  protected void register(String email, String password) throws Exception {
    mvc.perform(post("/api/v1/auth/register")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", email, "password", password))))
        .andExpect(status().isCreated());
  }

  protected TestUser login(String email, String password) throws Exception {
    MvcResult result = mvc.perform(post("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(jsonBody(body("email", email, "password", password))))
        .andExpect(status().isOk())
        .andReturn();
    String responseBody = result.getResponse().getContentAsString();
    return new TestUser(
        UUID.fromString(JsonPath.read(responseBody, "$.user.id")),
        email,
        JsonPath.read(responseBody, "$.accessToken"),
        result.getResponse().getCookie(REFRESH_COOKIE));
  }

  protected TestUser registerAndLogin(String email) throws Exception {
    register(email, PASSWORD);
    return login(email, PASSWORD);
  }

  // ---- Drive helpers -----------------------------------------------------------------------

  /** Creates a folder through the API and returns its id. */
  protected UUID createFolder(TestUser user, String name, UUID parentId) throws Exception {
    MvcResult result = mvc.perform(post("/api/v1/folders")
            .header(HttpHeaders.AUTHORIZATION, user.bearer())
            .contentType(JSON)
            .content(jsonBody(body("name", name, "parentId", parentId))))
        .andExpect(status().isCreated())
        .andReturn();
    return UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.id"));
  }

  protected ResultActions patchFolder(TestUser user, UUID folderId, Map<String, Object> body)
      throws Exception {
    return mvc.perform(patch("/api/v1/folders/" + folderId)
        .header(HttpHeaders.AUTHORIZATION, user.bearer())
        .contentType(JSON)
        .content(jsonBody(body)));
  }

  protected ResultActions patchFile(TestUser user, UUID fileId, Map<String, Object> body)
      throws Exception {
    return mvc.perform(patch("/api/v1/files/" + fileId)
        .header(HttpHeaders.AUTHORIZATION, user.bearer())
        .contentType(JSON)
        .content(jsonBody(body)));
  }

  /** Performs an authenticated GET that is expected to succeed and returns the response body. */
  protected String getJson(TestUser user, String uri) throws Exception {
    return mvc.perform(get(uri).header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  // ---- Direct inserts ----------------------------------------------------------------------
  // Files are only created by the upload pipeline (Phase 5), so Phase 3 tests seed them.

  protected UUID insertFolder(UUID ownerId, UUID parentId, String name) {
    return insertFolderAt(ownerId, parentId, name, Instant.now());
  }

  protected UUID insertFolderAt(UUID ownerId, UUID parentId, String name, Instant createdAt) {
    UUID id = UUID.randomUUID();
    OffsetDateTime timestamp = OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC);
    jdbc.update(
        "INSERT INTO folders (id, owner_id, parent_id, name, normalized_name, created_at, updated_at) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?)",
        id, ownerId, parentId, name, name.toLowerCase(Locale.ROOT), timestamp, timestamp);
    return id;
  }

  protected UUID insertFile(UUID ownerId, UUID folderId, String name) {
    return insertFileAt(ownerId, folderId, name, Instant.now());
  }

  protected UUID insertFileAt(UUID ownerId, UUID folderId, String name, Instant createdAt) {
    UUID id = UUID.randomUUID();
    OffsetDateTime timestamp = OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC);
    jdbc.update(
        "INSERT INTO files (id, owner_id, folder_id, display_name, normalized_name, state, created_at, updated_at) "
            + "VALUES (?, ?, ?, ?, ?, 'ACTIVE', ?, ?)",
        id, ownerId, folderId, name, name.toLowerCase(Locale.ROOT), timestamp, timestamp);
    return id;
  }

  /** Flattens a listing response into labels such as {@code FOLDER:Documents} / {@code FILE:notes.txt}. */
  protected static List<String> itemLabels(String responseBody) {
    List<Map<String, Object>> items = JsonPath.read(responseBody, "$.items");
    return items.stream()
        .map(item -> {
          if ("FOLDER".equals(item.get("type"))) {
            return "FOLDER:" + ((Map<?, ?>) item.get("folder")).get("name");
          }
          return "FILE:" + ((Map<?, ?>) item.get("file")).get("displayName");
        })
        .toList();
  }
}
