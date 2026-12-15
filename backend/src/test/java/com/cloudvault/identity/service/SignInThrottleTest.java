package com.cloudvault.identity.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudvault.config.CloudVaultProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** The in-memory sign-in throttle: window, per-caller counting, reset and its size bound. */
class SignInThrottleTest {

  private static final String EMAIL = "ada@example.com";
  private static final String IP = "203.0.113.7";

  private final MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
  private final SignInThrottle throttle =
      new SignInThrottle(config(true, 3, Duration.ofMinutes(10), 100), clock);

  @Test
  void refusesOnceTheLimitIsReachedAndOpensAgainWhenTheWindowEnds() {
    for (int attempt = 0; attempt < 3; attempt++) {
      assertThat(throttle.retryAfterSeconds(EMAIL, IP)).isZero();
      throttle.recordFailure(EMAIL, IP);
    }
    assertThat(throttle.retryAfterSeconds(EMAIL, IP)).isEqualTo(600);

    // A further failure while locked out does not push the end of the window away.
    throttle.recordFailure(EMAIL, IP);
    clock.advance(Duration.ofMinutes(9));
    assertThat(throttle.retryAfterSeconds(EMAIL, IP)).isEqualTo(60);

    clock.advance(Duration.ofSeconds(60));
    assertThat(throttle.retryAfterSeconds(EMAIL, IP)).isZero();
  }

  @Test
  void countsEveryAddressAndEveryEmailOnItsOwn() {
    for (int attempt = 0; attempt < 3; attempt++) {
      throttle.recordFailure(EMAIL, IP);
    }
    assertThat(throttle.retryAfterSeconds(EMAIL, IP)).isPositive();
    assertThat(throttle.retryAfterSeconds(EMAIL, "198.51.100.4")).isZero();
    assertThat(throttle.retryAfterSeconds("bob@example.com", IP)).isZero();
  }

  @Test
  void aSuccessfulSignInForgetsEarlierFailures() {
    throttle.recordFailure(EMAIL, IP);
    throttle.recordFailure(EMAIL, IP);
    throttle.recordSuccess(EMAIL, IP);

    for (int attempt = 0; attempt < 3; attempt++) {
      assertThat(throttle.retryAfterSeconds(EMAIL, IP)).isZero();
      throttle.recordFailure(EMAIL, IP);
    }
    assertThat(throttle.retryAfterSeconds(EMAIL, IP)).isPositive();
  }

  @Test
  void aDisabledThrottleNeverRefusesAndKeepsNothing() {
    SignInThrottle disabled =
        new SignInThrottle(config(false, 1, Duration.ofMinutes(10), 100), clock);
    for (int attempt = 0; attempt < 5; attempt++) {
      disabled.recordFailure(EMAIL, IP);
    }
    assertThat(disabled.retryAfterSeconds(EMAIL, IP)).isZero();
    assertThat(disabled.tracked()).isZero();
  }

  @Test
  void neverTracksMoreCallersThanConfigured() {
    SignInThrottle small = new SignInThrottle(config(true, 3, Duration.ofMinutes(10), 2), clock);
    small.recordFailure("a@example.com", IP);
    small.recordFailure("b@example.com", IP);
    // The table is full of live entries, so a caller that is new is let through untracked.
    small.recordFailure("c@example.com", IP);
    assertThat(small.tracked()).isEqualTo(2);
    assertThat(small.retryAfterSeconds("c@example.com", IP)).isZero();

    // Once the entries have expired they make room again.
    clock.advance(Duration.ofMinutes(11));
    small.recordFailure("c@example.com", IP);
    assertThat(small.tracked()).isEqualTo(1);
  }

  private static CloudVaultProperties.SignInThrottle config(
      boolean enabled, int maxFailures, Duration window, int maxEntries) {
    return new CloudVaultProperties.SignInThrottle(enabled, maxFailures, window, maxEntries);
  }

  private static final class MutableClock extends Clock {

    private Instant now;

    private MutableClock(Instant now) {
      this.now = now;
    }

    private void advance(Duration amount) {
      now = now.plus(amount);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
