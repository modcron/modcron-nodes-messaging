// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Two flows at once: two accounts read by two Mail In nodes while Send Email sends to both, in one
 * engine. Each Mail In emits exactly its own account's mail, once.
 */
class TwoFlowsTest {

  @Test
  void twoMailInNodesAndSendEmailAtOnceKeepEachAccountsMailApart() throws Exception {
    try (TestMail t = TestMail.start()) {
      boolean ok = TwoAtOnce.run(t.smtpPort, t.imapPort, 40, 200_000, 4, 0, 60, null);
      assertThat(ok).as("see the output above").isTrue();
      assertThat(t.seen(TestMail.ADA, "INBOX").values()).hasSize(22).doesNotContain(false);
      assertThat(t.seen(TestMail.BOB, "INBOX").values()).hasSize(22).doesNotContain(false);
    }
  }
}
