// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A TCP relay between the node and the test mail server, on loopback, that a test can break: drop
 * every connection at once, cut one after so many bytes from the server (a drop mid-fetch), go
 * silent (forward nothing, close nothing: a connection that died without a word), or refuse new
 * connections.
 */
final class Cutter implements AutoCloseable {
  private final ServerSocket listener;
  private final int target;
  private final Set<Socket> open = ConcurrentHashMap.newKeySet();
  private volatile boolean silent;
  private volatile boolean refusing;
  private volatile boolean unannounced;
  /** The IDLE commands that have come from the node. */
  final AtomicInteger idles = new AtomicInteger();
  /** Bytes from the server after which a connection is cut, once; -1 for none. */
  private final AtomicLong cutAfter = new AtomicLong(-1);
  final AtomicInteger connections = new AtomicInteger();
  final AtomicInteger cuts = new AtomicInteger();

  Cutter(int target) throws IOException {
    this.target = target;
    this.listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    Thread.ofVirtual().name("cutter").start(this::accept);
  }

  int port() {
    return listener.getLocalPort();
  }

  /** Drops every open connection now. */
  void drop() {
    for (Socket s : open) {
      quietly(s);
    }
    open.clear();
  }

  /** The next connection is cut after this many bytes from the server (once). */
  void cutAfter(long bytes) {
    cutAfter.set(bytes);
  }

  /** Forwards nothing either way and closes nothing, while on. */
  void silent(boolean on) {
    silent = on;
  }

  /**
   * While on, an IMAP server's word of new mail (plain text only) is held back until the node ends
   * its IDLE: a server that does not announce what lands as the IDLE begins.
   */
  void unannounced(boolean on) {
    unannounced = on;
  }

  /** Closes new connections at once, while on. */
  void refusing(boolean on) {
    refusing = on;
  }

  private void accept() {
    while (!listener.isClosed()) {
      try {
        Socket client = listener.accept();
        if (refusing) {
          quietly(client);
          continue;
        }
        Socket server = new Socket(InetAddress.getLoopbackAddress(), target);
        connections.incrementAndGet();
        open.add(client);
        open.add(server);
        long cut = cutAfter.getAndSet(-1);
        StringBuilder held = new StringBuilder();
        Thread.ofVirtual().start(() -> pump(client, server, -1, held, true));
        Thread.ofVirtual().start(() -> pump(server, client, cut, held, false));
      } catch (IOException e) {
        // closed, or the server is down: the client sees its connection closed
      }
    }
  }

  /**
   * The bytes to forward from the server in place of these: word of new mail is kept in {@code
   * held} while {@link #unannounced}, and goes out ahead of what the server says once the node has
   * ended its IDLE.
   */
  private byte[] announce(String said, StringBuilder held) {
    StringBuilder out = new StringBuilder();
    synchronized (held) {
      for (String line : said.split("(?<=\n)")) {
        if (unannounced && line.matches("\\* [0-9]+ (EXISTS|RECENT)\r\n")) {
          held.append(line);
        } else {
          out.append(line);
        }
      }
    }
    return out.toString().getBytes(StandardCharsets.ISO_8859_1);
  }

  private void pump(Socket from, Socket to, long cut, StringBuilder held, boolean fromNode) {
    byte[] buf = new byte[8192];
    long passed = 0;
    try (InputStream in = from.getInputStream(); OutputStream out = to.getOutputStream()) {
      while (true) {
        int n = in.read(buf);
        if (n < 0) {
          break;
        }
        while (silent) {
          Thread.sleep(10);
        }
        String text = new String(buf, 0, n, StandardCharsets.ISO_8859_1);
        if (fromNode) {
          if (text.matches("(?s).*\\sIDLE\r\n")) {
            idles.incrementAndGet();
          }
          if (text.equals("DONE\r\n")) {
            synchronized (held) {
              from.getOutputStream().write(held.toString().getBytes(StandardCharsets.ISO_8859_1));
              held.setLength(0);
            }
          }
        }
        if (cut >= 0 && passed + n > cut) {
          int part = (int) Math.max(0, cut - passed);
          out.write(buf, 0, part);
          out.flush();
          cuts.incrementAndGet();
          break;
        }
        if (!fromNode && unannounced) {
          out.write(announce(text, held));
        } else {
          out.write(buf, 0, n);
        }
        out.flush();
        passed += n;
      }
    } catch (IOException | InterruptedException e) {
      // one side closed
    } finally {
      quietly(from);
      quietly(to);
      open.remove(from);
      open.remove(to);
    }
  }

  private static void quietly(Socket s) {
    try {
      s.close();
    } catch (IOException ignored) {
      // closing
    }
  }

  @Override
  public void close() {
    try {
      listener.close();
    } catch (IOException ignored) {
      // closing
    }
    drop();
  }
}
