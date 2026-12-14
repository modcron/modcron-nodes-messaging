// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.ActionAnswer;
import com.modcron.node.ControlAction;
import com.modcron.node.ServiceType;
import com.modcron.nodes.email.FakeMailServer.Behaviour;
import com.modcron.nodes.email.FakeMailServer.Identity;
import com.modcron.nodes.email.FakeMailServer.Protocol;
import com.modcron.nodes.email.FakeMailServer.Security;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The "Test" action of the email account, against stand-in mail servers on loopback. */
class EmailAccountTestActionTest {
  private static Identity identity;
  private static Identity otherName;

  private final List<FakeMailServer> servers = new ArrayList<>();

  @BeforeAll
  static void certificates() throws Exception {
    identity = Identity.create("ip:127.0.0.1,dns:localhost");
    otherName = Identity.create("dns:mail.other.example");
  }

  @AfterEach
  void stop() throws Exception {
    for (FakeMailServer s : servers) {
      s.close();
    }
  }

  private FakeMailServer smtp(Security security) throws Exception {
    return start(Protocol.SMTP, security, identity);
  }

  private FakeMailServer imap(Security security) throws Exception {
    return start(Protocol.IMAP, security, identity);
  }

  private FakeMailServer start(Protocol p, Security s, Identity id) throws Exception {
    FakeMailServer f = new FakeMailServer(p, s, id);
    servers.add(f);
    return f;
  }

  private static String name(Security s) {
    return switch (s) {
      case PLAIN -> "none";
      case IMPLICIT_TLS -> "TLS";
      case STARTTLS -> "STARTTLS";
    };
  }

  private static EmailAccount account(
      FakeMailServer smtp, FakeMailServer imap, String user, String password) {
    return account(smtp, imap, user, password, false);
  }

  private static EmailAccount account(
      FakeMailServer smtp, FakeMailServer imap, String user, String password, boolean skip) {
    return new EmailAccount(
        imap == null ? "" : "127.0.0.1",
        imap == null ? null : name(imap.security),
        imap == null ? null : imap.port(),
        smtp == null ? "" : "127.0.0.1",
        smtp == null ? null : name(smtp.security),
        smtp == null ? null : smtp.port(),
        user,
        password,
        null,
        null,
        skip);
  }

  private EmailActionHost host(EmailAccount a) {
    return new EmailActionHost(a, identity.clientTrusting());
  }

  private ActionAnswer run(EmailActionHost host) {
    return new EmailAccountActions(Duration.ofSeconds(5)).test(host);
  }

  private String say(FakeMailServer smtp, FakeMailServer imap) {
    return run(host(account(smtp, imap, FakeMailServer.USER, FakeMailServer.PASSWORD))).text();
  }

  private void assertNothingSentOrChanged(FakeMailServer... all) {
    for (FakeMailServer s : all) {
      if (s != null) {
        assertThat(s.verbs()).doesNotContainAnyElementsOf(FakeMailServer.CHANGING);
      }
    }
  }

  private void assertNoSecret(ActionAnswer a, EmailActionHost h) {
    assertThat(a.secret()).isFalse();
    assertThat(a.text()).doesNotContain(FakeMailServer.PASSWORD);
    assertThat(String.join("\n", h.logLines)).doesNotContain(FakeMailServer.PASSWORD);
  }

  @Test
  void typeDeclaresItsActions() throws Exception {
    Class<?> actions = EmailAccount.class.getAnnotation(ServiceType.class).actions();
    assertThat(actions).isEqualTo(EmailAccountActions.class);
    assertThat(actions.getDeclaredConstructor().newInstance()).isNotNull();
    var m = actions.getMethod("test", com.modcron.node.ServiceActionHost.class);
    assertThat(m.getAnnotation(ControlAction.class).value()).isEqualTo("test");
  }

  // ---------------------------------------------------------------- both sides

  @Test
  void bothSidesInOneLine() throws Exception {
    var smtp = smtp(Security.STARTTLS);
    var imap = imap(Security.IMPLICIT_TLS);
    assertThat(say(smtp, imap))
        .isEqualTo(
            "Sending: connected to fake.example, signed in as anna. Receiving: signed in as anna,"
                + " INBOX has 42 messages.");
    assertThat(smtp.verbs()).containsExactly("EHLO", "STARTTLS", "EHLO", "AUTH", "QUIT");
    assertThat(imap.verbs()).containsExactly("CAPABILITY", "LOGIN", "EXAMINE", "LOGOUT");
    assertNothingSentOrChanged(smtp, imap);
  }

  @Test
  void aFailingSideIsNamedAndTheOtherStillShows() throws Exception {
    var smtp = smtp(Security.PLAIN);
    var imap = imap(Security.PLAIN);
    imap.refuseSignIn = true;
    String said = say(smtp, imap);
    assertThat(said)
        .startsWith("Sending: connected to fake.example, signed in as anna. Receiving: ")
        .contains("the server refused the sign-in as anna");
    assertNothingSentOrChanged(smtp, imap);
  }

