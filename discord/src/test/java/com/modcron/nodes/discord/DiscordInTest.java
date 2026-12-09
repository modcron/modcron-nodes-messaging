// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.HttpReply;
import com.modcron.node.Message;
import com.modcron.node.Problem;
import com.modcron.testing.NodeHarness;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DiscordInTest {
  static final JsonMapper JSON = JsonMapper.builder().build();
  static final String GUILD = "444444444444444444";

  static final String COMMAND =
      "{\"id\":\"1001\",\"application_id\":\"333\",\"type\":2,\"token\":\"tok-abcdefgh\",\"guild_id\":\"" + GUILD
          + "\",\"channel_id\":\"222\",\"locale\":\"en-US\","
          + "\"member\":{\"user\":{\"id\":\"9\",\"username\":\"ada\",\"global_name\":\"Ada\"},\"roles\":[\"r1\"]},"
          + "\"data\":{\"id\":\"5\",\"name\":\"weather\",\"type\":1,\"options\":["
          + "{\"name\":\"forecast\",\"type\":1,\"options\":[{\"name\":\"city\",\"type\":3,\"value\":\"Oslo\"},{\"name\":\"days\",\"type\":4,\"value\":3}]}]}}";

  static final String BUTTON =
      "{\"id\":\"1002\",\"application_id\":\"333\",\"type\":3,\"token\":\"tok-button00\",\"guild_id\":\"" + GUILD
          + "\",\"channel_id\":\"222\",\"user\":{\"id\":\"9\",\"username\":\"ada\"},\"message\":{\"id\":\"555\"},"
          + "\"data\":{\"custom_id\":\"approve-7\",\"component_type\":2}}";

  static final String FORM =
      "{\"id\":\"1003\",\"application_id\":\"333\",\"type\":5,\"token\":\"tok-form0000\",\"guild_id\":\"" + GUILD
          + "\",\"channel_id\":\"222\",\"user\":{\"id\":\"9\",\"username\":\"ada\"},"
          + "\"data\":{\"custom_id\":\"feedback\",\"components\":[{\"type\":1,\"components\":[{\"type\":4,\"custom_id\":\"why\",\"value\":\"because\"}]}]}}";

  final Signer discord = new Signer();

  NodeHarness.Builder node(Map<String, ?> extra) {
    Map<String, Object> c = new HashMap<>(Map.of("app", "app", "path", "/discord"));
    c.putAll(extra);
    return NodeHarness.of(DiscordIn.class)
        .config(c)
        .service("app", new DiscordApp(discord.publicKeyHex(), "333", null))
        .startingAt(java.time.Instant.parse("2026-12-09T10:00:00Z"));
  }

  static final long NOW = java.time.Instant.parse("2026-12-09T10:00:00Z").getEpochSecond();

  HttpReply post(NodeHarness h, String body) {
    return post(h, body, discord.headers(NOW, body));
  }

  HttpReply post(NodeHarness h, String body, Map<String, String> headers) {
    return h.http("POST", "/discord", headers, body.getBytes(StandardCharsets.UTF_8), Duration.ofSeconds(10));
  }

  static JsonNode json(HttpReply r) {
    return JSON.readTree(new String(r.body(), StandardCharsets.UTF_8));
  }

  @Test
  void discordsPingIsAnsweredWithAPong() {
    try (NodeHarness h = node(Map.of()).start()) {
      HttpReply r = post(h, "{\"type\":1}");
      assertThat(r.status()).isEqualTo(200);
      assertThat(json(r).path("type").asInt()).isEqualTo(1);
      assertThat(r.headers().get("Content-Type")).startsWith("application/json");
      h.expectNothing(Duration.ofMillis(200)); // a ping is not a Modcron message
    }
  }

  @Test
  void aSlashCommandIsAnsweredThinkingAtOnceAndSentIntoTheFlow() {
    try (NodeHarness h = node(Map.of()).start()) {
      HttpReply r = post(h, COMMAND);
      assertThat(r.status()).isEqualTo(200);
      assertThat(json(r).path("type").asInt()).isEqualTo(5);
      assertThat(json(r).has("data")).isFalse();
      JsonNode p = h.next("out").payload();
      assertThat(p.path("kind").asString()).isEqualTo("command");
      assertThat(p.path("name").asString()).isEqualTo("weather");
      assertThat(p.path("subcommand").asString()).isEqualTo("forecast");
      assertThat(p.path("options").path("city").asString()).isEqualTo("Oslo");
      assertThat(p.path("options").path("days").asInt()).isEqualTo(3);
      assertThat(p.path("interactionId").asString()).isEqualTo("1001");
      assertThat(p.path("applicationId").asString()).isEqualTo("333");
      assertThat(p.path("token").asString()).isEqualTo("tok-abcdefgh");
      assertThat(p.path("guildId").asString()).isEqualTo(GUILD);
      assertThat(p.path("channelId").asString()).isEqualTo("222");
      assertThat(p.path("user").path("username").asString()).isEqualTo("ada");
      assertThat(p.path("user").path("globalName").asString()).isEqualTo("Ada");
      assertThat(p.path("memberRoles").get(0).asString()).isEqualTo("r1");
    }
  }

  @Test
  void thinkingCanBeForThePersonAlone() {
    try (NodeHarness h = node(Map.of("ephemeral", true)).start()) {
      JsonNode a = json(post(h, COMMAND));
      assertThat(a.path("type").asInt()).isEqualTo(5);
      assertThat(a.path("data").path("flags").asInt()).isEqualTo(64);
    }
  }

  @Test
  void aButtonPressIsAcknowledgedInSilenceAndAFormIsReadByItsFields() {
    try (NodeHarness h = node(Map.of()).start()) {
      assertThat(json(post(h, BUTTON)).path("type").asInt()).isEqualTo(6);
      JsonNode b = h.next("out").payload();
      assertThat(b.path("kind").asString()).isEqualTo("button or menu");
      assertThat(b.path("customId").asString()).isEqualTo("approve-7");
      assertThat(b.path("messageId").asString()).isEqualTo("555");
      assertThat(json(post(h, FORM)).path("type").asInt()).isEqualTo(5);
      JsonNode f = h.next("out").payload();
      assertThat(f.path("kind").asString()).isEqualTo("form");
      assertThat(f.path("fields").path("why").asString()).isEqualTo("because");
    }
  }

  @Test
  void autocompleteIsAnsweredWithNoChoicesAndNotSent() {
    try (NodeHarness h = node(Map.of()).start()) {
      JsonNode a = json(post(h, "{\"type\":4,\"data\":{\"name\":\"weather\"}}"));
      assertThat(a.path("type").asInt()).isEqualTo(8);
      assertThat(a.path("data").path("choices")).isEmpty();
      h.expectNothing(Duration.ofMillis(200));
    }
  }

  @Test
  void aRequestNotSignedByDiscordIsRefused401AndNothingIsSent() {
    try (NodeHarness h = node(Map.of()).start()) {
      Signer stranger = new Signer();
      // signed with another key
      assertThat(post(h, COMMAND, stranger.headers(NOW, COMMAND)).status()).isEqualTo(401);
      // the body changed after it was signed
      assertThat(post(h, COMMAND.replace("weather", "other"), discord.headers(NOW, COMMAND)).status()).isEqualTo(401);
      // the timestamp changed after it was signed
      Map<String, String> late = new HashMap<>(discord.headers(NOW, COMMAND));
      late.put("X-Signature-Timestamp", Long.toString(NOW + 1));
      assertThat(post(h, COMMAND, late).status()).isEqualTo(401);
      // no signature headers, a signature that is not hex, one of the wrong length
      assertThat(post(h, COMMAND, Map.of("Content-Type", "application/json")).status()).isEqualTo(401);
      Map<String, String> junk = new HashMap<>(discord.headers(NOW, COMMAND));
      junk.put("X-Signature-Ed25519", "not hex at all");
      assertThat(post(h, COMMAND, junk).status()).isEqualTo(401);
      junk.put("X-Signature-Ed25519", "abcd");
      assertThat(post(h, COMMAND, junk).status()).isEqualTo(401);
      h.expectNothing(Duration.ofMillis(200));
      assertThat(h.log()).anyMatch(l -> l.contains("Refused a request: it is not signed with this application's key"));
      assertThat(h.log()).anyMatch(l -> l.contains("has no signature headers"));
    }
  }

  @Test
  void aSignedRequestWithAStaleOrFutureTimestampIsRefused() {
    try (NodeHarness h = node(Map.of()).start()) {
      for (long at : new long[] {NOW - 301, NOW + 301, NOW - 3600}) {
        assertThat(post(h, COMMAND, discord.headers(at, COMMAND)).status()).as("at " + at).isEqualTo(401);
      }
      assertThat(post(h, COMMAND, discord.headers(NOW - 299, COMMAND)).status()).isEqualTo(200);
      assertThat(post(h, COMMAND, discord.headers(NOW + 299, COMMAND)).status()).isEqualTo(200);
      assertThat(h.log()).anyMatch(l -> l.contains("is signed, but its timestamp is not within 5 minutes"));
    }
  }

  @Test
  void aSignedRequestOverTheLimitIsRefusedInWordsBeforeItIsRead() {
    try (NodeHarness h = node(Map.of()).start()) {
      String big = "{\"type\":1,\"pad\":\"" + "p".repeat(DiscordIn.MAX_BODY) + "\"}";
      HttpReply r = post(h, big);
      assertThat(r.status()).isEqualTo(413);
      assertThat(new String(r.body(), StandardCharsets.UTF_8)).isEqualTo("Too large.");
      assertThat(h.log()).anyMatch(l -> l.contains("Refused a request: it is 1.0 MiB, over the 1 MiB taken") || l.contains("over the 1 MiB taken"));
      h.expectNothing(Duration.ofMillis(200));
      assertThat(post(h, COMMAND).status()).isEqualTo(200); // the node goes on
    }
  }

  @Test
  void aSignedRequestWithContentWeDoNotKnowIsSaidInWords() {
    try (NodeHarness h = node(Map.of()).start()) {
      HttpReply r = post(h, "{\"type\":99}");
      assertThat(r.status()).isEqualTo(400);
      assertThat(new String(r.body(), StandardCharsets.UTF_8)).isEqualTo("Unknown interaction type 99.");
      HttpReply r2 = post(h, "{\"id\":\"1\"}");
      assertThat(r2.status()).isEqualTo(400);
      HttpReply r3 = post(h, "this is not json");
      assertThat(r3.status()).isEqualTo(400);
      assertThat(new String(r3.body(), StandardCharsets.UTF_8)).isEqualTo("The body is not JSON.");
    }
  }

  @Test
  void whatIsNotInHearOrNotFromAllowedServersIsAnsweredInWordsAndNotSent() {
    try (NodeHarness h = node(Map.of("hear", List.of("command"))).start()) {
      JsonNode a = json(post(h, BUTTON));
      assertThat(a.path("type").asInt()).isEqualTo(4);
      assertThat(a.path("data").path("content").asString()).isEqualTo("This is not available here.");
      assertThat(a.path("data").path("flags").asInt()).isEqualTo(64);
      h.expectNothing(Duration.ofMillis(200));
      assertThat(h.log()).anyMatch(l -> l.contains("Did not pass on a button or menu (not in Hear)"));
    }
    try (NodeHarness h = node(Map.of("allowedServers", List.of("999"))).start()) {
      assertThat(json(post(h, COMMAND)).path("type").asInt()).isEqualTo(4);
      h.expectNothing(Duration.ofMillis(200));
      assertThat(h.log()).anyMatch(l -> l.contains("from a server that is not allowed"));
    }
    try (NodeHarness h = node(Map.of("allowedServers", List.of(GUILD))).start()) {
      assertThat(json(post(h, COMMAND)).path("type").asInt()).isEqualTo(5);
      h.next("out");
    }
  }

  @Test
  void aKeyChangedOnTheRunningServiceIsUsedFromTheNextRequest() {
    NodeHarness.Builder b = node(Map.of());
    try (NodeHarness h = b.start()) {
      assertThat(post(h, COMMAND).status()).isEqualTo(200);
      h.next("out");
      Signer renewed = new Signer();
      b.service("app", new DiscordApp(renewed.publicKeyHex(), "333", null));
      assertThat(post(h, COMMAND).status()).isEqualTo(401);
      assertThat(post(h, COMMAND, renewed.headers(NOW, COMMAND)).status()).isEqualTo(200);
    }
  }

  @Test
  void aWrongKeyIsSaidInWordsAndNeverQuoted() {
    String bad = "not-a-key-" + "zz".repeat(10);
    try (NodeHarness h =
        NodeHarness.of(DiscordIn.class)
            .config(Map.of("app", "app", "path", "/discord"))
            .service("app", new DiscordApp(bad, null, null))
            .start()) {
      String alarm = h.awaitAlarm().text();
      assertThat(alarm).contains("is not one Discord gives").doesNotContain(bad);
      HttpReply r = h.http("POST", "/discord", Map.of(), "{}".getBytes(StandardCharsets.UTF_8), Duration.ofSeconds(5));
      assertThat(r.status()).isEqualTo(503);
      assertThat(new String(r.body(), StandardCharsets.UTF_8)).contains("is not one Discord gives").doesNotContain(bad);
    }
  }

  @Test
  void theAlarmOfAWrongKeyEndsWhenTheKeyIsRight() {
    NodeHarness.Builder b = node(Map.of());
    b.service("app", new DiscordApp("not a key", null, null));
    try (NodeHarness h = b.start()) {
      assertThat(h.awaitAlarm().text()).contains("is not one Discord gives");
      assertThat(post(h, "{\"type\":1}").status()).isEqualTo(503);
      b.service("app", new DiscordApp(discord.publicKeyHex(), null, null));
      assertThat(post(h, "{\"type\":1}").status()).isEqualTo(200);
      assertThat(h.alarm()).isNull();
    }
  }

  @Test
  void theDraftCheckRefusesWhatCannotWork() {
    var in = new DiscordIn();
    java.util.function.Function<Map<String, ?>, List<Problem>> check =
        m -> in.validate(com.modcron.node.Configs.build(DiscordIn.Config.class, m), null);
    assertThat(check.apply(Map.of("app", "a", "path", "/discord"))).isEmpty();
    assertThat(check.apply(Map.of("path", "/discord"))).extracting(Problem::field).contains("app");
    assertThat(check.apply(Map.of("app", "a", "path", "/a b"))).extracting(Problem::field).contains("path");
    assertThat(check.apply(Map.of("app", "a", "path", "/d", "allowedServers", List.of("123", "general"))))
        .singleElement()
        .satisfies(p -> assertThat(p.message()).startsWith("'general' is not a server ID"));
    assertThat(check.apply(Map.of("app", "a", "path", "/d", "hear", List.of("command", "reaction"))))
        .extracting(Problem::field)
        .contains("hear");
  }

  @Test
  void theFlowGetsEachSignedRequestOnceInOrderWhenManyComeTogether() throws Exception {
    try (NodeHarness h = node(Map.of()).start()) {
      int n = 50;
      for (int i = 0; i < n; i++) {
        String body = COMMAND.replace("\"1001\"", "\"" + (2000 + i) + "\"");
        assertThat(post(h, body).status()).isEqualTo(200);
      }
      for (int i = 0; i < n; i++) {
        Message m = h.next("out");
        assertThat(m.payload().path("interactionId").asString()).isEqualTo(Integer.toString(2000 + i));
      }
    }
  }
}
