package com.cloudvault.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base class for integration tests: full application context, real security filter chain, real
 * PostgreSQL. Every test starts from an empty database.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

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

  protected String jsonBody(Object value) {
    return json.writeValueAsString(value);
  }
}
