// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.slack;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class SlackSendTest {
  FakeSlack s;

  /** What Slack In sends for a mention in channel C0123ABCD. */
  static final String FROM_SLACK_IN =
      "{\"eventId\":\"Ev1\",\"kind\":\"app_mention\",\"channel\":\"C0123ABCD\",\"user\":\"U9\","
          + "\"text\":\"<@UBOT> hi\",\"ts\":\"1765000000.000100\",\"threadTs\":\"1765000000.000050\"}";

  @BeforeEach
  void fake() throws Exception {
    s = FakeSlack.start();
  }

  @AfterEach
  void close() {
    s.close();
  }

  @Test
  void itAnswersInTheChannelTheEventCameFrom() {
    try (NodeHarness h = s.send(Map.of("text", "You said: {{payload.text}}")).start()) {
      h.send(FROM_SLACK_IN);
      Message out = h.next("out");
      assertThat(s.posts()).hasSize(1);
      JsonNode b = s.posts().getFirst();
      assertThat(b.path("channel").asString()).isEqualTo("C0123ABCD");
      assertThat(b.path("text").asString()).isEqualTo("You said: <@UBOT> hi");
      assertThat(b.has("thread_ts")).isFalse();
      assertThat(out.payload().path("slack").path("ts").asString()).matches("\\d+\\.\\d{6}");
      assertThat(out.payload().path("channel").asString()).isEqualTo("C0123ABCD"); // kept
      var seen = s.fake.seen("POST", "/chat.postMessage").getFirst();
      assertThat(seen.header("Authorization")).isEqualTo("Bearer " + FakeSlack.TOKEN);
      assertThat(seen.header("Content-Type")).startsWith("application/json");
      assertThat(h.log()).anyMatch(l -> l.contains("Acting as the Slack bot modcron_bot in the workspace Test Team"));
    }
  }

  @Test
  void aReplyInTheThreadAndAlsoInTheChannel() {
    try (NodeHarness h =
        s.send(Map.of("text", "ok", "threadTs", "{{payload.ts}}", "replyBroadcast", true)).start()) {
      h.send(FROM_SLACK_IN);
      h.next("out");
      JsonNode b = s.posts().getFirst();
      assertThat(b.path("thread_ts").asString()).isEqualTo("1765000000.000100");
      assertThat(b.path("reply_broadcast").asBoolean()).isTrue();
    }
    try (NodeHarness h = s.send(Map.of("text", "ok", "threadTs", "not-a-ts")).start()) {
      h.send(FROM_SLACK_IN);
      assertThat(h.nextError().error().what()).startsWith("The thread 'not-a-ts' is not a Slack message's ts");
    }
  }

  @Test
  void aPersonCanBePostedTo() {
    try (NodeHarness h = s.send(Map.of("text", "psst", "channel", "U0123ABCD")).start()) {
      h.send("{}");
      h.next("out");
      assertThat(s.posts().getFirst().path("channel").asString()).isEqualTo("U0123ABCD");
    }
  }

  @Test
  void blocksFromTheFieldOrFromAPath() {
    String layout = "[{\"type\":\"section\",\"text\":{\"type\":\"mrkdwn\",\"text\":\"*hi*\"}}]";
    try (NodeHarness h = s.send(Map.of("text", "fallback", "blocks", layout)).start()) {
      h.send(FROM_SLACK_IN);
      h.next("out");
      assertThat(s.posts().getFirst().path("blocks").get(0).path("type").asString()).isEqualTo("section");
      assertThat(s.posts().getFirst().path("text").asString()).isEqualTo("fallback");
    }
    try (NodeHarness h = s.send(Map.of("blocks", "payload.layout")).start()) {
      h.send("{\"channel\":\"C1\",\"layout\":" + layout + "}");
      h.next("out");
      h.send("{\"channel\":\"C1\",\"layout\":" + SlackApi.JSON.writeValueAsString(layout) + "}"); // as JSON text
      h.next("out");
      assertThat(s.posts().get(1).path("blocks").size()).isEqualTo(1);
      assertThat(s.posts().get(2).path("blocks").size()).isEqualTo(1);
      assertThat(s.posts().get(1).has("text")).isFalse();
      h.send("{\"channel\":\"C1\"}"); // nothing there and no text
      assertThat(h.nextError().error().what()).isEqualTo("There is nothing to post: give text or blocks");
      h.send("{\"channel\":\"C1\",\"layout\":\"{oops\"}");
      assertThat(h.nextError().error().what()).isEqualTo("The blocks at payload.layout are not valid JSON");
      h.send("{\"channel\":\"C1\",\"layout\":{\"a\":1}}");
      assertThat(h.nextError().error().what()).startsWith("The blocks must be a JSON array of blocks");
    }
  }

  @Test
  void tooManyBlocksAndTooLongATextAreRefusedInWords() {
    StringBuilder many = new StringBuilder("[");
    for (int i = 0; i < 51; i++) {
      many.append(i == 0 ? "" : ",").append("{\"type\":\"divider\"}");
    }
    many.append("]");
    try (NodeHarness h = s.send(Map.of("text", "x", "blocks", "payload.b")).start()) {
      h.send("{\"channel\":\"C1\",\"b\":" + many + "}");
      assertThat(h.nextError().error().what()).isEqualTo("There are 51 blocks; Slack takes at most 50 in one post");
    }
    try (NodeHarness h = s.send(Map.of("text", "{{payload.t}}")).start()) {
      h.send("{\"channel\":\"C1\",\"t\":\"" + "x".repeat(40_001) + "\"}");
      assertThat(h.nextError().error().what())
          .startsWith("The text is 40001 characters; Slack takes at most 40000 in one post");
    }
    assertThat(s.posts()).isEmpty();
  }

  @Test
  void whatSlackRefusesGoesToTheErrorOutputInPlainWords() {
    Map<String, String> expected =
        Map.of(
            "channel_not_found", "Slack does not know that channel (channel_not_found)",
            "not_in_channel", "The bot is not in that channel (not_in_channel): invite it with /invite",
            "is_archived", "That channel is archived (is_archived)",
            "msg_too_long", "Slack refused the text as too long (msg_too_long)",
            "internal_error", "Slack failed on its side (internal_error); it may or may not have carried out chat.postMessage",
            "some_new_code", "Slack did not carry out chat.postMessage: some_new_code");
    expected.forEach(
        (code, words) -> {
          s.fake.override("POST", "/chat.postMessage", x -> FakeSlack.error(code));
          try (NodeHarness h = s.send(Map.of("text", "hi")).start()) {
            h.send(FROM_SLACK_IN);
            assertThat(h.nextError().error().what()).as(code).startsWith(words);
          }
        });
    s.fake.override(
        "POST",
        "/chat.postMessage",
        x ->
            Answer.json(
                "{\"ok\":false,\"error\":\"missing_scope\",\"needed\":\"chat:write\",\"provided\":\"app_mentions:read\"}"));
    try (NodeHarness h = s.send(Map.of("text", "hi")).start()) {
      h.send(FROM_SLACK_IN);
      assertThat(h.nextError().error().what())
          .isEqualTo("The app lacks a permission (missing_scope: it needs chat:write): add it under"
              + " OAuth & Permissions and reinstall the app");
    }
    s.fake.override(
        "POST",
        "/chat.postMessage",
        x ->
            Answer.json(
                "{\"ok\":false,\"error\":\"invalid_blocks\",\"response_metadata\":{\"messages\":[\"[ERROR] must be less than 3001 characters [json-pointer:/blocks/0/text/text]\"]}}"));
    try (NodeHarness h = s.send(Map.of("text", "hi")).start()) {
      h.send(FROM_SLACK_IN);
      assertThat(h.nextError().error().what())
          .isEqualTo("Slack refused the blocks (invalid_blocks): they are not a valid Block Kit layout"
              + " ([ERROR] must be less than 3001 characters [json-pointer:/blocks/0/text/text])");
    }
  }

  @Test
  void a429IsWaitedOutAsSlackAsksAndPostedOnce() {
    AtomicInteger calls = new AtomicInteger();
    s.fake.override(
        "POST",
        "/chat.postMessage",
        x -> calls.getAndIncrement() == 0 ? FakeSlack.throttled(1) : FakeSlack.ok(FakeSlack.F.objectNode().put("channel", "C1").put("ts", "1.2")));
    try (NodeHarness h = s.send(Map.of("text", "hello")).start()) {
      h.send(FROM_SLACK_IN);
      h.next("out");
      assertThat(calls.get()).isEqualTo(2); // the 429 said Slack did nothing
      assertThat(h.log()).anyMatch(l -> l.contains("429") && l.contains("waiting 1 s"));
    }
  }

  @Test
  void aThrottleLongerThanAMinuteIsSaidInWordsWithTheWaitSlackAsked() {
    s.fake.override("POST", "/chat.postMessage", x -> FakeSlack.throttled(300));
    try (NodeHarness h = s.send(Map.of("text", "hello")).start()) {
      h.send(FROM_SLACK_IN);
      String what = h.nextError().error().what();
      assertThat(what).contains("429").contains("5 min").contains("longer than a call waits (60 s)");
      assertThat(s.posts()).hasSize(1);
    }
  }

  @Test
  void aPostIsNeverRepeatedOnceItMayHaveReachedSlack() {
    for (Answer lost : List.of(Answer.dropped(), Answer.status(502, "Bad Gateway"))) {
      s.fake.override("POST", "/chat.postMessage", x -> lost);
      int before = s.posts().size();
      try (NodeHarness h = s.send(Map.of("text", "only once")).start()) {
        h.send(FROM_SLACK_IN);
        String what = h.nextError().error().what();
        assertThat(what).contains("may or may not have been carried out");
        assertThat(s.posts().size() - before).as(what).isEqualTo(1);
      }
    }
  }

  @Test
  void aFileIsUploadedInThreeStepsAndItsBytesAreNotSentWithTheToken() {
    byte[] bytes = "%PDF-1 the report".getBytes(StandardCharsets.UTF_8);
    try (NodeHarness h =
        s.send(
                Map.of(
                    "operation", "upload file", "attachment", "r.pdf", "text", "the report",
                    "title", "Report", "fileName", "report.pdf", "threadTs", "{{payload.ts}}"))
            .start()) {
      h.send(h.message(FROM_SLACK_IN).withAttachment("r.pdf", "application/pdf", bytes));
      Message out = h.next("out");
      var reserve = s.fake.seen("POST", "/files.getUploadURLExternal").getFirst();
      assertThat(reserve.text()).isEqualTo("filename=report.pdf&length=" + bytes.length);
      assertThat(reserve.header("Content-Type")).startsWith("application/x-www-form-urlencoded");
      var upload = s.fake.seen("POST", "/upload/F123").getFirst();
      assertThat(upload.body()).isEqualTo(bytes);
      assertThat(upload.header("Authorization")).isNull(); // the token goes to Slack's API only
      JsonNode done = FakeSlack.body(s.fake.seen("POST", "/files.completeUploadExternal").getFirst());
      assertThat(done.path("files").get(0).path("id").asString()).isEqualTo("F123");
      assertThat(done.path("files").get(0).path("title").asString()).isEqualTo("Report");
      assertThat(done.path("channel_id").asString()).isEqualTo("C0123ABCD");
      assertThat(done.path("initial_comment").asString()).isEqualTo("the report");
      assertThat(done.path("thread_ts").asString()).isEqualTo("1765000000.000100");
      assertThat(out.payload().path("slack").path("files").get(0).path("id").asString()).isEqualTo("F123");
    }
  }

  @Test
  void anUploadSaysWhereItStoppedAndNeverRepeatsAStep() {
    byte[] bytes = "data".getBytes(StandardCharsets.UTF_8);
    s.fake.override("POST", "/files.getUploadURLExternal", x -> FakeSlack.error("file_uploads_disabled"));
    try (NodeHarness h = s.send(Map.of("operation", "upload file", "attachment", "a")).start()) {
      h.send(h.message(FROM_SLACK_IN).withAttachment("a", "text/plain", bytes));
      assertThat(h.nextError().error().what())
          .startsWith("Nothing was uploaded: The workspace has file uploads turned off");
    }
    s.fake.clearOverrides();
    s.fake.override("POST", "/upload/F123", x -> Answer.dropped());
    try (NodeHarness h = s.send(Map.of("operation", "upload file", "attachment", "a")).start()) {
      h.send(h.message(FROM_SLACK_IN).withAttachment("a", "text/plain", bytes));
      assertThat(h.nextError().error().what())
          .startsWith("The file was not shared in Slack: sending its bytes failed:")
          .contains("may or may not");
      assertThat(s.fake.seen("POST", "/upload/F123")).hasSize(1);
      assertThat(s.fake.seen("POST", "/files.completeUploadExternal")).isEmpty();
    }
    s.fake.clearOverrides();
    s.fake.override("POST", "/files.completeUploadExternal", x -> FakeSlack.error("channel_not_found"));
    try (NodeHarness h = s.send(Map.of("operation", "upload file", "attachment", "a")).start()) {
      h.send(h.message(FROM_SLACK_IN).withAttachment("a", "text/plain", bytes));
      assertThat(h.nextError().error().what())
          .startsWith("The file's bytes reached Slack but sharing it in the channel failed")
          .contains("channel_not_found");
      assertThat(s.fake.seen("POST", "/files.completeUploadExternal")).hasSize(1);
    }
  }

  @Test
  void anUploadAddressOnAnotherServerIsNotUsed() {
    s.fake.override(
        "POST",
        "/files.getUploadURLExternal",
        x -> FakeSlack.ok(FakeSlack.F.objectNode().put("upload_url", "https://evil.example/up").put("file_id", "F0999ABCD")));
    try (NodeHarness h = s.send(Map.of("operation", "upload file", "attachment", "a")).start()) {
      h.send(h.message(FROM_SLACK_IN).withAttachment("a", "text/plain", "data".getBytes(StandardCharsets.UTF_8)));
      assertThat(h.nextError().error().what()).contains("an upload address on another server (evil.example)");
    }
  }

  @Test
  void aMissingOrEmptyAttachmentIsSaidInWords() {
    try (NodeHarness h = s.send(Map.of("operation", "upload file", "attachment", "nope")).start()) {
      h.send(FROM_SLACK_IN);
      assertThat(h.nextError().error().what()).isEqualTo("The Modcron message has no attachment named 'nope' (it has none)");
      h.send(h.message(FROM_SLACK_IN).withAttachment("nope", "text/plain", new byte[0]));
      assertThat(h.nextError().error().what()).isEqualTo("The attachment 'nope' is empty: Slack does not take an empty file");
    }
  }

  @Test
  void simulatedNothingIsPostedOrUploaded() {
    try (NodeHarness h = s.send(Map.of("text", "You said: {{payload.text}}")).simulating(true).start()) {
      h.send(FROM_SLACK_IN);
      JsonNode p = h.next("out").payload().path("slack");
      assertThat(p.path("simulated").asBoolean()).isTrue();
      assertThat(p.path("method").asString()).isEqualTo("chat.postMessage");
      assertThat(p.path("channel").asString()).isEqualTo("C0123ABCD");
      assertThat(p.path("text").asString()).isEqualTo("You said: <@UBOT> hi");
      assertThat(h.log()).anyMatch(l -> l.startsWith("Simulated: would call chat.postMessage"));
    }
    try (NodeHarness h =
        s.send(Map.of("operation", "upload file", "attachment", "a")).simulating(true).start()) {
      h.send(h.message(FROM_SLACK_IN).withAttachment("a", "text/plain", "data".getBytes(StandardCharsets.UTF_8)));
      JsonNode p = h.next("out").payload().path("slack");
      assertThat(p.path("method").asString()).isEqualTo("files.uploadV2");
      assertThat(p.path("size").asLong()).isEqualTo(4);
    }
    // only auth.test (it changes nothing) went to Slack
    assertThat(s.fake.seen().stream().map(x -> x.method() + " " + x.path()).distinct().toList())
        .containsExactly("GET /auth.test");
  }

  @Test
  void aRefusedTokenRaisesTheAlarmAndClearsWhenSlackTakesItAgain() {
    s.fake.override("GET", "/auth.test", x -> FakeSlack.error("invalid_auth"));
    s.fake.override("POST", "/chat.postMessage", x -> FakeSlack.error("invalid_auth"));
    try (NodeHarness h = s.send(Map.of("text", "hi")).start()) {
      assertThat(h.awaitAlarm().text()).contains("Slack refused the bot token (invalid_auth)");
      h.send(FROM_SLACK_IN);
      assertThat(h.nextError().error().what()).contains("Slack refused the bot token (invalid_auth)");
      s.fake.clearOverrides();
      h.send(FROM_SLACK_IN);
      h.next("out");
      assertThat(h.alarm()).isNull();
    }
  }

  @Test
  void aTokenOfTheWrongShapeIsSaidWithoutQuotingIt() {
    try (NodeHarness h =
        NodeHarness.of(SlackSend.class)
            .config(Map.of("bot", "bot", "text", "hi"))
            .service("bot", new SlackBot("not a token SECRETSECRETSECRET", null, s.base()))
            .start()) {
      h.send(FROM_SLACK_IN);
      String what = h.nextError().error().what();
      assertThat(what).startsWith("The bot token of the Slack bot service 'bot' is not one");
      assertThat(what).doesNotContain("SECRETSECRETSECRET");
      assertThat(s.fake.seen()).isEmpty(); // nothing went to Slack with it
    }
  }

  @Test
  void theSecretsAreNeverInWords() {
    List<String> words = new ArrayList<>();
    s.fake.override("POST", "/chat.postMessage", x -> Answer.status(500, "oops " + FakeSlack.TOKEN + " " + FakeSlack.SIGNING));
    s.fake.override("GET", "/auth.test", x -> FakeSlack.error("invalid_auth"));
    try (NodeHarness h = s.send(Map.of("text", "hi")).start()) {
      h.send(FROM_SLACK_IN);
      Message err = h.nextError();
      words.add(err.error().what());
      words.add(err.payload().toString());
      words.add(h.awaitAlarm().text());
      words.addAll(h.log());
    }
    assertThat(words).isNotEmpty();
    for (String w : words) {
      assertThat(w).doesNotContain("testTokenNotReal").doesNotContain("0123456789abcdef0123");
    }
  }

  @Test
  void aServiceWithNoBotTokenYetIsNotSetUpYetInTheStatusNotAnAlarm() throws Exception {
    NodeHarness.Builder b =
        NodeHarness.of(SlackSend.class)
            .config(Map.of("bot", "bot", "channel", "C1", "text", "hi"))
            .service("bot", new SlackBot("", null, s.base()));
    try (NodeHarness h = b.start()) {
      for (int i = 0; i < 100 && h.report().statusText() == null; i++) {
        Thread.sleep(50); // the node starts on its own thread: wait for its status
      }
      assertThat(h.report().statusText())
          .isEqualTo(
              "Slack is not set up yet: the bot service 'bot' needs its Bot User OAuth Token.");
      assertThat(h.alarm()).isNull();
      assertThat(h.log())
          .anyMatch(
              l ->
                  l.contains(
                      "needs its Bot User OAuth Token (it is on the app's OAuth & Permissions"
                          + " page)."));
      assertThat(h.log()).noneMatch(l -> l.contains("Exception") || l.contains("NodeError"));
    }
  }
}
