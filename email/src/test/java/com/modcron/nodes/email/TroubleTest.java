// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.modcron.kit.PollingTrigger;
import com.modcron.kit.PollingTrigger.Trouble;
import com.modcron.node.NodeError;
import com.modcron.node.NodeStatus;
import com.modcron.nodes.email.FakeMailServer.Protocol;
import com.modcron.nodes.email.FakeMailServer.Security;
import com.modcron.testing.NodeHarness;
import jakarta.mail.MessagingException;
import java.time.Duration;
import java.util.Map;
import javax.net.ssl.SSLSocketFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What Mail In takes an IMAP server's refusals for: only a refused sign-in makes it give up. */
class TroubleTest {
  private static EmailAccount account(FakeMailServer s) {
    return new EmailAccount(
        "127.0.0.1", "none", s.port(), "127.0.0.1", "none", 1, FakeMailServer.USER, FakeMailServer.PASSWORD, null, null, false);
  }

  private static Trouble troubleOf(FakeMailServer s) {
    MailFailure f =
        catchThrowableOfType(
            MailFailure.class,
            () -> Mailbox.open(account(s), "INBOX", true, null, (SSLSocketFactory) SSLSocketFactory.getDefault()));
    return new MailIn().trouble(f);
  }

  @ParameterizedTest(name = "a sign-in answered {0} is {1}")
  @CsvSource({
    "NO [UNAVAILABLE] try later, OUTAGE",
    "NO [INUSE] mailbox in use, OUTAGE",
    "NO [LIMIT] too many connections, OUTAGE",
    "NO [SERVERBUG] internal error, OUTAGE",
    "NO [PRIVACYREQUIRED] use TLS, OPERATOR_MUST_CHANGE",
    "NO [CONTACTADMIN] call us, OPERATOR_MUST_CHANGE",
    "NO [AUTHENTICATIONFAILED] wrong, SIGN_IN",
    "NO [AUTHORIZATIONFAILED] not as this user, SIGN_IN",
    "NO [EXPIRED] password too old, SIGN_IN",
    "NO [SOMETHINGNEW] no, SIGN_IN",
    "NO wrong user or password, SIGN_IN",
  })
  void aRefusedSignInIsToldFromAServerThatCannotTakeOneNow(String answer, Trouble expected) throws Exception {
    try (FakeMailServer s = new FakeMailServer(Protocol.IMAP, Security.PLAIN, null)) {
      s.loginAnswer = answer;
      assertThat(troubleOf(s)).isEqualTo(expected);
    }
  }

  @ParameterizedTest(name = "a folder answered {0} is {1}")
  @CsvSource({
    "NO [UNAVAILABLE] try later, OUTAGE",
    "NO something odd, OUTAGE",
    "NO [NOPERM] not yours, OPERATOR_MUST_CHANGE",
    "NO [NONEXISTENT] gone, OPERATOR_MUST_CHANGE",
    "NO [CANNOT] not a mailbox name, OPERATOR_MUST_CHANGE",
    "NO [noperm] not yours, OPERATOR_MUST_CHANGE",
    "NO [AUTHORIZATIONFAILED] not as this user, SIGN_IN",
    "NO [EXPIRED] password too old, SIGN_IN",
    "NO see [NOPERM] in the manual, OUTAGE",
  })
  void aFolderThatCannotBeOpenedIsSortedByItsCode(String answer, Trouble expected) throws Exception {
    try (FakeMailServer s = new FakeMailServer(Protocol.IMAP, Security.PLAIN, null)) {
      s.loginAnswer = "OK signed in";
      s.selectAnswer = answer;
      assertThat(troubleOf(s)).isEqualTo(expected);
    }
  }

  /** A server that cannot check a sign-in just now says nothing against the password. */
  @ParameterizedTest(name = "an SMTP sign-in answered {0}")
  @CsvSource({
    "454 4.7.0 Temporary authentication failure, could not check the sign-in for now, check the account",
    "535 5.7.8 sign-in refused, refused the sign-in, for now",
  })
  void anSmtpSignInThatFailsForNowIsNotWordedAsARefusedOne(String answer, String said, String unsaid)
      throws Exception {
    try (FakeMailServer s = new FakeMailServer(Protocol.SMTP, Security.PLAIN, null)) {
      s.authAnswer = answer;
      EmailAccount a =
          new EmailAccount(
              "127.0.0.1", "none", 1, "127.0.0.1", "none", s.port(), FakeMailServer.USER, FakeMailServer.PASSWORD, "anna@example.org", null, false);
      try (NodeHarness h = NodeHarness.of(SendEmail.class).config(SendEmailTest.send()).service("mail", a).start()) {
        h.send("{}");
        assertThat(h.nextError().error().what())
            .contains(said, answer.substring(0, 3))
            .doesNotContain(unsaid)
            .endsWith("nothing was sent");
        assertThat(s.verbs()).doesNotContain("MAIL");
      }
    }
  }

