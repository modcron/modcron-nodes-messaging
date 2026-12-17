// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import com.modcron.kit.CallFailed;
import com.modcron.kit.NotSetUp;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitHttp;
import com.modcron.kit.KitRequest;
import com.modcron.kit.Why;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * ntfy: {@code POST /<topic>}. The text is the body and the title and link go in header fields; with
 * an attachment the file is the body and the text goes in the Message header. Header values that are
 * not plain ASCII are sent as RFC 2047 words, which ntfy reads.
 */
final class NtfyBackend implements Backend {
  /** The most text (bytes) sent in the Message header beside a file: a proxy's header limit is often 8 KB. */
  static final int MOST_TEXT_WITH_FILE = 2048;

  private final NtfyServer n;
  private final String service;

  NtfyBackend(NtfyServer n, String service) {
    this.n = n;
    this.service = service;
  }

  @Override
  public String name() {
    return "ntfy";
  }

  private String topic() throws NodeError {
    String t = n.topic() == null ? "" : n.topic().strip();
    if (t.isEmpty()) {
      throw new NotSetUp("ntfy is not set up yet: the service '" + service + "' needs its Topic.");
    }
    if (!t.matches("[A-Za-z0-9_-]{1,64}")) {
      throw new NodeError("The Topic of the ntfy service '" + service
          + "' is not one ntfy takes (letters, digits, _ and - only, at most 64 characters)");
    }
    return t;
  }

  /** The Authorization header's value, or null for an open topic. */
  private String authorization() throws NodeError {
    boolean user = n.username() != null && !n.username().isBlank();
    boolean password = n.password() != null && !n.password().isEmpty();
    if (!n.token().isEmpty() && (user || password)) {
      throw new NodeError("The ntfy service '" + service + "' has an Access token and a User and Password: use one of the two");
    }
    if (!n.token().isEmpty()) {
      return "Bearer " + n.token();
    }
    if (user != password) {
      throw new NodeError("The ntfy service '" + service + "' has " + (user ? "a User but no Password" : "a Password but no User"));
    }
    if (user) {
      return "Basic " + Base64.getEncoder().encodeToString((n.username().strip() + ":" + n.password()).getBytes(StandardCharsets.UTF_8));
    }
    return null;
  }

  @Override
  public KitHttp client(NodeHost<?> host, int tries) throws NodeError {
    topic();
    String auth = authorization();
    KitHttp.Builder kit;
    try {
      kit = KitHttp.of(host, n.server());
    } catch (IllegalArgumentException e) {
      throw new NodeError("The server of the ntfy service '" + service + "': " + Why.of(e));
    }
    kit.service("ntfy").maxTries(tries).timeout(Push.answerWithin).errorWords(Words::ntfy);
    if (auth != null) {
      kit.secretHeader("Authorization", auth);
      if (!n.token().isEmpty()) {
        kit.secret(n.token());
      } else {
        kit.secret(n.password());
        kit.secret(auth.substring("Basic ".length()));
      }
    }
    return kit.build();
  }

  @Override
  public Outgoing prepare(Note note) throws NodeError {
    String path = "/" + topic();
    if (!note.linkTitle().isEmpty()) {
      throw new NodeError("ntfy has no link title: leave Link title empty (it is for Pushover); nothing was sent");
    }
    ObjectNode shown = Support.F.objectNode();
    shown.put("simulated", true).put("service", "ntfy").put("method", "POST");
    shown.put("address", n.server() + path);
    ObjectNode h = shown.putObject("headers");
    if (authorization() != null) {
      h.put("Authorization", n.token().isEmpty() ? "Basic ••••••••" : "Bearer ••••••••");
    }
    KitRequest r = KitRequest.post(path);
    h.put("Priority", Integer.toString(note.level().ntfy));
    r.header("Priority", Integer.toString(note.level().ntfy));
    if (!note.title().isEmpty()) {
      h.put("Title", note.title());
      r.header("Title", word(note.title()));
    }
    if (!note.link().isEmpty()) {
      if (!note.link().matches("\\p{ASCII}+") || note.link().chars().anyMatch(c -> c < 32 || c == 127)) {
        throw new NodeError("The link has characters a header field cannot carry (non-ASCII or control ones): write it"
            + " percent-encoded; nothing was sent");
      }
      h.put("Click", note.link());
      r.header("Click", note.link());
    }
    long size;
    if (note.attachment() == null) {
      byte[] body = note.text().getBytes(StandardCharsets.UTF_8);
      r.body(body, "text/plain; charset=utf-8");
      shown.put("body", note.text());
      size = body.length;
    } else {
      var a = note.attachment();
      size = a.size();
      if (size <= 0) {
        throw new NodeError("The attachment '" + a.name() + "' is empty; nothing was sent");
      }
      if (size > note.largestAttachment()) {
        throw new NodeError("The attachment '" + a.name() + "' is " + Support.mib(size) + ", larger than Largest attachment ("
            + Support.mib(note.largestAttachment()) + "); nothing was sent");
      }
      String type = a.contentType() == null || a.contentType().isBlank() ? "application/octet-stream" : a.contentType();
      h.put("Filename", a.name());
      r.header("Filename", word(a.name()));
      if (note.text().getBytes(StandardCharsets.UTF_8).length > MOST_TEXT_WITH_FILE) {
        throw new NodeError("With an attachment ntfy gets the text in a header field, which proxies refuse when long: the text is "
            + note.text().getBytes(StandardCharsets.UTF_8).length + " bytes, and at most " + MOST_TEXT_WITH_FILE
            + " are taken with a file; shorten it, or push it without the attachment; nothing was sent");
      }
      h.put("Message", note.text());
      r.header("Message", word(note.text()));
      r.body(a::openStream, size, type.replaceAll("[\\r\\n]", ""));
      shown.put("attachment", a.name() + " (" + size + " bytes)");
    }
    return new Outgoing(r, shown, size);
  }

  /** A header value: as it is when plain, else as RFC 2047 words of at most 45 bytes each. */
  static String word(String s) {
    boolean plain = s.chars().allMatch(c -> c >= 32 && c < 127);
    if (plain) {
      return s;
    }
    StringBuilder out = new StringBuilder();
    StringBuilder chunk = new StringBuilder();
    int bytes = 0;
    for (int i = 0; i < s.length(); ) {
      int cp = s.codePointAt(i);
      i += Character.charCount(cp);
      int len = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
      if (bytes + len > 45) {
        flush(out, chunk);
        bytes = 0;
      }
      chunk.appendCodePoint(cp);
      bytes += len;
    }
    flush(out, chunk);
    return out.toString();
  }

  private static void flush(StringBuilder out, StringBuilder chunk) {
    if (chunk.isEmpty()) {
      return;
    }
    if (!out.isEmpty()) {
      out.append(' ');
    }
    out.append("=?UTF-8?B?")
        .append(Base64.getEncoder().encodeToString(chunk.toString().getBytes(StandardCharsets.UTF_8)))
        .append("?=");
    chunk.setLength(0);
  }

  @Override
  public ObjectNode result(KitAnswer answer) throws NodeError {
    ObjectNode r = Support.F.objectNode();
    r.put("service", "ntfy");
    JsonNode j = Push.read(answer, name());
    if (j != null) {
      r.put("id", j.path("id").asString(""));
    }
    return r;
  }

  @Override
  public boolean signInRefused(CallFailed f) {
    return f.kind() == CallFailed.Kind.SIGN_IN_REFUSED;
  }
}
