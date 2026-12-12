// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocketFactory;

/**
 * The conversations of the account's "Test": the SMTP server (connect, EHLO, STARTTLS and AUTH as
 * set, QUIT) and the IMAP server (connect, STARTTLS, LOGIN, EXAMINE INBOX, LOGOUT). Nothing is sent
 * or changed: there is no MAIL, DATA, STORE, APPEND or EXPUNGE here. Each ends in words, a failure
 * included, and no word of the password goes into them.
 */
final class MailChecks {
  private MailChecks() {}

  /** What one side found, in words that continue "Sending: " or "Receiving: ". */
  record Outcome(boolean ok, String words) {}

  /** The most characters of a server's own words in an answer. */
  static final int MAX_SERVER_WORDS = 100;

  /** The most lines of one multi-line answer read. */
  static final int MAX_REPLY_LINES = 100;

  // ---------------------------------------------------------------- SMTP

  static Outcome smtp(
      EmailAccount.Server server,
      String user,
      String password,
      SSLSocketFactory tls,
      boolean checkNames,
      Duration total) {
    String where = server.host() + ":" + server.port();
    try (Dialogue d = new Dialogue(server.host(), server.port(), total)) {
      if (server.tls()) {
        d.secure(tls, checkNames);
      }
      Reply greeting = smtpReply(d);
      if (greeting.code != 220) {
        return fail(
            "the server at " + where + " did not greet us" + said(greeting.text(), password));
      }
      Reply ehlo = ehlo(d);
      if (ehlo.code != 250) {
        return fail("the server at " + where + " refused EHLO" + said(ehlo.text(), password));
      }
      String name = firstWord(ehlo.first());
      if (server.startTls()) {
        if (!ehlo.offers("STARTTLS")) {
          return fail(
              "the server at "
                  + where
                  + " does not offer STARTTLS, and this account needs it (it is never used"
                  + " without encryption); nothing was sent");
        }
        d.send("STARTTLS");
        Reply go = smtpReply(d);
        if (go.code != 220) {
          return fail(
              "the server at " + where + " refused STARTTLS" + said(go.text(), password));
        }
        d.secure(tls, checkNames);
        ehlo = ehlo(d);
        if (ehlo.code != 250) {
          return fail(
              "the server at "
                  + where
                  + " refused EHLO after STARTTLS"
                  + said(ehlo.text(), password));
        }
      }
      if (user.isEmpty()) {
        quit(d);
        return new Outcome(true, "connected to " + name + ", no sign-in configured");
      }
      List<String> methods = ehlo.authMethods();
      Reply auth;
      if (methods.contains("PLAIN")) {
        d.send("AUTH PLAIN " + b64("\0" + user + "\0" + password));
        auth = smtpReply(d);
      } else if (methods.contains("LOGIN")) {
        d.send("AUTH LOGIN");
        auth = smtpReply(d);
        if (auth.code == 334) {
          d.send(b64(user));
          auth = smtpReply(d);
        }
        if (auth.code == 334) {
          d.send(b64(password));
          auth = smtpReply(d);
        }
      } else {
        return fail(
            "connected to "
                + name
                + ", but it offers no sign-in method this test can use"
                + (methods.isEmpty() ? " (none offered)" : " (it offers " + String.join(", ", methods) + ")"));
      }
      if (auth.code != 235) {
        return fail(
            "connected to "
                + name
                + ", but the server refused the sign-in as "
                + user
                + said(auth.text(), password));
      }
      quit(d);
      return new Outcome(true, "connected to " + name + ", signed in as " + user);
    } catch (IOException | RuntimeException e) {
      return failed(e, server, where);
    }
  }

  private static Reply ehlo(Dialogue d) throws IOException {
    d.send("EHLO localhost");
    return smtpReply(d);
  }

  /** A polite goodbye; its answer does not matter. */
  private static void quit(Dialogue d) {
    try {
      d.send("QUIT");
      d.readLine();
    } catch (IOException e) {
      // the check is done; how the server ends the call is of no concern
    }
  }

  /** An SMTP answer: its code and its lines (without the code). */
  record Reply(int code, List<String> lines) {
    String first() {
      return lines.isEmpty() ? "" : lines.getFirst();
    }

    /** The code and the first line, as the server said them. */
    String text() {
      return code + " " + first();
    }

    boolean offers(String keyword) {
      return lines.stream()
          .skip(1)
          .anyMatch(
              l -> {
                String u = l.strip().toUpperCase(Locale.ROOT);
                return u.equals(keyword) || u.startsWith(keyword + " ");
              });
    }

