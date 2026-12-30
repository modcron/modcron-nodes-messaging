// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.SmallHeap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The limit test: on the smallest server (a 128 MB heap, working memory as a server sizes it), two
 * at once, a burst of 1,000 sends by Discord and an upload at the default largest file size, end
 * in a result or a refusal in words, never an exit; and the file one MiB over is refused in words.
 */
class LimitTest {

  @Test
  void aBurstOf1000SendsAndAnUploadAtItsLimitAtOnceOn512Mb() throws Exception {
    SmallHeap.Result r = Heap512.run(900, TwoAtTheLimit.class);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }

  /** The smaller-server case: best effort. */
  @Tag("below-floor")
  @Test
  void aBurstOf1000SendsAndAnUploadAtItsLimitAtOnceOnA128MbHeap() throws Exception {
    SmallHeap.Result r = SmallHeap.run("-Xmx128m", 900, TwoAtTheLimit.class);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }

  @Test
  void aBurstOf1000SignedInteractionsAtDiscordInOn512Mb() throws Exception {
    SmallHeap.Result r = Heap512.run(900, InAtTheLimit.class);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }

  /** The smaller-server case: best effort. */
  @Tag("below-floor")
  @Test
  void aBurstOf1000SignedInteractionsAtDiscordInOnA128MbHeap() throws Exception {
    SmallHeap.Result r = SmallHeap.run(InAtTheLimit.class);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }
}
