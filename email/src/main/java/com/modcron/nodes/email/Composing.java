// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.node.Attachment;
import com.modcron.node.NodeError;
import jakarta.activation.DataHandler;
import jakarta.activation.DataSource;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.internet.MimeUtility;
import jakarta.mail.util.ByteArrayDataSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An email, put together: addresses parsed and checked, the text and HTML as UTF-8, attachments
 * streamed from the Modcron message's attachments as the mail is written (no second copy), and a
 * Message-ID of its own, known before it is sent. Parts are written without the mail library's
 * content handlers, so it works the same wherever the plugin is loaded.
 */
final class Composing {
  private Composing() {}

  static final JsonMapper JSON = JsonMapper.builder().build();

  /** The most recipients of one email (To, Cc and Bcc together). */
  static final int MOST_RECIPIENTS = 500;

  /** Header fields the node sets itself: a header row may not set them. */
  static final Set<String> OWN_HEADERS =
      Set.of(
          "from", "sender", "to", "cc", "bcc", "reply-to", "subject", "date", "message-id",
          "mime-version", "content-type", "content-transfer-encoding", "content-disposition",
          "content-id");

  private static final Session WRITING = Session.getInstance(new Properties());

  /** One email to send. */
  record Mail(
      InternetAddress from,
      List<InternetAddress> to,
      List<InternetAddress> cc,
      List<InternetAddress> bcc,
      List<InternetAddress> replyTo,
      String subject,
      String text,
      String html,
      List<Attachment> attachments,
      List<String[]> headers) {

    List<InternetAddress> recipients() {
      List<InternetAddress> all = new ArrayList<>(to);
      all.addAll(cc);
      all.addAll(bcc);
      return all;
    }
  }

  /**
   * Addresses from a field: "ada@example.com, Bob <bob@example.com>" (commas or semicolons), or a
   * JSON list of addresses or of {address, name}, as Mail In gives them.
   *
   * @param what the field, for words
   */
  static List<InternetAddress> addresses(String text, String what) throws NodeError {
    List<InternetAddress> out = new ArrayList<>();
    String t = text == null ? "" : text.strip();
    if (t.isEmpty()) {
      return out;
    }
    if (t.startsWith("[") || t.startsWith("{")) {
      JsonNode j;
      try {
        j = JSON.readTree(t);
      } catch (RuntimeException e) {
        throw new NodeError(what + " is neither addresses nor a JSON list of them: '" + Support.cut(t, 60) + "'");
      }
      for (JsonNode n : j.isArray() ? j : List.of(j)) {
        if (n.isString()) {
          out.addAll(addresses(n.asString(), what));
        } else if (n.isObject() && n.hasNonNull("address")) {
          String name = n.path("name").isString() ? n.path("name").asString() : null;
          out.add(one(n.path("address").asString(), name, what));
        } else {
          throw new NodeError(what + " holds something that is not an address: " + Support.cut(n.toString(), 60));
        }
      }
      return out;
    }
    if (t.indexOf('\r') >= 0 || t.indexOf('\n') >= 0) {
      t = t.replaceAll("[\\r\\n]+", ",");
    }
    InternetAddress[] parsed;
    try {
      parsed = InternetAddress.parse(semicolons(t), true);
    } catch (AddressException e) {
      throw new NodeError(what + ": '" + Support.cut(t, 80) + "' is not an email address or a list of them (" + e.getMessage() + ")");
    }
    for (InternetAddress a : parsed) {
      out.add(checked(a, what));
    }
    return out;
  }

  /** Semicolons between addresses as commas, outside quotes and angle brackets. */
  static String semicolons(String s) {
    StringBuilder b = new StringBuilder(s.length());
    boolean quoted = false;
    int angle = 0;
    for (int i = 0; i < s.length(); i++) {
      char ch = s.charAt(i);
      if (ch == '"' && (i == 0 || s.charAt(i - 1) != '\\')) quoted = !quoted;
      else if (!quoted && ch == '<') angle++;
      else if (!quoted && ch == '>' && angle > 0) angle--;
      b.append(ch == ';' && !quoted && angle == 0 ? ',' : ch);
    }
    return b.toString();
  }

  static InternetAddress one(String address, String name, String what) throws NodeError {
    String a = address == null ? "" : address.strip();
    try {
      InternetAddress ia = new InternetAddress(a, true);
      if (name != null && !name.isBlank()) {
        ia.setPersonal(name.strip(), StandardCharsets.UTF_8.name());
      }
      return checked(ia, what);
    } catch (AddressException | UnsupportedEncodingException e) {
      throw new NodeError(what + ": '" + Support.cut(a, 80) + "' is not an email address");
    }
  }

  private static InternetAddress checked(InternetAddress a, String what) throws NodeError {
    String addr = a.getAddress();
    if (addr == null || addr.indexOf('@') <= 0 || addr.endsWith("@") || a.isGroup()) {
      throw new NodeError(what + ": '" + Support.cut(String.valueOf(a), 80) + "' is not an email address (user@domain)");
    }
    return a;
  }

