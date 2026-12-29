// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.kit.Why;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.FolderClosedException;
import jakarta.mail.FolderNotFoundException;
import jakarta.mail.MessagingException;
import jakarta.mail.StoreClosedException;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;

/**
 * A failure talking to a mail server, in words, with what kind it is: the server could not be
 * reached or the connection was lost (an outage: try again), it refused the sign-in (a person
 * must act), its certificate failed the check, or it refused what was asked. The words never hold
 * the password.
 */
final class MailFailure extends Exception {
  private static final long serialVersionUID = 1L;

  enum Kind {
    /** Unreachable, the connection lost or timed out, the server going away: try again. */
    OUTAGE,
    /** The sign-in was refused. */
    SIGN_IN,
    /** TLS failed: the certificate, its name, or no STARTTLS offered. */
    TLS,
    /** The server refused what was asked (a folder that is not there, a command it said no to). */
    REFUSED
  }

  private final Kind kind;

  MailFailure(Kind kind, String words, Throwable cause) {
    super(words, cause, false, false);
    this.kind = kind;
  }

  Kind kind() {
    return kind;
  }

  /**
   * A failure of a call to this server, in words.
   *
   * @param server the server, as "the IMAP server imap.example.com:993 (TLS)"
   * @param password blanked wherever it appears
   */
  static MailFailure of(Throwable e, String server, String password) {
    if (e instanceof MailFailure f) {
      return f;
    }
    Set<Throwable> seen = new HashSet<>();
    String words = null;
    Kind kind = null;
    for (Throwable t = e; t != null && seen.add(t); t = next(t)) {
      if (t instanceof AuthenticationFailedException) {
        String m = clean(t.getMessage());
        kind = Kind.SIGN_IN;
        words =
            server
                + " refused the sign-in"
                + (m.isEmpty() || m.equalsIgnoreCase("failed") ? "" : " (" + m + ")")
                + ": check the account's user and password (an app password where the provider"
                + " asks for one)";
        break;
      }
      if (t instanceof UnknownHostException) {
        kind = Kind.OUTAGE;
        words = server + " cannot be found: its host name is not known (" + clean(t.getMessage()) + ")";
        break;
      }
      if (t instanceof ConnectException || t instanceof NoRouteToHostException) {
        kind = Kind.OUTAGE;
        words = server + " cannot be reached: the connection was refused";
        break;
      }
      if (t instanceof SSLHandshakeException || t instanceof CertificateException
          || t instanceof CertPathValidatorException) {
        kind = Kind.TLS;
        words = server + tlsWords(e);
        break;
      }
      if (t instanceof SocketTimeoutException) {
        kind = Kind.OUTAGE;
        words = server + " did not answer in time";
        break;
      }
      if (t instanceof FolderNotFoundException f) {
        kind = Kind.REFUSED;
        words =
            "There is no folder '"
                + (f.getFolder() == null ? "?" : f.getFolder().getFullName())
                + "' at "
                + server;
        break;
      }
      if (t instanceof FolderClosedException || t instanceof StoreClosedException
          || t instanceof EOFException || t instanceof SocketException
          || t instanceof InterruptedIOException
          || closedBeforeGreeting(t)
          || t.getClass().getSimpleName().equals("ConnectionException")
          || t.getClass().getSimpleName().equals("SocketConnectException")) {
        kind = Kind.OUTAGE;
        words = server + ": the connection was lost (" + Why.of(t) + ")";
        // look further: a cause may say more (a refused connection, an unknown host)
        continue;
      }
      if (t instanceof SSLException) {
        kind = Kind.TLS;
        words = server + tlsWords(e);
        break;
      }
      String m = t.getMessage() == null ? "" : t.getMessage();
      if (m.contains("STARTTLS is required")) {
        kind = Kind.TLS;
        words =
            server
                + " does not offer STARTTLS, so the connection was not made: nothing is sent"
                + " unencrypted when STARTTLS is chosen (choose TLS if it takes that, or none"
                + " for a server on a network you trust)";
        break;
      }
    }
    if (kind == null) {
      kind = Kind.REFUSED;
      words = server + ": " + Why.of(e);
    }
    return new MailFailure(kind, blank(words, password), e);
  }

  /**
   * Whether the IMAP server closed the connection before its greeting was whole. The mail library
   * says so with a plain IOException, known only by its words; later in a conversation it wraps the
   * same words in a ConnectionException.
   */
  private static boolean closedBeforeGreeting(Throwable t) {
    return t.getClass() == IOException.class
        && t.getMessage() != null
        && t.getMessage().startsWith("Connection dropped by server");
  }

  private static Throwable next(Throwable t) {
    if (t instanceof MessagingException m && m.getNextException() != null) {
      return m.getNextException();
    }
    return t.getCause();
  }

  private static String tlsWords(Throwable e) {
    String all = everything(e).toLowerCase(Locale.ROOT);
    if (all.contains("no subject alternative") || all.contains("doesn't match")
        || all.contains("server identity") || all.contains("does not match")) {
      return "'s certificate does not name its host, so the connection was not made (give the"
          + " host name the certificate names, or turn on 'Don't check the server's certificate'"
          + " in the account)";
    }
    if (all.contains("expired") || all.contains("not yet valid")) {
      return "'s certificate is out of date, so the connection was not made";
    }
    if (all.contains("pkix") || all.contains("certification path") || all.contains("trust")) {
      return "'s certificate is not from an authority this server trusts, so the connection was"
          + " not made (add it to modcron.tls.extra-certificates, or turn on 'Don't check the"
          + " server's certificate' in the account)";
    }
    return ": TLS failed (" + clean(Why.of(e)) + ")";
  }

  private static String everything(Throwable e) {
    StringBuilder b = new StringBuilder();
    Set<Throwable> seen = new HashSet<>();
    for (Throwable t = e; t != null && seen.add(t); t = next(t)) {
      b.append(t.getClass().getName()).append(' ').append(t.getMessage()).append('\n');
    }
    return b.toString();
  }

  private static String clean(String m) {
    if (m == null) {
      return "";
    }
    String s = m.strip();
    // an IMAP answer's tag and the library's own prefixes say nothing to a person
    s = s.replaceFirst("^[A-Z]?[0-9]+ (NO|BAD) ", "");
    return Support.cut(s.replaceAll("\\s+", " "), 200);
  }

  /** The text with the password blanked (one of four characters or more; shorter ones are common). */
  static String blank(String text, String password) {
    if (text == null || password == null || password.length() < 4) {
      return text;
    }
    return text.replace(password, "****");
  }
}
