// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Turns a Telegram update into the payload of the Modcron message Telegram In sends: the same
 * shape for every kind, so a flow reads {@code payload.chat.id} and {@code payload.text} whatever
 * came, and Telegram's whole update under {@code payload.update} for the rest.
 */
final class Updates {
  private Updates() {}

  /** The kinds of update Telegram In can ask for, by Telegram's names (allowed_updates). */
  static final List<String> KINDS =
      List.of("message", "edited_message", "channel_post", "callback_query");

  /** The kinds of Telegram file a message can carry, in the order they are looked for. */
  static final List<String> FILE_KINDS =
      List.of("document", "photo", "video", "audio", "voice", "animation", "video_note", "sticker");

  /** The kind of an update: the first of {@link #KINDS} it holds, or null for any other. */
  static String kind(JsonNode update) {
    for (String k : KINDS) {
      if (update.has(k)) {
        return k;
      }
    }
    return null;
  }

  /** The Telegram message an update is about (the button's message for a callback query). */
  static JsonNode message(JsonNode update, String kind) {
    JsonNode u = update.path(kind);
    return kind.equals("callback_query") ? u.path("message") : u;
  }

  /** The chat an update came from, or a missing node (a button on an inline message has none). */
  static JsonNode chat(JsonNode update, String kind) {
    return message(update, kind).path("chat");
  }

  /** The payload for an update of a known kind. */
  static ObjectNode payload(JsonNode update, String kind) {
    ObjectNode p = Support.F.objectNode();
    p.put("updateId", update.path("update_id").asLong());
    p.put("kind", kind);
    JsonNode m = message(update, kind);
    if (m.has("message_id")) {
      p.put("messageId", m.path("message_id").asLong());
    }
    JsonNode chat = m.path("chat");
    if (chat.isObject()) {
      ObjectNode c = p.putObject("chat");
      c.put("id", chat.path("id").asLong());
      c.put("type", chat.path("type").asString(""));
      String title = chat.path("title").asString("");
      if (title.isEmpty()) {
        title = name(chat); // a private chat is named after the person
      }
      c.put("title", title);
      if (chat.has("username")) {
        c.put("username", chat.path("username").asString());
      }
    }
    JsonNode from =
        kind.equals("callback_query") ? update.path(kind).path("from") : m.path("from");
    if (from.isObject()) {
      ObjectNode f = p.putObject("from");
      f.put("id", from.path("id").asLong());
      if (from.has("username")) {
        f.put("username", from.path("username").asString());
      }
      f.put("name", name(from));
      f.put("isBot", from.path("is_bot").asBoolean(false));
    }
    String text = m.has("text") ? m.path("text").asString() : m.path("caption").asString("");
    p.put("text", text);
    long date = m.path("date").asLong(0);
    if (date > 0) {
      p.put("date", Instant.ofEpochSecond(date).toString());
    }
    if (m.has("edit_date")) {
      p.put("editDate", Instant.ofEpochSecond(m.path("edit_date").asLong()).toString());
    }
    if (m.path("reply_to_message").has("message_id")) {
      p.put("replyTo", m.path("reply_to_message").path("message_id").asLong());
    }
    if (kind.equals("callback_query")) {
      JsonNode q = update.path(kind);
      p.put("callbackQueryId", q.path("id").asString(""));
      p.put("data", q.path("data").asString(""));
    }
    ArrayNode files = Support.F.arrayNode();
    for (ObjectNode f : files(m)) {
      files.add(f);
    }
    p.set("files", files);
    p.set("update", update);
    return p;
  }

  /**
   * File references in a Telegram message: one per file (the largest size of a photo), with its
   * file id, size and name where Telegram gives them. Nothing is downloaded here.
   */
  static List<ObjectNode> files(JsonNode m) {
    List<ObjectNode> out = new ArrayList<>();
    for (String kind : FILE_KINDS) {
      JsonNode f = m.path(kind);
      if (kind.equals("photo")) {
        f = largest(f);
      }
      if (!f.isObject() || !f.has("file_id")) {
        continue;
      }
      ObjectNode r = Support.F.objectNode();
      r.put("kind", kind);
      r.put("fileId", f.path("file_id").asString());
      r.put("fileUniqueId", f.path("file_unique_id").asString(""));
      if (f.has("file_size")) {
        r.put("size", f.path("file_size").asLong());
      }
      r.put("name", fileName(kind, f));
      if (f.has("mime_type")) {
        r.put("mimeType", f.path("mime_type").asString());
      }
      out.add(r);
    }
    return out;
  }

  /** The largest size of a photo (Telegram lists them smallest first), or a missing node. */
  private static JsonNode largest(JsonNode sizes) {
    JsonNode best = Support.F.missingNode();
    long most = -1;
    for (JsonNode s : sizes) {
      long area = s.path("width").asLong(0) * s.path("height").asLong(0);
      long size = Math.max(area, s.path("file_size").asLong(0));
      if (size >= most) {
        most = size;
        best = s;
      }
    }
    return best;
  }

  /** The file's own name, or one made from its kind and unique id (a photo has none). */
  static String fileName(String kind, JsonNode f) {
    String n = f.path("file_name").asString("").strip();
    if (!n.isEmpty()) {
      return safeName(n);
    }
    String id = f.path("file_unique_id").asString("file");
    String ext =
        switch (kind) {
          case "photo" -> ".jpg";
          case "voice" -> ".ogg";
          case "video", "video_note", "animation" -> ".mp4";
          case "sticker" -> f.path("is_video").asBoolean(false) ? ".webm" : ".webp";
          default -> "";
        };
    return safeName(kind + "-" + id + ext);
  }

  /** A name with no path in it and no control characters, at most 200 characters. */
  static String safeName(String name) {
    String n = name.replaceAll("[\\p{Cntrl}/\\\\]", "_").strip();
    if (n.isEmpty() || n.equals(".") || n.equals("..")) {
      n = "file";
    }
    return Support.cut(n, 200).replace("…", "");
  }

  /** A person's or private chat's name: first and last name. */
  static String name(JsonNode who) {
    String first = who.path("first_name").asString("");
    String last = who.path("last_name").asString("");
    return (first + " " + last).strip();
  }
}
