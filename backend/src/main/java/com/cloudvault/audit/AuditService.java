package com.cloudvault.audit;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Append-only audit log. Events are written with {@link JdbcTemplate} in the caller's transaction,
 * so an action and its audit record commit or roll back together.
 */
@Service
public class AuditService {

  private static final String INSERT_SQL = """
      INSERT INTO audit_events (id, actor_id, action, resource_type, resource_id, metadata, created_at)
      VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
      """;

  private final JdbcTemplate jdbc;
  private final JsonMapper jsonMapper;
  private final Clock clock;

  public AuditService(JdbcTemplate jdbc, JsonMapper jsonMapper, Clock clock) {
    this.jdbc = jdbc;
    this.jsonMapper = jsonMapper;
    this.clock = clock;
  }

  /** Builds an event payload from key/value pairs; unlike {@code Map.of} it accepts null values. */
  public static Map<String, Object> metadata(Object... keyValues) {
    Map<String, Object> map = new LinkedHashMap<>();
    for (int index = 0; index < keyValues.length; index += 2) {
      map.put(String.valueOf(keyValues[index]), keyValues[index + 1]);
    }
    return map;
  }

  /**
   * Records an event. Must be called inside an existing transaction; it never starts or commits one
   * of its own.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void record(
      UUID actorId,
      AuditAction action,
      AuditResourceType resourceType,
      UUID resourceId,
      Map<String, Object> metadata) {
    String payload = jsonMapper.writeValueAsString(metadata == null ? Map.of() : metadata);
    jdbc.update(
        INSERT_SQL,
        UUID.randomUUID(),
        actorId,
        action.name(),
        resourceType.name(),
        resourceId,
        payload,
        OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
  }
}
