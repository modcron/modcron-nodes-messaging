// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.node.ActionAnswer;
import com.modcron.node.ControlAction;
import com.modcron.node.NodeError;
import com.modcron.node.ServiceActionHost;
import com.modcron.node.ServiceTlsChecks;
import com.modcron.node.TlsTrust;
import java.time.Duration;
import javax.net.ssl.SSLSocketFactory;

/**
 * The actions of the {@code email-account} service type. "Test" checks each side the account has:
 * the SMTP server (connect, EHLO, STARTTLS and sign-in as set, QUIT) and the IMAP server (connect,
 * STARTTLS, sign-in, EXAMINE INBOX, LOGOUT). It sends nothing and changes nothing, on either side;
 * a failing side is said in words and the other side's result still shows. The password is never
 * put in an answer or a log line.
 */
public final class EmailAccountActions implements ServiceTlsChecks<EmailAccount> {
  /**
   * The most time one side's check may take. The server stops an action at 30 seconds, so two
   * sides that both go silent still answer in words, well before that.
   */
  static final Duration TIMEOUT = Duration.ofSeconds(12);

  private final Duration timeout;

  /** Used by the server. */
  public EmailAccountActions() {
    this(TIMEOUT);
  }

  /** For tests: another time limit for each side. */
  EmailAccountActions(Duration timeout) {
    this.timeout = timeout;
  }

  @Override
  public boolean skipsTlsChecks(EmailAccount settings) {
    return !settings.checksCertificates();
  }

  @ControlAction(
      value = "test",
      label = "Test",
      description =
          "Connects to the account's SMTP and IMAP servers and signs in, as the account says, and"
              + " says what it found. Sends nothing and changes nothing.")
  public ActionAnswer test(ServiceActionHost<EmailAccount> host) {
    EmailAccount account;
    try {
      account = host.settings();
    } catch (NodeError e) {
      host.log().info("Test: the account's settings could not be read.");
      return ActionAnswer.text("The account's settings could not be read: " + e.getMessage());
    }
    boolean sends = account.smtpHost() != null && !account.smtpHost().isBlank();
    boolean reads = account.imapHost() != null && !account.imapHost().isBlank();
    if (!sends && !reads) {
      return ActionAnswer.text(
          "The account has no SMTP server and no IMAP server, so there is nothing to test. Fill in"
              + " the server or servers it should use.");
    }
    StringBuilder answer = new StringBuilder();
    SSLSocketFactory tls = null;
    String user = account.userName();
    String password = account.secret();

    if (sends) {
      answer.append("Sending: ");
      try {
        EmailAccount.Server server = account.smtp();
        if (server.encrypted()) {
          tls = tlsFactory(host, account);
        }
        answer.append(MailChecks.smtp(server, user, password, tls, account.checksCertificates(), timeout).words());
      } catch (NodeError e) {
        answer.append(e.getMessage());
      }
      answer.append('.');
    }
    if (reads) {
      if (!answer.isEmpty()) {
        answer.append(' ');
      }
      answer.append("Receiving: ");
      try {
        EmailAccount.Server server = account.imap();
        if (server.encrypted()) {
          tls = tls != null ? tls : tlsFactory(host, account);
        }
        answer.append(MailChecks.imap(server, user, password, tls, account.checksCertificates(), timeout).words());
      } catch (NodeError e) {
        answer.append(e.getMessage());
      }
      answer.append('.');
    }
    host.log().info("Test: the account was checked, nothing was sent or changed.");
    return ActionAnswer.text(answer.toString());
  }

  /** The server's own TLS, checking certificates unless the account says not to. */
  private static SSLSocketFactory tlsFactory(
      ServiceActionHost<EmailAccount> host, EmailAccount account) throws NodeError {
    return host.tlsSocketFactory(account.checksCertificates() ? TlsTrust.VERIFIED : TlsTrust.UNVERIFIED);
  }
}
