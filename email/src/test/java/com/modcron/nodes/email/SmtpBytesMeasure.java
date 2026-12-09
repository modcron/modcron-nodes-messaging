// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.node.Attachment;
import jakarta.mail.Address;
import jakarta.mail.URLName;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import javax.net.ssl.SSLSocketFactory;
import org.eclipse.angus.mail.smtp.SMTPTransport;

/**
 * Measures what one Send Email connection holds on the heap while it sends, for {@link
 * SendEmail#SMTP_BYTES}: n sends at once of a mail with a 1 MiB attachment (the attachment's bytes
 * shared, as one Modcron message's are), each held in the middle of the mail by a server that has
 * stopped reading, and the growth of the heap after a full collection divided by n; without TLS or
 * with it. Run by {@link ConnectionBytesTest}; prints "per connection: N". Args: the SMTP port,
 * "tls" or "plain".
 */
public final class SmtpBytesMeasure {
  static final byte[] FILE = new byte[1024 * 1024];

  public static void main(String[] args) throws Exception {
    int port = Integer.parseInt(args[0]);
    boolean tls = args[1].equals("tls");
    SSLSocketFactory factory = tls ? ConnectionBytesMeasure.trustAll() : (SSLSocketFactory) SSLSocketFactory.getDefault();
    EmailAccount.Server server =
        new EmailAccount(null, null, null, "127.0.0.1", tls ? "TLS" : "none", port, "", "", null, null, true).smtp();
    int n = 20;
    send(server, factory, 2);
    Thread.sleep(1000);
    long before = ConnectionBytesMeasure.used();
    send(server, factory, n);
    Thread.sleep(2000); // every send has filled the socket's buffers and waits
    long after = ConnectionBytesMeasure.used();
    System.out.println("per connection: " + (after - before) / n);
    System.exit(0); // the sends are still waiting on the server
  }

  static final List<Object> KEEP = new ArrayList<>();

  static void send(EmailAccount.Server server, SSLSocketFactory factory, int n) throws Exception {
    Attachment file = attachment();
    for (int i = 0; i < n; i++) {
      Sockets sockets = new Sockets(factory);
      jakarta.mail.Session session = Sessions.smtp(server, sockets, false, false);
      SMTPTransport t = new SMTPTransport(session, new URLName("smtp", server.host(), server.port(), null, null, null));
      Composing.Mail mail =
          new Composing.Mail(new InternetAddress("ada@example.com"), List.of(new InternetAddress("bob@example.com")),
              List.of(), List.of(), List.of(), "measure " + i, "text", null, List.of(file), List.of());
      MimeMessage msg = Composing.message(mail, Composing.messageId(mail.from()), new Date());
      KEEP.add(List.of(sockets, t, msg));
      Thread.ofVirtual().start(() -> {
        try {
          t.connect();
          t.sendMessage(msg, new Address[] {new InternetAddress("bob@example.com")});
        } catch (Exception stopped) {
          // the JVM ends while it waits
        }
      });
    }
  }

  static Attachment attachment() {
    return new Attachment() {
      @Override public String name() { return "file.bin"; }
      @Override public String contentType() { return "application/octet-stream"; }
      @Override public long size() { return FILE.length; }
      @Override public String checksum() { return ""; }
      @Override public InputStream openStream() { return new ByteArrayInputStream(FILE); }
      @Override public ByteBuffer asReadOnlyBuffer() { return ByteBuffer.wrap(FILE).asReadOnlyBuffer(); }
      @Override public byte[] copyBytes() { return FILE.clone(); }
      @Override public byte[] bytesDoNotModify() { return FILE; }
    };
  }
}
