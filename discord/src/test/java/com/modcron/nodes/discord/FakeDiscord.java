// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import com.modcron.kit.testing.FakeService;
import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.kit.testing.FakeService.Seen;
import com.modcron.testing.NodeHarness;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A stand-in for Discord's HTTP API on the kit's {@link FakeService}: a webhook, a bot's channel
 * and an interaction's follow-ups, answering as Discord does (the message back, 204 for a delete,
 * the error body with its code, the rate-limit headers). The real Discord is never called.
 */
final class FakeDiscord implements AutoCloseable {
  /** Not a real webhook: the shape of one. */
  static final String HOOK_ID = "123456789012345678";

  static final String HOOK_TOKEN = "NOTaRealWebhookToken-0123456789_abcdefghijklmnopqrstuvwxyz";
  static final String BOT_TOKEN = "NOTaRealBotToken.abcdef.0123456789_abcdefghijklmnopqrstu";
  static final String CHANNEL = "222222222222222222";
  static final String APP_ID = "333333333333333333";
  static final String INTERACTION_TOKEN = "aW50ZXJhY3Rpb24tTk9UYVJlYWwtMDEyMzQ1Njc4OWFiY2RlZg";
  static final String MESSAGE = "777000000000000001";

  static final String API = "/api/v10";
  static final String HOOK = "/api/webhooks/" + HOOK_ID + "/" + HOOK_TOKEN;
  static final String CHANNEL_MESSAGES = API + "/channels/" + CHANNEL + "/messages";
  static final String FOLLOW_UP = API + "/webhooks/" + APP_ID + "/" + INTERACTION_TOKEN;

  static final JsonNodeFactory F = JsonNodeFactory.instance;
  static final JsonMapper JSON = JsonMapper.builder().build();

  final FakeService fake;
  private final AtomicLong next = new AtomicLong(1);

  private FakeDiscord() throws IOException {
    fake = FakeService.start();
    fake.on("GET", HOOK, s -> Answer.json("{\"id\":\"" + HOOK_ID + "\",\"name\":\"Test hook\"}"));
    fake.on("GET", API + "/users/@me", s -> Answer.json("{\"id\":\"1\",\"username\":\"modcron-test-bot\"}"));
    for (String path : new String[] {HOOK, CHANNEL_MESSAGES, FOLLOW_UP}) {
      fake.on("POST", path, s -> Answer.json(message(s).toString()));
    }
    for (String path : new String[] {HOOK, CHANNEL_MESSAGES, FOLLOW_UP}) {
      String base = path.equals(CHANNEL_MESSAGES) ? path : path + "/messages";
      fake.on("PATCH", base + "/" + MESSAGE, s -> Answer.json(message(s).toString()));
      fake.on("DELETE", base + "/" + MESSAGE, s -> Answer.status(204, ""));
    }
    fake.on("PATCH", FOLLOW_UP + "/messages/@original", s -> Answer.json(message(s).toString()));
  }

  static FakeDiscord start() throws IOException {
    return new FakeDiscord();
  }

  String base() {
    return fake.base();
  }

  /** The webhook's URL as Discord would show it, at the fake. */
  String hookUrl() {
    return base() + HOOK;
  }

  DiscordWebhook webhook() {
    return new DiscordWebhook(hookUrl());
  }

  DiscordBot bot() {
    return new DiscordBot(BOT_TOKEN, base() + API);
  }

  DiscordApp app(String publicKeyHex) {
    return new DiscordApp(publicKeyHex, APP_ID, base() + API);
  }

  /** Discord's message for what was sent: its id, and the text it was given. */
  ObjectNode message(Seen s) {
    ObjectNode m = F.objectNode().put("id", Long.toString(MessageIds.BASE + next.getAndIncrement()));
    m.put("channel_id", CHANNEL);
    String type = s.header("Content-Type");
    if (type != null && type.startsWith("application/json")) {
      JsonNode b = body(s);
      m.put("content", b.path("content").asString(""));
      m.set("embeds", b.path("embeds").isArray() ? b.path("embeds") : F.arrayNode());
    }
    return m;
  }

  /** The ids of the messages the stand-in makes. */
  static final class MessageIds {
    static final long BASE = 880_000_000_000_000_000L;
  }

  static JsonNode body(Seen s) {
    return JSON.readTree(s.text());
  }

  /** Discord's error answer with its code, such as 404 "Unknown Channel" 10003. */
  static Answer error(int status, int code, String message) {
    ObjectNode o = F.objectNode().put("message", message).put("code", code);
    return Answer.status(status, o.toString()).header("Content-Type", "application/json");
  }

  /** Discord's 429: the wait in its body (seconds, decimal) and in Retry-After (whole seconds). */
  static Answer throttled(double seconds, boolean global) {
    ObjectNode o =
        F.objectNode()
            .put("message", "You are being rate limited.")
            .put("retry_after", seconds)
            .put("global", global);
    return Answer.status(429, o.toString())
        .header("Content-Type", "application/json")
        .header("Retry-After", Long.toString((long) Math.ceil(seconds)));
  }

  /** The same message as a success, with its rate-limit headers: a bucket, calls left, refill. */
  static Answer withLimit(Answer a, String bucket, int remaining, double resetAfter) {
    return a.header("X-RateLimit-Bucket", bucket)
        .header("X-RateLimit-Limit", "5")
        .header("X-RateLimit-Remaining", Integer.toString(remaining))
        .header("X-RateLimit-Reset-After", Double.toString(resetAfter));
  }

  NodeHarness.Builder send(Map<String, ?> config) {
    return NodeHarness.of(Discord.class)
        .config(config)
        .service("hook", webhook())
        .service("bot", bot())
        .service("app", app("00".repeat(32)));
  }

  @Override
  public void close() {
    fake.close();
  }
}
