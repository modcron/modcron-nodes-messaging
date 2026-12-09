// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.kit.testing.FakeService.Seen;
import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class DiscordTest {
  FakeDiscord d;

  /** What Discord In sends for a slash command in channel 222... */
  static final String FROM_DISCORD_IN =
      "{\"kind\":\"command\",\"name\":\"hello\",\"options\":{\"who\":\"Ada\"},\"channelId\":\""
          + FakeDiscord.CHANNEL
          + "\",\"applicationId\":\""
          + FakeDiscord.APP_ID
          + "\",\"token\":\""
          + FakeDiscord.INTERACTION_TOKEN
          + "\",\"messageId\":\"555\",\"discord\":{\"id\":\""
          + FakeDiscord.MESSAGE
          + "\"}}";

  @BeforeEach
  void fake() throws Exception {
    d = FakeDiscord.start();
  }

  @AfterEach
  void close() {
    d.close();
  }

  NodeHarness.Builder node(Map<String, ?> config) {
    return d.send(config);
  }

  static Map<String, Object> with(Object... kv) {
    Map<String, Object> m = new HashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put((String) kv[i], kv[i + 1]);
    }
    return m;
  }

  List<Seen> posts(String path) {
    return d.fake.seen("POST", path);
  }

  // ---------------------------------------------------------------- by webhook

  @Test
  void aWebhookPostsTheTextAndWaitsForTheMessage() {
    try (NodeHarness h =
        node(with("via", "webhook", "webhook", "hook", "content", "Hello {{payload.options.who}}",
                "username", "Modcron", "avatarUrl", "https://example.com/a.png"))
            .start()) {
      h.send(FROM_DISCORD_IN);
      Message out = h.next("out");
      assertThat(posts(FakeDiscord.HOOK)).hasSize(1);
      Seen s = posts(FakeDiscord.HOOK).getFirst();
      assertThat(s.q("wait")).isEqualTo("true");
      JsonNode b = FakeDiscord.body(s);
      assertThat(b.path("content").asString()).isEqualTo("Hello Ada");
      assertThat(b.path("username").asString()).isEqualTo("Modcron");
      assertThat(b.path("avatar_url").asString()).isEqualTo("https://example.com/a.png");
      assertThat(b.path("allowed_mentions").path("parse")).isEmpty(); // nobody is pinged
      assertThat(s.header("User-Agent")).startsWith("DiscordBot (");
      assertThat(out.payload().path("discord").path("id").asString()).isNotEmpty();
      assertThat(out.payload().path("options").path("who").asString()).isEqualTo("Ada"); // kept
      assertThat(h.log()).anyMatch(l -> l.contains("Posting as the Discord webhook 'Test hook'"));
    }
  }

  @Test
  void aWebhookCanPostIntoAThread() {
    try (NodeHarness h =
        node(with("webhook", "hook", "content", "in a thread", "thread", "{{payload.messageId}}")).start()) {
      h.send(FROM_DISCORD_IN);
      h.next("out");
      assertThat(posts(FakeDiscord.HOOK).getFirst().q("thread_id")).isEqualTo("555");
    }
  }

  @Test
  void mentionsPingNobodyUnlessAskedTo() {
    for (var e : Map.of("none", List.of(), "users and roles", List.of("users", "roles"), "everyone too",
        List.of("users", "roles", "everyone")).entrySet()) {
      int before = posts(FakeDiscord.HOOK).size();
      try (NodeHarness h =
          node(with("webhook", "hook", "content", "@everyone", "mentions", e.getKey())).start()) {
        h.send(FROM_DISCORD_IN);
        h.next("out");
        JsonNode parse =
            FakeDiscord.body(posts(FakeDiscord.HOOK).get(before)).path("allowed_mentions").path("parse");
        List<String> got = new ArrayList<>();
        parse.forEach(n -> got.add(n.asString()));
        assertThat(got).containsExactlyInAnyOrderElementsOf((List<String>) e.getValue());
      }
    }
  }

  @Test
  void embedsFromRowsAndFromJsonAreSentWithinDiscordsLimits() {
    try (NodeHarness h =
        node(with("webhook", "hook", "embeds",
                List.of(Map.of("title", "Report for {{payload.options.who}}", "description", "All fine",
                    "color", "#5865F2", "footer", "Modcron", "author", "A bot",
                    "imageUrl", "https://example.com/i.png", "thumbnailUrl", "https://example.com/t.png",
                    "fields", "Disk | 40%\nCPU | 3% | inline")),
                "embedsJson", "[{\"title\":\"From JSON\",\"timestamp\":\"2026-01-01T00:00:00Z\"}]"))
            .start()) {
      h.send(FROM_DISCORD_IN);
      h.next("out");
      JsonNode b = FakeDiscord.body(posts(FakeDiscord.HOOK).getFirst());
      assertThat(b.has("content")).isFalse();
      JsonNode e = b.path("embeds").get(0);
      assertThat(e.path("title").asString()).isEqualTo("Report for Ada");
      assertThat(e.path("color").asInt()).isEqualTo(0x5865F2);
      assertThat(e.path("footer").path("text").asString()).isEqualTo("Modcron");
      assertThat(e.path("image").path("url").asString()).isEqualTo("https://example.com/i.png");
      assertThat(e.path("fields").get(0).path("name").asString()).isEqualTo("Disk");
      assertThat(e.path("fields").get(1).path("inline").asBoolean()).isTrue();
      assertThat(b.path("embeds").get(1).path("title").asString()).isEqualTo("From JSON");
    }
  }

  @Test
  void whatDiscordWouldRefuseIsRefusedInWordsBeforeAnythingIsSent() {
    String longText = "x".repeat(2001);
    Map<String, String> cases = new java.util.LinkedHashMap<>();
    cases.put("{\"t\":\"" + longText + "\"}", "The text is 2001 characters; Discord takes at most 2000");
    try (NodeHarness h = node(with("webhook", "hook", "content", "{{payload.t}}")).start()) {
      for (var c : cases.entrySet()) {
        h.send(c.getKey());
        assertThat(h.nextError().error().what()).startsWith(c.getValue());
      }
    }
    try (NodeHarness h = node(with("webhook", "hook", "content", "{{payload.nothing}}")).start()) {
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what()).isEqualTo("There is nothing to send: give a text, an embed or an attachment");
    }
    try (NodeHarness h =
        node(with("webhook", "hook", "embeds", List.of(Map.of("title", "{{payload.t}}")))).start()) {
      h.send("{\"t\":\"" + "t".repeat(257) + "\"}");
      assertThat(h.nextError().error().what())
          .isEqualTo("Embed 1: the title is 257 characters; Discord takes at most 256");
    }
    try (NodeHarness h =
        node(with("webhook", "hook", "embeds", List.of(Map.of("title", "x", "color", "{{payload.name}}")))).start()) {
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what()).startsWith("Embed 1: the colour must be like #5865F2").contains("not 'hello'");
    }
    try (NodeHarness h =
        node(with("webhook", "hook", "embedsJson", "[{\"description\":\"" + "d".repeat(4000) + "\"},{\"description\":\""
                + "d".repeat(3000) + "\"}]"))
            .start()) {
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what()).startsWith("The embeds have 7000 characters in all");
    }
    try (NodeHarness h = node(with("webhook", "hook", "embedsJson", "not json")).start()) {
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what()).startsWith("The embeds JSON is not JSON");
    }
    try (NodeHarness h =
        node(with("webhook", "hook", "content", "hi", "embedsJson", "[" + "{\"title\":\"a\"},".repeat(10) + "{\"title\":\"b\"}]"))
            .start()) {
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what()).startsWith("There are 11 embeds; Discord takes at most 10");
    }
    assertThat(posts(FakeDiscord.HOOK)).isEmpty();
  }

  // ---------------------------------------------------------------- by bot

  @Test
  void aBotSendsToTheChannelOfTheInteractionWithItsToken() {
    try (NodeHarness h =
        node(with("via", "bot", "bot", "bot", "content", "pong", "replyTo", "{{payload.messageId}}")).start()) {
      h.send(FROM_DISCORD_IN);
      Message out = h.next("out");
      assertThat(posts(FakeDiscord.CHANNEL_MESSAGES)).hasSize(1);
      Seen s = posts(FakeDiscord.CHANNEL_MESSAGES).getFirst();
      assertThat(s.header("Authorization")).isEqualTo("Bot " + FakeDiscord.BOT_TOKEN);
      assertThat(s.q("wait")).isNull();
      JsonNode b = FakeDiscord.body(s);
      assertThat(b.path("message_reference").path("message_id").asString()).isEqualTo("555");
      assertThat(b.path("message_reference").path("fail_if_not_exists").asBoolean(true)).isFalse();
      assertThat(out.payload().path("discord").path("content").asString()).isEqualTo("pong");
      assertThat(h.log()).anyMatch(l -> l.contains("Acting as the Discord bot modcron-test-bot"));
    }
  }

  @Test
  void aChannelThatIsNotAnIdIsSaidInWords() {
    try (NodeHarness h = node(with("via", "bot", "bot", "bot", "content", "x", "channel", "general")).start()) {
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what()).isEqualTo("The channel must be the channel's ID, a long number, not 'general'");
    }
  }

  @Test
  void aBotTokenWithABotInFrontIsTakenAsPasted() {
    NodeHarness.Builder b = node(with("via", "bot", "bot", "bot", "content", "pong"));
    b.service("bot", new DiscordBot("Bot " + FakeDiscord.BOT_TOKEN, d.base() + FakeDiscord.API));
    try (NodeHarness h = b.start()) {
      h.send(FROM_DISCORD_IN);
      h.next("out");
      assertThat(posts(FakeDiscord.CHANNEL_MESSAGES).getFirst().header("Authorization"))
          .isEqualTo("Bot " + FakeDiscord.BOT_TOKEN);
    }
  }

  // ---------------------------------------------------------------- answering an interaction

  @Test
  void anInteractionIsAnsweredWithItsTokenAndEphemeralIfAsked() {
    try (NodeHarness h =
        node(with("via", "interaction", "app", "app", "content", "Hi {{payload.options.who}}", "ephemeral", true))
            .start()) {
      h.send(FROM_DISCORD_IN);
      h.next("out");
      Seen s = posts(FakeDiscord.FOLLOW_UP).getFirst();
      JsonNode b = FakeDiscord.body(s);
      assertThat(b.path("content").asString()).isEqualTo("Hi Ada");
      assertThat(b.path("flags").asInt()).isEqualTo(64);
      assertThat(s.header("Authorization")).isNull(); // an interaction token needs no bot token
    }
  }

  @Test
  void theFirstAnswerIsEditedByLeavingTheMessageIdEmpty() {
    try (NodeHarness h =
        node(with("via", "interaction", "app", "app", "operation", "edit message", "messageId", "", "content", "done"))
            .start()) {
      h.send(FROM_DISCORD_IN);
      h.next("out");
      assertThat(d.fake.seen("PATCH", FakeDiscord.FOLLOW_UP + "/messages/@original")).hasSize(1);
    }
  }

  @Test
  void anInteractionWithNoTokenIsSaidInWords() {
    try (NodeHarness h = node(with("via", "interaction", "app", "app", "content", "x")).start()) {
      h.send("{\"applicationId\":\"" + FakeDiscord.APP_ID + "\"}");
      assertThat(h.nextError().error().what()).startsWith("There is no interaction token");
    }
  }

  // ---------------------------------------------------------------- edit and delete

  @Test
  void aMessageIsEditedAndDeletedByItsId() {
    try (NodeHarness h =
        node(with("webhook", "hook", "operation", "edit message", "content", "new text")).start()) {
      h.send(FROM_DISCORD_IN);
      Message out = h.next("out");
      Seen s = d.fake.seen("PATCH", FakeDiscord.HOOK + "/messages/" + FakeDiscord.MESSAGE).getFirst();
      assertThat(FakeDiscord.body(s).path("content").asString()).isEqualTo("new text");
      assertThat(out.payload().path("discord").path("content").asString()).isEqualTo("new text");
    }
    try (NodeHarness h = node(with("via", "bot", "bot", "bot", "operation", "delete message")).start()) {
      h.send(FROM_DISCORD_IN);
      JsonNode r = h.next("out").payload().path("discord");
      assertThat(r.path("deleted").asBoolean()).isTrue();
      assertThat(r.path("id").asString()).isEqualTo(FakeDiscord.MESSAGE);
      assertThat(d.fake.seen("DELETE", FakeDiscord.CHANNEL_MESSAGES + "/" + FakeDiscord.MESSAGE)).hasSize(1);
    }
  }

  @Test
  void aMessageIdThatIsNotOneIsSaidInWords() {
    try (NodeHarness h = node(with("webhook", "hook", "operation", "delete message", "messageId", "{{payload.name}}")).start()) {
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what()).isEqualTo("The message ID must be a long number, not 'hello'");
    }
    try (NodeHarness h = node(with("webhook", "hook", "operation", "delete message", "messageId", "{{payload.nothing}}")).start()) {
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what()).isEqualTo("There is no message ID ({{payload.nothing}} is empty)");
    }
  }

  // ---------------------------------------------------------------- a file

  @Test
  void aFileIsUploadedWithTheMessageAsAForm() {
    byte[] file = "%PDF-1 the report".getBytes(StandardCharsets.UTF_8);
    try (NodeHarness h = node(with("webhook", "hook", "content", "here", "attachment", "report.pdf")).start()) {
      h.send(h.message(FROM_DISCORD_IN).withAttachment("report.pdf", "application/pdf", file));
      h.next("out");
      Seen s = posts(FakeDiscord.HOOK).getFirst();
      assertThat(s.header("Content-Type")).startsWith("multipart/form-data; boundary=");
      String form = s.text();
      assertThat(form).contains("name=\"payload_json\"").contains("\"filename\":\"report.pdf\"");
      assertThat(form).contains("name=\"files[0]\"; filename=\"report.pdf\"").contains("%PDF-1 the report");
    }
  }

  @Test
  void aFileOverTheLimitOrMissingIsSaidInWords() {
    try (NodeHarness h =
        node(with("webhook", "hook", "attachment", "big.bin", "fileLimitMib", 1)).start()) {
      h.send(h.message(FROM_DISCORD_IN).withAttachment("big.bin", "application/octet-stream", new byte[1024 * 1024 + 1]));
      assertThat(h.nextError().error().what())
          .isEqualTo("The attachment 'big.bin' is 1.0 MiB; this node uploads at most 1 MiB (Largest file)");
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what())
          .isEqualTo("The Modcron message has no attachment named 'big.bin' (it has none)");
    }
    assertThat(posts(FakeDiscord.HOOK)).isEmpty();
  }

  // ---------------------------------------------------------------- Discord's answers in words

  @Test
  void whatDiscordRefusesGoesToTheErrorOutputInItsWords() {
    d.fake.override("POST", FakeDiscord.CHANNEL_MESSAGES, s -> FakeDiscord.error(404, 10003, "Unknown Channel"));
    try (NodeHarness h = node(with("via", "bot", "bot", "bot", "content", "x")).start()) {
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what())
          .isEqualTo("Discord answered 404: Unknown Channel (10003). The channel does not exist, or the bot cannot see it");
    }
    d.fake.override("POST", FakeDiscord.CHANNEL_MESSAGES, s -> Answer.status(400,
        "{\"message\":\"Invalid Form Body\",\"code\":50035,\"errors\":{\"embeds\":{\"0\":{\"title\":{\"_errors\":"
            + "[{\"code\":\"BASE_TYPE_MAX_LENGTH\",\"message\":\"Must be 256 or fewer in length.\"}]}}}}}"));
    try (NodeHarness h = node(with("via", "bot", "bot", "bot", "content", "x")).start()) {
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what())
          .isEqualTo("Discord answered 400: Invalid Form Body (50035): embeds[0].title: Must be 256 or fewer in length.");
    }
  }

  @Test
  void aRefusedTokenRaisesTheAlarmAndASendSaysSo() {
    d.fake.override("GET", FakeDiscord.API + "/users/@me", s -> FakeDiscord.error(401, 0, "401: Unauthorized"));
    try (NodeHarness h = node(with("via", "bot", "bot", "bot", "content", "x")).start()) {
      assertThat(h.awaitAlarm().text()).contains("Discord refused the token of the service 'bot'");
    }
  }

  @Test
  void aWebhookThatIsGoneRaisesTheAlarm() {
    d.fake.override("GET", FakeDiscord.HOOK, s -> FakeDiscord.error(404, 10015, "Unknown Webhook"));
    try (NodeHarness h = node(with("webhook", "hook", "content", "x")).start()) {
      assertThat(h.awaitAlarm().text()).contains("Unknown Webhook (10015)").contains("deleted");
    }
  }

  @Test
  void aServiceThatIsMissingOrWrongIsSaidInWords() {
    try (NodeHarness h =
        NodeHarness.of(Discord.class)
            .config(with("webhook", "hook", "content", "x"))
            .service("hook", new DiscordWebhook("https://discord.com/not-a-webhook"))
            .start()) {
      assertThat(h.awaitAlarm().text()).contains("is not one Discord gives");
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what()).contains("'hook' is not one Discord gives");
    }
  }

  // ---------------------------------------------------------------- never sent twice

  @Test
  void aSendIsNeverRepeatedOnceItMayHaveReachedDiscord() {
    for (Answer lost : List.of(Answer.dropped(), Answer.status(502, "Bad Gateway"))) {
      d.fake.override("POST", FakeDiscord.HOOK, s -> lost);
      int before = posts(FakeDiscord.HOOK).size();
      try (NodeHarness h = node(with("webhook", "hook", "content", "only once")).start()) {
        h.send(FROM_DISCORD_IN);
        String what = h.nextError().error().what();
        assertThat(what).contains("the request may or may not have been carried out (not repeated");
        assertThat(posts(FakeDiscord.HOOK).size() - before).as(what).isEqualTo(1);
      }
    }
  }

  // ---------------------------------------------------------------- rate limits

  @Test
  void aThrottleIsWaitedOutAsDiscordAsksAndTheSendIsTriedAgain() {
    AtomicInteger calls = new AtomicInteger();
    d.fake.override("POST", FakeDiscord.HOOK,
        s -> calls.getAndIncrement() == 0 ? FakeDiscord.throttled(0.4, false) : Answer.json("{\"id\":\"9\"}"));
    try (NodeHarness h = node(with("webhook", "hook", "content", "hello")).start()) {
      h.send(FROM_DISCORD_IN);
      h.next("out");
      assertThat(calls.get()).isEqualTo(2); // the 429 said Discord did nothing
      assertThat(h.log()).anyMatch(l -> l.contains("rate limited") && l.contains("waiting 1 s"));
    }
  }

  @Test
  void aThrottleLongerThanAMinuteIsSaidInWordsAndWaitedForNoMore() {
    d.fake.override("POST", FakeDiscord.HOOK, s -> FakeDiscord.throttled(300, true));
    try (NodeHarness h = node(with("webhook", "hook", "content", "hello")).start()) {
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what()).contains("You are being rate limited").contains("5 min");
      assertThat(posts(FakeDiscord.HOOK)).hasSize(1);
      // the next send does not even try: Discord has said when
      h.send(FROM_DISCORD_IN);
      assertThat(h.nextError().error().what())
          .startsWith("Discord has asked for calls here to wait")
          .endsWith("nothing was sent, so try again later");
      assertThat(posts(FakeDiscord.HOOK)).hasSize(1);
    }
  }

  @Test
  void aBucketThatIsUsedUpIsWaitedForBeforeTheNextCall() {
    List<Long> times = new ArrayList<>();
    d.fake.override("POST", FakeDiscord.HOOK, s -> {
      times.add(System.nanoTime());
      return FakeDiscord.withLimit(Answer.json("{\"id\":\"9\"}"), "bucket-a", times.size() == 1 ? 0 : 3, 1.2);
    });
    try (NodeHarness h = node(with("webhook", "hook", "content", "hello")).start()) {
      h.send(FROM_DISCORD_IN);
      h.next("out");
      h.send(FROM_DISCORD_IN);
      h.next("out");
      assertThat((times.get(1) - times.get(0)) / 1_000_000).isGreaterThanOrEqualTo(1100);
      assertThat(h.log()).anyMatch(l -> l.contains("rate limit for this webhook is used up: waiting 2 s"));
    }
  }

  @Test
  void anotherWebhooksBucketIsNotWaitedFor() {
    // a bucket is kept for each webhook, channel or application: the bot's channel goes at once
    d.fake.override("POST", FakeDiscord.HOOK,
        s -> FakeDiscord.withLimit(Answer.json("{\"id\":\"9\"}"), "bucket-a", 0, 30));
    try (NodeHarness h = node(with("webhook", "hook", "content", "hello")).start()) {
      h.send(FROM_DISCORD_IN);
      h.next("out");
    }
    try (NodeHarness h = node(with("via", "bot", "bot", "bot", "content", "hello")).start()) {
      long t = System.nanoTime();
      h.send(FROM_DISCORD_IN);
      h.next("out");
      assertThat((System.nanoTime() - t) / 1_000_000).isLessThan(5000);
    }
  }

  // ---------------------------------------------------------------- simulate, secrets

  @Test
  void simulatedNothingIsSentAndThePreviewShowsWhatWouldBe() {
    for (Map<String, Object> c : List.of(
        with("webhook", "hook", "content", "Hi {{payload.options.who}}"),
        with("via", "bot", "bot", "bot", "content", "Hi {{payload.options.who}}"),
        with("via", "interaction", "app", "app", "content", "Hi {{payload.options.who}}"),
        with("webhook", "hook", "operation", "delete message"))) {
      try (NodeHarness h = node(c).simulating(true).start()) {
        h.send(FROM_DISCORD_IN);
        JsonNode p = h.next("out").payload().path("discord");
        assertThat(p.path("simulated").asBoolean()).isTrue();
        if (!c.containsKey("operation")) {
          assertThat(p.path("body").path("content").asString()).isEqualTo("Hi Ada");
        }
        assertThat(p.toString()).doesNotContain(FakeDiscord.HOOK_TOKEN).doesNotContain(FakeDiscord.INTERACTION_TOKEN);
        assertThat(h.log()).anyMatch(l -> l.startsWith("Simulated: would "));
      }
    }
    assertThat(d.fake.seen().stream().filter(s -> !s.method().equals("GET"))).isEmpty();
  }

  @Test
  void noTokenIsEverInWords() {
    List<String> words = new ArrayList<>();
    d.fake.override("POST", FakeDiscord.HOOK, s -> Answer.dropped());
    d.fake.override("POST", FakeDiscord.CHANNEL_MESSAGES, s -> FakeDiscord.error(403, 50013, "Missing Permissions"));
    d.fake.override("POST", FakeDiscord.FOLLOW_UP, s -> Answer.status(500, "oops " + FakeDiscord.INTERACTION_TOKEN));
    d.fake.override("GET", FakeDiscord.HOOK, s -> FakeDiscord.error(401, 0, "bad " + FakeDiscord.HOOK_TOKEN));
    for (Map<String, Object> c : List.of(
        with("webhook", "hook", "content", "x"),
        with("via", "bot", "bot", "bot", "content", "x"),
        with("via", "interaction", "app", "app", "content", "x"))) {
      try (NodeHarness h = node(c).start()) {
        h.send(FROM_DISCORD_IN);
        Message err = h.nextError();
        words.add(err.error().what());
        words.addAll(h.log());
        if (c.get("via") == null) {
          words.add(h.awaitAlarm().text());
        }
      }
    }
    try (NodeHarness h = node(with("webhook", "hook", "content", "x")).simulating(true).start()) {
      h.send(FROM_DISCORD_IN);
      words.add(h.next("out").payload().path("discord").toString());
      words.addAll(h.log());
    }
    assertThat(words).hasSizeGreaterThan(8);
    for (String w : words) {
      assertThat(w)
          .doesNotContain(FakeDiscord.HOOK_TOKEN)
          .doesNotContain(FakeDiscord.BOT_TOKEN)
          .doesNotContain(FakeDiscord.INTERACTION_TOKEN);
    }
  }

  @Test
  void aTokenChangedOnTheRunningServiceIsUsedFromTheNextSend() {
    String renewed = "NOTaRealBotToken.renewed.9876543210_zyxwvutsrqponmlkji";
    NodeHarness.Builder b = node(with("via", "bot", "bot", "bot", "content", "hello"));
    try (NodeHarness h = b.start()) {
      h.send(FROM_DISCORD_IN);
      h.next("out");
      b.service("bot", new DiscordBot(renewed, d.base() + FakeDiscord.API));
      h.send(FROM_DISCORD_IN);
      h.next("out");
      var seen = posts(FakeDiscord.CHANNEL_MESSAGES);
      assertThat(seen).hasSize(2);
      assertThat(seen.get(0).header("Authorization")).isEqualTo("Bot " + FakeDiscord.BOT_TOKEN);
      assertThat(seen.get(1).header("Authorization")).isEqualTo("Bot " + renewed);
    }
  }
}
