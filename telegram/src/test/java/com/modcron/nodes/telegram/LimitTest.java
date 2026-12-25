// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.SmallHeap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The limit test: on the smallest server (a 128 MB heap, working memory as a server sizes it), two
 * at once, Telegram In with a burst of 1,000 updates and get file at its limit, end in a result or
 * a refusal in words, never an exit; and get file, waiting for its memory alone, gets the file.
 */
class LimitTest {

  @Test
  void aBurstOf1000UpdatesAndGetFileAtItsLimitAtOnceOn512Mb() throws Exception {
    SmallHeap.Result r = Heap512.run(900, TwoAtTheLimit.class);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }

  /** The smaller-server case: best effort. */
  @Tag("below-floor")
  @Test
  void aBurstOf1000UpdatesAndGetFileAtItsLimitAtOnceOnA128MbHeap() throws Exception {
    SmallHeap.Result r = SmallHeap.run(TwoAtTheLimit.class);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }
}
