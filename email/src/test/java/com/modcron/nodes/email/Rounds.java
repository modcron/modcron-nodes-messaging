// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.kit.PollingTrigger;
import com.modcron.node.Context;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import tools.jackson.databind.JsonNode;

/**
 * Waiting, in real time, for what Mail In does. Its looks hold an IDLE open for minutes, so a test
 * waits for what it expects (a place saved, a Modcron message out) rather than for looks to end.
 */
final class Rounds {
  private Rounds() {}

  /** Starts the harness and waits until Mail In has saved its first place. */
  static NodeHarness started(NodeHarness.Builder b) {
    NodeHarness h = b.start();
    until(() -> place(h) != null);
    pause(300); // the look after it has begun its wait
    return h;
  }

  /** The place saved, or null. */
  static Place place(NodeHarness h) {
    JsonNode p = h.context(Context.Level.NODE).get(PollingTrigger.PLACE_KEY);
    return Place.of(p);
  }

  /** Waits until this many Modcron messages have left output out. */
  static void out(NodeHarness h, int n) {
    until(() -> h.received("out").size() >= n);
  }

  /** Waits, in real time, until done; at most 20 s. */
  static void until(BooleanSupplier done) {
    until(done, Duration.ofSeconds(20));
  }

  static void until(BooleanSupplier done, Duration limit) {
    long end = System.nanoTime() + limit.toNanos();
    while (!done.getAsBoolean()) {
      if (System.nanoTime() > end) {
        throw new AssertionError("Not done within " + limit.toSeconds() + " s");
      }
      pause(10);
    }
  }

  static void pause(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }
}
