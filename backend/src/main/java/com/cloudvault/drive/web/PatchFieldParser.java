package com.cloudvault.drive.web;

import com.cloudvault.common.ApiException;
import com.cloudvault.common.PatchField;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Converts the raw JSON of a PATCH body into typed fields, keeping "absent" and "null" distinct.
 * A field holding the wrong kind of value is a validation error, not a silent no-op.
 */
@Component
public class PatchFieldParser {

  private final JsonMapper jsonMapper;

  public PatchFieldParser(JsonMapper jsonMapper) {
    this.jsonMapper = jsonMapper;
  }

  public PatchField<String> text(JsonNode node, String field) {
    return read(node, String.class, field, "a string");
  }

  public PatchField<UUID> uuid(JsonNode node, String field) {
    return read(node, UUID.class, field, "a valid UUID");
  }

  private <T> PatchField<T> read(JsonNode node, Class<T> type, String field, String expected) {
    if (node == null) {
      return PatchField.absent();
    }
    if (node.isNull()) {
      return PatchField.of(null);
    }
    try {
      return PatchField.of(jsonMapper.convertValue(node, type));
    } catch (RuntimeException exception) {
      throw ApiException.validation(field, "Must be " + expected + ".");
    }
  }
}
