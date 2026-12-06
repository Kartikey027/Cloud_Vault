package com.cloudvault.sharing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.common.Hashes;
import com.cloudvault.support.AbstractIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Share management: who may share, what is stored, expiry, revocation, the "shared with me"
 * listing and search over shared items. No object storage is needed here.
 */
class ShareIT extends AbstractIntegrationTest {

  private ResultActions createShare(TestUser user, Map<String, Object> body) throws Exception {
    return mvc.perform(post("/api/v1/shares")
        .header(HttpHeaders.AUTHORIZATION, user.bearer())
        .contentType(JSON)
        .content(jsonBody(body)));
  }

  private String shareWithUser(
      TestUser owner, String type, UUID resourceId, String recipient, String permission)
      throws Exception {
    return createShare(owner, body(
            "resourceType", type,
            "resourceId", resourceId,
            "recipientEmail", recipient,
            "permission", permission))
        .andExpect(status().isCreated())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private String createLink(TestUser owner, String type, UUID resourceId, String permission)
      throws Exception {
    String response = createShare(owner, body(
            "resourceType", type,
            "resourceId", resourceId,
            "permission", permission))
        .andExpect(status().isCreated())
        .andReturn()
        .getResponse()
        .getContentAsString();
    return JsonPath.read(response, "$.token");
  }

  private ResultActions listShares(TestUser user, String type, UUID resourceId) throws Exception {
    return mvc.perform(get("/api/v1/shares")
        .param("resourceType", type)
        .param("resourceId", resourceId.toString())
        .header(HttpHeaders.AUTHORIZATION, user.bearer()));
  }

  private List<String> receivedNames(TestUser user) throws Exception {
    return JsonPath.read(getJson(user, "/api/v1/shares/received"), "$.items[*].name");
  }

  private void expire(UUID shareId) {
    jdbc.update(
        "UPDATE shares SET created_at = created_at - interval '2 days', "
            + "expires_at = now() - interval '1 hour' WHERE id = ?",
        shareId);
  }

  @Test
  void sharesWithAUserStoreTheNormalisedAddressAndNoToken() throws Exception {
    TestUser owner = registerAndLogin("share-owner@example.com");
    TestUser recipient = registerAndLogin("Share.Recipient@Example.COM");
    UUID folder = createFolder(owner, "Docs", null);

    String response = shareWithUser(owner, "FOLDER", folder, "  SHARE.RECIPIENT@example.com  ", "VIEW");

    assertThat(JsonPath.<String>read(response, "$.share.kind")).isEqualTo("USER");
    assertThat(JsonPath.<String>read(response, "$.share.recipientEmail"))
        .isEqualTo("share.recipient@example.com");
    assertThat(JsonPath.<String>read(response, "$.share.resourceName")).isEqualTo("Docs");
    assertThat(JsonPath.<String>read(response, "$.share.permission")).isEqualTo("VIEW");
    assertThat(JsonPath.<Object>read(response, "$.token")).isNull();
    assertThat(JsonPath.<Object>read(response, "$.share.expiresAt")).isNull();

    Map<String, Object> row = jdbc.queryForMap(
        "SELECT recipient_email, token_hash, permission, revoked_at FROM shares");
    assertThat(row.get("recipient_email")).isEqualTo("share.recipient@example.com");
    assertThat(row.get("token_hash")).isNull();
    assertThat(row.get("permission")).isEqualTo("VIEW");
    assertThat(row.get("revoked_at")).isNull();

    Map<String, Object> event = jdbc.queryForMap(
        "SELECT resource_type, metadata->>'kind' AS kind, metadata->>'resourceType' AS target "
            + "FROM audit_events WHERE action = 'SHARE_CREATED'");
    assertThat(event.get("resource_type")).isEqualTo("SHARE");
    assertThat(event.get("kind")).isEqualTo("USER");
    assertThat(event.get("target")).isEqualTo("FOLDER");

    // The recipient sees it; nobody else does.
    assertThat(receivedNames(recipient)).containsExactly("Docs");
    assertThat(receivedNames(owner)).isEmpty();
  }

  @Test
  void linkSharesReturnTheTokenOnceAndStoreOnlyItsHash() throws Exception {
    TestUser owner = registerAndLogin("link-owner@example.com");
    UUID file = insertFile(owner.id(), null, "report.txt");
    Instant before = Instant.now();

    String token = createLink(owner, "FILE", file, "DOWNLOAD");
    String again = createLink(owner, "FILE", file, "DOWNLOAD");

    assertThat(token).hasSize(43).isNotEqualTo(again);
    Map<String, Object> row = jdbc.queryForMap(
        "SELECT token_hash, recipient_email, permission, expires_at FROM shares WHERE token_hash = ?",
        Hashes.sha256Hex(token));
    assertThat(row.get("token_hash")).isEqualTo(Hashes.sha256Hex(token));
    assertThat(row.get("recipient_email")).isNull();
    assertThat(row.get("permission")).isEqualTo("DOWNLOAD");
    // A link expires by default; the default is seven days.
    Instant expiresAt = ((java.sql.Timestamp) row.get("expires_at")).toInstant();
    assertThat(expiresAt).isBetween(before.plusSeconds(6 * 24 * 3600), Instant.now().plusSeconds(8 * 24 * 3600));

    // The token is not stored anywhere and is never handed out again.
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM shares WHERE token_hash = ?", Integer.class, token)).isZero();
    String listed = listShares(owner, "FILE", file).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    assertThat(listed).doesNotContain(token).contains("\"kind\":\"LINK\"");
  }

  @Test
  void onlyTheOwnerCanShareOrListTheSharesOfAnItem() throws Exception {
    TestUser owner = registerAndLogin("only-owner@example.com");
    TestUser stranger = registerAndLogin("only-stranger@example.com");
    UUID folder = createFolder(owner, "Private", null);
    UUID deleted = createFolder(owner, "Gone", null);
    mvc.perform(delete("/api/v1/folders/" + deleted).header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isNoContent());
    UUID missing = UUID.randomUUID();

    for (UUID target : List.of(folder, deleted, missing)) {
      createShare(stranger, body(
              "resourceType", "FOLDER",
              "resourceId", target,
              "recipientEmail", "only-owner@example.com",
              "permission", "DOWNLOAD"))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("not_found"));
      listShares(stranger, "FOLDER", target).andExpect(status().isNotFound());
    }

    // The owner's own shares are listed newest first, and a share is tied to its creator.
    shareWithUser(owner, "FOLDER", folder, "a@example.com", "VIEW");
    shareWithUser(owner, "FOLDER", folder, "b@example.com", "DOWNLOAD");
    // Make the order unambiguous: 'a' is a second older than 'b'.
    jdbc.update("UPDATE shares SET created_at = created_at - interval '1 second' "
        + "WHERE recipient_email = 'a@example.com'");
    String listed = listShares(owner, "FOLDER", folder).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    assertThat(JsonPath.<List<String>>read(listed, "$[*].recipientEmail"))
        .containsExactly("b@example.com", "a@example.com");
    UUID shareId = UUID.fromString(JsonPath.read(listed, "$[0].id"));
    mvc.perform(delete("/api/v1/shares/" + shareId)
            .header(HttpHeaders.AUTHORIZATION, stranger.bearer()))
        .andExpect(status().isNotFound());
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM shares WHERE id = ? AND revoked_at IS NOT NULL", Integer.class, shareId))
        .isZero();
  }

