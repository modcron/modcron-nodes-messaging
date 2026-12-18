// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.slack;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.HttpReply;
import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class SlackInTest {
  static final String PATH = "/slack/events";
  FakeSlack s;

  @BeforeEach
  void fake() throws Exception {
    s = FakeSlack.start();
  }

  @AfterEach
  void close() {
    s.close();
  }

  // ---------------------------------------------------------------- requests as Slack makes them

  static String callback(String eventId, String eventJson) {
    return "{\"type\":\"event_callback\",\"team_id\":\"T0TEST\",\"event_id\":\""
        + eventId
        + "\",\"event_time\":1765000001,\"event\":"
        + eventJson
        + ",\"authorizations\":[{\"user_id\":\"UBOT\",\"is_bot\":true}]}";
  }

  static final java.util.concurrent.atomic.AtomicLong TS = new java.util.concurrent.atomic.AtomicLong(100);

  static String message(String text) {
    return "{\"type\":\"message\",\"channel\":\"C0123ABCD\",\"channel_type\":\"channel\",\"user\":\"U9\","
        + "\"text\":\""
        + text
        + "\",\"ts\":\"1765000000." + String.format("%06d", TS.getAndIncrement()) + "\"}";
  }

  /** A request signed as Slack signs it, at the harness's time. */
  static HttpReply post(NodeHarness h, String body) {
    return post(h, body, FakeSlack.SIGNING, h.now().getEpochSecond(), Map.of());
  }

  static HttpReply post(NodeHarness h, String body, String secret, long ts, Map<String, String> more) {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    Map<String, String> headers = new HashMap<>(more);
    headers.putIfAbsent("content-type", "application/json");
    headers.put("x-slack-request-timestamp", Long.toString(ts));
    headers.put("x-slack-signature", SlackIn.sign(secret, ts, bytes));
    return h.http("POST", PATH, headers, bytes, Duration.ofSeconds(10));
  }

  static String text(HttpReply r) {
    return new String(r.body(), StandardCharsets.UTF_8);
  }

  List<Message> got(NodeHarness h) {
    h.awaitHandled(0);
    return h.received("out");
  }

  // ---------------------------------------------------------------- tests

  @Test
  void theUrlVerificationChallengeIsAnsweredOnlyWhenSigned() {
    try (NodeHarness h = s.in(Map.of()).start()) {
      HttpReply r = post(h, "{\"type\":\"url_verification\",\"challenge\":\"3eZbrw1aBm2rZgRNFdxV2595E9CY3gmdALWMmHkvFXO7tYXAYM8P\",\"token\":\"x\"}");
      assertThat(r.status()).isEqualTo(200);
      assertThat(SlackApi.JSON.readTree(r.body()).path("challenge").asString())
          .isEqualTo("3eZbrw1aBm2rZgRNFdxV2595E9CY3gmdALWMmHkvFXO7tYXAYM8P");
      assertThat(r.headers().get("Content-Type")).contains("json");
      assertThat(h.log()).anyMatch(l -> l.contains("Slack checked this address"));
      // the same challenge from anyone but Slack is not answered
      HttpReply bad = post(h, "{\"type\":\"url_verification\",\"challenge\":\"abc\"}", "not-the-secret", h.now().getEpochSecond(), Map.of());
      assertThat(bad.status()).isEqualTo(401);
      assertThat(text(bad)).doesNotContain("abc");
    }
  }

  @Test
  void aMessageBecomesOneModcronMessageAndSlackIsAnsweredAtOnce() {
    try (NodeHarness h = s.in(Map.of()).start()) {
      HttpReply r = post(h, callback("Ev1", message("hello <@UBOT>")));
      assertThat(r.status()).isEqualTo(200);
      assertThat(r.body()).isEmpty();
      JsonNode p = got(h).getFirst().payload();
      assertThat(p.path("eventId").asString()).isEqualTo("Ev1");
      assertThat(p.path("kind").asString()).isEqualTo("message");
      assertThat(p.path("team").asString()).isEqualTo("T0TEST");
      assertThat(p.path("channel").asString()).isEqualTo("C0123ABCD");
      assertThat(p.path("channelType").asString()).isEqualTo("channel");
      assertThat(p.path("user").asString()).isEqualTo("U9");
      assertThat(p.path("text").asString()).isEqualTo("hello <@UBOT>");
      assertThat(p.path("ts").asString()).matches("1765000000\\.\\d{6}");
      assertThat(p.has("threadTs")).isFalse();
      assertThat(p.has("subtype")).isFalse();
    }
  }

  @Test
  void aThreadReplyAFileAndABroadcastKeepTheirThreadAndFileReferences() {
    try (NodeHarness h = s.in(Map.of()).start()) {
      post(
          h,
          callback(
              "Ev2",
              "{\"type\":\"message\",\"subtype\":\"file_share\",\"channel\":\"C1\",\"user\":\"U9\",\"text\":\"here\","
                  + "\"ts\":\"1765000002.000200\",\"thread_ts\":\"1765000000.000100\","
                  + "\"files\":[{\"id\":\"F0123ABCD\",\"name\":\"a.pdf\",\"mimetype\":\"application/pdf\",\"filetype\":\"pdf\",\"size\":9,\"url_private\":\"https://files.slack.com/x\"}]}"));
      JsonNode p = got(h).getFirst().payload();
      assertThat(p.path("threadTs").asString()).isEqualTo("1765000000.000100");
      assertThat(p.path("subtype").asString()).isEqualTo("file_share");
      assertThat(p.path("files").get(0).path("id").asString()).isEqualTo("F0123ABCD");
      assertThat(p.path("files").get(0).path("size").asLong()).isEqualTo(9);
      assertThat(p.path("files").get(0).has("url_private")).isFalse(); // a reference, not a way in
    }
  }

  @Test
  void aMentionIsTakenAndEventsNotPickedAreDropped() {
    try (NodeHarness h = s.in(Map.of("events", List.of("app_mention"))).start()) {
      post(h, callback("Ev1", message("plain")));
      post(
          h,
          callback(
              "Ev2",
              "{\"type\":\"app_mention\",\"channel\":\"C1\",\"user\":\"U9\",\"text\":\"<@UBOT> go\",\"ts\":\"1765000003.000300\"}"));
      List<Message> m = got(h);
      assertThat(m).hasSize(1);
      assertThat(m.getFirst().payload().path("kind").asString()).isEqualTo("app_mention");
      assertThat(h.log()).anyMatch(l -> l.contains("Dropped events: 1") && l.contains("not among Events"));
    }
  }

  @Test
  void aMentionHeardAsBothKindsIsSentOnceWithMentionedTrue() {
    String text = "<@UBOT> go";
    String msg = "{\"type\":\"message\",\"channel\":\"C1\",\"user\":\"U9\",\"text\":\"" + text + "\",\"ts\":\"1765000009.000900\"}";
    String men = "{\"type\":\"app_mention\",\"channel\":\"C1\",\"user\":\"U9\",\"text\":\"" + text + "\",\"ts\":\"1765000009.000900\"}";
    for (boolean mentionFirst : List.of(false, true)) {
      try (NodeHarness h = s.in(Map.of()).start()) {
        post(h, callback("E1", mentionFirst ? men : msg));
        post(h, callback("E2", mentionFirst ? msg : men));
        post(h, callback("E3", message("no mention")));
        List<Message> m = got(h);
        assertThat(m).hasSize(2);
        assertThat(m.get(0).payload().path("mentioned").asBoolean()).isTrue();
        assertThat(m.get(0).payload().path("kind").asString()).isEqualTo(mentionFirst ? "app_mention" : "message");
        assertThat(m.get(1).payload().path("mentioned").asBoolean()).isFalse();
      }
    }
  }

  @Test
  void editsDeletesAndJoinsAreNotSaid() {
    try (NodeHarness h = s.in(Map.of()).start()) {
      for (String sub : List.of("message_changed", "message_deleted", "channel_join")) {
        HttpReply r = post(h, callback("Ev-" + sub, "{\"type\":\"message\",\"subtype\":\"" + sub + "\",\"channel\":\"C1\",\"ts\":\"1.1\"}"));
        assertThat(r.status()).isEqualTo(200); // Slack is not made to send them again
      }
      post(h, callback("Ev9", message("said")));
      assertThat(got(h)).hasSize(1);
    }
  }

  @Test
  void theBotsOwnMessagesAreNeverSentAndOtherBotsOnlyIfAsked() {
    String own = "{\"type\":\"message\",\"channel\":\"C1\",\"user\":\"UBOT\",\"bot_id\":\"BBOT\",\"text\":\"mine\",\"ts\":\"1.1\"}";
    String other = "{\"type\":\"message\",\"subtype\":\"bot_message\",\"channel\":\"C1\",\"bot_id\":\"B77\",\"text\":\"theirs\",\"ts\":\"1.2\"}";
    try (NodeHarness h = s.in(Map.of()).start()) {
      post(h, callback("Ev1", own));
      post(h, callback("Ev2", other));
      assertThat(got(h)).isEmpty();
    }
    try (NodeHarness h = s.in(Map.of("includeBots", true)).start()) {
      post(h, callback("Ev1", own));
      post(h, callback("Ev2", other));
      List<Message> m = got(h);
      assertThat(m).hasSize(1);
      assertThat(m.getFirst().payload().path("botId").asString()).isEqualTo("B77");
    }
  }

  @Test
  void onlyAllowedChannelsAreHeard() {
    try (NodeHarness h = s.in(Map.of("allowedChannels", List.of("C0123ABCD"))).start()) {
      post(h, callback("Ev1", message("in")));
      post(h, callback("Ev2", message("out").replace("C0123ABCD", "C0OTHER99")));
      List<Message> m = got(h);
      assertThat(m).hasSize(1);
      assertThat(m.getFirst().payload().path("text").asString()).isEqualTo("in");
      assertThat(h.log()).anyMatch(l -> l.contains("Dropped events: 1") && l.contains("not in Allowed channels"));
    }
  }

  @Test
  void anEventSlackSendsAgainIsNotSentTwice() {
    try (NodeHarness h = s.in(Map.of()).start()) {
      post(h, callback("EvA", message("once")));
      HttpReply again = post(h, callback("EvA", message("once")), FakeSlack.SIGNING, h.now().getEpochSecond(),
          Map.of("x-slack-retry-num", "1", "x-slack-retry-reason", "http_timeout"));
      assertThat(again.status()).isEqualTo(200);
      post(h, callback("EvB", message("twice")));
      assertThat(got(h)).extracting(m -> m.payload().path("eventId").asString()).containsExactly("EvA", "EvB");
      assertThat(h.log()).anyMatch(l -> l.contains("Slack sent event EvA again"));
    }
  }

  // ---------------------------------------------------------------- who may call

  @Test
  void aRequestSlackDidNotSignIsRefusedAndNeverSent() {
    try (NodeHarness h = s.in(Map.of()).start()) {
      String body = callback("Ev1", message("hello"));
      long now = h.now().getEpochSecond();
      // no signature at all
      HttpReply none = h.http("POST", PATH, Map.of("content-type", "application/json"), body.getBytes(StandardCharsets.UTF_8), Duration.ofSeconds(10));
      assertThat(none.status()).isEqualTo(401);
      // a wrong secret
      assertThat(post(h, body, "another-secret", now, Map.of()).status()).isEqualTo(401);
      // a body changed after signing
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      HttpReply changed = h.http("POST", PATH,
          Map.of("content-type", "application/json", "x-slack-request-timestamp", Long.toString(now),
              "x-slack-signature", SlackIn.sign(FakeSlack.SIGNING, now, bytes)),
          body.replace("hello", "HELLO").getBytes(StandardCharsets.UTF_8), Duration.ofSeconds(10));
      assertThat(changed.status()).isEqualTo(401);
      // too old, and too far ahead
      assertThat(post(h, body, FakeSlack.SIGNING, now - 301, Map.of()).status()).isEqualTo(401);
      assertThat(post(h, body, FakeSlack.SIGNING, now + 301, Map.of()).status()).isEqualTo(401);
      // a timestamp that is not a number
      HttpReply nan = h.http("POST", PATH,
          Map.of("content-type", "application/json", "x-slack-request-timestamp", "soon", "x-slack-signature", "v0=00"),
          bytes, Duration.ofSeconds(10));
      assertThat(nan.status()).isEqualTo(401);
      assertThat(text(none)).isEqualTo("Not signed by Slack.");
      // the edge of the window is taken
      assertThat(post(h, body, FakeSlack.SIGNING, now - 300, Map.of()).status()).isEqualTo(200);
      assertThat(got(h)).hasSize(1);
      assertThat(h.log()).anyMatch(l -> l.contains("Refused requests:") && l.contains("no Slack signature"));
      assertThat(String.join("\n", h.log())).doesNotContain(FakeSlack.SIGNING);
    }
  }

  @Test
  void theSignatureIsWhatSlackDocuments() {
    // The example in Slack's documentation of verifying requests.
    String secret = "8f742231b10e8888abcd99yyyzzz85a5";
    byte[] body =
        ("token=xyzz0WbapA4vBCDEFasx0q6G&team_id=T1DC2JH3J&team_domain=testteamnow&channel_id=G8PSS9T3V&channel_name=foobar"
                + "&user_id=U2CERLKJA&user_name=roadrunner&command=%2Fwebhook-collect&text=&response_url=https%3A%2F%2Fhooks.slack.com%2Fcommands%2FT1DC2JH3J%2F397700885554%2F96rGlfmibIGlgcZRskXaIFfN&trigger_id=398738663015.47445629121.803a0bc887a14d10d2c447fce8b6703c")
            .getBytes(StandardCharsets.UTF_8);
    assertThat(SlackIn.sign(secret, 1531420618, body))
        .isEqualTo("v0=a2114d57b48eac39b9ad189dd8316235a7b4a8d21a10bd27519666489c69b503");
    assertThat(SlackIn.signatureProblem(secret, "1531420618", "v0=a2114d57b48eac39b9ad189dd8316235a7b4a8d21a10bd27519666489c69b503", body, 1531420620)).isNull();
  }

  @Test
  void aRequestThatIsNotAnEventsApiOneIsAnsweredInWords() {
    try (NodeHarness h = s.in(Map.of()).start()) {
      // Slack's own ssl check
      HttpReply ssl = post(h, "ssl_check=1&token=abc", FakeSlack.SIGNING, h.now().getEpochSecond(),
          Map.of("content-type", "application/x-www-form-urlencoded"));
      assertThat(ssl.status()).isEqualTo(200);
      // a slash command or button press sent to this address
      HttpReply cmd = post(h, "command=%2Fdeploy&text=now", FakeSlack.SIGNING, h.now().getEpochSecond(),
          Map.of("content-type", "application/x-www-form-urlencoded"));
      assertThat(cmd.status()).isEqualTo(400);
      assertThat(text(cmd)).isEqualTo("Not an Events API request.");
      // signed, but not JSON; and JSON of a kind this node does not take
      assertThat(post(h, "hello").status()).isEqualTo(400);
      assertThat(post(h, "{\"type\":\"block_actions\"}").status()).isEqualTo(400);
      assertThat(got(h)).isEmpty();
    }
  }

  @Test
  void aBodyOverTheLimitIsRefusedBeforeItIsRead() {
    try (NodeHarness h = s.in(Map.of()).start()) {
      HttpReply r = post(h, "x".repeat(SlackIn.MAX_BODY + 1));
      assertThat(r.status()).isEqualTo(413);
      assertThat(h.log()).anyMatch(l -> l.contains("over the 2 MiB taken"));
    }
  }

  @Test
  void aRateLimitNoticeIsLoggedAndAnswered() {
    try (NodeHarness h = s.in(Map.of()).start()) {
      HttpReply r = post(h, "{\"type\":\"app_rate_limited\",\"minute_rate_limited\":1765000000,\"team_id\":\"T1\"}");
      assertThat(r.status()).isEqualTo(200);
      assertThat(h.log()).anyMatch(l -> l.contains("Slack says it stopped sending this app's events for a minute"));
    }
  }

  // ---------------------------------------------------------------- the service

  @Test
  void aServiceWithNoSigningSecretIsNotSetUpYetNoAlarmAndRefusesEveryRequest() throws Exception {
    try (NodeHarness h =
        NodeHarness.of(SlackIn.class)
            .config(Map.of("bot", "bot", "path", PATH))
            .service("bot", new SlackBot(FakeSlack.TOKEN, null, s.base()))
            .start()) {
      for (int i = 0; i < 100 && h.report().statusText() == null; i++) {
        Thread.sleep(50); // the node starts on its own thread: wait for its status
      }
      assertThat(h.report().statusText())
          .isEqualTo(
              "Slack is not set up yet: the bot service 'bot' needs the app's Signing Secret (Basic Information page).");
      assertThat(h.alarm()).isNull();
      assertThat(h.log())
          .anyMatch(
              l ->
                  l.contains(
                      "Slack In is not set up yet: the bot service 'bot' needs the app's Signing"
                          + " Secret (Basic Information page); until then it refuses requests."));
      assertThat(h.log()).noneMatch(l -> l.contains("Could not check the bot token"));
      HttpReply r = post(h, "{\"type\":\"url_verification\",\"challenge\":\"c\"}");
      assertThat(r.status()).isEqualTo(503);
      assertThat(text(r)).isEqualTo("Unavailable.");
    }
  }

  @Test
  void theBotsNameIsLoggedAndARefusedTokenRaisesTheAlarm() {
    try (NodeHarness h = s.in(Map.of()).start()) {
      assertThat(h.log()).anyMatch(l -> l.contains("Acting as the Slack bot modcron_bot"));
    }
    s.fake.override("GET", "/auth.test", x -> FakeSlack.error("token_revoked"));
    try (NodeHarness h = s.in(Map.of()).start()) {
      assertThat(h.awaitAlarm().text()).contains("Slack refused the bot token (token_revoked)");
    }
  }

  // ---------------------------------------------------------------- a flow that is backed up

  /** Slack In on a host whose flow refuses every emit with this; returns the answers given. */
  static List<HttpReply> refusedBy(RuntimeException refusal, int requests) throws Exception {
    List<HttpReply> answers = new java.util.ArrayList<>();
    List<String> log = new java.util.concurrent.CopyOnWriteArrayList<>();
    com.modcron.node.HttpHandler[] handler = new com.modcron.node.HttpHandler[1];
    com.modcron.node.Logger logger =
        (com.modcron.node.Logger)
            java.lang.reflect.Proxy.newProxyInstance(
                SlackInTest.class.getClassLoader(),
                new Class<?>[] {com.modcron.node.Logger.class},
                (p, m, a) -> {
                  if (a != null && a.length > 0 && a[0] instanceof String t) {
                    log.add(m.getName() + ": " + t);
                  }
                  return null;
                });
    var config = new SlackIn.Config("bot", PATH, null, List.of("message"), null, false);
    @SuppressWarnings("unchecked")
    com.modcron.node.TriggerHost<SlackIn.Config> host =
        (com.modcron.node.TriggerHost<SlackIn.Config>)
            java.lang.reflect.Proxy.newProxyInstance(
                SlackInTest.class.getClassLoader(),
                new Class<?>[] {com.modcron.node.TriggerHost.class},
                (p, m, a) ->
                    switch (m.getName()) {
                      case "config" -> config;
                      case "http" -> (com.modcron.node.HttpSource) (method, path, h) -> {
                        handler[0] = h;
                        return () -> {};
                      };
                      case "service" -> new SlackBot(FakeSlack.TOKEN, FakeSlack.SIGNING, "http://127.0.0.1:1");
                      case "now" -> java.time.Instant.ofEpochSecond(1_765_000_000L);
                      case "log" -> logger;
                      case "memory" -> com.modcron.node.NodeMemory.UNCOUNTED;
                      case "emit" -> throw refusal;
                      case "newMessage" -> null;
                      default -> null;
                    });
    SlackIn in = new SlackIn();
    in.listen(host);
    byte[] body = callback("EvBusy", message("hello")).getBytes(StandardCharsets.UTF_8);
    for (int i = 0; i < requests; i++) {
      var req =
          new com.modcron.node.HttpRequest(
              "POST", PATH, Map.of(),
              Map.of("x-slack-request-timestamp", List.of("1765000000"),
                  "x-slack-signature", List.of(SlackIn.sign(FakeSlack.SIGNING, 1_765_000_000L, body))),
              "application/json", body, null, null);
      handler[0].handle(req, new com.modcron.node.PendingReply() {
        @Override public boolean send(HttpReply reply) { return answers.add(reply); }
        @Override public boolean isOpen() { return true; }
      });
    }
    return answers;
  }

  @Test
  void aBackedUpFlowIsAnswered503SoSlackSendsTheEventAgain() throws Exception {
    List<HttpReply> answers = refusedBy(new com.modcron.node.Overloaded("the inbox of a node is closed"), 2);
    for (HttpReply r : answers) { // the event was not taken, so its repeat is not taken for a duplicate
      assertThat(r.status()).isEqualTo(503);
      assertThat(r.headers()).containsEntry("Retry-After", "5");
      assertThat(text(r)).contains("flow-busy").doesNotContain("inbox");
    }
  }

  @Test
  void aDisabledTriggerAnswers503AndIsNotCalledBusy() throws Exception {
    HttpReply r = refusedBy(new com.modcron.node.TriggerDisabled("disabled"), 1).getFirst();
    assertThat(r.status()).isEqualTo(503);
    assertThat(text(r)).isEqualTo("Unavailable.");
  }

  @Test
  void anEventIdIsClaimedOnceAndReleasedWhenTheFlowRefusedIt() {
    SlackIn.Seen seen = new SlackIn.Seen(2);
    assertThat(seen.claim("a")).isTrue();
    assertThat(seen.claim("a")).isFalse();
    seen.release("a");
    assertThat(seen.claim("a")).isTrue();
    seen.claim("b");
    seen.claim("c"); // only the newest two are remembered
    assertThat(seen.claim("a")).isTrue();
  }
}
