// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.SmallHeap;
import org.junit.jupiter.api.Test;

/**
 * The limit test: on the smallest server (a 128 MB heap, working memory as a server sizes it), two
 * Push nodes at once, one pushing a 14 MiB file through ntfy and one a 4 MiB image through Pushover,
 * end in a result or a refusal in words, never an exit.
 */
class LimitTest {

  @Test
  void aBigFileThroughNtfyAndAnImageThroughPushoverAtOnceOnA128MbHeap() throws Exception {
    SmallHeap.Result r = SmallHeap.run(TwoAtTheLimit.class);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }
}
