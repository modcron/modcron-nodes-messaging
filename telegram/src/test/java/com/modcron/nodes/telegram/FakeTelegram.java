// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import com.modcron.kit.Sleeper;
import com.modcron.kit.testing.FakeService;
import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.kit.testing.FakeService.Seen;
import com.modcron.node.NodeType;
import com.modcron.testing.NodeHarness;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A stand-in for the Telegram Bot API on the kit's {@link FakeService}: getMe, and getUpdates over
 * a feed of updates that drops what an offset confirms, as Telegram does. The real Telegram is
 * never called.
 */
final class FakeTelegram implements AutoCloseable {
  /** A token of the shape @BotFather gives; not a real one. */
  static final String TOKEN = "123456789:AAFtestTokenNotReal-0123456789_abcdef";

  /** What of the token is secret: the key after the colon. */
  static final String KEY = TOKEN.substring(TOKEN.indexOf(':') + 1);

  static final String BOT = "/bot" + TOKEN;
  static final String FILES = "/file/bot" + TOKEN;

  static final JsonNodeFactory F = JsonNodeFactory.instance;
  static final JsonMapper JSON = JsonMapper.builder().build();

  final FakeService fake;
  final List<ObjectNode> updates = new CopyOnWriteArrayList<>();
  private final AtomicLong nextUpdate = new AtomicLong(1000);
  private final AtomicLong nextMessage = new AtomicLong(1);
  private volatile long confirmed;

  private FakeTelegram() throws IOException {
    fake = FakeService.start();
    fake.on("GET", BOT + "/getMe", s -> ok(me()));
    fake.on("GET", BOT + "/getUpdates", this::getUpdates);
  }

  static FakeTelegram start() throws IOException {
    return new FakeTelegram();
  }

  /** The Bot API server's address: the fake's. */
  String base() {
    return fake.base();
  }

  TelegramBot bot() {
    return new TelegramBot(TOKEN, base());
  }

  static ObjectNode me() {
    return F.objectNode().put("id", 123456789L).put("is_bot", true).put("username", "modcron_test_bot");
  }

  /** {"ok":true,"result":...} */
  static Answer ok(JsonNode result) {
    ObjectNode o = F.objectNode().put("ok", true);
    o.set("result", result);
    return Answer.json(o.toString());
  }

  /** Telegram's error answer, such as 403 "Forbidden: bot was blocked by the user". */
  static Answer error(int status, String description) {
    ObjectNode o =
        F.objectNode().put("ok", false).put("error_code", status).put("description", description);
    return Answer.status(status, o.toString()).header("Content-Type", "application/json");
  }

  /** Telegram's 429, with its wait in the body and in Retry-After. */
  static Answer throttled(int seconds) {
    ObjectNode o =
        F.objectNode()
            .put("ok", false)
            .put("error_code", 429)
            .put("description", "Too Many Requests: retry after " + seconds);
    o.putObject("parameters").put("retry_after", seconds);
    return Answer.status(429, o.toString())
        .header("Content-Type", "application/json")
        .header("Retry-After", Integer.toString(seconds));
  }

  // ---------------------------------------------------------------- the update feed

  /** A text message from a person in a private chat. */
  ObjectNode message(long chatId, String text) {
    ObjectNode u = update();
    ObjectNode m = u.putObject("message");
    m.put("message_id", nextMessage.getAndIncrement());
    m.putObject("from")
        .put("id", chatId)
        .put("is_bot", false)
        .put("first_name", "Ada")
        .put("last_name", "Lovelace")
        .put("username", "ada");
    m.putObject("chat")
        .put("id", chatId)
        .put("type", "private")
        .put("first_name", "Ada")
        .put("last_name", "Lovelace")
        .put("username", "ada");
    m.put("date", 1_765_000_000L);
    m.put("text", text);
    updates.add(u);
    return u;
  }

  /** A message in a group with a username. */
  ObjectNode groupMessage(long chatId, String username, String text) {
    ObjectNode u = message(chatId, text);
    ObjectNode chat = (ObjectNode) u.path("message").path("chat");
    chat.removeAll();
    chat.put("id", chatId).put("type", "supergroup").put("title", "The group");
    if (username != null) {
      chat.put("username", username);
    }
    return u;
  }

  /** A document of this size (null: no size given). */
  ObjectNode document(long chatId, String name, Long size) {
    ObjectNode u = message(chatId, "");
    ObjectNode m = (ObjectNode) u.path("message");
    m.remove("text");
    m.put("caption", "the report");
    ObjectNode d = m.putObject("document");
    d.put("file_id", "doc-" + u.path("update_id").asLong());
    d.put("file_unique_id", "u" + u.path("update_id").asLong());
    d.put("file_name", name);
    d.put("mime_type", "application/pdf");
    if (size != null) {
      d.put("file_size", size);
    }
    return u;
  }

  /** A press of a button under a message the bot sent. */
  ObjectNode callback(long chatId, String data) {
    ObjectNode u = update();
    ObjectNode q = u.putObject("callback_query");
    q.put("id", "cbq-" + u.path("update_id").asLong());
    q.putObject("from").put("id", chatId).put("is_bot", false).put("first_name", "Ada");
    ObjectNode m = q.putObject("message");
    m.put("message_id", 77);
    m.putObject("chat").put("id", chatId).put("type", "private").put("first_name", "Ada");
    m.put("date", 1_765_000_000L);
    m.put("text", "Pick one");
    q.put("data", data);
    updates.add(u);
    return u;
  }

  private ObjectNode update() {
    return F.objectNode().put("update_id", nextUpdate.getAndIncrement());
  }

  /** getUpdates as Telegram answers it: from the offset (confirming what is before it), at most limit. */
  Answer getUpdates(Seen s) {
    long offset = s.q("offset") == null ? 0 : Long.parseLong(s.q("offset"));
    if (offset > confirmed) {
      confirmed = offset;
    }
    int limit = s.q("limit") == null ? 100 : Integer.parseInt(s.q("limit"));
    ArrayNode result = F.arrayNode();
    for (ObjectNode u : updates) {
      if (u.path("update_id").asLong() >= confirmed && result.size() < limit) {
        result.add(u);
      }
    }
    return ok(result);
  }

  /** The offsets getUpdates was asked for, in order ("-" for none). */
  List<String> offsets() {
    return fake.seen("GET", BOT + "/getUpdates").stream()
        .map(s -> s.q("offset") == null ? "-" : s.q("offset"))
        .toList();
  }

  /** The JSON body a POST carried. */
  static JsonNode body(Seen s) {
    return JSON.readTree(s.text());
  }

  @Override
  public void close() {
    fake.close();
  }

  // ---------------------------------------------------------------- harnesses

  /** Telegram In for tests: its calls do not wait in real time. */
  @NodeType(id = "telegram-in-test", name = "Telegram In", category = "telegram")
  public static class TestIn extends TelegramIn {
    @Override
    public Sleeper waits() {
      return d -> {};
    }
  }

  /** A harness for Telegram In (the test subclass) with the bot service "bot". */
  NodeHarness.Builder in(Map<String, ?> config) {
    Map<String, Object> c = new HashMap<>(config);
    c.putIfAbsent("bot", "bot");
    return NodeHarness.of(TestIn.class).config(c).service("bot", bot());
  }

  /** A harness for the Telegram node with the bot service "bot". */
  NodeHarness.Builder node(Map<String, ?> config) {
    Map<String, Object> c = new HashMap<>(config);
    c.putIfAbsent("bot", "bot");
    return NodeHarness.of(Telegram.class).config(c).service("bot", bot());
  }
}
