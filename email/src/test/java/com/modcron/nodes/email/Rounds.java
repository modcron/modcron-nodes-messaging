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
    firstLook(h);
    until(() -> place(h) != null);
    pause(300); // the look after it has begun its wait
    return h;
  }

  /**
   * Call after a start: Mail In's first look then happens however the trigger makes it. Where the
   * poll at start is a tick of the engine's schedule, it runs only when the test clock advances, on
   * the thread that advances. The look may hold an IDLE until mail comes, so the clock advances on
   * a thread of its own and the test goes on. The clock is held while a tick runs, so a test makes
   * its own later advances only where the look does not hold. Where the trigger polls by itself at
   * start, no tick is due yet and the advance does nothing.
   */
  static void firstLook(NodeHarness h) {
    Thread.ofVirtual().name("test-clock").start(() -> h.advance(Duration.ZERO));
  }

  /**
   * Call after an enable. Where the first look of a trigger enabled again is a tick one interval
   * on, this runs it, on a thread of its own for the same reason as at start. Where the trigger
   * polls by itself at once, the tick that falls due can, depending on timing, add at most one
   * extra look, which the tests do not count. The test clock is one interval further on in both
   * cases.
   */
  static void nextLook(NodeHarness h) {
    Thread.ofVirtual().name("test-clock").start(() -> h.advance(MailIn.RETRY_STEP));
  }

  /** The place saved, or null. */
  static Place place(NodeHarness h) {
    JsonNode p = h.context(Context.Level.NODE).get(PollingTrigger.PLACE_KEY);
    return Place.of(p);
  }

  /** Waits until this many Modcron messages have left output out. */
  static void out(NodeHarness h, int n) {
    try {
      until(() -> h.received("out").size() >= n);
    } catch (AssertionError e) {
      throw new AssertionError(
          e.getMessage() + "; got " + h.received("out").size() + " of " + n + "; alarms: " + h.alarmHistory()
              + "; log: " + h.log(),
          e);
    }
  }

  /**
   * Waits, in real time, until done; a bound that only says it ends. It is longer than {@link
   * Mailbox#IDLE_WINDOW}: a mail the test server does not announce is found at the next renewal.
   */
  static void until(BooleanSupplier done) {
    until(done, Duration.ofSeconds(90));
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
