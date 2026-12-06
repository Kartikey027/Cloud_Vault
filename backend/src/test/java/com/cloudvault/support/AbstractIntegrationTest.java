package com.cloudvault.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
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
}
