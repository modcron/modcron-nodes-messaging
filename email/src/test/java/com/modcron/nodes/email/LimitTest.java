// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.SmallHeap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The limit test: on the smallest server (a 128 MB heap, working memory as a server sizes it), two
 * flows at once: Send Email sending 200 small mails and two with a 6 MiB attachment to two
 * accounts, two Mail In nodes reading them (the two large ones at once need more working memory
 * than the server has: one waits, in words), and a 12 MiB mail no such server can read (its header
 * only, in words). Every mail ends in a result or a refusal in words, never an exit.
 */
class LimitTest {

  @Test
  void twoFlowsAtOnceWithLargeMailOn512Mb() throws Exception {
    try (TestMail t = TestMail.start()) {
      SmallHeap.Result r =
          Heap512.run(900,
              TwoAtOnce.class,
              String.valueOf(t.smtpPort),
              String.valueOf(t.imapPort),
              "200",
              String.valueOf(6 * 1024 * 1024),
              "2",
              "1",
              "600");
      System.out.println(r.output());
      assertThat(r.outOfMemory()).as(r.output()).isFalse();
      assertThat(r.exitCode()).as(r.output()).isZero();
    }
  }

  /** The smaller-server case: best effort. */
  @Tag("below-floor")
  @Test
  void twoFlowsAtOnceWithLargeMailOnA128MbHeap() throws Exception {
    try (TestMail t = TestMail.start()) {
      SmallHeap.Result r =
          SmallHeap.run(
              SmallHeap.HEAP,
              900,
              TwoAtOnce.class,
              String.valueOf(t.smtpPort),
              String.valueOf(t.imapPort),
              "200",
              String.valueOf(6 * 1024 * 1024),
              "2",
              "1",
              "600");
      System.out.println(r.output());
      assertThat(r.outOfMemory()).as(r.output()).isFalse();
      assertThat(r.exitCode()).as(r.output()).isZero();
    }
  }
}
