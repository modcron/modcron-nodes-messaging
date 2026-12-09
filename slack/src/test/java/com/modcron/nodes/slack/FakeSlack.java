// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.slack;

import com.modcron.kit.testing.FakeService;
import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.kit.testing.FakeService.Seen;
import com.modcron.testing.NodeHarness;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A stand-in for Slack's Web API on the kit's {@link FakeService}: auth.test, chat.postMessage and
 * the three steps of a file upload. The real Slack is never called, and no token here is real.
 */
final class FakeSlack implements AutoCloseable {
  /** A token of the shape Slack gives; not a real one. */
  static final String TOKEN = "xox" + "b-1111111111-2222222222-testTokenNotReal0123"; // split so no scanner takes it for a real one

  /** What of the token is secret: all of it. */
  static final String SIGNING = "0123456789abcdef0123456789abcdef-not-real";

  static final JsonNodeFactory F = JsonNodeFactory.instance;
  static final JsonMapper JSON = JsonMapper.builder().build();

  final FakeService fake;
  private final AtomicLong ts = new AtomicLong(1_765_000_000_000_100L);

  private FakeSlack() throws IOException {
    fake = FakeService.start();
    fake.on("GET", "/auth.test", s -> ok(me()));
    fake.on("POST", "/chat.postMessage", this::post);
    fake.on(
        "POST",
        "/files.getUploadURLExternal",
        s -> ok(F.objectNode().put("upload_url", fake.base() + "/upload/F123").put("file_id", "F123")));
    fake.on("POST", "/upload/F123", s -> Answer.status(200, "OK - " + s.size()));
    fake.on(
        "POST",
        "/files.completeUploadExternal",
        s -> {
          ObjectNode o = F.objectNode();
          o.set("files", body(s).path("files"));
          return ok(o);
        });
  }

  static FakeSlack start() throws IOException {
    return new FakeSlack();
  }

  String base() {
    return fake.base();
  }

  SlackBot bot() {
    return new SlackBot(TOKEN, SIGNING, base());
  }

  static ObjectNode me() {
    return F.objectNode()
        .put("url", "https://test.slack.com/")
        .put("team", "Test Team")
        .put("user", "modcron_bot")
        .put("team_id", "T0TEST")
        .put("user_id", "UBOT")
        .put("bot_id", "BBOT");
  }

  /** {"ok":true, ...fields} */
  static Answer ok(ObjectNode fields) {
    ObjectNode o = F.objectNode().put("ok", true);
    o.setAll(fields);
    return Answer.json(o.toString());
  }

  /** Slack's refusal: status 200 and {"ok":false,"error":code}. */
  static Answer error(String code) {
    return Answer.json(F.objectNode().put("ok", false).put("error", code).toString());
  }

  /** Slack's 429, with its wait in Retry-After. */
  static Answer throttled(int seconds) {
    return Answer.status(429, F.objectNode().put("ok", false).put("error", "ratelimited").toString())
        .header("Content-Type", "application/json")
        .header("Retry-After", Integer.toString(seconds));
  }

  private Answer post(Seen s) {
    JsonNode b = body(s);
    ObjectNode o = F.objectNode();
    o.put("channel", b.path("channel").asString(""));
    o.put("ts", slackTs());
    ObjectNode m = o.putObject("message");
    m.put("text", b.path("text").asString(""));
    m.put("type", "message");
    return ok(o);
  }

  private String slackTs() {
    long v = ts.getAndIncrement();
    return (v / 1_000_000) + "." + String.format("%06d", v % 1_000_000);
  }

  static JsonNode body(Seen s) {
    return JSON.readTree(s.text());
  }

  /** The JSON bodies the posts carried. */
  List<JsonNode> posts() {
    return fake.seen("POST", "/chat.postMessage").stream().map(FakeSlack::body).toList();
  }

  @Override
  public void close() {
    fake.close();
  }

  /** A harness for Slack Send with the bot service "bot". */
  NodeHarness.Builder send(Map<String, ?> config) {
    Map<String, Object> c = new HashMap<>(config);
    c.putIfAbsent("bot", "bot");
    return NodeHarness.of(SlackSend.class).config(c).service("bot", bot());
  }

  /** A harness for Slack In with the bot service "bot". */
  NodeHarness.Builder in(Map<String, ?> config) {
    Map<String, Object> c = new HashMap<>(config);
    c.putIfAbsent("bot", "bot");
    c.putIfAbsent("path", "/slack/events");
    return NodeHarness.of(SlackIn.class).config(c).service("bot", bot());
  }
}