  @Test
  void aSendOnlyAccountSaysNothingOfReceiving() throws Exception {
    var smtp = smtp(Security.PLAIN);
    assertThat(say(smtp, null)).startsWith("Sending: ").doesNotContain("Receiving");
  }

  @Test
  void noServerAtAllIsSaid() {
    assertThat(run(host(account(null, null, "anna", "x"))).text())
        .contains("no SMTP server and no IMAP server");
  }

  @Test
  void anAccountSetNotToCheckCertificatesPassesAgainstASelfSignedServer() throws Exception {
    var smtp = smtp(Security.IMPLICIT_TLS);
    var imap = imap(Security.STARTTLS);
    var a = account(smtp, imap, FakeMailServer.USER, FakeMailServer.PASSWORD, true);
    var h = new EmailActionHost(a, null); // no trusted authority holds the stand-in's certificate
    assertThat(new EmailAccountActions().skipsTlsChecks(a)).isTrue();
    ActionAnswer answer = run(h);
    assertThat(answer.text())
        .isEqualTo(
            "Sending: connected to fake.example, signed in as anna. Receiving: signed in as anna,"
                + " INBOX has 42 messages.");
    assertNoSecret(answer, h);
    assertNothingSentOrChanged(smtp, imap);
  }

  @Test
  void aCheckingAccountStillFailsAgainstTheSameServer() throws Exception {
    var smtp = smtp(Security.IMPLICIT_TLS);
    var a = account(smtp, null, FakeMailServer.USER, FakeMailServer.PASSWORD, false);
    assertThat(new EmailAccountActions().skipsTlsChecks(a)).isFalse();
    assertThat(run(new EmailActionHost(a, null)).text())
        .contains("certificate this server does not trust");
    assertThat(smtp.commands).isEmpty();
  }

