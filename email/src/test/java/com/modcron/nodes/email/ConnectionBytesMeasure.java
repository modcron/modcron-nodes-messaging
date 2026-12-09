// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.eclipse.angus.mail.imap.IMAPInputStream;

/**
 * Measures what one Mail In connection holds on the heap, for {@link MailIn#IMAP_BYTES}: opens
 * connections as Mail In does, all waiting in IDLE, or all in the middle of fetching a mail (one
 * chunk read, the stream held open), and divides the growth of the heap after a full
 * collection; without TLS or with it. Run by {@link ConnectionBytesTest}; prints "per connection:
 * N". Args: the IMAP port, "tls" or "plain", the user, "idle" or "fetch".
 */
public final class ConnectionBytesMeasure {
  public static void main(String[] args) throws Exception {
    int port = Integer.parseInt(args[0]);
    boolean tls = args[1].equals("tls");
    String user = args[2];
    String mode = args.length > 3 ? args[3] : "idle";
    EmailAccount a =
        new EmailAccount("127.0.0.1", tls ? "TLS" : "none", port, null, null, null, user, TestMail.PASSWORD, null, null, tls);
    SSLSocketFactory factory = tls ? trustAll() : (SSLSocketFactory) SSLSocketFactory.getDefault();
    int n = 20;
    // warm up: classes loaded, before the first figure
    hold(a, factory, 2, mode).forEach(Mailbox::close);
    Thread.sleep(500);
    long before = used();
    List<Mailbox> held = hold(a, factory, n, mode);
    Thread.sleep(500);
    long after = used();
    System.out.println("per connection: " + (after - before) / n);
    held.forEach(Mailbox::close);
  }

  /** n connections, each waiting in IDLE, or each with a fetch half done. */
  static List<Mailbox> hold(EmailAccount a, SSLSocketFactory factory, int n, String mode) throws Exception {
    List<Mailbox> out = new ArrayList<>();
    List<InputStream> fetching = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      Mailbox mb = Mailbox.open(a, "INBOX", true, null, factory);
      out.add(mb);
      if (mode.equals("idle")) {
        Thread.ofVirtual().start(() -> {
          try {
            mb.idle();
          } catch (Exception closed) {
            // closed at the end
          }
        });
      } else {
        Mailbox.Info info = mb.info(mb.uidsAfter(0, 1)).getFirst();
        InputStream in = new IMAPInputStream(info.m(), null, -1, true);
        in.read(); // one chunk fetched and held
        fetching.add(in);
      }
    }
    KEEP.add(fetching);
    return out;
  }

  static final List<Object> KEEP = new ArrayList<>();

  static SSLSocketFactory trustAll() throws Exception {
    SSLContext c = SSLContext.getInstance("TLS");
    c.init(null, new TrustManager[] {new X509TrustManager() {
      @Override public void checkClientTrusted(X509Certificate[] chain, String type) {}
      @Override public void checkServerTrusted(X509Certificate[] chain, String type) {}
      @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }}, null);
    return c.getSocketFactory();
  }

  static long used() throws InterruptedException {
    for (int i = 0; i < 4; i++) {
      System.gc();
      Thread.sleep(100);
    }
    return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
  }
}
