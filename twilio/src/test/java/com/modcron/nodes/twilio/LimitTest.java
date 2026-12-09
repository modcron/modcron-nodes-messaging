// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.SmallHeap;
import org.junit.jupiter.api.Test;

/**
 * The limit test: on the smallest server (a 128 MB heap, working memory as a server sizes it), two
 * Twilio Send nodes sending the largest Twilio message, two Twilio Check Signature nodes checking
 * the largest form, and two Sends whose answer is larger than a node reads, all at once, end in a
 * result or a refusal in words, never an exit.
 */
class LimitTest {

  @Test
  void theLargestSendsAndChecksTwoAtOnceOnA128MbHeap() throws Exception {
    SmallHeap.Result r = SmallHeap.run(TwoAtTheLimit.class);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }
}
