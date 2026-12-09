// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What Discord has said of its rate limits, kept by a node so that its calls wait their turn
 * before Discord has to refuse them. Discord groups routes into buckets and tells which bucket a
 * route is in ({@code X-RateLimit-Bucket}), how many calls are left in it ({@code
 * X-RateLimit-Remaining}) and when it refills ({@code X-RateLimit-Reset-After}, seconds). A bucket
 * is kept for each webhook, channel or application separately (its major parameter). A 429 tells
 * how long to wait ({@code Retry-After}), and the client waits that out (and tries again);
 * what it said is also kept here, so calls that follow do not run into it again. Both maps are
 * bounded: the oldest entries go first.
 */
final class Limits {
  /** The most routes and buckets kept; Discord's own list is long but one node uses a few. */
  static final int KEPT = 512;

  /** The longest wait before a call that this node takes on itself (the kit's own is 60 s). */
  static final Duration LONGEST = Duration.ofSeconds(60);

  private final Map<String, String> bucketOf = bounded();
  private final Map<String, Instant> openAt = bounded();

  private static <V> Map<String, V> bounded() {
    return new LinkedHashMap<>(16, 0.75f, true) {
      @Override
      protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
        return size() > KEPT;
      }
    };
  }

  private String key(String route, String major) {
    String bucket = bucketOf.get(route);
    return (bucket != null ? bucket : route) + "|" + major;
  }

  /** How long a call on this route must wait for its bucket to refill; zero if it need not. */
  synchronized Duration waitFor(String route, String major, Instant now) {
    String k = key(route, major);
    Instant at = openAt.get(k);
    if (at == null) {
      return Duration.ZERO;
    }
    Duration left = Duration.between(now, at);
    if (left.isNegative() || left.isZero()) {
      openAt.remove(k);
      return Duration.ZERO;
    }
    return left;
  }

  /** Learns from an answer's headers (names in lower case). */
  synchronized void saw(String route, String major, Map<String, String> headers, Instant now) {
    String bucket = headers.get("x-ratelimit-bucket");
    if (bucket != null && !bucket.isBlank()) {
      bucketOf.put(route, bucket.strip());
    }
    String remaining = headers.get("x-ratelimit-remaining");
    Duration reset = seconds(headers.get("x-ratelimit-reset-after"));
    String k = key(route, major);
    if (remaining != null && reset != null && remaining.strip().matches("-?\\d{1,9}")) {
      if (Long.parseLong(remaining.strip()) <= 0) {
        openAt.put(k, now.plus(reset));
      } else {
        openAt.remove(k);
      }
    }
  }

  /** Learns from a 429 that gave up waiting: nothing for this long. */
  synchronized void refused(String route, String major, Duration wait, Instant now) {
    openAt.put(key(route, major), now.plus(wait));
  }

  /** How many buckets are kept (for tests). */
  synchronized int kept() {
    return openAt.size() + bucketOf.size();
  }

  /** Seconds as Discord writes them (a decimal), or null. */
  static Duration seconds(String value) {
    if (value == null) {
      return null;
    }
    try {
      double s = Double.parseDouble(value.strip());
      if (Double.isNaN(s) || Double.isInfinite(s) || s < 0 || s > 86_400) {
        return null;
      }
      return Duration.ofMillis((long) Math.ceil(s * 1000));
    } catch (NumberFormatException e) {
      return null;
    }
  }
}