  @Test
  void bothSidesSilentAnswerInWordsWellBeforeTheActionLimit() throws Exception {
    var smtp = smtp(Security.PLAIN);
    var imap = imap(Security.PLAIN);
    smtp.behaviour = Behaviour.SILENT;
    imap.behaviour = Behaviour.SILENT;
    long t0 = System.nanoTime();
    ActionAnswer a =
        new EmailAccountActions(Duration.ofMillis(600))
            .test(host(account(smtp, imap, "anna", "pw")));
    assertThat(a.text())
        .startsWith("Sending: the server at ")
        .contains(" did not answer in time")
        .contains("Receiving: the server at ");
    assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(4));
    // the real limit for the two sides together stays under the action's 30 seconds
    assertThat(EmailAccountActions.TIMEOUT.multipliedBy(2)).isLessThan(Duration.ofSeconds(30));
  }

  // ---------------------------------------------------------------- SMTP

  @Test
  void smtpPlainWithoutSignIn() throws Exception {
    var smtp = smtp(Security.PLAIN);
    assertThat(run(host(account(smtp, null, "", ""))).text())
        .isEqualTo("Sending: connected to fake.example, no sign-in configured.");
    assertThat(smtp.verbs()).containsExactly("EHLO", "QUIT");
  }

  @Test
  void smtpImplicitTlsSignedIn() throws Exception {
    var smtp = smtp(Security.IMPLICIT_TLS);
    assertThat(say(smtp, null))
        .isEqualTo("Sending: connected to fake.example, signed in as anna.");
    assertNothingSentOrChanged(smtp);
  }

  @Test
  void smtpSignInByLoginWhenPlainIsNotOffered() throws Exception {
    var smtp = smtp(Security.PLAIN);
    smtp.smtpAuth = "LOGIN";
    assertThat(say(smtp, null)).contains("signed in as anna");
  }

  @Test
  void smtpRefusedSignInIsSaidAndTheSecretStaysOut() throws Exception {
    var smtp = smtp(Security.STARTTLS);
    smtp.refuseSignIn = true;
    smtp.refusalEchoesPassword = true;
    var h = host(account(smtp, null, FakeMailServer.USER, FakeMailServer.PASSWORD));
    ActionAnswer a = run(h);
    assertThat(a.text())
        .startsWith("Sending: connected to fake.example, but the server refused the sign-in as anna")
        .contains("535");
    assertNoSecret(a, h);
    assertNothingSentOrChanged(smtp);
  }

  @Test
  void smtpStartTlsNotOfferedIsRefusedNeverUsedPlain() throws Exception {
    var smtp = smtp(Security.STARTTLS);
    smtp.offerStartTls = false;
    String said = say(smtp, null);
    assertThat(said).contains("does not offer STARTTLS").contains("never used without encryption");
    assertThat(smtp.verbs()).doesNotContain("AUTH");
  }

  @Test
  void smtpCertificateNotTrusted() throws Exception {
    var smtp = smtp(Security.IMPLICIT_TLS);
    var h = new EmailActionHost(account(smtp, null, "anna", "pw"), null); // the JDK's authorities
    assertThat(run(h).text()).contains("certificate this server does not trust");
    assertThat(smtp.commands).isEmpty();
  }

  @Test
  void smtpCertificateForAnotherName() throws Exception {
    var smtp = start(Protocol.SMTP, Security.STARTTLS, otherName);
    var h =
        new EmailActionHost(
            account(smtp, null, "anna", "pw"), otherName.clientTrusting());
    assertThat(run(h).text()).contains("certificate").contains("127.0.0.1");
    assertThat(smtp.verbs()).doesNotContain("AUTH");
  }

  @Test
  void smtpNothingListening() throws Exception {
    // A port that is bound but not listening: a connect to it is refused every time, and
    // no other process can take it meanwhile (a freed port could be taken between close and connect).
    try (var held = new java.net.Socket()) {
      held.bind(new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0));
      var a =
          new EmailAccount(
              "", null, null, "127.0.0.1", "none", held.getLocalPort(), "anna", "pw", null, null, false);
      assertThat(run(host(a)).text()).startsWith("Sending: could not reach 127.0.0.1:");
    }
  }

  @Test
  void smtpSilentServerIsGivenUpOnInTime() throws Exception {
    var smtp = smtp(Security.PLAIN);
    smtp.behaviour = Behaviour.SILENT;
    long t0 = System.nanoTime();
    ActionAnswer a =
        new EmailAccountActions(Duration.ofMillis(500))
            .test(host(account(smtp, null, "anna", "pw")));
    assertThat(a.text()).contains("did not answer in time");
    assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(3));
  }

  @Test
  void smtpServerThatClosesMidAnswer() throws Exception {
    var smtp = smtp(Security.PLAIN);
    smtp.behaviour = Behaviour.DROPS_MID_ANSWER;
    assertThat(say(smtp, null)).contains("closed the connection while it was answering");
  }

  @Test
  void smtpPortOfAnotherKindOfServer() throws Exception {
    var imap = imap(Security.PLAIN); // an IMAP server where SMTP was expected
    var a = account(null, imap, "", "");
    var wrong =
        new EmailAccount("", null, null, "127.0.0.1", "none", imap.port(), "anna", "pw", null, null, false);
    assertThat(run(host(wrong)).text()).contains("is not SMTP");
    assertThat(a).isNotNull();
  }

  // ---------------------------------------------------------------- IMAP

  @Test
  void imapPlainSignedInWithOneMessage() throws Exception {
    var imap = imap(Security.PLAIN);
    imap.messages = 1;
    assertThat(say(null, imap))
        .isEqualTo("Receiving: signed in as anna, INBOX has 1 message.");
    assertNothingSentOrChanged(imap);
  }

  @Test
  void imapStartTlsThenSignIn() throws Exception {
    var imap = imap(Security.STARTTLS);
    assertThat(say(null, imap)).isEqualTo("Receiving: signed in as anna, INBOX has 42 messages.");
    assertThat(imap.verbs())
        .containsExactly("CAPABILITY", "STARTTLS", "CAPABILITY", "LOGIN", "EXAMINE", "LOGOUT");
  }

  @Test
  void imapStartTlsNotOffered() throws Exception {
    var imap = imap(Security.STARTTLS);
    imap.offerStartTls = false;
    assertThat(say(null, imap)).contains("does not offer STARTTLS");
    assertThat(imap.verbs()).doesNotContain("LOGIN");
  }

  @Test
  void imapRefusedSignInKeepsTheSecretOut() throws Exception {
    var imap = imap(Security.IMPLICIT_TLS);
    imap.refuseSignIn = true;
    imap.refusalEchoesPassword = true;
    var h = host(account(null, imap, FakeMailServer.USER, FakeMailServer.PASSWORD));
    ActionAnswer a = run(h);
    assertThat(a.text()).contains("the server refused the sign-in as anna");
    assertNoSecret(a, h);
    assertThat(imap.verbs()).doesNotContain("EXAMINE");
  }

  @Test
  void imapWithoutSignInSaysSoAndDoesNotLookAtTheInbox() throws Exception {
    var imap = imap(Security.PLAIN);
    assertThat(run(host(account(null, imap, "", ""))).text())
        .contains("no sign-in configured");
    assertThat(imap.verbs()).doesNotContain("EXAMINE", "LOGIN");
  }

  @Test
  void imapSilentServer() throws Exception {
    var imap = imap(Security.PLAIN);
    imap.behaviour = Behaviour.SILENT;
    ActionAnswer a =
        new EmailAccountActions(Duration.ofMillis(500))
            .test(host(account(null, imap, "anna", "pw")));
    assertThat(a.text()).contains("did not answer in time");
  }

  @Test
  void imapServerThatClosesMidAnswer() throws Exception {
    var imap = imap(Security.PLAIN);
    imap.behaviour = Behaviour.DROPS_MID_ANSWER;
    assertThat(say(null, imap)).contains("closed the connection while it was answering");
  }

  @Test
  void imapCertificateNotTrusted() throws Exception {
    var imap = imap(Security.IMPLICIT_TLS);
    var h = new EmailActionHost(account(null, imap, "anna", "pw"), null);
    assertThat(run(h).text()).contains("certificate this server does not trust");
    assertThat(imap.commands).isEmpty();
  }
}
