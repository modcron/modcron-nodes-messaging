// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.node.Logger;
import com.modcron.node.NodeHost;
import com.modcron.node.ServiceHealth;
import com.modcron.nodes.email.FakeMailServer.Identity;
import com.modcron.nodes.email.FakeMailServer.Protocol;
import com.modcron.nodes.email.FakeMailServer.Security;
import jakarta.mail.Address;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.URLName;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.eclipse.angus.mail.smtp.SMTPTransport;
import org.junit.jupiter.api.Test;

/** What the account's nodes say of the service as a whole, as opposed to one mail's failure. */
class ServiceStatusTest {
  /** What a node said: {@code service, health, words}. */
  private final List<String[]> said = new CopyOnWriteArrayList<>();

  @SuppressWarnings("unchecked")
  private NodeHost<SendEmail.Config> host() {
    Logger log =
        (Logger)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {Logger.class},
                (p, m, a) -> null);
    return (NodeHost<SendEmail.Config>)
        Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] {NodeHost.class},
            (p, m, a) -> {
              switch (m.getName()) {
                case "serviceStatus" -> {
                  said.add(new String[] {(String) a[0], ((ServiceHealth) a[1]).name(), (String) a[2]});
                  return null;
                }
                case "log" -> {
                  return log;
                }
                case "sleep" -> {
                  return null;
                }
                default -> throw new UnsupportedOperationException(m.getName());
              }
            });
  }

  private void connect(int port, String user, String password) throws Exception {
    var server = new EmailAccount.Server("SMTP", "127.0.0.1", port, "none");
    try (Sockets sockets = new Sockets((javax.net.ssl.SSLSocketFactory) javax.net.ssl.SSLSocketFactory.getDefault())) {
      Session session = Sessions.smtp(server, sockets, true, !user.isEmpty());
      SMTPTransport t = new SMTPTransport(session, new URLName("smtp", "127.0.0.1", port, null, null, null));
      try {
        SendEmail.connect(host(), t, server, user, password, "The SMTP server " + server.where(), "mail");
      } finally {
        t.close();
      }
    }
  }

  private List<String> levels() {
    return said.stream().map(s -> s[1]).toList();
  }

  @Test
  void signInRefusedIsAnErrorWithWordsThenTheNextGoodConnectIsOk() throws Exception {
    Identity none = Identity.create("ip:127.0.0.1");
    try (var smtp = new FakeMailServer(Protocol.SMTP, Security.PLAIN, none)) {
      smtp.refuseSignIn = true;
      smtp.refusalEchoesPassword = true;
      assertThatThrownBy(() -> connect(smtp.port(), FakeMailServer.USER, FakeMailServer.PASSWORD))
          .hasMessageContaining("nothing was sent");
      assertThat(levels()).containsExactly("ERROR");
      assertThat(said.getFirst()[0]).isEqualTo("mail");
      assertThat(said.getFirst()[2]).contains("refused the sign-in").hasSizeLessThanOrEqualTo(300);
      assertThat(said.getFirst()[2]).doesNotContain(FakeMailServer.PASSWORD);

      smtp.refuseSignIn = false;
      try {
        connect(smtp.port(), FakeMailServer.USER, FakeMailServer.PASSWORD);
      } catch (Exception e) {
        throw new AssertionError(smtp.commands.toString().replace(FakeMailServer.PASSWORD, "pw"), e);
      }
      assertThat(levels()).containsExactly("ERROR", "OK");
      assertThat(said.get(1)[2]).isEmpty();
    }
  }

  @Test
  void aServerThatCannotBeReachedIsAnError() throws Exception {
    int port;
    try (var s = new java.net.ServerSocket(0)) {
      port = s.getLocalPort();
    }
    final int closed = port;
    assertThatThrownBy(() -> connect(closed, "anna", "pw")).isInstanceOf(Exception.class);
    assertThat(levels()).containsExactly("ERROR");
    assertThat(said.getFirst()[2]).contains("cannot be reached");
  }

  @Test
  void aRefusedRecipientIsTheMailsErrorAndSaysNothingAgainstTheService() throws Exception {
    try (var smtp = new FakeSmtp()) {
      smtp.refuse = Set.of("nobody@example.com");
      connectAndSend(smtp.port());
      // the connection was good (OK); the refusal changed nothing about the service
      assertThat(levels()).containsExactly("OK");
    }
  }

  private void connectAndSend(int port) throws Exception {
    var server = new EmailAccount.Server("SMTP", "127.0.0.1", port, "none");
    try (Sockets sockets = new Sockets((javax.net.ssl.SSLSocketFactory) javax.net.ssl.SSLSocketFactory.getDefault())) {
      Session session = Sessions.smtp(server, sockets, true, true);
      SMTPTransport t = new SMTPTransport(session, new URLName("smtp", "127.0.0.1", port, null, null, null));
      try {
        SendEmail.connect(host(), t, server, "anna", "pw", "The SMTP server", "mail");
        MimeMessage msg = new MimeMessage(session);
        msg.setFrom(new InternetAddress("anna@example.com"));
        msg.setSubject("x");
        msg.setText("x");
        Address[] to = {new InternetAddress("nobody@example.com")};
        assertThatThrownBy(() -> t.sendMessage(msg, to)).isInstanceOf(jakarta.mail.MessagingException.class);
      } finally {
        t.close();
      }
    }
  }

  @Test
  void onlyTheServicesOwnFailuresAreSaid() {
    var h = host();
    ServiceReport.connectFailed(h, "mail", new MailFailure(MailFailure.Kind.REFUSED, "no folder", null));
    assertThat(said).isEmpty();
    ServiceReport.connectFailed(h, "mail", new MailFailure(MailFailure.Kind.TLS, "certificate", null));
    ServiceReport.connectFailed(h, "mail", new MailFailure(MailFailure.Kind.SIGN_IN, "x".repeat(900), null));
    assertThat(levels()).containsExactly("ERROR", "ERROR");
    assertThat(said.get(1)[2]).hasSizeLessThanOrEqualTo(300).endsWith("…");
    ServiceReport.connected(h, "mail");
    assertThat(levels()).endsWith("OK");
  }
}
