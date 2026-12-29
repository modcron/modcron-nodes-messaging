// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import com.modcron.testing.NodeHarness;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * TLS against the test mail server's own self-signed certificate: refused in words while the
 * certificate is checked, used when the account says not to check it (and the node says so). IMAP
 * over TLS from the start, SMTP with STARTTLS.
 */
class TlsTest {
  GreenMail gm;
  int imaps;
  int smtp;

  @BeforeEach
  void server() {
    gm =
        new GreenMail(
            new ServerSetup[] {
              new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_IMAPS),
              new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP).setStartTlsEnabled(true)
            });
    gm.start(); // on ports it finds itself: one looked up before can be taken by then
    imaps = gm.getImaps().getPort();
    smtp = gm.getSmtp().getPort();
    gm.setUser(TestMail.ADA, TestMail.ADA, TestMail.PASSWORD);
  }

  @AfterEach
  void close() {
    gm.stop();
  }

  EmailAccount account(boolean skip) {
    return new EmailAccount(
        "127.0.0.1", "TLS", imaps, "127.0.0.1", "STARTTLS", smtp, TestMail.ADA, TestMail.PASSWORD, null, null, skip);
  }

  @Test
  void aCertificateNoAuthoritySignedIsRefusedInWordsByMailIn() {
    try (NodeHarness h = NodeHarness.of(MailIn.class).config(TestMail.in()).service("mail", account(false)).start()) {
      Rounds.firstLook(h);
      Rounds.until(() -> !h.alarmHistory().isEmpty());
      Rounds.until(() -> h.log().stream().anyMatch(l -> l.contains("certificate is not from an authority this server trusts")));
      assertThat(h.received("out")).isEmpty();
    }
  }

  @Test
  void notCheckingTheCertificateReadsMailOverTls() throws Exception {
    try (NodeHarness h = Rounds.started(NodeHarness.of(MailIn.class).config(TestMail.in()).service("mail", account(true)))) {
      gm.getUserManager().getUser(TestMail.ADA).deliver(TestMail.mail("x@example.org", TestMail.ADA, "over TLS", "hi"));
      Rounds.out(h, 1);
      assertThat(h.received("out").getFirst().payload().path("subject").asString()).isEqualTo("over TLS");
      MailIn.Config c = new MailIn.Config("mail", "INBOX", null, null, null, null, null, null, null);
      assertThat(new MailIn().skipsTlsChecks(c, new Views(account(true)))).isTrue();
      assertThat(new MailIn().skipsTlsChecks(c, new Views(account(false)))).isFalse();
    }
  }

  @Test
  void startTlsWithACertificateNoAuthoritySignedIsRefusedInWordsAndNothingIsSent() {
    try (NodeHarness h = NodeHarness.of(SendEmail.class).config(SendEmailTest.send()).service("mail", account(false)).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what())
          .contains("certificate is not from an authority this server trusts")
          .endsWith("nothing was sent");
      assertThat(gm.getReceivedMessages()).isEmpty();
    }
  }

  @Test
  void notCheckingTheCertificateSendsWithStartTls() throws Exception {
    try (NodeHarness h = NodeHarness.of(SendEmail.class).config(SendEmailTest.send()).service("mail", account(true)).start()) {
      h.send("{}");
      h.next("out");
      assertThat(gm.waitForIncomingEmail(5000, 1)).isTrue();
      SendEmail.Config c = new SendEmail.Config("mail", "b@example.com", null, null, null, "t", null, null, null, null, null, null, null, null);
      assertThat(new SendEmail().skipsTlsChecks(c, new Views(account(true)))).isTrue();
      assertThat(new SendEmail().skipsTlsChecks(c, new Views(account(false)))).isFalse();
    }
  }

  /** The services a deploy sees: this account under any name. */
  record Views(EmailAccount a) implements com.modcron.node.ServiceView {
    @Override
    public <S extends Record> S service(String name, Class<S> type) {
      return type.cast(a);
    }
  }
}
