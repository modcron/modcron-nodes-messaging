// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.node.Attachment;
import com.modcron.node.MemoryLease;
import jakarta.mail.Header;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.InternetHeaders;
import jakarta.mail.internet.MailDateFormat;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.internet.MimePart;
import jakarta.mail.internet.MimePartDataSource;
import jakarta.mail.internet.MimeUtility;
import jakarta.mail.util.SharedByteArrayInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A mail, as Mail In gives it: its header fields, its text and HTML, and its attachments, each
 * read straight from the mail's own bytes (the parts share them; nothing is copied but what is
 * decoded). Parts are read without the mail library's content handlers, so it works the same
 * wherever the plugin is loaded.
 */
final class Reading {
  private Reading() {}

  /** The most header bytes kept in {@code headers}; the rest is left out and said so. */
  static final int MOST_HEADER_BYTES = 64 * 1024;

  /** The deepest nesting of parts read. */
  static final int MOST_DEPTH = 20;

  /** The most parts read in one mail. */
  static final int MOST_PARTS = 500;

  private static final Session PARSING = Session.getInstance(new Properties());

  /**
   * Reading a mail needs more working memory than this server has at all: it can never be read
   * whole here, however long it waits.
   */
  static final class TooLarge extends Exception {
    private static final long serialVersionUID = 1L;
    final long needed;

    TooLarge(long needed) {
      super(null, null, false, false);
      this.needed = needed;
    }
  }

  /** What a mail came to: the payload and the attachments for the Modcron message. */
  record Read(ObjectNode payload, List<Attachment> attachments) {}

  /** Reads the header fields any mail has into the payload. */
  interface Headers {
    String[] get(String name) throws MessagingException;

    Enumeration<Header> all() throws MessagingException;
  }

  /**
   * A whole mail.
   *
   * @param keepAttachments false to list the attachments only (name, type, size)
   * @param lease the working memory for what is decoded; grown before each part is read
   * @param held what the lease holds for this mail already (its bytes)
   * @param share the server's working memory, or 0 if it is not counted
   * @throws TooLarge if reading it needs more than the server's working memory
   */
  static Read whole(byte[] raw, boolean keepAttachments, MemoryLease lease, long held, long share)
      throws MessagingException, IOException, TooLarge {
    MimeMessage m = new MimeMessage(PARSING, new SharedByteArrayInputStream(raw));
    ObjectNode p = Support.F.objectNode();
    headerFields(p, headersOf(m));
    Body body = new Body(keepAttachments, lease, held, share);
    body.walk(m, 0);
    p.put("text", body.text == null ? null : body.text.toString());
    p.put("html", body.html);
    p.set("attachments", body.listed);
    if (body.partsLeftOut > 0) {
      p.put(
          "partsLeftOut",
          body.partsLeftOut
              + " parts were not read: a mail is read to "
              + MOST_PARTS
              + " parts, nested at most "
              + MOST_DEPTH
              + " deep");
    }
    return new Read(p, body.kept);
  }

  /** The header of a mail whose body was not read: its fields only. */
  static ObjectNode header(byte[] header) throws MessagingException {
    InternetHeaders h = new InternetHeaders(new ByteArrayInputStream(header));
    ObjectNode p = Support.F.objectNode();
    headerFields(
        p,
        new Headers() {
          @Override
          public String[] get(String name) {
            return h.getHeader(name);
          }

          @Override
          public Enumeration<Header> all() {
            return h.getAllHeaders();
          }
        });
    p.putNull("text");
    p.putNull("html");
    p.putArray("attachments");
    return p;
  }

  private static Headers headersOf(MimeMessage m) {
    return new Headers() {
      @Override
      public String[] get(String name) throws MessagingException {
        return m.getHeader(name);
      }

      @Override
      public Enumeration<Header> all() throws MessagingException {
        return m.getAllHeaders();
      }
    };
  }

