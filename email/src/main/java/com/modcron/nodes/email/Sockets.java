// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import javax.net.SocketFactory;
import javax.net.ssl.SSLSocketFactory;

/**
 * The sockets of one connection to a mail server, made through factories this class gives the
 * mail library, so they can all be closed at once from any thread: a stop, or a server that has
 * stopped answering, ends a read that would otherwise wait for ever. TLS goes through the socket
 * factory the node's host gave (checking the server's certificate, or not, as the account says).
 * Each connection also has its own timer for write time limits, on a virtual thread, ended with it.
 */
final class Sockets implements AutoCloseable {
  private final Set<Socket> open = ConcurrentHashMap.newKeySet();
  private final SSLSocketFactory tls;
  private final ScheduledExecutorService writeTimer =
      Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("email-write-timer").factory());
  private volatile boolean closed;

  /** A plain socket factory whose sockets are remembered. */
  final SocketFactory plain =
      new SocketFactory() {
        @Override
        public Socket createSocket() throws IOException {
          return track(new Socket());
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
          return track(new Socket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress local, int localPort)
            throws IOException {
          return track(new Socket(host, port, local, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
          return track(new Socket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort)
            throws IOException {
          return track(new Socket(host, port, local, localPort));
        }
      };

  /** A TLS socket factory: the host's, with the plain socket under each TLS one remembered. */
  final SSLSocketFactory secure;

  Sockets(SSLSocketFactory tls) {
    this.tls = tls;
    this.secure =
        new SSLSocketFactory() {
          @Override
          public String[] getDefaultCipherSuites() {
            return Sockets.this.tls.getDefaultCipherSuites();
          }

          @Override
          public String[] getSupportedCipherSuites() {
            return Sockets.this.tls.getSupportedCipherSuites();
          }

          @Override
          public Socket createSocket(Socket s, String host, int port, boolean autoClose)
              throws IOException {
            track(s);
            return Sockets.this.tls.createSocket(s, host, port, autoClose);
          }

          @Override
          public Socket createSocket() throws IOException {
            return track(Sockets.this.tls.createSocket());
          }

          @Override
          public Socket createSocket(String host, int port) throws IOException {
            return track(Sockets.this.tls.createSocket(host, port));
          }

          @Override
          public Socket createSocket(String host, int port, InetAddress local, int localPort)
              throws IOException {
            return track(Sockets.this.tls.createSocket(host, port, local, localPort));
          }

          @Override
          public Socket createSocket(InetAddress host, int port) throws IOException {
            return track(Sockets.this.tls.createSocket(host, port));
          }

          @Override
          public Socket createSocket(
              InetAddress host, int port, InetAddress local, int localPort) throws IOException {
            return track(Sockets.this.tls.createSocket(host, port, local, localPort));
          }
        };
  }

  /** The timer the mail library uses for write time limits. */
  ScheduledExecutorService writeTimer() {
    return writeTimer;
  }

  private Socket track(Socket s) throws IOException {
    open.add(s);
    if (closed) {
      // closed while connecting: no socket outlives the connection
      quietly(s);
      throw new IOException("The connection was closed");
    }
    return s;
  }

  /** Whether any socket is still open. */
  boolean anyOpen() {
    return open.stream().anyMatch(s -> !s.isClosed());
  }

  /**
   * Closes every socket at once, without a word to the server: a read or write blocked on one
   * fails. Safe from any thread, and to call again.
   */
  @Override
  public void close() {
    closed = true;
    for (Socket s : open) {
      quietly(s);
    }
    open.clear();
    writeTimer.shutdownNow();
  }

  private static void quietly(Socket s) {
    try {
      s.close();
    } catch (IOException | RuntimeException ignored) {
      // closing a socket that has failed
    }
  }
}