  @Test
  void rejectsSelfSharesInvalidAddressesAndBadInput() throws Exception {
    TestUser owner = registerAndLogin("validation@example.com");
    UUID file = insertFile(owner.id(), null, "notes.txt");

    createShare(owner, body(
            "resourceType", "FILE", "resourceId", file,
            "recipientEmail", "VALIDATION@example.com", "permission", "VIEW"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"))
        .andExpect(jsonPath("$.errors[0].field").value("recipientEmail"));
    createShare(owner, body(
            "resourceType", "FILE", "resourceId", file,
            "recipientEmail", "not-an-address", "permission", "VIEW"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("recipientEmail"));
    createShare(owner, body("resourceType", "FILE", "resourceId", file, "permission", "OWNER"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_json"));
    createShare(owner, body("resourceId", file, "permission", "VIEW"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"));
    createShare(owner, body(
            "resourceType", "FILE", "resourceId", file,
            "recipientEmail", "someone@example.com", "permission", "VIEW", "typo", true))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_json"));
    // A null recipient is a link share, not an empty user share.
    createShare(owner, body(
            "resourceType", "FILE", "resourceId", file,
            "recipientEmail", "", "permission", "VIEW"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("recipientEmail"));

    assertThat(jdbc.queryForObject("SELECT count(*) FROM shares", Integer.class)).isZero();
  }

  @Test
  void expiryMustBeInTheFutureAndWithinTheMaximum() throws Exception {
    TestUser owner = registerAndLogin("expiry@example.com");
    UUID file = insertFile(owner.id(), null, "notes.txt");
    Instant now = Instant.now();

    for (Instant expiresAt : List.of(now.minusSeconds(60), now.plusSeconds(366 * 24 * 3600L))) {
      createShare(owner, body(
              "resourceType", "FILE", "resourceId", file,
              "recipientEmail", "someone@example.com", "permission", "VIEW",
              "expiresAt", expiresAt.toString()))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.errors[0].field").value("expiresAt"));
    }

    createShare(owner, body(
            "resourceType", "FILE", "resourceId", file,
            "recipientEmail", "someone@example.com", "permission", "VIEW",
            "expiresAt", now.plusSeconds(3600).toString()))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.share.expiresAt").isNotEmpty());
    // A link without an explicit expiry gets the default one; it never lives forever.
    createLink(owner, "FILE", file, "VIEW");
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM shares WHERE token_hash IS NOT NULL AND expires_at IS NOT NULL",
        Integer.class)).isEqualTo(1);
  }

  @Test
  void aUserShareCannotBeDuplicatedAndAnExpiredOneIsReplaced() throws Exception {
    TestUser owner = registerAndLogin("duplicate@example.com");
    UUID file = insertFile(owner.id(), null, "notes.txt");

    String first = shareWithUser(owner, "FILE", file, "friend@example.com", "VIEW");
    createShare(owner, body(
            "resourceType", "FILE", "resourceId", file,
            "recipientEmail", "FRIEND@example.com", "permission", "DOWNLOAD"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("share.already_exists"));
    assertThat(jdbc.queryForObject("SELECT count(*) FROM shares", Integer.class)).isEqualTo(1);

    expire(UUID.fromString(JsonPath.read(first, "$.share.id")));
    String second = shareWithUser(owner, "FILE", file, "friend@example.com", "DOWNLOAD");
    assertThat(JsonPath.<String>read(second, "$.share.id"))
        .isNotEqualTo(JsonPath.read(first, "$.share.id"));

    // Revoking the current share frees the slot for another one.
    mvc.perform(delete("/api/v1/shares/" + JsonPath.read(second, "$.share.id"))
            .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isNoContent());
    for (int round = 0; round < 2; round++) {
      UUID current = UUID.fromString(JsonPath.read(
          shareWithUser(owner, "FILE", file, "friend@example.com", "VIEW"), "$.share.id"));
      mvc.perform(delete("/api/v1/shares/" + current)
              .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
          .andExpect(status().isNoContent());
    }
    shareWithUser(owner, "FILE", file, "friend@example.com", "VIEW");
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM shares WHERE recipient_email = 'friend@example.com' "
            + "AND revoked_at IS NULL", Integer.class)).isEqualTo(1);
    // first (retired when replaced), second, two in the loop, and the live one.
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM shares WHERE recipient_email = 'friend@example.com'",
        Integer.class)).isEqualTo(5);
  }

  @Test
  void revokingIsIdempotentAndAuditedOnce() throws Exception {
    TestUser owner = registerAndLogin("revoke@example.com");
    UUID file = insertFile(owner.id(), null, "notes.txt");
    String share = shareWithUser(owner, "FILE", file, "friend@example.com", "DOWNLOAD");
    UUID shareId = UUID.fromString(JsonPath.read(share, "$.share.id"));

    for (int attempt = 0; attempt < 2; attempt++) {
      mvc.perform(delete("/api/v1/shares/" + shareId)
              .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
          .andExpect(status().isNoContent());
    }
    mvc.perform(delete("/api/v1/shares/" + UUID.randomUUID())
            .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isNotFound());

    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM audit_events WHERE action = 'SHARE_REVOKED' AND resource_id = ?",
        Integer.class, shareId)).isEqualTo(1);
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM audit_events WHERE action = 'SHARE_CREATED' AND resource_id = ?",
        Integer.class, shareId)).isEqualTo(1);
    assertThat(jdbc.queryForObject(
        "SELECT revoked_at IS NOT NULL FROM shares WHERE id = ?", Boolean.class, shareId)).isTrue();
  }

  @Test
  void sharedWithMeListsActiveSharesNewestFirstAndPaginates() throws Exception {
    TestUser alice = registerAndLogin("alice@example.com");
    TestUser bob = registerAndLogin("bob@example.com");
    TestUser recipient = registerAndLogin("recipient@example.com");
    UUID aliceFolder = createFolder(alice, "Alice folder", null);
    // A second root item, so Alice's own listing has a second page and can hand out a cursor.
    createFolder(alice, "Alice second folder", null);
    UUID bobFile = insertFile(bob.id(), null, "bob-file.txt");
    UUID hidden = insertFile(bob.id(), null, "hidden.txt");
    shareWithUser(alice, "FOLDER", aliceFolder, "recipient@example.com", "VIEW");
    String bobShare = shareWithUser(bob, "FILE", bobFile, "recipient@example.com", "DOWNLOAD");
    shareWithUser(bob, "FILE", hidden, "someone-else@example.com", "VIEW");
    UUID bobShareId = UUID.fromString(JsonPath.read(bobShare, "$.share.id"));
    // Make the order unambiguous: Bob's share is a second newer than Alice's.
    jdbc.update("UPDATE shares SET created_at = created_at - interval '1 second' "
        + "WHERE resource_id = ?", aliceFolder);
    jdbc.update("UPDATE users SET display_name = 'Bob' WHERE id = ?", bob.id());

    String page = getJson(recipient, "/api/v1/shares/received?limit=1");
    assertThat(JsonPath.<List<String>>read(page, "$.items[*].name")).containsExactly("bob-file.txt");
    assertThat(JsonPath.<String>read(page, "$.items[0].permission")).isEqualTo("DOWNLOAD");
    assertThat(JsonPath.<String>read(page, "$.items[0].ownerDisplayName")).isEqualTo("Bob");
    String cursor = JsonPath.read(page, "$.nextCursor");
    assertThat(cursor).isNotBlank();

    String next = getJson(recipient, "/api/v1/shares/received?limit=1&cursor=" + cursor);
    assertThat(JsonPath.<List<String>>read(next, "$.items[*].name")).containsExactly("Alice folder");
    assertThat(JsonPath.<Object>read(next, "$.nextCursor")).isNull();

    // A cursor issued for a folder listing is refused here.
    String folderCursor = JsonPath.read(
        getJson(alice, "/api/v1/folders/root/children?limit=1"), "$.nextCursor");
    assertThat(folderCursor).isNotBlank();
    mvc.perform(get("/api/v1/shares/received").param("cursor", folderCursor)
            .header(HttpHeaders.AUTHORIZATION, recipient.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_cursor"));

    // Revoked, expired and deleted shares leave the listing at once.
    mvc.perform(delete("/api/v1/shares/" + bobShareId).header(HttpHeaders.AUTHORIZATION, bob.bearer()))
        .andExpect(status().isNoContent());
    assertThat(receivedNames(recipient)).containsExactly("Alice folder");
    mvc.perform(delete("/api/v1/folders/" + aliceFolder).header(HttpHeaders.AUTHORIZATION, alice.bearer()))
        .andExpect(status().isNoContent());
    assertThat(receivedNames(recipient)).isEmpty();
  }

  @Test
  void searchCoversSharedItemsAndStopsAtRevocation() throws Exception {
    TestUser owner = registerAndLogin("search-owner@example.com");
    TestUser recipient = registerAndLogin("search-recipient@example.com");
    TestUser stranger = registerAndLogin("search-stranger@example.com");
    UUID folder = createFolder(owner, "Team", null);
    insertFile(owner.id(), folder, "quarterly-report.txt");
    insertFile(owner.id(), null, "private-report.txt");
    String share = shareWithUser(owner, "FOLDER", folder, "search-recipient@example.com", "VIEW");
    String search = "/api/v1/search?q=report";

    assertThat(itemLabels(getJson(owner, search)))
        .containsExactly("FILE:private-report.txt", "FILE:quarterly-report.txt");
    assertThat(itemLabels(getJson(recipient, search)))
        .containsExactly("FILE:quarterly-report.txt");
    assertThat(itemLabels(getJson(recipient, "/api/v1/search?q=report&type=FOLDER"))).isEmpty();
    assertThat(itemLabels(getJson(stranger, search))).isEmpty();

    mvc.perform(delete("/api/v1/shares/" + JsonPath.read(share, "$.share.id"))
            .header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isNoContent());

    // No cache, no delay: the next search no longer sees the item.
    assertThat(itemLabels(getJson(recipient, search))).isEmpty();
  }
}
