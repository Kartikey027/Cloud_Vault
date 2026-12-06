package com.cloudvault;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudvault.support.AbstractIntegrationTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Phase 1 exit gate: Flyway migrated the database and the baseline extension is present. */
class MigrationIT extends AbstractIntegrationTest {

  @Test
  void allMigrationsAppliedSuccessfully() {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT version, success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank");

    assertThat(rows).isNotEmpty();
    assertThat(rows).allSatisfy(row -> assertThat(row.get("success")).isEqualTo(Boolean.TRUE));
    assertThat(rows).extracting(row -> String.valueOf(row.get("version"))).contains("1");
  }

  @Test
  void trigramExtensionIsInstalled() {
    Integer count = jdbc.queryForObject(
        "SELECT count(*) FROM pg_extension WHERE extname = 'pg_trgm'", Integer.class);

    assertThat(count).isEqualTo(1);
  }
}
