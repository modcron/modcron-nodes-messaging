// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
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
        Thread.ofVirtual().start(() -> pump(client, server, -1));
        Thread.ofVirtual().start(() -> pump(server, client, cut));
      } catch (IOException e) {
        // closed, or the server is down: the client sees its connection closed
      }
    }
  }

  private void pump(Socket from, Socket to, long cut) {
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
        if (cut >= 0 && passed + n > cut) {
          int part = (int) Math.max(0, cut - passed);
          out.write(buf, 0, part);
          out.flush();
          cuts.incrementAndGet();
          break;
        }
        out.write(buf, 0, n);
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
