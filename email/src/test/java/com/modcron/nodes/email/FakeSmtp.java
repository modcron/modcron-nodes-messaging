// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A scripted SMTP server on loopback for what the test mail server cannot do: refuse some
 * recipients, refuse a mail, or lose the connection just after a mail was sent and before it
 * answers (did the server take it?). It counts each mail whose end it read.
 */
final class FakeSmtp implements AutoCloseable {
  private final ServerSocket listener;
  /** Recipients answered 550. */
  volatile Set<String> refuse = Set.of();
  /** The answer to the end of a mail; null to close the connection without one. */
  volatile String afterData = "250 2.0.0 Ok: queued as FAKE1";
  /** What EHLO offers besides the defaults. */
  volatile List<String> offers = List.of("8BITMIME", "AUTH PLAIN LOGIN");
  final AtomicInteger mails = new AtomicInteger();
  final AtomicInteger connections = new AtomicInteger();
  final List<String> commands = new CopyOnWriteArrayList<>();

  /** While on, a mail's body is not read: the sender stays in the middle of sending it. */
  volatile boolean stall;

  FakeSmtp() throws IOException {
    this(false);
  }

  /** With TLS from the start (the test mail server's self-signed certificate), or plain. */
  FakeSmtp(boolean tls) throws IOException {
    listener =
        tls
            ? ((javax.net.ssl.SSLServerSocketFactory) com.icegreen.greenmail.util.DummySSLServerSocketFactory.getDefault())
                .createServerSocket(0, 50, InetAddress.getLoopbackAddress())
            : new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    Thread.ofVirtual().start(this::accept);
  }

  int port() {
    return listener.getLocalPort();
  }

  private void accept() {
    while (!listener.isClosed()) {
      try {
        Socket s = listener.accept();
        connections.incrementAndGet();
        Thread.ofVirtual().start(() -> serve(s));
      } catch (IOException e) {
        return;
      }
    }
  }

  private void serve(Socket s) {
    try (s;
        BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1));
        OutputStream out = s.getOutputStream()) {
      say(out, "220 fake.example ESMTP");
      String line;
      while ((line = in.readLine()) != null) {
        commands.add(line);
        String u = line.toUpperCase();
        if (u.startsWith("EHLO")) {
          StringBuilder b = new StringBuilder("250-fake.example\r\n");
          for (String o : offers) b.append("250-").append(o).append("\r\n");
          b.append("250 SIZE 100000000");
          say(out, b.toString());
        } else if (u.startsWith("AUTH")) {
          say(out, "235 2.7.0 ok");
        } else if (u.startsWith("MAIL FROM")) {
          say(out, "250 2.1.0 ok");
        } else if (u.startsWith("RCPT TO")) {
          String addr = line.substring(line.indexOf('<') + 1, line.indexOf('>'));
          say(out, refuse.contains(addr) ? "550 5.1.1 <" + addr + ">: no such user" : "250 2.1.5 ok");
        } else if (u.startsWith("DATA")) {
          say(out, "354 go ahead");
          while (stall) {
            try {
              Thread.sleep(50);
            } catch (InterruptedException e) {
              return;
            }
          }
          String d;
          while ((d = in.readLine()) != null && !d.equals(".")) {
            // the mail
          }
          mails.incrementAndGet();
          if (afterData == null) {
            return; // the connection is lost before the answer
          }
          say(out, afterData);
        } else if (u.startsWith("QUIT")) {
          say(out, "221 bye");
          return;
        } else if (u.startsWith("RSET") || u.startsWith("NOOP")) {
          say(out, "250 ok");
        } else {
          say(out, "502 5.5.2 not here");
        }
      }
    } catch (IOException e) {
      // the client went
    }
  }

  private static void say(OutputStream out, String text) throws IOException {
    out.write((text + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
    out.flush();
  }

  @Override
  public void close() throws IOException {
    listener.close();
  }
}
