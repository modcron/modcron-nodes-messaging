// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * One short conversation with a mail server, line by line, for the account's "Test" action. Every
 * wait ends by one deadline for the whole conversation, a line is read up to a fixed length, and
 * the socket is closed with the conversation. It sends only what the caller writes.
 */
final class Dialogue implements AutoCloseable {
  /** The most bytes of one line read. */
  static final int MAX_LINE_BYTES = 8 * 1024;

  /** The server did not answer in time. */
  static final class Silent extends IOException {
    private static final long serialVersionUID = 1L;

    Silent() {
      super("no answer in time");
    }
  }

  /** The server closed the connection while it was being waited on. */
  static final class Closed extends IOException {
    private static final long serialVersionUID = 1L;

    Closed() {
      super("closed by the server");
    }
  }

  /** The server sent a line longer than {@link #MAX_LINE_BYTES}. */
  static final class TooLong extends IOException {
    private static final long serialVersionUID = 1L;

    TooLong() {
      super("a line too long");
    }
  }

  private final String host;
  private final int port;
  private final long deadline;
  private Socket socket;
  private InputStream in;
  private OutputStream out;

  /** Connects, within the deadline. */
  Dialogue(String host, int port, Duration total) throws IOException {
    this.host = host;
    this.port = port;
    this.deadline = System.nanoTime() + total.toNanos();
    Socket s = new Socket();
    try {
      s.connect(new InetSocketAddress(host, port), (int) remainingMillis());
      attach(s);
    } catch (SocketTimeoutException e) {
      closeQuietly(s);
      throw new Silent();
    } catch (IOException | RuntimeException e) {
      closeQuietly(s);
      throw e;
    }
  }

  private void attach(Socket s) throws IOException {
    this.socket = s;
    this.in = new BufferedInputStream(s.getInputStream(), 4096);
    this.out = s.getOutputStream();
  }

  private long remainingMillis() throws Silent {
    long ms = (deadline - System.nanoTime()) / 1_000_000L;
    if (ms < 1) {
      throw new Silent();
    }
    return Math.min(ms, Integer.MAX_VALUE);
  }

  /** Speaks TLS on the open connection (from its start, or after STARTTLS); {@code checkName}
   * checks that the certificate is for the host (off only for an account set not to check). */
  void secure(SSLSocketFactory factory, boolean checkName) throws IOException {
    SSLSocket tls = (SSLSocket) factory.createSocket(socket, host, port, true);
    if (checkName) {
      SSLParameters p = tls.getSSLParameters();
      p.setEndpointIdentificationAlgorithm("HTTPS");
      tls.setSSLParameters(p);
    }
    this.socket = tls;
    try {
      tls.setSoTimeout((int) remainingMillis());
      tls.startHandshake();
    } catch (SocketTimeoutException e) {
      throw new Silent();
    }
    attach(tls);
  }

  /** One line, without its end. */
  String readLine() throws IOException {
    ByteArrayOutputStream line = new ByteArrayOutputStream(80);
    while (true) {
      int b;
      try {
        socket.setSoTimeout((int) remainingMillis());
        b = in.read();
      } catch (SocketTimeoutException e) {
        throw new Silent();
      } catch (java.net.SocketException e) {
        throw new Closed();
      }
      if (b < 0) {
        throw new Closed();
      }
      if (b == '\n') {
        break;
      }
      if (line.size() >= MAX_LINE_BYTES) {
        throw new TooLong();
      }
      line.write(b);
    }
    String s = line.toString(StandardCharsets.ISO_8859_1);
    return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
  }

  void send(String line) throws IOException {
    try {
      socket.setSoTimeout((int) remainingMillis());
      out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
      out.flush();
    } catch (java.net.SocketException e) {
      throw new Closed();
    }
  }

  @Override
  public void close() {
    closeQuietly(socket);
  }

  private static void closeQuietly(Socket s) {
    if (s != null) {
      try {
        s.close();
      } catch (IOException e) {
        // closing: nothing more to do
      }
    }
  }
}
