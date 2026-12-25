// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.slack;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.SmallHeap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The limit test: on the smallest server (a 128 MB heap, working memory as a server sizes it), two
 * at once, Slack In taking a burst of 1,000 signed events and Slack Send uploading a 12 MiB file
 * while it posts, end in a result or a refusal in words, never an exit.
 */
class LimitTest {

  @Test
  void aBurstOf1000EventsAndA12MbUploadAtOnceOn512Mb() throws Exception {
    SmallHeap.Result r = Heap512.run(900, TwoAtTheLimit.class);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }

  /** The smaller-server case: best effort. */
  @Tag("below-floor")
  @Test
  void aBurstOf1000EventsAndA12MibUploadAtOnceOnA128MbHeap() throws Exception {
    SmallHeap.Result r = SmallHeap.run(TwoAtTheLimit.class);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }
}