  /**
   * The email as a MIME message: text/plain, text/html, both as multipart/alternative, and with
   * attachments as multipart/mixed.
   */
  static MimeMessage message(Mail m, String messageId, Date date) throws MessagingException {
    MimeMessage msg = new Fixed(WRITING, messageId);
    msg.setFrom(m.from());
    if (!m.to().isEmpty()) msg.setRecipients(jakarta.mail.Message.RecipientType.TO, m.to().toArray(new InternetAddress[0]));
    if (!m.cc().isEmpty()) msg.setRecipients(jakarta.mail.Message.RecipientType.CC, m.cc().toArray(new InternetAddress[0]));
    // Bcc is never written into the mail: its addresses are recipients of the envelope only
    if (!m.replyTo().isEmpty()) msg.setReplyTo(m.replyTo().toArray(new InternetAddress[0]));
    msg.setSubject(m.subject().replaceAll("[\\r\\n]+", " "), StandardCharsets.UTF_8.name());
    msg.setSentDate(date);
    for (String[] h : m.headers()) {
      msg.addHeader(h[0], fold(h[0], h[1]));
    }
    MimeBodyPart body = body(m.text(), m.html());
    if (m.attachments().isEmpty()) {
      copy(body, msg);
    } else {
      MimeMultipart mixed = new MimeMultipart("mixed");
      mixed.addBodyPart(body);
      for (Attachment a : m.attachments()) {
        MimeBodyPart part = new MimeBodyPart();
        String name = PartName.clean(a.name());
        part.setDataHandler(new DataHandler(new AttachmentSource(a, name)));
        part.setFileName(name);
        part.setDisposition(MimeBodyPart.ATTACHMENT);
        mixed.addBodyPart(part);
      }
      msg.setDataHandler(new Parts(mixed));
    }
    msg.saveChanges();
    return msg;
  }

  /** A header field's value folded and, outside plain ASCII, encoded. */
  static String fold(String name, String value) {
    try {
      return MimeUtility.fold(name.length() + 2, MimeUtility.encodeText(value, StandardCharsets.UTF_8.name(), null));
    } catch (UnsupportedEncodingException e) {
      return value;
    }
  }

  private static MimeBodyPart body(String text, String html) throws MessagingException {
    boolean hasText = text != null && !text.isEmpty();
    boolean hasHtml = html != null && !html.isEmpty();
    if (hasText && hasHtml) {
      MimeMultipart alt = new MimeMultipart("alternative");
      alt.addBodyPart(textPart(text, "plain"));
      alt.addBodyPart(textPart(html, "html"));
      MimeBodyPart p = new MimeBodyPart();
      p.setDataHandler(new Parts(alt));
      return p;
    }
    return hasHtml ? textPart(html, "html") : textPart(hasText ? text : "", "plain");
  }

  private static MimeBodyPart textPart(String text, String subtype) throws MessagingException {
    MimeBodyPart p = new MimeBodyPart();
    String type = "text/" + subtype + "; charset=UTF-8";
    p.setDataHandler(new DataHandler(new ByteArrayDataSource(text.getBytes(StandardCharsets.UTF_8), type)));
    p.setHeader("Content-Type", type);
    return p;
  }

  /** The single body part's content and type as the message's own. */
  private static void copy(MimeBodyPart part, MimeMessage msg) throws MessagingException {
    msg.setDataHandler(part.getDataHandler());
    String type = part.getHeader("Content-Type", null);
    if (type != null) {
      msg.setHeader("Content-Type", type);
    }
  }

  /** A MimeMessage whose Message-ID is the one given, not one the library makes up. */
  private static final class Fixed extends MimeMessage {
    private final String id;

    Fixed(Session s, String id) {
      super(s);
      this.id = id;
    }

    @Override
    protected void updateMessageID() throws MessagingException {
      setHeader("Message-ID", id);
    }
  }

  /** A multipart as a part's content, written by itself (no content handler needed). */
  static final class Parts extends DataHandler {
    private final Multipart mp;

    Parts(Multipart mp) {
      super(mp, mp.getContentType());
      this.mp = mp;
    }

    @Override
    public Object getContent() {
      return mp;
    }

    @Override
    public void writeTo(OutputStream os) throws IOException {
      try {
        mp.writeTo(os);
      } catch (MessagingException e) {
        throw new IOException(e.getMessage(), e);
      }
    }
  }

  /** A Modcron attachment as the content of a part: read as it is written, never copied. */
  record AttachmentSource(Attachment a, String partName) implements DataSource {
    @Override
    public InputStream getInputStream() {
      return a.openStream();
    }

    @Override
    public OutputStream getOutputStream() throws IOException {
      throw new IOException("read only");
    }

    @Override
    public String getContentType() {
      String t = a.contentType();
      return t == null || t.isBlank() ? "application/octet-stream" : t;
    }

    @Override
    public String getName() {
      return partName;
    }
  }

  /** A Message-ID of our own: a random part at the sender's domain. */
  static String messageId(InternetAddress from) {
    String addr = from.getAddress();
    String domain = addr.substring(addr.lastIndexOf('@') + 1).toLowerCase(Locale.ROOT);
    if (!domain.matches("[a-z0-9.-]+")) {
      domain = "modcron.invalid";
    }
    return "<" + UUID.randomUUID() + "@" + domain + ">";
  }

  /** How many bytes the email is when written, counted without keeping it. */
  static long size(MimeMessage msg) throws MessagingException, IOException {
    long[] n = {0};
    msg.writeTo(
        new OutputStream() {
          @Override
          public void write(int b) {
            n[0]++;
          }

          @Override
          public void write(byte[] b, int off, int len) {
            n[0] += len;
          }
        });
    return n[0];
  }
}