    List<String> authMethods() {
      List<String> methods = new ArrayList<>();
      for (String l : lines.stream().skip(1).toList()) {
        String u = l.strip().toUpperCase(Locale.ROOT).replace('=', ' ');
        if (u.startsWith("AUTH ")) {
          for (String m : u.substring(5).split("\\s+")) {
            if (!m.isEmpty() && !methods.contains(m)) {
              methods.add(m);
            }
          }
        }
      }
      return methods;
    }
  }

  private static Reply smtpReply(Dialogue d) throws IOException {
    List<String> lines = new ArrayList<>();
    int code = 0;
    for (int i = 0; i < MAX_REPLY_LINES; i++) {
      String l = d.readLine();
      if (l.length() < 3 || !Character.isDigit(l.charAt(0)) || !Character.isDigit(l.charAt(1)) || !Character.isDigit(l.charAt(2))) {
        throw new java.net.ProtocolException("not an SMTP answer");
      }
      code = Integer.parseInt(l.substring(0, 3));
      lines.add(l.length() > 4 ? l.substring(4) : "");
      if (l.length() == 3 || l.charAt(3) != '-') {
        return new Reply(code, lines);
      }
    }
    throw new java.net.ProtocolException("an answer of too many lines");
  }

  // ---------------------------------------------------------------- IMAP

  static Outcome imap(
      EmailAccount.Server server,
      String user,
      String password,
      SSLSocketFactory tls,
      boolean checkNames,
      Duration total) {
    String where = server.host() + ":" + server.port();
    try (Dialogue d = new Dialogue(server.host(), server.port(), total)) {
      if (server.tls()) {
        d.secure(tls, checkNames);
      }
      String greeting = d.readLine();
      String g = greeting.toUpperCase(Locale.ROOT);
      boolean preAuthenticated = g.startsWith("* PREAUTH");
      if (!g.startsWith("* OK") && !preAuthenticated) {
        return fail(
            "the server at " + where + " did not greet us" + said(afterStar(greeting), password));
      }
      Tagged caps = imapCommand(d, "a1", "CAPABILITY");
      if (!caps.ok) {
        return fail("the server at " + where + " refused CAPABILITY" + said(caps.text, password));
      }
      if (server.startTls()) {
        if (!caps.has("STARTTLS")) {
          return fail(
              "the server at "
                  + where
                  + " does not offer STARTTLS, and this account needs it (it is never used"
                  + " without encryption); nothing was changed");
        }
        Tagged go = imapCommand(d, "a2", "STARTTLS");
        if (!go.ok) {
          return fail("the server at " + where + " refused STARTTLS" + said(go.text, password));
        }
        d.secure(tls, checkNames);
        caps = imapCommand(d, "a3", "CAPABILITY");
      }
      if (user.isEmpty() && !preAuthenticated) {
        logout(d);
        return new Outcome(true, "connected to " + where + ", no sign-in configured");
      }
      if (!preAuthenticated) {
        if (caps.has("LOGINDISABLED")) {
          return fail(
              "the server at "
                  + where
                  + " does not allow LOGIN on this connection"
                  + (server.encrypted() ? "" : " (it asks for encryption first)"));
        }
        if (!quotable(user) || !quotable(password)) {
          return fail(
              "the user or password has characters this test cannot send over IMAP LOGIN, so the"
                  + " sign-in was not tried");
        }
        Tagged login = imapCommand(d, "a4", "LOGIN " + quote(user) + " " + quote(password));
        if (!login.ok) {
          return fail(
              "connected to "
                  + where
                  + ", but the server refused the sign-in as "
                  + user
                  + said(login.text, password));
        }
      }
      Tagged examine = imapCommand(d, "a5", "EXAMINE INBOX");
      if (!examine.ok) {
        return fail(
            "signed in as "
                + user
                + ", but INBOX could not be opened (read-only)"
                + said(examine.text, password));
      }
      logout(d);
      String who = user.isEmpty() ? "signed in" : "signed in as " + user;
      if (examine.exists < 0) {
        return new Outcome(true, who + ", INBOX opened (the server gave no message count)");
      }
      return new Outcome(
          true,
          who + ", INBOX has " + examine.exists + (examine.exists == 1 ? " message" : " messages"));
    } catch (IOException | RuntimeException e) {
      return failed(e, server, where);
    }
  }

  /** The end of an IMAP command: whether OK, the tagged words, and what the untagged lines said. */
  private record Tagged(boolean ok, String text, List<String> untagged, int exists) {
    boolean has(String capability) {
      return untagged.stream()
          .anyMatch(
              l ->
                  l.toUpperCase(Locale.ROOT).startsWith("* CAPABILITY")
                      && List.of(l.toUpperCase(Locale.ROOT).split("\\s+")).contains(capability));
    }
  }

