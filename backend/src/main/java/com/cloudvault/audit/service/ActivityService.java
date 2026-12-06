package com.cloudvault.audit.service;

import com.cloudvault.audit.dto.ActivityDto;
import com.cloudvault.audit.dto.ActivityPage;
import com.cloudvault.common.PageCursor;
import com.cloudvault.common.PageRequest;
import com.cloudvault.common.SortField;
import com.cloudvault.common.SortOrder;
import com.cloudvault.config.CloudVaultProperties;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** The activity feed: the caller's own audit events, newest first, keyset-paginated (ADR-005). */
@Service
public class ActivityService {

  private static final String SCOPE = "activity";

  private final JdbcTemplate jdbc;
  private final JsonMapper jsonMapper;
  private final CloudVaultProperties properties;

  public ActivityService(JdbcTemplate jdbc, JsonMapper jsonMapper, CloudVaultProperties properties) {
    this.jdbc = jdbc;
    this.jsonMapper = jsonMapper;
    this.properties = properties;
  }

  @Transactional(readOnly = true)
  public ActivityPage list(UUID userId, Integer limit, String cursor) {
    PageRequest page = PageRequest.of(limit, cursor, "createdAt", "desc", properties.drive());
    PageCursor pageCursor = page.cursor();
    if (pageCursor != null) {
      pageCursor.requireMatching(SCOPE, SortField.CREATED_AT, SortOrder.DESC);
      if (pageCursor.rank() != 0) {
        throw PageCursor.invalidCursor();
      }
    }

    StringBuilder sql = new StringBuilder("""
        SELECT id, action, resource_type, resource_id, metadata, created_at
        FROM audit_events
        WHERE actor_id = ?::uuid
        """);
    List<Object> parameters = new ArrayList<>();
    parameters.add(userId);
    if (pageCursor != null) {
      sql.append(" AND (created_at, id) < (?::timestamptz, ?::uuid)");
      parameters.add(OffsetDateTime.ofInstant(Instant.parse(pageCursor.key()), ZoneOffset.UTC));
      parameters.add(pageCursor.id());
    }
    sql.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
    parameters.add(page.limit() + 1);

    List<ActivityDto> rows = jdbc.query(
        sql.toString(),
        (resultSet, rowNumber) -> new ActivityDto(
            resultSet.getObject("id", UUID.class),
            resultSet.getString("action"),
            resultSet.getString("resource_type"),
            resultSet.getObject("resource_id", UUID.class),
            jsonMapper.readTree(resultSet.getString("metadata")),
            resultSet.getObject("created_at", OffsetDateTime.class).toInstant()),
        parameters.toArray());

    String nextCursor = null;
    if (rows.size() > page.limit()) {
      ActivityDto last = rows.get(page.limit() - 1);
      nextCursor = new PageCursor(
          SCOPE, SortField.CREATED_AT, SortOrder.DESC, 0, last.id(), last.createdAt().toString())
          .encode();
      rows = rows.subList(0, page.limit());
    }
    return new ActivityPage(List.copyOf(rows), nextCursor);
  }
}
