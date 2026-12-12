package com.cloudvault.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractRedisIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;

/**
 * The metadata cache is cache-aside and PostgreSQL stays authoritative. The TTL here is long (60 s),
 * so anything a test observes changing within a second can only be the result of invalidation.
 */
@TestPropertySource(properties = {
    "cloudvault.cache.enabled=true",
    "cloudvault.cache.listing-ttl=60s"
})
class ListingCacheIT extends AbstractRedisIntegrationTest {

  private static final String ROOT = "/api/v1/folders/root/children";

  @Test
  void repeatedListingsAreServedFromTheCache() throws Exception {
    TestUser user = registerAndLogin("cache@example.com");
    createFolder(user, "Docs", null);
    assertThat(itemLabels(getJson(user, ROOT))).containsExactly("FOLDER:Docs");

    // A change that bypasses the application is not visible while the page is cached.
    jdbc.update("UPDATE folders SET name = 'Changed' WHERE owner_id = ?", user.id());
    assertThat(itemLabels(getJson(user, ROOT))).containsExactly("FOLDER:Docs");

    // Exactly one page is cached for this owner, and it expires on its own.
    Set<String> keys = keys("cv:cache:listing:" + user.id() + ":*");
    assertThat(keys).hasSize(1);
    assertThat(ttl(keys.iterator().next())).isBetween(1L, 60L);
  }

  @Test
  void creatingAFolderInvalidatesTheListings() throws Exception {
    TestUser user = registerAndLogin("create@example.com");
    assertThat(itemLabels(getJson(user, ROOT))).isEmpty();
    // Nothing has been invalidated for this owner yet: generation 0.
    assertThat(redis.opsForValue().get("cv:cache:gen:" + user.id())).isNull();

    createFolder(user, "Docs", null);

    // The very first invalidation must move the page cached above out of reach.
    assertThat(redis.opsForValue().get("cv:cache:gen:" + user.id())).isEqualTo("1");
    assertThat(itemLabels(getJson(user, ROOT))).containsExactly("FOLDER:Docs");
  }

