package com.cloudvault.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractRedisIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Rate limiting: per-caller fixed windows, counted atomically in Redis.
 *
 * <p>The window is an hour, not a minute: a fixed window that ends while the test is running
 * resets the counter and the expected {@code 429} becomes a {@code 200}. Rollover itself is
 * covered by {@code RateLimitWindowIT}.
 */
@TestPropertySource(properties = {
    "cloudvault.rate-limit.enabled=true",
    "cloudvault.rate-limit.api.limit=3",
    "cloudvault.rate-limit.api.window=1h",
    "cloudvault.rate-limit.auth.limit=100"
})
class RateLimitIT extends AbstractRedisIntegrationTest {

  @Test
  void limitsRequestsPerUserAndReportsWhenToRetry() throws Exception {
    TestUser user = registerAndLogin("limit@example.com");
    for (int attempt = 0; attempt < 3; attempt++) {
      mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, user.bearer()))
          .andExpect(status().isOk())
          .andExpect(header().string("X-RateLimit-Limit", "3"))
          .andExpect(header().string("X-RateLimit-Remaining", String.valueOf(2 - attempt)));
    }

    ResultActions fourth =
        mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, user.bearer()));
    // The message separates the two ways this can fail: a remaining budget of 3 means the limiter
    // was unavailable and failed open, 2 means the window rolled over.
    assertThat(fourth.andReturn().getResponse().getStatus())
        .as("remaining=%s", fourth.andReturn().getResponse().getHeader("X-RateLimit-Remaining"))
        .isEqualTo(429);
    fourth.andExpect(header().string("X-RateLimit-Remaining", "0"))
        .andExpect(header().string("Retry-After", org.hamcrest.Matchers.matchesPattern("[1-9][0-9]*")))
        .andExpect(jsonPath("$.code").value("rate_limited"));

    // Another user has their own budget.
    TestUser other = registerAndLogin("limit-other@example.com");
    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, other.bearer()))
        .andExpect(status().isOk());
  }

  @Test
  void countsConcurrentRequestsAtomically() throws Exception {
    TestUser user = registerAndLogin("burst@example.com");
    List<MockHttpServletRequestBuilder> requests = new ArrayList<>();
    for (int index = 0; index < 10; index++) {
      requests.add(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, user.bearer()));
    }

    List<Integer> statuses = sendTogether(requests);

    // Three requests fit in the window; the counter cannot be over- or under-counted by a race.
    assertThat(statuses).filteredOn(status -> status == 200).hasSize(3);
    assertThat(statuses).filteredOn(status -> status == 429).hasSize(7);
  }

  @Test
  void aRejectionIsCountedForItsScope() throws Exception {
    TestUser user = registerAndLogin("counted@example.com");
    for (int attempt = 0; attempt < 4; attempt++) {
      mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, user.bearer()));
    }

    String body = mvc.perform(get("/actuator/prometheus")
            .header(HttpHeaders.AUTHORIZATION, user.bearer()))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
    assertThat(body).containsPattern(
        "cloudvault_ratelimit_rejected_total\\{[^}]*scope=\"api\"[^}]*} [1-9][0-9.]*");
  }

  private List<Integer> sendTogether(List<MockHttpServletRequestBuilder> requests) throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(requests.size());
    CountDownLatch ready = new CountDownLatch(1);
    try {
      List<Future<Integer>> futures = new ArrayList<>();
      for (MockHttpServletRequestBuilder request : requests) {
        futures.add(pool.submit(() -> {
          ready.await();
          return mvc.perform(request).andReturn().getResponse().getStatus();
        }));
      }
      ready.countDown();
      List<Integer> statuses = new ArrayList<>();
      for (Future<Integer> future : futures) {
        statuses.add(future.get());
      }
      return statuses;
    } finally {
      pool.shutdownNow();
    }
  }
}
