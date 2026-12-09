// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import jakarta.mail.Session;
import java.util.Properties;

/**
 * The mail library's settings for one connection: every wait has a time limit, every socket comes
 * from the connection's {@link Sockets}, a body is only ever peeked at (reading a mail never marks
 * it read), only plain sign-ins are offered, and STARTTLS, when chosen, is required.
 */
final class Sessions {
  private Sessions() {}

  /** How long a connection may take to open, in milliseconds. */
  static volatile int connectMillis = 10_000;

  /** How long a read may wait for the server, in milliseconds (an IDLE ends before it). */
  static volatile int readMillis = 60_000;

  /** How long a write may wait for a slow server, in milliseconds. */
  static volatile int writeMillis = 60_000;

  /** The chunk a mail is fetched in. */
  static final int FETCH_BYTES = 64 * 1024;

  /** A session for an IMAP connection to this server. */
  static Session imap(EmailAccount.Server server, Sockets sockets, boolean checkName) {
    Properties p = common("imap", server, sockets, checkName);
    // reading a body never sets \Seen: only what was emitted is marked read, and only if asked
    p.put("mail.imap.peek", "true");
    p.put("mail.imap.partialfetch", "true");
    p.put("mail.imap.fetchsize", String.valueOf(FETCH_BYTES));
    p.put("mail.imap.connectionpoolsize", "1");
    p.put("mail.imap.separatestoreconnection", "false");
    p.put("mail.imap.closefoldersonstorefailure", "true");
    p.put("mail.imap.throwsearchexception", "true");
    p.put("mail.imap.auth.mechanisms", "PLAIN LOGIN");
    p.put("mail.imap.auth.ntlm.disable", "true");
    p.put("mail.imap.auth.xoauth2.disable", "true");
    p.put("mail.imap.enableimapevents", "false");
    // the folder's events (new mail seen) on a virtual thread, which ends when the folder closes
    p.put("mail.event.executor", (java.util.concurrent.Executor) r -> Thread.ofVirtual().name("email-events").start(r));
    return Session.getInstance(p);
  }

  /** A session for an SMTP connection to this server. */
  static Session smtp(
      EmailAccount.Server server, Sockets sockets, boolean checkName, boolean signIn) {
    Properties p = common("smtp", server, sockets, checkName);
    p.put("mail.smtp.auth", String.valueOf(signIn));
    p.put("mail.smtp.auth.mechanisms", "PLAIN LOGIN");
    p.put("mail.smtp.auth.ntlm.disable", "true");
    p.put("mail.smtp.auth.xoauth2.disable", "true");
    // recipients the server refuses are named; the mail still goes to the ones it takes
    p.put("mail.smtp.sendpartial", "true");
    return Session.getInstance(p);
  }

  private static Properties common(
      String protocol, EmailAccount.Server server, Sockets sockets, boolean checkName) {
    String m = "mail." + protocol + ".";
    Properties p = new Properties();
    p.put(m + "host", server.host());
    p.put(m + "port", String.valueOf(server.port()));
    p.put(m + "connectiontimeout", String.valueOf(connectMillis));
    p.put(m + "timeout", String.valueOf(readMillis));
    p.put(m + "writetimeout", String.valueOf(writeMillis));
    p.put(m + "executor.writetimeout", sockets.writeTimer());
    p.put(m + "socketFactory", sockets.plain);
    p.put(m + "socketFactory.fallback", "false");
    p.put(m + "ssl.enable", String.valueOf(server.tls()));
    p.put(m + "starttls.enable", String.valueOf(server.startTls()));
    p.put(m + "starttls.required", String.valueOf(server.startTls()));
    if (server.encrypted()) {
      p.put(m + "ssl.socketFactory", sockets.secure);
      p.put(m + "ssl.checkserveridentity", String.valueOf(checkName));
    }
    return p;
  }
}
