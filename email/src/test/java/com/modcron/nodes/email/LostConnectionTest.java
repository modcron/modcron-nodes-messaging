// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.modcron.nodes.email.FakeMailServer.Behaviour;
import com.modcron.nodes.email.FakeMailServer.Protocol;
import com.modcron.nodes.email.FakeMailServer.Security;
import com.modcron.testing.NodeHarness;
import jakarta.mail.MessagingException;
import java.io.IOException;
import java.util.List;
import javax.net.ssl.SSLSocketFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * An IMAP server that takes the connection and then goes away, with or without a word, is an
 * outage: Mail In raises its alarm and keeps trying, and never gives up.
 */
class LostConnectionTest {
  @ParameterizedTest
  @EnumSource(
      value = Behaviour.class,
      names = {"CLOSES_AT_ONCE", "DROPS_MID_GREETING", "GREETS_WITH_BYE", "ANSWERS_WITH_BYE", "DROPS_MID_ANSWER"})
  void aServerThatGoesAwayIsAnOutage(Behaviour how) throws Exception {
    try (FakeMailServer s = new FakeMailServer(Protocol.IMAP, Security.PLAIN, null)) {
      s.behaviour = how;
      EmailAccount a =
          new EmailAccount(
              "127.0.0.1", "none", s.port(), "127.0.0.1", "none", 1, FakeMailServer.USER, FakeMailServer.PASSWORD, null, null, false);
      MailFailure f =
          catchThrowableOfType(
              MailFailure.class,
              () -> Mailbox.open(a, "INBOX", true, null, (SSLSocketFactory) SSLSocketFactory.getDefault()));
      assertThat(f.kind()).isEqualTo(MailFailure.Kind.OUTAGE);
      assertThat(f.getMessage()).contains("127.0.0.1:" + s.port()).contains("the connection was lost (");
    }
  }

  @Test
  void anotherInputOrOutputFailureIsNotTakenForALostConnection() {
    for (IOException e : List.of(new IOException("something else"), new IOException())) {
      MailFailure f = MailFailure.of(new MessagingException(e.getMessage(), e), "The IMAP server", "");
      assertThat(f.kind()).as("%s", e).isEqualTo(MailFailure.Kind.NOT_NOW);
      assertThat(f.getMessage()).doesNotContain("the connection was lost");
    }
  }

  @Test
  void aServerThatClosesEveryNewConnectionKeepsTheAlarmAndItsMailIsReadOnceItIsBack() throws Exception {
    TestMail t = TestMail.start();
    try (Cutter cut = new Cutter(t.imapPort);
        NodeHarness h =
            Rounds.started(NodeHarness.of(MailIn.class).config(TestMail.in()).service("mail", t.account(TestMail.ADA, cut.port())))) {
      cut.refusing(true);
      cut.drop();
      Rounds.until(() -> h.alarm() != null);
      t.deliver(TestMail.ADA, 1, "meanwhile");
      // more tries than a trigger that is stuck gets before it fails
      MailInTest.tickUntil(h, () -> h.log().stream().filter(l -> l.contains("Could not reach")).count() >= 8);
      assertThat(h.log()).noneMatch(l -> l.contains("in a row"));
      assertThat(h.alarm()).isNotNull();
      cut.refusing(false);
      MailInTest.tickUntil(h, () -> h.received("out").size() == 1);
      assertThat(MailInTest.subjects(h)).containsExactly("meanwhile 0");
      Rounds.until(() -> h.alarm() == null);
    } finally {
      t.close();
    }
  }
}
