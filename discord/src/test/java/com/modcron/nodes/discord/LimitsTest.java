// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LimitsTest {
  static final Instant T0 = Instant.parse("2026-12-09T10:00:00Z");

  @Test
  void aBucketWithCallsLeftIsNotWaitedFor() {
    Limits l = new Limits();
    l.saw("POST create", "webhook:1", Map.of("x-ratelimit-bucket", "b", "x-ratelimit-remaining", "3", "x-ratelimit-reset-after", "2.5"), T0);
    assertThat(l.waitFor("POST create", "webhook:1", T0)).isZero();
  }

  @Test
  void aBucketUsedUpIsWaitedForUntilItRefillsAndThenForgotten() {
    Limits l = new Limits();
    l.saw("POST create", "webhook:1", Map.of("x-ratelimit-bucket", "b", "x-ratelimit-remaining", "0", "x-ratelimit-reset-after", "2.5"), T0);
    assertThat(l.waitFor("POST create", "webhook:1", T0)).isEqualTo(Duration.ofMillis(2500));
    assertThat(l.waitFor("POST create", "webhook:1", T0.plusSeconds(1))).isEqualTo(Duration.ofMillis(1500));
    assertThat(l.waitFor("POST create", "webhook:1", T0.plusSeconds(3))).isZero();
    assertThat(l.waitFor("POST create", "webhook:1", T0)).isZero(); // forgotten once over
  }

  @Test
  void eachWebhookOrChannelHasItsOwnBucketAndRoutesInOneBucketShareIt() {
    Limits l = new Limits();
    var used = Map.of("x-ratelimit-bucket", "shared", "x-ratelimit-remaining", "0", "x-ratelimit-reset-after", "5");
    l.saw("POST create", "webhook:1", used, T0);
    assertThat(l.waitFor("POST create", "webhook:2", T0)).isZero();
    assertThat(l.waitFor("PATCH edit", "webhook:1", T0)).isZero(); // not known to be in the bucket yet
    l.saw("PATCH edit", "webhook:1", Map.of("x-ratelimit-bucket", "shared", "x-ratelimit-remaining", "0", "x-ratelimit-reset-after", "5"), T0);
    // the edit was told it is in the bucket "shared": now it and the create wait on the one bucket
    assertThat(l.waitFor("PATCH edit", "webhook:1", T0)).isEqualTo(Duration.ofSeconds(5));
    assertThat(l.waitFor("POST create", "webhook:1", T0)).isEqualTo(Duration.ofSeconds(5));
    assertThat(l.waitFor("POST create", "webhook:2", T0)).isZero();
  }

  @Test
  void aCallThatLeavesCallsLeftOpensTheBucketAgain() {
    Limits l = new Limits();
    l.refused("POST create", "webhook:1", Duration.ofSeconds(10), T0);
    assertThat(l.waitFor("POST create", "webhook:1", T0)).isEqualTo(Duration.ofSeconds(10));
    l.saw("POST create", "webhook:1", Map.of("x-ratelimit-remaining", "2", "x-ratelimit-reset-after", "1"), T0);
    assertThat(l.waitFor("POST create", "webhook:1", T0)).isZero();
  }

  @Test
  void headersThatAreMissingOrNotNumbersChangeNothing() {
    Limits l = new Limits();
    l.saw("POST create", "w", Map.of(), T0);
    l.saw("POST create", "w", Map.of("x-ratelimit-remaining", "lots", "x-ratelimit-reset-after", "soon"), T0);
    l.saw("POST create", "w", Map.of("x-ratelimit-remaining", "0", "x-ratelimit-reset-after", "-4"), T0);
    l.saw("POST create", "w", Map.of("x-ratelimit-remaining", "0", "x-ratelimit-reset-after", "999999999"), T0);
    assertThat(l.waitFor("POST create", "w", T0)).isZero();
  }

  @Test
  void whatIsKeptIsBounded() {
    Limits l = new Limits();
    for (int i = 0; i < 5000; i++) {
      l.saw("POST create", "channel:" + i, Map.of("x-ratelimit-bucket", "b" + i, "x-ratelimit-remaining", "0", "x-ratelimit-reset-after", "60"), T0);
    }
    assertThat(l.kept()).isLessThanOrEqualTo(2 * Limits.KEPT);
  }

  @Test
  void aDiscordWaitIsReadInSecondsWithFractions() {
    assertThat(Limits.seconds("0.25")).isEqualTo(Duration.ofMillis(250));
    assertThat(Limits.seconds("1")).isEqualTo(Duration.ofSeconds(1));
    assertThat(Api.retryAfter("{\"message\":\"You are being rate limited.\",\"retry_after\":1.5,\"global\":false}"))
        .contains(Duration.ofMillis(1500));
    assertThat(Api.retryAfter("<html>")).isEmpty();
    assertThat(Api.retryAfter("{\"retry_after\":\"soon\"}")).isEmpty();
  }
}
