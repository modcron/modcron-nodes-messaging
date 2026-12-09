// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * A local test mail server (GreenMail: SMTP, IMAP and IMAP over TLS on loopback, each on a port of
 * its own), with the accounts and helpers the tests use. No real provider is ever called.
 */
final class TestMail implements AutoCloseable {
  static final String ADA = "ada@example.com";
  static final String BOB = "bob@example.com";
  static final String PASSWORD = "Secret-Pw-4711";

  final int smtpPort = freePort();
  final int imapPort = freePort();
  final int imapsPort = freePort();
  GreenMail gm;

  private TestMail() {}

  /** A TCP port nothing listens on now. */
  static int freePort() {
    try (java.net.ServerSocket s = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
      return s.getLocalPort();
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /**
   * Starts it on free ports. A port found free can be taken by another process on the host before
   * the server binds it: then it starts again on other free ports (three tries).
   */
  static TestMail start() {
    for (int tryNo = 1; ; tryNo++) {
      TestMail t = new TestMail();
      try {
        t.up();
        return t;
      } catch (IllegalStateException taken) {
        t.gm.stop();
        if (tryNo == 3) {
          throw taken;
        }
      }
    }
  }

  private void up() {
    gm =
        new GreenMail(
            new ServerSetup[] {
              new ServerSetup(smtpPort, "127.0.0.1", ServerSetup.PROTOCOL_SMTP),
              new ServerSetup(imapPort, "127.0.0.1", ServerSetup.PROTOCOL_IMAP),
              new ServerSetup(imapsPort, "127.0.0.1", ServerSetup.PROTOCOL_IMAPS)
            });
    gm.start();
    gm.setUser(ADA, ADA, PASSWORD);
    gm.setUser(BOB, BOB, PASSWORD);
  }

  /** Stops the server, and starts it again on the same ports (its mail is gone: a new store). */
  void restart() {
    gm.stop();
    up();
  }

  void stop() {
    gm.stop();
  }

  void startAgain() {
    up();
  }

  GreenMailUser user(String email) {
    return gm.getUserManager().getUser(email);
  }

  /** An account on this server for this user, plain IMAP and SMTP. */
  EmailAccount account(String user) {
    return account(user, imapPort);
  }

  /** As above, with IMAP on another port (a cutter in front of it). */
  EmailAccount account(String user, int imap) {
    return new EmailAccount(
        "127.0.0.1", "none", imap, "127.0.0.1", "none", smtpPort, user, PASSWORD, null, null, false);
  }

  /** A plain mail from someone to a user. */
  static MimeMessage mail(String from, String to, String subject, String text) throws MessagingException {
    MimeMessage m = new MimeMessage(Session.getInstance(new Properties()));
    m.setFrom(new InternetAddress(from));
    m.setRecipient(Message.RecipientType.TO, new InternetAddress(to));
    m.setSubject(subject, "UTF-8");
    m.setText(text, "UTF-8");
    m.setSentDate(new Date());
    m.saveChanges();
    return m;
  }

  /** A mail with a body of about this many bytes (an attachment of random-looking bytes). */
  static MimeMessage big(String to, String subject, int bytes) throws MessagingException {
    MimeMessage m = new MimeMessage(Session.getInstance(new Properties()));
    m.setFrom(new InternetAddress("sender@example.org"));
    m.setRecipient(Message.RecipientType.TO, new InternetAddress(to));
    m.setSubject(subject);
    MimeMultipart mp = new MimeMultipart();
    MimeBodyPart t = new MimeBodyPart();
    t.setText("see the file");
    mp.addBodyPart(t);
    MimeBodyPart a = new MimeBodyPart();
    byte[] data = new byte[bytes];
    for (int i = 0; i < bytes; i++) {
      data[i] = (byte) (i * 31 + (i >> 8));
    }
    a.setDataHandler(new jakarta.activation.DataHandler(new ByteArrayDataSource(data, "application/octet-stream")));
    a.setFileName("data.bin");
    mp.addBodyPart(a);
    m.setContent(mp);
    m.saveChanges();
    return m;
  }

  /** Delivers a mail into the user's INBOX. */
  void deliver(String user, MimeMessage m) {
    user(user).deliver(m);
  }

  /** Delivers n plain mails, "subject 0" … */
  void deliver(String user, int n, String subject) throws MessagingException {
    for (int i = 0; i < n; i++) {
      deliver(user, mail("someone@example.org", user, subject + " " + i, "text " + i));
    }
  }

  /**
   * Sends a mail of about this many bytes through SMTP by hand, writing it as it goes: so a JVM
   * with a small heap can put a huge mail on the server without holding it.
   */
  static void streamHuge(int smtpPort, String to, String subject, int bytes) throws java.io.IOException {
    try (java.net.Socket s = new java.net.Socket(java.net.InetAddress.getLoopbackAddress(), smtpPort);
        java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(s.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
        java.io.OutputStream out = new java.io.BufferedOutputStream(s.getOutputStream(), 65536)) {
      java.util.function.Consumer<String> say = line -> {
        try {
          out.write((line + "\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        } catch (java.io.IOException e) {
          throw new java.io.UncheckedIOException(e);
        }
      };
      in.readLine();
      for (String c : List.of("HELO test", "MAIL FROM:<sender@example.org>", "RCPT TO:<" + to + ">", "DATA")) {
        say.accept(c);
        out.flush();
        String answer;
        do {
          answer = in.readLine();
        } while (answer != null && answer.length() > 3 && answer.charAt(3) == '-');
      }
      say.accept("From: sender@example.org");
      say.accept("To: " + to);
      say.accept("Subject: " + subject);
      say.accept("Content-Type: text/plain; charset=us-ascii");
      say.accept("");
      String line = "0123456789".repeat(7) + "abcdefgh";
      for (int written = 0; written < bytes; written += line.length() + 2) {
        say.accept(line);
      }
      say.accept(".");
      out.flush();
      in.readLine();
      say.accept("QUIT");
      out.flush();
    }
  }

  // ---------------------------------------------------------------- a client of our own

  /** A connected IMAP client of the user (the tests' own, not the node's). */
  Store client(String user) throws MessagingException {
    Properties p = new Properties();
    p.put("mail.imap.peek", "true");
    Store s = Session.getInstance(p).getStore("imap");
    s.connect("127.0.0.1", imapPort, user, PASSWORD);
    return s;
  }

  /** The subjects in a folder and whether each is read, in UID order. */
  Map<String, Boolean> seen(String user, String folder) throws MessagingException {
    try (Store s = client(user)) {
      Folder f = s.getFolder(folder);
      f.open(Folder.READ_ONLY);
      Map<String, Boolean> out = new java.util.LinkedHashMap<>();
      for (Message m : f.getMessages()) {
        out.put(m.getSubject(), m.isSet(Flags.Flag.SEEN));
      }
      f.close(false);
      return out;
    }
  }

  /** The subjects in a folder, in UID order. */
  List<String> subjects(String user, String folder) throws MessagingException {
    return new ArrayList<>(seen(user, folder).keySet());
  }

  void createFolder(String user, String folder) throws MessagingException {
    try (Store s = client(user)) {
      Folder f = s.getFolder(folder);
      if (!f.exists()) {
        f.create(Folder.HOLDS_MESSAGES);
      }
    }
  }

  void deleteFolder(String user, String folder) throws MessagingException {
    try (Store s = client(user)) {
      s.getFolder(folder).delete(true);
    }
  }

  /** Appends mails to a folder, each received at the time given (its INTERNALDATE). */
  void append(String user, String folder, Map<MimeMessage, Instant> mails) throws MessagingException {
    try (Store s = client(user)) {
      Folder f = s.getFolder(folder);
      List<Message> ms = new ArrayList<>();
      for (Map.Entry<MimeMessage, Instant> e : mails.entrySet()) {
        Date d = Date.from(e.getValue());
        ms.add(
            new MimeMessage(e.getKey()) {
              @Override
              public Date getReceivedDate() {
                return d;
              }
            });
      }
      f.appendMessages(ms.toArray(new Message[0]));
    }
  }

  /** The UIDVALIDITY of a folder. */
  long uidValidity(String user, String folder) throws MessagingException {
    try (Store s = client(user)) {
      jakarta.mail.UIDFolder f = (jakarta.mail.UIDFolder) s.getFolder(folder);
      return f.getUIDValidity();
    }
  }

  /** The config of a Mail In on this account service ("mail"), with these settings. */
  static Map<String, Object> in(Object... kv) {
    Map<String, Object> c = new HashMap<>();
    c.put("account", "mail");
    for (int i = 0; i < kv.length; i += 2) {
      c.put((String) kv[i], kv[i + 1]);
    }
    return c;
  }

  @Override
  public void close() {
    gm.stop();
  }
}