  private static Tagged imapCommand(Dialogue d, String tag, String command) throws IOException {
    d.send(tag + " " + command);
    List<String> untagged = new ArrayList<>();
    int exists = -1;
    for (int i = 0; i < MAX_REPLY_LINES; i++) {
      String l = d.readLine();
      if (l.startsWith(tag + " ")) {
        String rest = l.substring(tag.length() + 1);
        boolean ok = rest.toUpperCase(Locale.ROOT).startsWith("OK");
        return new Tagged(ok, rest.length() > 3 ? rest.substring(3) : "", untagged, exists);
      }
      if (l.startsWith("* ")) {
        untagged.add(l);
        String[] w = l.split("\\s+");
        if (w.length == 3 && w[2].equalsIgnoreCase("EXISTS")) {
          try {
            exists = Integer.parseInt(w[1]);
          } catch (NumberFormatException e) {
            // not a count: the line is ignored
          }
        }
      }
    }
    throw new java.net.ProtocolException("an answer of too many lines");
  }

  private static void logout(Dialogue d) {
    try {
      imapCommand(d, "a9", "LOGOUT");
    } catch (IOException e) {
      // the check is done; how the server ends the call is of no concern
    }
  }

  private static boolean quotable(String s) {
    return s.chars().allMatch(c -> c >= 0x20 && c < 0x7f);
  }

  private static String quote(String s) {
    return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }

  private static String afterStar(String line) {
    return line.startsWith("* ") ? line.substring(2) : line;
  }

  // ---------------------------------------------------------------- failures and words

  private static Outcome fail(String words) {
    return new Outcome(false, words);
  }

  private static Outcome failed(Exception e, EmailAccount.Server server, String where) {
    if (e instanceof Dialogue.Silent) {
      return fail(
          "the server at "
              + where
              + " did not answer in time, so the test gave up (nothing was changed)");
    }
    if (e instanceof Dialogue.Closed) {
      return fail(
          "the server at "
              + where
              + " closed the connection while it was answering (nothing was changed)");
    }
    if (e instanceof Dialogue.TooLong || e instanceof java.net.ProtocolException) {
      return fail(
          "the server at "
              + where
              + " answered in a way that is not "
              + server.kind()
              + ", so the test stopped (is the port right?)");
    }
    if (e instanceof SSLException ssl) {
      if (causedBy(ssl, CertificateException.class)) {
        return fail(
            "the server at "
                + where
                + " has a certificate this server does not trust, or one that is not for the name"
                + " "
                + server.host());
      }
      return fail(
          "the encrypted connection to "
              + where
              + " could not be set up (is the security setting right for this port?)");
    }
    if (e instanceof UnknownHostException) {
      return fail("the name " + server.host() + " could not be found");
    }
    if (e instanceof ConnectException) {
      return fail("could not reach " + where + " (connection refused)");
    }
    if (e instanceof NoRouteToHostException) {
      return fail("could not reach " + where + " (no route to it)");
    }
    if (e instanceof IOException) {
      return fail("could not reach " + where);
    }
    return fail("the test of " + where + " could not be done");
  }

  private static boolean causedBy(Throwable e, Class<? extends Throwable> type) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (type.isInstance(t)) {
        return true;
      }
    }
    return false;
  }

  /** ": the server said '<words>'" for the server's own words, without a secret, or empty. */
  static String said(String serverWords, String password) {
    String w = serverWords == null ? "" : serverWords;
    if (!password.isEmpty()) {
      w = w.replace(password, "…").replace(b64(password), "…");
    }
    StringBuilder b = new StringBuilder();
    w.codePoints()
        .forEach(
            c -> {
              if (b.length() < MAX_SERVER_WORDS) {
                b.appendCodePoint(Character.isISOControl(c) ? ' ' : c);
              }
            });
    String s = b.toString().strip();
    return s.isEmpty() ? "" : ": the server said \"" + s + "\"";
  }

  private static String firstWord(String line) {
    String t = line.strip();
    int i = t.indexOf(' ');
    String w = i < 0 ? t : t.substring(0, i);
    return w.isEmpty() ? "the server" : cutTo(w, 100);
  }

  private static String cutTo(String s, int n) {
    StringBuilder b = new StringBuilder();
    s.codePoints()
        .forEach(
            c -> {
              if (b.length() < n) {
                b.appendCodePoint(Character.isISOControl(c) ? '?' : c);
              }
            });
    return b.toString();
  }

  private static String b64(String s) {
    return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
  }
}
