// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

import com.modcron.node.Attachment;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.NoSuchElementException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * One email as SendGrid's {@code POST /v3/mail/send} takes it, checked. The request is JSON; the
 * attachments are base64 text inside it, so the body is written as it is sent: the JSON up to the
 * attachments is held (it is small), and each attachment is read from the Modcron message and
 * encoded block by block into the request, never held whole nor twice. Its length is known before
 * anything is sent.
 */
record Mail(
    Addresses.Address from,
    List<Addresses.Address> to,
    List<Addresses.Address> cc,
    List<Addresses.Address> bcc,
    List<Addresses.Address> replyTo,
    String subject,
    String text,
    String html,
    String templateId,
    JsonNode templateData,
    List<String> categories,
    Long sendAt,
    List<String[]> headers,
    List<Attachment> attachments) {

  static final JsonMapper JSON = JsonMapper.builder().build();
  static final JsonNodeFactory F = JsonNodeFactory.instance;

  /** The part of the request that is not attachments. */
  ObjectNode json() {
    ObjectNode root = F.objectNode();
    ObjectNode p = root.putArray("personalizations").addObject();
    p.set("to", people(to));
    if (!cc.isEmpty()) {
      p.set("cc", people(cc));
    }
    if (!bcc.isEmpty()) {
      p.set("bcc", people(bcc));
    }
    if (templateData != null) {
      p.set("dynamic_template_data", templateData);
    }
    root.set("from", person(from));
    if (replyTo.size() == 1) {
      root.set("reply_to", person(replyTo.getFirst()));
    } else if (replyTo.size() > 1) {
      root.set("reply_to_list", people(replyTo));
    }
    if (!subject.isEmpty()) {
      root.put("subject", subject);
    }
    if (!text.isBlank() || !html.isBlank()) {
      ArrayNode content = root.putArray("content"); // text/plain must come first
      if (!text.isBlank()) {
        content.addObject().put("type", "text/plain").put("value", text);
      }
      if (!html.isBlank()) {
        content.addObject().put("type", "text/html").put("value", html);
      }
    }
    if (!templateId.isEmpty()) {
      root.put("template_id", templateId);
    }
    if (!categories.isEmpty()) {
      ArrayNode a = root.putArray("categories");
      categories.forEach(a::add);
    }
    if (!headers.isEmpty()) {
      ObjectNode h = root.putObject("headers");
      headers.forEach(kv -> h.put(kv[0], kv[1]));
    }
    if (sendAt != null) {
      root.put("send_at", sendAt);
    }
    return root;
  }

  private static ArrayNode people(List<Addresses.Address> as) {
    ArrayNode a = F.arrayNode();
    as.forEach(x -> a.add(person(x)));
    return a;
  }

  private static ObjectNode person(Addresses.Address a) {
    ObjectNode o = F.objectNode().put("email", a.email());
    if (a.name() != null) {
      o.put("name", a.name());
    }
    return o;
  }

  /** The request's body: its length and a way to open it (once for each try). */
  Body body() {
    String head = JSON.writeValueAsString(json());
    if (attachments.isEmpty()) {
      return new Body(head.getBytes(StandardCharsets.UTF_8), List.of(), List.of(), List.of());
    }
    // the JSON without its closing brace, then the attachments, then the brace
    String open = head.substring(0, head.length() - 1) + ",\"attachments\":[";
    List<byte[]> heads = new ArrayList<>();
    List<byte[]> tails = new ArrayList<>();
    int i = 0;
    for (Attachment a : attachments) {
      String type = a.contentType() == null || a.contentType().isBlank() ? "application/octet-stream" : a.contentType();
      heads.add(((i++ == 0 ? "" : ",") + "{\"content\":\"").getBytes(StandardCharsets.UTF_8));
      ObjectNode rest = F.objectNode();
      rest.put("filename", a.name()).put("type", type).put("disposition", "attachment");
      String r = JSON.writeValueAsString(rest);
      tails.add(("\"," + r.substring(1)).getBytes(StandardCharsets.UTF_8)); // ",filename...}
    }
    return new Body(open.getBytes(StandardCharsets.UTF_8), heads, tails, attachments);
  }

  /** The request body as it will be sent. */
  record Body(byte[] first, List<byte[]> heads, List<byte[]> tails, List<Attachment> files) {
    private static final byte[] END = "]}".getBytes(StandardCharsets.UTF_8);

    /** The body's length in bytes. */
    long length() {
      long n = first.length;
      for (int i = 0; i < files.size(); i++) {
        n += heads.get(i).length + Base64Stream.encodedLength(files.get(i).size()) + tails.get(i).length;
      }
      return files.isEmpty() ? n : n + END.length;
    }

    /** A new stream of the body: each attachment is opened only when its turn comes. */
    InputStream open() {
      if (files.isEmpty()) {
        return new ByteArrayInputStream(first);
      }
      List<java.util.function.Supplier<InputStream>> parts = new ArrayList<>();
      parts.add(() -> new ByteArrayInputStream(first));
      for (int i = 0; i < files.size(); i++) {
        byte[] h = heads.get(i);
        byte[] t = tails.get(i);
        Attachment a = files.get(i);
        parts.add(() -> new ByteArrayInputStream(h));
        parts.add(() -> new Base64Stream(a.openStream(), a.size(), a.name()));
        parts.add(() -> new ByteArrayInputStream(t));
      }
      parts.add(() -> new ByteArrayInputStream(END));
      return new SequenceInputStream(
          new Enumeration<InputStream>() {
            private int next;

            @Override
            public boolean hasMoreElements() {
              return next < parts.size();
            }

            @Override
            public InputStream nextElement() {
              if (next >= parts.size()) {
                throw new NoSuchElementException();
              }
              return parts.get(next++).get();
            }
          });
    }
  }

  /**
   * What a simulated run shows: the request as it would be sent, with each attachment's content
   * left out (its name, type and size shown instead).
   */
  ObjectNode shown() {
    ObjectNode o = json();
    if (!attachments.isEmpty()) {
      ArrayNode a = o.putArray("attachments");
      for (Attachment x : attachments) {
        a.addObject()
            .put("filename", x.name())
            .put("type", x.contentType() == null ? "application/octet-stream" : x.contentType())
            .put("size", x.size())
            .put("content", "(" + x.size() + " bytes, sent as base64)");
      }
    }
    return o;
  }

  List<Addresses.Address> recipients() {
    List<Addresses.Address> all = new ArrayList<>(to);
    all.addAll(cc);
    all.addAll(bcc);
    return all;
  }

}