  @Test
  void everyFolderMutationInvalidatesTheListings() throws Exception {
    TestUser user = registerAndLogin("folders@example.com");
    UUID docs = createFolder(user, "Docs", null);
    UUID archive = createFolder(user, "Archive", null);
    insertFile(user.id(), docs, "notes.txt");
    assertThat(itemLabels(getJson(user, ROOT))).containsExactly("FOLDER:Archive", "FOLDER:Docs");
    assertThat(itemLabels(getJson(user, "/api/v1/folders/" + docs + "/children")))
        .containsExactly("FILE:notes.txt");

    patchFolder(user, docs, body("name", "Documents")).andExpect(status().isOk());
    assertThat(itemLabels(getJson(user, ROOT)))
        .containsExactly("FOLDER:Archive", "FOLDER:Documents");
    assertThat(itemLabels(getJson(user, "/api/v1/folders/" + docs + "/children")))
        .containsExactly("FILE:notes.txt");

    patchFolder(user, docs, body("parentId", archive)).andExpect(status().isOk());
    assertThat(itemLabels(getJson(user, ROOT))).containsExactly("FOLDER:Archive");
    // The file did not move: it is still inside Docs, which is now inside Archive.
    assertThat(itemLabels(getJson(user, "/api/v1/folders/" + docs + "/children")))
        .containsExactly("FILE:notes.txt");
    assertThat(itemLabels(getJson(user, "/api/v1/folders/" + archive + "/children")))
        .containsExactly("FOLDER:Documents");

    mvc.perform(delete("/api/v1/folders/" + archive)
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNoContent());
    assertThat(itemLabels(getJson(user, ROOT))).isEmpty();
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .get("/api/v1/folders/" + archive + "/children")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNotFound());
  }

  @Test
  void everyFileMutationInvalidatesTheListings() throws Exception {
    TestUser user = registerAndLogin("files@example.com");
    UUID docs = createFolder(user, "Docs", null);
    UUID other = createFolder(user, "Other", null);
    UUID file = insertFile(user.id(), docs, "notes.txt");
    String docsChildren = "/api/v1/folders/" + docs + "/children";
    String otherChildren = "/api/v1/folders/" + other + "/children";
    assertThat(itemLabels(getJson(user, docsChildren))).containsExactly("FILE:notes.txt");

    patchFile(user, file, body("displayName", "renamed.txt")).andExpect(status().isOk());
    assertThat(itemLabels(getJson(user, docsChildren))).containsExactly("FILE:renamed.txt");

    patchFile(user, file, body("folderId", other)).andExpect(status().isOk());
    assertThat(itemLabels(getJson(user, docsChildren))).isEmpty();
    assertThat(itemLabels(getJson(user, otherChildren))).containsExactly("FILE:renamed.txt");

    mvc.perform(delete("/api/v1/files/" + file).header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isNoContent());
    assertThat(itemLabels(getJson(user, otherChildren))).isEmpty();
  }

  @Test
  void cachedPagesAreNotSharedBetweenUsers() throws Exception {
    TestUser alice = registerAndLogin("alice@example.com");
    TestUser bob = registerAndLogin("bob@example.com");
    createFolder(alice, "Alice", null);
    assertThat(itemLabels(getJson(alice, ROOT))).containsExactly("FOLDER:Alice");
    assertThat(itemLabels(getJson(bob, ROOT))).isEmpty();

    // Bob's mutation only invalidates Bob's pages.
    createFolder(bob, "Bob", null);
    assertThat(itemLabels(getJson(alice, ROOT))).containsExactly("FOLDER:Alice");
    assertThat(itemLabels(getJson(bob, ROOT))).containsExactly("FOLDER:Bob");
    // Each owner is on generation 1 now and has exactly one live page. The page cached under
    // generation 0 is unreachable and simply expires; nothing is scanned or deleted.
    assertThat(redis.opsForValue().get("cv:cache:gen:" + alice.id())).isEqualTo("1");
    assertThat(redis.opsForValue().get("cv:cache:gen:" + bob.id())).isEqualTo("1");
    assertThat(keys("cv:cache:listing:" + alice.id() + ":1:*")).hasSize(1);
    assertThat(keys("cv:cache:listing:" + bob.id() + ":1:*")).hasSize(1);
    assertThat(keys("cv:cache:listing:" + alice.id() + ":*"))
        .allMatch(key -> key.startsWith("cv:cache:listing:" + alice.id() + ":"));
  }

  @Test
  void everyPageParameterIsPartOfTheCacheKey() throws Exception {
    TestUser user = registerAndLogin("pages@example.com");
    insertFolderAt(user.id(), null, "A", Instant.parse("2026-01-01T00:00:00Z"));
    insertFolderAt(user.id(), null, "B", Instant.parse("2026-02-01T00:00:00Z"));
    insertFolderAt(user.id(), null, "C", Instant.parse("2026-03-01T00:00:00Z"));

    String first = getJson(user, ROOT + "?limit=1");
    assertThat(itemLabels(first)).containsExactly("FOLDER:A");
    String cursor = JsonPath.read(first, "$.nextCursor");

    assertThat(itemLabels(getJson(user, ROOT + "?limit=1&cursor=" + cursor)))
        .containsExactly("FOLDER:B");
    assertThat(itemLabels(getJson(user, ROOT + "?limit=2"))).containsExactly("FOLDER:A", "FOLDER:B");
    assertThat(itemLabels(getJson(user, ROOT + "?order=desc")))
        .containsExactly("FOLDER:C", "FOLDER:B", "FOLDER:A");
    assertThat(itemLabels(getJson(user, ROOT + "?sort=createdAt&order=desc")))
        .containsExactly("FOLDER:C", "FOLDER:B", "FOLDER:A");

    // Five different requests, five cached pages: none of them overwrote another.
    assertThat(keys("cv:cache:listing:" + user.id() + ":*")).hasSize(5);
  }

  @Test
  void searchIsNeverCachedBecauseItDependsOnShares() throws Exception {
    TestUser user = registerAndLogin("search@example.com");
    createFolder(user, "Report", null);
    UUID file = insertFile(user.id(), null, "report.txt");
    String search = "/api/v1/search?q=report";
    assertThat(itemLabels(getJson(user, search)))
        .containsExactly("FOLDER:Report", "FILE:report.txt");

    // Since Phase 7 a search also covers items other users have shared with the caller, so its
    // result is read from PostgreSQL every time (ADR-009). A change that bypasses the application
    // is visible at once.
    jdbc.update(
        "UPDATE files SET display_name = 'other.txt', normalized_name = 'other.txt' "
            + "WHERE owner_id = ?",
        user.id());
    assertThat(itemLabels(getJson(user, search))).containsExactly("FOLDER:Report");
    assertThat(itemLabels(getJson(user, "/api/v1/search?q=other")))
        .containsExactly("FILE:other.txt");

    patchFile(user, file, body("displayName", "report-v2.txt")).andExpect(status().isOk());
    assertThat(itemLabels(getJson(user, search)))
        .containsExactly("FOLDER:Report", "FILE:report-v2.txt");

    // Listings are still cached; searches are not.
    getJson(user, ROOT);
    assertThat(keys("cv:cache:listing:" + user.id() + ":*")).hasSize(1);
  }
}