  @Test
  void aMissingFolderAndSettingsThatCannotBeUsedAreForAnOperatorAndABadCertificateIsAnOutage() throws Exception {
    try (FakeMailServer s = new FakeMailServer(Protocol.IMAP, Security.PLAIN, null)) {
      s.loginAnswer = "OK signed in";
      s.folderIsThere = false;
      assertThat(troubleOf(s)).isEqualTo(Trouble.OPERATOR_MUST_CHANGE);
    }
    MailIn in = new MailIn();
    assertThat(in.trouble(new NodeError("no such account"))).isEqualTo(Trouble.OPERATOR_MUST_CHANGE);
    assertThat(in.trouble(new MailFailure(MailFailure.Kind.TLS, "certificate", null))).isEqualTo(Trouble.UNREACHABLE);
    assertThat(in.trouble(new MailFailure(MailFailure.Kind.OUTAGE, "lost", null))).isEqualTo(Trouble.UNREACHABLE);
  }

  @Test
  void anAccountWhoseServerAnswersNotNowIsSaidToFail() throws Exception {
    try (FakeMailServer s = new FakeMailServer(Protocol.IMAP, Security.PLAIN, null);
        NodeHarness h = in(s)) {
      s.loginAnswer = "NO [UNAVAILABLE] try later";
      Rounds.firstLook(h);
      MailInTest.tickUntil(h, () -> h.serviceStatus("mail").filter(x -> x.text().contains("try later")).isPresent());
    }
  }

  /** The mail library's tags grow from A1 to AA1 and on with each connection it makes. */
  @ParameterizedTest
  @ValueSource(strings = {"A4", "AB12", "XFD1048"})
  void aRefusalsCodeIsReadBehindATagOfAnyLength(String tag) {
    MailFailure f = MailFailure.of(new MessagingException(tag + " NO [NOPERM] not yours"), "The IMAP server", "");
    assertThat(f.kind()).isEqualTo(MailFailure.Kind.REFUSED);
  }

  /** Signing in for ever with a wrong password can lock the account. */
  @Test
  void afterFiveRefusedSignInsTheServerSeesNoMore() throws Exception {
    try (FakeMailServer s = new FakeMailServer(Protocol.IMAP, Security.PLAIN, null);
        NodeHarness h = in(s)) {
      s.refuseSignIn = true;
      Rounds.firstLook(h);
      MailInTest.tickUntil(h, () -> h.alarm() != null && h.alarm().text().startsWith("Polling has stopped"));
      ticks(h, Duration.ofMinutes(30));
      assertThat(logins(s)).isEqualTo(PollingTrigger.GIVE_UP_AFTER);
      assertThat(h.alarm().text()).startsWith("Polling has stopped").contains("then reset the node.");
      assertThat(h.report().status()).isEqualTo(NodeStatus.ENABLED);
      assertThat(h.report().crashes()).isZero();
    }
  }

  @Test
  void aServerThatCannotTakeASignInNowIsAskedForEver() throws Exception {
    try (FakeMailServer s = new FakeMailServer(Protocol.IMAP, Security.PLAIN, null);
        NodeHarness h = in(s)) {
      s.loginAnswer = "NO [UNAVAILABLE] try later";
      Rounds.firstLook(h);
      MailInTest.tickUntil(h, () -> logins(s) >= 7);
      assertThat(h.alarm().text()).startsWith("No usable answer from").contains("try later");
      assertThat(h.report().crashes()).isZero();
    }
  }

  private static NodeHarness in(FakeMailServer s) {
    return NodeHarness.of(MailIn.class).config(Map.copyOf(TestMail.in())).service("mail", account(s)).start();
  }

  private static void ticks(NodeHarness h, Duration time) {
    for (long i = time.dividedBy(MailIn.RETRY_STEP); i > 0; i--) {
      h.advance(MailIn.RETRY_STEP);
    }
    Rounds.until(PollingTrigger::noRoundUnderWay);
  }

  private static long logins(FakeMailServer s) {
    return s.verbs().stream().filter("LOGIN"::equals).count();
  }
}