  private static void headerFields(ObjectNode p, Headers h) throws MessagingException {
    p.put("messageId", first(h, "Message-ID"));
    String subject = first(h, "Subject");
    p.put("subject", subject == null ? null : decode(unfold(subject)));
    ArrayNode from = addresses(first(h, "From"));
    p.set("from", from.isEmpty() ? Support.F.nullNode() : from.get(0));
    p.set("to", addresses(joined(h, "To")));
    p.set("cc", addresses(joined(h, "Cc")));
    p.set("replyTo", addresses(joined(h, "Reply-To")));
    p.put("date", date(first(h, "Date")));
    p.put("inReplyTo", first(h, "In-Reply-To") == null ? null : unfold(first(h, "In-Reply-To")));
    p.put("references", first(h, "References") == null ? null : unfold(first(h, "References")));
    ObjectNode all = Support.F.objectNode();
    long bytes = 0;
    boolean cut = false;
    for (Enumeration<Header> e = h.all(); e.hasMoreElements(); ) {
      Header x = e.nextElement();
      String name = x.getName().toLowerCase(Locale.ROOT);
      String value = x.getValue() == null ? "" : unfold(x.getValue());
      bytes += name.length() + value.length();
      if (bytes > MOST_HEADER_BYTES) {
        cut = true;
        break;
      }
      ArrayNode values = all.has(name) ? (ArrayNode) all.get(name) : all.putArray(name);
      values.add(value);
    }
    p.set("headers", all);
    if (cut) {
      p.put("headersCut", true);
    }
  }

  private static String first(Headers h, String name) throws MessagingException {
    String[] v = h.get(name);
    return v == null || v.length == 0 ? null : v[0].strip();
  }

  private static String joined(Headers h, String name) throws MessagingException {
    String[] v = h.get(name);
    return v == null || v.length == 0 ? null : String.join(",", v);
  }

  static String unfold(String s) {
    return MimeUtility.unfold(s).strip();
  }

  static String decode(String s) {
    try {
      return MimeUtility.decodeText(s);
    } catch (IOException | RuntimeException e) {
      return s; // not decodable: as it came
    }
  }

  /** Addresses as {address, name}; a header that is not one keeps its words as the address. */
  static ArrayNode addresses(String header) {
    ArrayNode out = Support.F.arrayNode();
    if (header == null || header.isBlank()) {
      return out;
    }
    try {
      for (InternetAddress a : InternetAddress.parseHeader(unfold(header), false)) {
        ObjectNode o = out.addObject();
        o.put("address", a.getAddress());
        o.put("name", a.getPersonal());
      }
    } catch (Exception e) {
      out.addObject().put("address", decode(unfold(header))).putNull("name");
    }
    return out;
  }

  /** The Date header as an ISO time, or null if it is missing or not a date. */
  static String date(String header) {
    if (header == null) {
      return null;
    }
    try {
      Date d = new MailDateFormat().parse(unfold(header));
      return d == null ? null : d.toInstant().toString();
    } catch (ParseException | RuntimeException e) {
      return null;
    }
  }

  /** The parts of a mail: its text, its HTML and its attachments. */
  private static final class Body {
    final boolean keep;
    final MemoryLease lease;
    final long share;
    long held;
    StringBuilder text;
    String html;
    final ArrayNode listed = Support.F.arrayNode();
    final List<Attachment> kept = new ArrayList<>();
    final Set<String> names = new HashSet<>();
    int parts;
    int partsLeftOut;

    Body(boolean keep, MemoryLease lease, long held, long share) {
      this.keep = keep;
      this.lease = lease;
      this.held = held;
      this.share = share;
    }

    /**
     * More working memory for what is decoded next. What this mail holds is counted here, also
     * what has left the lease as an attachment: it is in memory until the mail is emitted.
     */
    private void grow(long n) throws TooLarge {
      if (share > 0 && held + n > share) {
        throw new TooLarge(held + n);
      }
      lease.grow(n);
      held += n;
    }

    void walk(MimePart part, int depth) throws MessagingException, IOException, TooLarge {
      if (depth > MOST_DEPTH || parts >= MOST_PARTS) {
        partsLeftOut++;
        return;
      }
      parts++;
      if (part.isMimeType("multipart/*")) {
        MimeMultipart mp = new MimeMultipart(new MimePartDataSource(part));
        for (int i = 0; i < mp.getCount(); i++) {
          walk((MimePart) mp.getBodyPart(i), depth + 1);
        }
        return;
      }
      String disposition = part.getDisposition();
      boolean attached = Part.ATTACHMENT.equalsIgnoreCase(disposition);
      if (!attached && part.isMimeType("text/plain")) {
        String t = text(part);
        if (text == null) {
          text = new StringBuilder(t);
        } else {
          text.append("\n").append(t);
        }
        return;
      }
      if (!attached && html == null && part.isMimeType("text/html")) {
        html = text(part);
        return;
      }
      attachment(part, disposition);
    }

    private String text(MimePart part) throws MessagingException, IOException, TooLarge {
      long size = decoded(part);
      // the decoded bytes, and the text made of them (two bytes a character outside Latin-1)
      grow(3L * size + 1024);
      try (InputStream in = part.getInputStream()) {
        byte[] b = in.readAllBytes();
        // lines end in CRLF on the wire; in a payload they end in a line feed
        return new String(b, charset(part)).replace("\r\n", "\n");
      }
    }

