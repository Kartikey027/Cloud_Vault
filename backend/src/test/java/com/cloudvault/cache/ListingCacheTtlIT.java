package com.cloudvault.cache;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudvault.support.AbstractRedisIntegrationTest;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * A cached page expires after its TTL even if nothing invalidates it, so the worst case for stale
 * data is the TTL — and the source of truth is PostgreSQL.
 */
@TestPropertySource(properties = {
    "cloudvault.cache.enabled=true",
    "cloudvault.cache.listing-ttl=1s"
})
class ListingCacheTtlIT extends AbstractRedisIntegrationTest {

  private static final String ROOT = "/api/v1/folders/root/children";

  @Test
  void cachedPagesExpireAndPostgresqlBecomesAuthoritativeAgain() throws Exception {
    TestUser user = registerAndLogin("ttl@example.com");
    createFolder(user, "Docs", null);
    assertThat(itemLabels(getJson(user, ROOT))).containsExactly("FOLDER:Docs");

    jdbc.update("UPDATE folders SET name = 'Changed' WHERE owner_id = ?", user.id());
    assertThat(itemLabels(getJson(user, ROOT))).containsExactly("FOLDER:Docs");
    Set<String> keys = keys("cv:cache:listing:" + user.id() + ":*");
    assertThat(keys).hasSize(1);
    assertThat(ttl(keys.iterator().next())).isBetween(0L, 1L);

    Thread.sleep(1300);

    assertThat(itemLabels(getJson(user, ROOT))).containsExactly("FOLDER:Changed");
  }
}
