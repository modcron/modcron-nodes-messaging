// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.kit.NotSetUp;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.ServiceType;
import com.modcron.node.ServiceView;

/**
 * An email account: where its IMAP server (for Mail In) and SMTP server (for Send Email) are, how
 * to reach them, and the user and password to sign in with. Every Email node names one; nodes hold
 * no password.
 */
@ServiceType(
    id = "email-account",
    name = "Email account",
    description =
        "An email account reached over IMAP (Mail In reads a folder of it) and SMTP (Send Email"
            + " sends as it), signed in with a user and a password or an app password. Give the"
            + " IMAP server, the SMTP server or both. Accounts at Gmail and Outlook that need"
            + " signing in through Google or Microsoft have plugins of their own; an app password"
            + " works here.",
    icon = "mail",
    actions = EmailAccountActions.class)
public record EmailAccount(
    @Field(
            label = "IMAP server",
            help =
                "The host name of the server mail is read from, such as imap.example.com, for Mail"
                    + " In. Empty if this account only sends. A host name or address only: no"
                    + " user, password or port in it.")
        String imapHost,
    @Field(
            label = "IMAP security",
            kind = FieldKind.SELECT,
            options = {Security.TLS, Security.STARTTLS, Security.NONE},
            defaultValue = "\"" + Security.TLS + "\"",
            help =
                "TLS (the usual, port 993): the connection is encrypted from the start. STARTTLS"
                    + " (port 143): it starts plain and must switch to encryption before signing"
                    + " in; a server that does not offer the switch is refused, never used plain."
                    + " none (port 143): nothing is encrypted, the password included; only for a"
                    + " server on a network you trust.")
        String imapSecurity,
    @Field(
            label = "IMAP port",
            kind = FieldKind.NUMBER,
            help = "Empty: 993 with TLS, 143 with STARTTLS or none.")
        Integer imapPort,
    @Field(
            label = "SMTP server",
            help =
                "The host name of the server mail is sent through, such as smtp.example.com, for"
                    + " Send Email. Empty if this account only reads mail. A host name or address"
                    + " only.")
        String smtpHost,
    @Field(
            label = "SMTP security",
            kind = FieldKind.SELECT,
            options = {Security.TLS, Security.STARTTLS, Security.NONE},
            defaultValue = "\"" + Security.STARTTLS + "\"",
            help =
                "STARTTLS (the usual, port 587): it starts plain and must switch to encryption"
                    + " before signing in; a server that does not offer the switch is refused,"
                    + " never used plain. TLS (port 465): encrypted from the start. none (port"
                    + " 25): nothing is encrypted, the password included; only for a relay on a"
                    + " network you trust.")
        String smtpSecurity,
    @Field(
            label = "SMTP port",
            kind = FieldKind.NUMBER,
            help = "Empty: 587 with STARTTLS, 465 with TLS, 25 with none.")
        Integer smtpPort,
    @Field(
            label = "User",
            help =
                "The user to sign in as, often the email address itself. Empty: no sign-in (a"
                    + " relay that takes mail without one).")
        String user,
    @Field(
            label = "Password",
            kind = FieldKind.SECRET,
            help =
                "The password, or an app password where the provider asks for one (accounts with"
                    + " two-step sign-in). Kept in the server's encrypted secrets file; never shown again, never"
                    + " written to a log line, an alarm, an error or a Modcron message. A new"
                    + " password is used from the next connection on.")
        String password,
    @Field(
            label = "From address",
            help =
                "The address Send Email sends from unless the node gives another, such as"
                    + " ada@example.com. Empty: the user, when it is an email address.")
        String fromAddress,
    @Field(
            label = "From name",
            help = "Optional. The name shown with the From address, such as Ada Lovelace.")
        String fromName,
    @Field(
            label = "Don't check the server's certificate",
            kind = FieldKind.BOOLEAN,
            defaultValue = "false",
            help =
                "Off (the default): with TLS or STARTTLS, each server's certificate must come from"
                    + " an authority this Modcron server trusts and name the server's host. On:"
                    + " it is not checked at all (any issuer, self-signed, expired, any name), for"
                    + " a mail server whose certificate cannot be put in"
                    + " modcron.tls.extra-certificates. Anyone on the network path could then"
                    + " read or change the mail, the password included. Has an effect only with"
                    + " TLS or STARTTLS. The draft check and the log of each node using this"
                    + " account say so.")
        Boolean skipTlsChecks) {

  /** Without the password: for anything printed. */
  @Override
  public String toString() {
    return "EmailAccount[imap=" + imapHost + ", smtp=" + smtpHost + ", user=" + user + "]";
  }

  /** The words for the three kinds of connection security. */
  static final class Security {
    private Security() {}

    static final String TLS = "TLS";
    static final String STARTTLS = "STARTTLS";
    static final String NONE = "none";

    /** What a server's messages say of it: the encrypting ones by name, none as "no encryption". */
    static String words(String security) {
      return NONE.equals(security) ? "no encryption" : security;
    }
  }

  /**
   * The account a node names, checked.
   *
   * @throws NodeError in words if there is none, or it is not of this type
   */
  static EmailAccount of(NodeHost<?> host, String name) throws NodeError {
    Support.ownMailLibraries();
    if (name == null || name.isBlank()) {
      throw new NodeError("Choose an Email account service");
    }
    EmailAccount a = host.service(name.strip(), EmailAccount.class);
    if (a == null) {
      throw new NodeError("There is no Email account service named '" + name.strip() + "'");
    }
    return a;
  }

  /** The account a config names as the deploy sees it, or null if there is none. */
  static EmailAccount of(ServiceView services, String name) {
    if (name == null || name.isBlank()) {
      return null;
    }
    return services.service(name.strip(), EmailAccount.class);
  }

  /**
   * The IMAP server, checked.
   *
   * @throws NodeError in words if the account has none, or it is not usable
   */
  Server imap() throws NodeError {
    return imap(null);
  }

  /**
   * The IMAP server, checked.
   *
   * @param name the service's name, for the words when there is no server; null if not known
   * @throws NodeError in words if the account has none, or it is not usable
   */
  Server imap(String name) throws NodeError {
    return Server.of(name, "IMAP", imapHost, imapSecurity, imapPort, Security.TLS, 993, 143, 143);
  }

  /**
   * The SMTP server, checked.
   *
   * @throws NodeError in words if the account has none, or it is not usable
   */
  Server smtp() throws NodeError {
    return smtp(null);
  }

  /**
   * The SMTP server, checked.
   *
   * @param name the service's name, for the words when there is no server; null if not known
   * @throws NodeError in words if the account has none, or it is not usable
   */
  Server smtp(String name) throws NodeError {
    return Server.of(name, "SMTP", smtpHost, smtpSecurity, smtpPort, Security.STARTTLS, 465, 587, 25);
  }

  /** The user, trimmed; empty for none. */
  String userName() {
    return user == null ? "" : user.strip();
  }

  /** The password as given; empty for none. */
  String secret() {
    return password == null ? "" : password;
  }

  /** Whether certificates are checked. */
  boolean checksCertificates() {
    return !Boolean.TRUE.equals(skipTlsChecks);
  }

  /**
   * One server of an account: its host, port and security.
   *
   * @param kind "IMAP" or "SMTP", for words
   */
  record Server(String kind, String host, int port, String security) {
    static Server of(
        String name,
        String kind,
        String host,
        String security,
        Integer port,
        String defaultSecurity,
        int tlsPort,
        int startTlsPort,
        int plainPort)
        throws NodeError {
      String h = host == null ? "" : host.strip();
      if (h.isEmpty()) {
        throw new NotSetUp(
            "Email is not set up yet: the account "
                + (name == null || name.isBlank() ? "" : "'" + name.strip() + "' ")
                + "needs "
                + (kind.equals("IMAP") ? "an IMAP server (for Mail In)." : "an SMTP server (for Send Email)."));
      }
      if (h.contains("/") || h.contains("@") || h.contains("?") || h.contains(" ")
          || (h.indexOf(':') >= 0 && !h.startsWith("[") && h.indexOf(':') == h.lastIndexOf(':'))) {
        throw new NodeError(
            "The Email account's "
                + kind
                + " server is a host name or address only, such as "
                + kind.toLowerCase(java.util.Locale.ROOT)
                + ".example.com (the port has a field of its own)");
      }
      if (h.startsWith("[") && h.endsWith("]")) {
        h = h.substring(1, h.length() - 1);
      }
      String s = security == null || security.isBlank() ? defaultSecurity : security.strip();
      int p;
      switch (s) {
        case Security.TLS -> p = tlsPort;
        case Security.STARTTLS -> p = startTlsPort;
        case Security.NONE -> p = plainPort;
        default ->
            throw new NodeError(
                "The Email account's "
                    + kind
                    + " security is TLS, STARTTLS or none, not '"
                    + Support.cut(s, 20)
                    + "'");
      }
      if (port != null) {
        if (port < 1 || port > 65535) {
          throw new NodeError("The Email account's " + kind + " port is 1 to 65535");
        }
        p = port;
      }
      return new Server(kind, h, p, s);
    }

    boolean tls() {
      return security.equals(Security.TLS);
    }

    boolean startTls() {
      return security.equals(Security.STARTTLS);
    }

    /** Whether the connection is encrypted (from the start or after STARTTLS). */
    boolean encrypted() {
      return !security.equals(Security.NONE);
    }

    /** "imap.example.com:993 (TLS)", "smtp.example.com:587 (STARTTLS)", "[::1]:143 (no encryption)". */
    String where() {
      return (host.indexOf(':') >= 0 ? "[" + host + "]" : host)
          + ":"
          + port
          + " ("
          + Security.words(security)
          + ")";
    }
  }
}
