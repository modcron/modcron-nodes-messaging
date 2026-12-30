// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

/**
 * A scripted stand-in for a mail server on loopback, SMTP or IMAP, for the account's "Test": it
 * records every command it is sent, and can be plain, encrypted from the start or offer STARTTLS,
 * take or refuse a sign-in, go silent, or close the connection in the middle of an answer.
 */
final class FakeMailServer implements AutoCloseable {
  enum Protocol {
    SMTP,
    IMAP
  }

  enum Security {
    PLAIN,
    IMPLICIT_TLS,
    STARTTLS
  }

  /** What the server does after it was connected to. */
  enum Behaviour {
    NORMAL,
    /** Accepts the connection and never says a word. */
    SILENT,
    /** Closes the connection at once, without a word. */
    CLOSES_AT_ONCE,
    /** Starts its greeting, and closes. */
    DROPS_MID_GREETING,
    /** Greets with a BYE, and closes. */
    GREETS_WITH_BYE,
    /** Answers the first command with a BYE, and closes. */
    ANSWERS_WITH_BYE,
    /** Starts the answer to the first command, and closes. */
    DROPS_MID_ANSWER
  }

  /** A self-signed certificate for the loopback address, and a context that trusts it. */
  record Identity(SSLContext server, SSLContext clientTrusting) {
    static Identity create(String san) throws Exception {
      Path dir = Files.createTempDirectory("fake-cert");
      Path store = dir.resolve("k.p12");
      Process p =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                  "-genkeypair",
                  "-alias",
                  "fake",
                  "-keyalg",
                  "RSA",
                  "-keysize",
                  "2048",
                  "-dname",
                  "CN=fake",
                  "-ext",
                  "san=" + san,
                  "-validity",
                  "2",
                  "-storetype",
                  "PKCS12",
                  "-keystore",
                  store.toString(),
                  "-storepass",
                  "changeit")
              .redirectErrorStream(true)
              .start();
      p.getInputStream().readAllBytes();
      if (p.waitFor() != 0) {
        throw new IllegalStateException("keytool failed");
      }
      KeyStore ks = KeyStore.getInstance("PKCS12");
      try (InputStream in = Files.newInputStream(store)) {
        ks.load(in, "changeit".toCharArray());
      }
      KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
      kmf.init(ks, "changeit".toCharArray());
      SSLContext server = SSLContext.getInstance("TLS");
      server.init(kmf.getKeyManagers(), null, null);
      KeyStore trust = KeyStore.getInstance("PKCS12");
      trust.load(null, null);
      trust.setCertificateEntry("fake", ks.getCertificate("fake"));
      TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      tmf.init(trust);
      SSLContext client = SSLContext.getInstance("TLS");
      client.init(null, tmf.getTrustManagers(), null);
      Files.deleteIfExists(store);
      Files.deleteIfExists(dir);
      return new Identity(server, client);
    }
  }

  static final String USER = "anna";
  static final String PASSWORD = "s3cret-pw-1";

  final Protocol protocol;
  final Security security;
  private final Identity identity;
  private final ServerSocket listener;

  volatile Behaviour behaviour = Behaviour.NORMAL;
  volatile boolean refuseSignIn;
  /** Whether STARTTLS is offered (when the security is STARTTLS). */
  volatile boolean offerStartTls = true;
  /** The sign-in methods SMTP offers. */
  volatile String smtpAuth = "PLAIN LOGIN";
  /** The refusal text; the stand-in may echo what it was given, as a careless server would. */
  volatile boolean refusalEchoesPassword;
  volatile int messages = 42;
  /** The answer to every IMAP LOGIN, without its tag; null for the usual one. */
  volatile String loginAnswer;
  /** The answer to every SMTP sign-in; null for the usual one. */
  volatile String authAnswer;
  /** Whether the folder is there, for LIST. */
  volatile boolean folderIsThere = true;
  /** The answer to every IMAP SELECT, without its tag. */
  volatile String selectAnswer = "NO not here";

  final List<String> commands = new CopyOnWriteArrayList<>();

  FakeMailServer(Protocol protocol, Security security, Identity identity) throws IOException {
    this.protocol = protocol;
    this.security = security;
    this.identity = identity;
    InetAddress lo = InetAddress.getLoopbackAddress();
    this.listener =
        security == Security.IMPLICIT_TLS
            ? identity.server().getServerSocketFactory().createServerSocket(0, 50, lo)
            : new ServerSocket(0, 50, lo);
    Thread.ofVirtual().start(this::accept);
  }

  int port() {
    return listener.getLocalPort();
  }

  /** The commands' first words, upper case. */
  List<String> verbs() {
    return commands.stream()
        .map(c -> c.strip().split("\\s+"))
        .map(w -> protocol == Protocol.IMAP && w.length > 1 ? w[1] : w[0])
        .map(String::toUpperCase)
        .toList();
  }

  private void accept() {
    while (!listener.isClosed()) {
      try {
        Socket s = listener.accept();
        Thread.ofVirtual().start(() -> serve(s));
      } catch (IOException e) {
        return;
      }
    }
  }


  private void serve(Socket raw) {
    Socket s = raw;
    try (raw) {
      if (behaviour == Behaviour.SILENT) {
        Thread.sleep(10_000);
        return;
      }
      InputStream in = s.getInputStream();
      OutputStream out = s.getOutputStream();
      boolean secure = security == Security.IMPLICIT_TLS;
      switch (behaviour) {
        case CLOSES_AT_ONCE -> {
          return;
        }
        case DROPS_MID_GREETING -> {
          out.write("* OK IM".getBytes(StandardCharsets.ISO_8859_1));
          out.flush();
          return;
        }
        case GREETS_WITH_BYE -> {
          say(out, "* BYE going down");
          return;
        }
        default -> {
          // greets
        }
      }
      say(out, protocol == Protocol.SMTP ? "220 fake.example ESMTP ready" : "* OK IMAP ready");
      String line;
      while ((line = readLine(in)) != null) {
        commands.add(line);
        String[] w = line.strip().split("\\s+");
        String tag = protocol == Protocol.IMAP ? w[0] : "";
        String verb = (protocol == Protocol.IMAP && w.length > 1 ? w[1] : w[0]).toUpperCase();
        if (behaviour == Behaviour.ANSWERS_WITH_BYE) {
          say(out, "* BYE going down");
          return;
        }
        if (behaviour == Behaviour.DROPS_MID_ANSWER) {
          say(out, protocol == Protocol.SMTP ? "250-fake.example" : "* CAPABILITY IMAP4rev1");
          return;
        }
        if (protocol == Protocol.SMTP) {
          switch (verb) {
            case "EHLO" -> {
              StringBuilder b = new StringBuilder("250-fake.example Hello");
              if (security == Security.STARTTLS && offerStartTls && !secure) {
                b.append("\r\n250-STARTTLS");
              }
              if (!smtpAuth.isEmpty()
                  && (security != Security.STARTTLS || secure)) {
                b.append("\r\n250-AUTH ").append(smtpAuth);
              }
              b.append("\r\n250 SIZE 1000");
              say(out, b.toString());
            }
            case "STARTTLS" -> {
              say(out, "220 go ahead");
              s = upgrade(s);
              in = s.getInputStream();
              out = s.getOutputStream();
              secure = true;
            }
            case "AUTH" -> {
              String mech = w[1].toUpperCase();
              if (mech.equals("PLAIN")) {
                String given;
                if (w.length > 2) {
                  given = w[2];
                } else {
                  say(out, "334 ");
                  given = readLine(in);
                  commands.add("(plain credentials)");
                }
                say(out, signedIn(plainMatches(given), "535"));
              } else {
                String u;
                if (w.length > 2) {
                  u = w[2];
                } else {
                  say(out, "334 VXNlcm5hbWU6");
                  u = readLine(in);
                }
                say(out, "334 UGFzc3dvcmQ6");
                String p = readLine(in);
                commands.add("(login credentials)");
                say(out, signedIn(b64(USER).equals(u) && b64(PASSWORD).equals(p), "535"));
              }
            }
            case "QUIT" -> {
              say(out, "221 bye");
              return;
            }
            default -> say(out, "502 5.5.2 not here");
          }
        } else {
          switch (verb) {
            case "CAPABILITY" -> {
              StringBuilder b = new StringBuilder("* CAPABILITY IMAP4rev1");
              if (security == Security.STARTTLS && !secure) {
                if (offerStartTls) {
                  b.append(" STARTTLS");
                }
                b.append(" LOGINDISABLED");
              }
              say(out, b + "\r\n" + tag + " OK done");
            }
            case "STARTTLS" -> {
              say(out, tag + " OK begin TLS");
              s = upgrade(s);
              in = s.getInputStream();
              out = s.getOutputStream();
              secure = true;
            }
            case "LOGIN" -> {
              String expect = "\"" + USER + "\" \"" + PASSWORD + "\"";
              boolean ok = line.strip().endsWith(expect) && !refuseSignIn;
              say(
                  out,
                  loginAnswer != null
                      ? tag + " " + loginAnswer
                      : ok
                      ? tag + " OK signed in"
                      : tag + " NO [AUTHENTICATIONFAILED] sign-in refused"
                          + (refusalEchoesPassword ? " for " + PASSWORD : ""));
            }
            case "LIST" ->
                say(out, (folderIsThere ? "* LIST () \"/\" INBOX\r\n" : "") + tag + " OK done");
            case "SELECT" -> say(out, tag + " " + selectAnswer);
            case "EXAMINE" ->
                say(
                    out,
                    "* "
                        + messages
                        + " EXISTS\r\n* 0 RECENT\r\n"
                        + tag
                        + " OK [READ-ONLY] opened");
            case "LOGOUT" -> {
              say(out, "* BYE bye\r\n" + tag + " OK done");
              return;
            }
            default -> say(out, tag + " BAD not here");
          }
        }
      }
    } catch (Exception e) {
      // the client went
    }
  }

  /** A PLAIN sign-in, with or without an authorisation identity, for the user and password. */
  private static boolean plainMatches(String given) {
    try {
      String[] parts = new String(Base64.getDecoder().decode(given), StandardCharsets.UTF_8).split("\0", -1);
      return parts.length >= 3
          && parts[parts.length - 2].equals(USER)
          && parts[parts.length - 1].equals(PASSWORD);
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private String signedIn(boolean ok, String refusal) {
    if (authAnswer != null) {
      return authAnswer;
    }
    if (ok && !refuseSignIn) {
      return "235 2.7.0 signed in";
    }
    return refusal + " 5.7.8 sign-in refused" + (refusalEchoesPassword ? " for " + PASSWORD : "");
  }

  private Socket upgrade(Socket s) throws IOException {
    SSLSocket t =
        (SSLSocket) identity.server().getSocketFactory().createSocket(s, null, s.getPort(), true);
    t.setUseClientMode(false);
    t.startHandshake();
    return t;
  }

  private static void say(OutputStream out, String text) throws IOException {
    out.write((text + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
    out.flush();
  }

  private static String readLine(InputStream in) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    int c;
    while ((c = in.read()) >= 0) {
      if (c == '\n') {
        String s = b.toString(StandardCharsets.ISO_8859_1);
        return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
      }
      b.write(c);
    }
    return null;
  }

  private static String b64(String s) {
    return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
  }

  /** Commands that would send or change something: none may ever arrive. */
  static final Set<String> CHANGING =
      Set.of("MAIL", "RCPT", "DATA", "STORE", "APPEND", "EXPUNGE", "SELECT", "COPY", "MOVE", "DELETE");

  @Override
  public void close() throws IOException {
    listener.close();
  }
}