    private void attachment(MimePart part, String disposition)
        throws MessagingException, IOException, TooLarge {
      int n = listed.size() + 1;
      String type = baseType(part);
      String own = name(part, type, n);
      String name = unique(own, names);
      ObjectNode a = listed.addObject();
      a.put("name", name);
      if (!name.equals(own)) {
        a.put("originalName", own);
      }
      a.put("contentType", type);
      a.put("inline", Part.INLINE.equalsIgnoreCase(disposition) || part.getContentID() != null);
      String cid = part.getContentID();
      if (cid != null) {
        a.put("contentId", cid.strip().replaceAll("^<|>$", ""));
      }
      if (!keep) {
        try (InputStream in = part.getInputStream()) {
          a.put("size", in.transferTo(java.io.OutputStream.nullOutputStream()));
        }
        return;
      }
      grow(decoded(part) + 1024L);
      byte[] bytes = bytes(part);
      a.put("size", bytes.length);
      a.put("attachment", name);
      kept.add(lease.attachment(name, type, bytes));
    }
  }

  /** Above this, a part is decoded twice: once to count its bytes, then into an array of that size. */
  static final int COUNT_FIRST = 256 * 1024;

  /**
   * A part's decoded bytes in an array of their size: a large part is counted first (the mail is
   * in memory, so decoding it twice costs time only), so it is never held twice while it grows.
   */
  static byte[] bytes(MimePart part) throws MessagingException, IOException {
    if (decoded(part) <= COUNT_FIRST) {
      try (InputStream in = part.getInputStream()) {
        return in.readAllBytes();
      }
    }
    long n;
    try (InputStream in = part.getInputStream()) {
      n = in.transferTo(java.io.OutputStream.nullOutputStream());
    }
    if (n > Integer.MAX_VALUE - 16) {
      throw new IOException("A part of " + Support.size(n) + " is larger than one attachment can be");
    }
    byte[] b = new byte[(int) n];
    try (InputStream in = part.getInputStream()) {
      int got = in.readNBytes(b, 0, b.length);
      if (got != b.length) {
        throw new IOException("A part gave " + got + " bytes the second time, not " + b.length);
      }
    }
    return b;
  }

  /** About how many bytes a part is once decoded: base64 three quarters of what it is written in. */
  static long decoded(MimePart part) throws MessagingException {
    long size = Math.max(part.getSize(), 0);
    String enc = part.getEncoding();
    return enc != null && enc.equalsIgnoreCase("base64") ? size * 3 / 4 + 4 : size;
  }

  /** The part's type without its parameters, such as application/pdf. */
  static String baseType(MimePart part) {
    try {
      return new ContentType(part.getContentType()).getBaseType().toLowerCase(Locale.ROOT);
    } catch (Exception e) {
      return "application/octet-stream";
    }
  }

  static Charset charset(MimePart part) {
    try {
      String cs = new ContentType(part.getContentType()).getParameter("charset");
      if (cs != null && !cs.isBlank()) {
        return Charset.forName(MimeUtility.javaCharset(cs.strip()));
      }
    } catch (Exception unknown) {
      // a charset Java does not know: read as UTF-8, which keeps ASCII as it is
    }
    return StandardCharsets.UTF_8;
  }

  /** A file name for an attachment: its own, made safe, or one made from its number and type. */
  static String name(MimePart part, String type, int n) {
    String name = null;
    try {
      name = part.getFileName();
    } catch (MessagingException | RuntimeException e) {
      // a broken parameter: a name of our own
    }
    if (name != null && name.contains("=?")) {
      name = decode(name);
    }
    if (name != null) {
      name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
      name = name.replaceAll("[\\p{Cntrl}]", "").strip();
      if (name.equals(".") || name.equals("..")) {
        name = "";
      }
      name = Support.cut(name, 200).replace("…", "");
    }
    if (name == null || name.isEmpty()) {
      String ext =
          switch (type) {
            case "message/rfc822" -> ".eml";
            case "text/calendar" -> ".ics";
            case "text/plain" -> ".txt";
            case "text/html" -> ".html";
            default -> "";
          };
      name = (type.equals("message/rfc822") ? "message-" : "attachment-") + n + ext;
    }
    return name;
  }

  static String unique(String name, Set<String> taken) {
    String n = name;
    for (int i = 2; !taken.add(n); i++) {
      n = i + "-" + name;
    }
    return n;
  }
}
