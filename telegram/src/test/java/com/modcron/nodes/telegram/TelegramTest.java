// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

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
import tools.jackson.databind.node.ObjectNode;

class TelegramTest {
  FakeTelegram t;

  /** What Telegram In sends for a text message in chat 111. */
  static final String FROM_TELEGRAM_IN =
      "{\"updateId\":1000,\"kind\":\"message\",\"messageId\":5,\"chat\":{\"id\":111,"
          + "\"type\":\"private\",\"title\":\"Ada\"},\"text\":\"hi\",\"callbackQueryId\":\"cbq-9\","
          + "\"files\":[{\"kind\":\"document\",\"fileId\":\"doc-1\",\"size\":6,\"name\":\"a.pdf\"}]}";

  @BeforeEach
  void fake() throws Exception {
    t = FakeTelegram.start();
    t.fake.on("POST", FakeTelegram.BOT + "/sendMessage", s -> FakeTelegram.ok(sent(s)));
  }

  @AfterEach
  void close() {
    t.close();
  }

  /** Telegram's result for a send: the Telegram message, with the text it was sent. */
  static ObjectNode sent(com.modcron.kit.testing.FakeService.Seen s) {
    JsonNode b = FakeTelegram.body(s);
    ObjectNode m = FakeTelegram.F.objectNode().put("message_id", 42);
    m.set("chat", FakeTelegram.F.objectNode().set("id", b.path("chat_id")));
    m.put("text", b.path("text").asString(""));
    return m;
  }

  List<JsonNode> sends() {
    return t.fake.seen("POST", FakeTelegram.BOT + "/sendMessage").stream()
        .map(FakeTelegram::body)
        .toList();
  }

  @Test
  void itRepliesInTheChatTheUpdateCameFrom() {
    try (NodeHarness h = t.node(Map.of("text", "You said: {{payload.text}}")).start()) {
      h.send(FROM_TELEGRAM_IN);
      Message out = h.next("out");
      assertThat(sends()).hasSize(1);
      JsonNode b = sends().getFirst();
      assertThat(b.path("chat_id").asLong()).isEqualTo(111);
      assertThat(b.path("chat_id").isNumber()).isTrue();
      assertThat(b.path("text").asString()).isEqualTo("You said: hi");
      assertThat(b.has("parse_mode")).isFalse();
      assertThat(out.payload().path("telegram").path("message_id").asLong()).isEqualTo(42);
      assertThat(out.payload().path("chat").path("id").asLong()).isEqualTo(111); // kept
      assertThat(h.log()).anyMatch(l -> l.contains("Acting as the Telegram bot @modcron_test_bot"));
    }
  }

  @Test
  void aReplyWithButtonsAndFormatting() {
    try (NodeHarness h =
        t.node(
                Map.of(
                    "chat",
                    "@mychannel",
                    "text",
                    "*Pick*",
                    "parseMode",
                    "MarkdownV2",
                    "replyTo",
                    "{{payload.messageId}}",
                    "buttonsPerRow",
                    2,
                    "buttons",
                    List.of(
                        Map.of("label", "Yes", "data", "yes-{{payload.updateId}}"),
                        Map.of("label", "No", "data", "no"),
                        Map.of("label", "Docs", "url", "https://example.com/docs"))))
            .start()) {
      h.send(FROM_TELEGRAM_IN);
      h.next("out");
      JsonNode b = sends().getFirst();
      assertThat(b.path("chat_id").asString()).isEqualTo("@mychannel");
      assertThat(b.path("parse_mode").asString()).isEqualTo("MarkdownV2");
      assertThat(b.path("reply_parameters").path("message_id").asLong()).isEqualTo(5);
      JsonNode rows = b.path("reply_markup").path("inline_keyboard");
      assertThat(rows.size()).isEqualTo(2);
      assertThat(rows.get(0).size()).isEqualTo(2);
      assertThat(rows.get(0).get(0).path("callback_data").asString()).isEqualTo("yes-1000");
      assertThat(rows.get(1).get(0).path("url").asString()).isEqualTo("https://example.com/docs");
    }
  }

  @Test
  void whatTelegramRefusesGoesToTheErrorOutputInItsWords() {
    t.fake.override(
        "POST",
        FakeTelegram.BOT + "/sendMessage",
        s -> FakeTelegram.error(403, "Forbidden: bot was blocked by the user"));
    try (NodeHarness h = t.node(Map.of("text", "hello")).start()) {
      h.send(FROM_TELEGRAM_IN);
      Message err = h.nextError();
      assertThat(err.error().what())
          .isEqualTo("Telegram answered 403: Forbidden: bot was blocked by the user");
    }
  }

  @Test
  void a429IsWaitedOutAsTelegramAsksAndSentOnce() {
    AtomicInteger calls = new AtomicInteger();
    t.fake.override(
        "POST",
        FakeTelegram.BOT + "/sendMessage",
        s -> calls.getAndIncrement() == 0 ? FakeTelegram.throttled(1) : FakeTelegram.ok(sent(s)));
    try (NodeHarness h = t.node(Map.of("text", "hello")).start()) {
      h.send(FROM_TELEGRAM_IN);
      h.next("out");
      assertThat(calls.get()).isEqualTo(2); // the 429 said Telegram did nothing
      assertThat(h.log()).anyMatch(l -> l.contains("429") && l.contains("waiting 1 s"));
    }
  }

  @Test
  void aThrottleLongerThanAMinuteIsSaidInWords() {
    t.fake.override(
        "POST", FakeTelegram.BOT + "/sendMessage", s -> FakeTelegram.throttled(300));
    try (NodeHarness h = t.node(Map.of("text", "hello")).start()) {
      h.send(FROM_TELEGRAM_IN);
      assertThat(h.nextError().error().what())
          .isEqualTo("Telegram answered 429: Too Many Requests: retry after 300; it asked us to"
              + " wait 5 minutes, longer than a call waits (60 seconds)");
      assertThat(sends()).hasSize(1);
    }
  }

  @Test
  void aSendIsNeverRepeatedOnceItMayHaveReachedTelegram() {
    for (Answer lost : List.of(Answer.dropped(), Answer.status(502, "Bad Gateway"))) {
      t.fake.override("POST", FakeTelegram.BOT + "/sendMessage", s -> lost);
      int before = sends().size();
      try (NodeHarness h = t.node(Map.of("text", "only once")).start()) {
        h.send(FROM_TELEGRAM_IN);
        String what = h.nextError().error().what();
        assertThat(what)
            .contains("the request may or may not have been carried out (not repeated, as it is"
                + " not safe to repeat)");
        assertThat(sends().size() - before).as(what).isEqualTo(1);
      }
    }
  }

  @Test
  void textOverTheLimitIsRefusedInWordsUnlessSplitIsOn() {
    String longText = "line one\n" + "x".repeat(5000) + "\nend " + "y ".repeat(1000);
    try (NodeHarness h = t.node(Map.of("text", "{{payload.long}}")).start()) {
      h.send("{\"chat\":{\"id\":111},\"long\":\"" + longText.replace("\n", "\\n") + "\"}");
      assertThat(h.nextError().error().what())
          .startsWith("The text is " + longText.length() + " characters; Telegram takes at most"
              + " 4096 in one Telegram message");
      assertThat(sends()).isEmpty();
    }
    try (NodeHarness h =
        t.node(
                Map.of(
                    "text",
                    "{{payload.long}}",
                    "splitLongText",
                    true,
                    "buttons",
                    List.of(Map.of("label", "OK", "data", "ok"))))
            .start()) {
      h.send("{\"chat\":{\"id\":111},\"long\":\"" + longText.replace("\n", "\\n") + "\"}");
      Message out = h.next("out");
      List<JsonNode> parts = sends();
      assertThat(parts.size()).isGreaterThan(1);
      StringBuilder whole = new StringBuilder();
      for (JsonNode p : parts) {
        assertThat(p.path("text").asString().length()).isLessThanOrEqualTo(4096);
        whole.append(p.path("text").asString());
      }
      assertThat(whole.toString().replaceAll("[\\s]", ""))
          .isEqualTo(longText.replaceAll("[\\s]", ""));
      assertThat(parts.getLast().has("reply_markup")).isTrue();
      assertThat(parts.getFirst().has("reply_markup")).isFalse();
      assertThat(out.payload().path("telegram").size()).isEqualTo(parts.size());
    }
  }

  @Test
  void splittingSaysHowManyPartsWereSentWhenALaterOneFails() {
    AtomicInteger calls = new AtomicInteger();
    t.fake.override(
        "POST",
        FakeTelegram.BOT + "/sendMessage",
        s ->
            calls.getAndIncrement() == 1
                ? FakeTelegram.error(400, "Bad Request: chat not found")
                : FakeTelegram.ok(sent(s)));
    try (NodeHarness h = t.node(Map.of("text", "{{payload.long}}", "splitLongText", true)).start()) {
      h.send("{\"chat\":{\"id\":111},\"long\":\"" + "word ".repeat(2000) + "\"}");
      assertThat(h.nextError().error().what())
          .isEqualTo("1 of 3 parts of the text were sent; part 2 failed: Telegram answered 400: Bad"
              + " Request: chat not found");
    }
  }

  @Test
  void simulatedNothingIsSentAndThePreviewShowsWhatWouldBe() {
    try (NodeHarness h =
        t.node(Map.of("text", "You said: {{payload.text}}")).simulating(true).start()) {
      h.send(FROM_TELEGRAM_IN);
      Message out = h.next("out");
      assertThat(t.fake.seen("POST", FakeTelegram.BOT + "/sendMessage")).isEmpty();
      JsonNode p = out.payload().path("telegram");
      assertThat(p.path("simulated").asBoolean()).isTrue();
      assertThat(p.path("method").asString()).isEqualTo("sendMessage");
      assertThat(p.path("chat").asLong()).isEqualTo(111);
      assertThat(p.path("text").asString()).isEqualTo("You said: hi");
      // the token is checked in the preview too: getMe changes nothing
      assertThat(t.fake.seen("GET", FakeTelegram.BOT + "/getMe")).hasSize(1);
      assertThat(h.log()).anyMatch(l -> l.startsWith("Simulated: would call sendMessage"));
    }
    try (NodeHarness h =
        t.node(Map.of("operation", "send document", "attachment", "a.pdf", "text", "here"))
            .simulating(true)
            .start()) {
      h.send(
          h.message(FROM_TELEGRAM_IN)
              .withAttachment("a.pdf", "application/pdf", "%PDF-1".getBytes(StandardCharsets.UTF_8)));
      JsonNode p = h.next("out").payload().path("telegram");
      assertThat(p.path("method").asString()).isEqualTo("sendDocument");
      assertThat(p.path("attachment").asString()).isEqualTo("a.pdf");
      assertThat(p.path("caption").asString()).isEqualTo("here");
      assertThat(t.fake.seen("POST", FakeTelegram.BOT + "/sendDocument")).isEmpty();
    }
  }

  @Test
  void aPhotoFromAnAttachmentIsUploadedAndOneFromAUrlIsNot() {
    t.fake.on(
        "POST",
        FakeTelegram.BOT + "/sendPhoto",
        s -> FakeTelegram.ok(FakeTelegram.F.objectNode().put("message_id", 43)));
    try (NodeHarness h =
        t.node(Map.of("operation", "send photo", "attachment", "cat.jpg", "text", "a cat"))
            .start()) {
      h.send(
          h.message(FROM_TELEGRAM_IN)
              .withAttachment("cat.jpg", "image/jpeg", "JPEGDATA".getBytes(StandardCharsets.UTF_8)));
      assertThat(h.next("out").payload().path("telegram").path("message_id").asLong())
          .isEqualTo(43);
      var seen = t.fake.seen("POST", FakeTelegram.BOT + "/sendPhoto").getLast();
      assertThat(seen.header("Content-Type")).startsWith("multipart/form-data; boundary=");
      assertThat(seen.text())
          .contains("name=\"chat_id\"\r\n\r\n111\r\n")
          .contains("name=\"caption\"\r\n\r\na cat\r\n")
          .contains("name=\"photo\"; filename=\"cat.jpg\"\r\nContent-Type: image/jpeg")
          .contains("JPEGDATA");
    }
    try (NodeHarness h =
        t.node(Map.of("operation", "send photo", "file", "https://example.com/cat.jpg")).start()) {
      h.send(FROM_TELEGRAM_IN);
      h.next("out");
      JsonNode b = FakeTelegram.body(t.fake.seen("POST", FakeTelegram.BOT + "/sendPhoto").getLast());
      assertThat(b.path("photo").asString()).isEqualTo("https://example.com/cat.jpg");
      assertThat(b.path("chat_id").asLong()).isEqualTo(111);
    }
  }

  @Test
  void editDeleteAnswerAndGetChat() {
    t.fake.on(
        "POST",
        FakeTelegram.BOT + "/editMessageText",
        s -> FakeTelegram.ok(FakeTelegram.F.objectNode().put("message_id", 5)));
    t.fake.on(
        "POST",
        FakeTelegram.BOT + "/deleteMessage",
        s -> FakeTelegram.ok(FakeTelegram.F.booleanNode(true)));
    t.fake.on(
        "POST",
        FakeTelegram.BOT + "/answerCallbackQuery",
        s -> FakeTelegram.ok(FakeTelegram.F.booleanNode(true)));
    t.fake.on(
        "GET",
        FakeTelegram.BOT + "/getChat",
        s -> FakeTelegram.ok(FakeTelegram.F.objectNode().put("id", 111).put("type", "private")));
    try (NodeHarness h = t.node(Map.of("operation", "edit message", "text", "edited")).start()) {
      h.send(FROM_TELEGRAM_IN);
      h.next("out");
      JsonNode b = FakeTelegram.body(t.fake.seen("POST", FakeTelegram.BOT + "/editMessageText").getLast());
      assertThat(b.path("message_id").asLong()).isEqualTo(5);
      assertThat(b.path("text").asString()).isEqualTo("edited");
    }
    try (NodeHarness h = t.node(Map.of("operation", "delete message")).start()) {
      h.send(FROM_TELEGRAM_IN);
      assertThat(h.next("out").payload().path("telegram").asBoolean()).isTrue();
    }
    try (NodeHarness h =
        t.node(Map.of("operation", "answer callback query", "text", "Done", "showAlert", true))
            .start()) {
      h.send(FROM_TELEGRAM_IN);
      h.next("out");
      JsonNode b =
          FakeTelegram.body(t.fake.seen("POST", FakeTelegram.BOT + "/answerCallbackQuery").getLast());
      assertThat(b.path("callback_query_id").asString()).isEqualTo("cbq-9");
      assertThat(b.path("text").asString()).isEqualTo("Done");
      assertThat(b.path("show_alert").asBoolean()).isTrue();
    }
    try (NodeHarness h = t.node(Map.of("operation", "get chat", "resultPath", "payload.info")).start()) {
      h.send(FROM_TELEGRAM_IN);
      assertThat(h.next("out").payload().path("info").path("type").asString()).isEqualTo("private");
      assertThat(t.fake.seen("GET", FakeTelegram.BOT + "/getChat").getLast().q("chat_id"))
          .isEqualTo("111");
    }
  }

  @Test
  void getFileDownloadsIntoAnAttachmentWithinTheLimit() {
    long mib = 1024 * 1024;
    t.fake.on(
        "GET",
        FakeTelegram.BOT + "/getFile",
        s -> {
          ObjectNode f = FakeTelegram.F.objectNode().put("file_id", s.q("file_id"));
          switch (s.q("file_id")) {
            case "doc-1" -> f.put("file_path", "documents/file_1.pdf").put("file_size", 6);
            case "big" -> f.put("file_path", "documents/big.pdf").put("file_size", 3 * mib);
            default -> f.put("file_path", "documents/unsized.pdf");
          }
          return FakeTelegram.ok(f);
        });
    t.fake.on(
        "GET", FakeTelegram.FILES + "/documents/file_1.pdf", s -> Answer.status(200, "%PDF-1"));
    t.fake.on(
        "GET",
        FakeTelegram.FILES + "/documents/unsized.pdf",
        s -> Answer.generated("%PDF", 3 * mib, ""));
    try (NodeHarness h =
        t.node(Map.of("operation", "get file", "downloadLimitMib", 2)).start()) {
      h.send(FROM_TELEGRAM_IN);
      Message out = h.next("out");
      assertThat(out.attachments()).containsKey("file_1.pdf");
      assertThat(new String(out.attachments().get("file_1.pdf").copyBytes(), StandardCharsets.UTF_8))
          .isEqualTo("%PDF-1");
      assertThat(out.payload().path("telegram").path("attachment").asString())
          .isEqualTo("file_1.pdf");

      h.send("{\"files\":[{\"fileId\":\"big\"}]}");
      assertThat(h.nextError().error().what())
          .isEqualTo("The file is 3 MB, larger than the 2 MB this node downloads (Largest file)");
      assertThat(t.fake.seen("GET", FakeTelegram.FILES + "/documents/big.pdf")).isEmpty();

      h.send("{\"files\":[{\"fileId\":\"unsized\"}]}");
      assertThat(h.nextError().error().what())
          .isEqualTo("The file is larger than the 2 MB this node downloads (Largest file)");
    }
  }

  @Test
  void aRefusedTokenRaisesTheAlarmAtStartAndEachSendSaysSo() {
    t.fake.override(
        "GET", FakeTelegram.BOT + "/getMe", s -> FakeTelegram.error(401, "Unauthorized"));
    t.fake.override(
        "POST", FakeTelegram.BOT + "/sendMessage", s -> FakeTelegram.error(401, "Unauthorized"));
    try (NodeHarness h = t.node(Map.of("text", "hi")).start()) {
      assertThat(h.awaitAlarm().text())
          .contains("Telegram refused the bot token of the service 'bot'")
          .contains("Telegram answered 401: Unauthorized");
      h.send(FROM_TELEGRAM_IN);
      assertThat(h.nextError().error().what()).isEqualTo("Telegram answered 401: Unauthorized");
      t.fake.clearOverrides();
      h.send(FROM_TELEGRAM_IN);
      h.next("out");
      assertThat(h.alarm()).isNull();
    }
  }

  @Test
  void aTokenOfTheWrongShapeIsSaidWithoutQuotingIt() {
    try (NodeHarness h =
        NodeHarness.of(Telegram.class)
            .config(Map.of("bot", "bot", "text", "hi"))
            .service("bot", new TelegramBot("not/a-token" + FakeTelegram.KEY, t.base()))
            .start()) {
      h.send(FROM_TELEGRAM_IN);
      String what = h.nextError().error().what();
      assertThat(what).startsWith("The bot token of the Telegram bot service 'bot' is not one");
      assertThat(what).doesNotContain(FakeTelegram.KEY);
      assertThat(t.fake.seen()).isEmpty(); // nothing went to Telegram with it
    }
  }

  @Test
  void theBotTokenIsNeverInWords() {
    List<String> words = new ArrayList<>();
    t.fake.override("POST", FakeTelegram.BOT + "/sendMessage", s -> Answer.dropped());
    t.fake.override("GET", FakeTelegram.BOT + "/getMe", s -> FakeTelegram.error(401, "Unauthorized"));
    t.fake.on("GET", FakeTelegram.BOT + "/getChat", s -> Answer.status(500, "oops"));
    try (NodeHarness h = t.node(Map.of("text", "hi")).start()) {
      h.send(FROM_TELEGRAM_IN);
      words.add(h.nextError().error().what());
      words.add(h.awaitAlarm().text());
      words.addAll(h.log());
    }
    try (NodeHarness h = t.node(Map.of("operation", "get chat")).start()) {
      h.send(FROM_TELEGRAM_IN);
      Message err = h.nextError();
      words.add(err.error().what());
      words.add(err.payload().toString());
      words.addAll(h.log());
    }
    try (NodeHarness h = t.node(Map.of("text", "hi")).simulating(true).start()) {
      h.send(FROM_TELEGRAM_IN);
      words.add(h.next("out").payload().toString());
      words.addAll(h.log());
    }
    assertThat(words).hasSizeGreaterThan(5);
    for (String w : words) {
      assertThat(w).doesNotContain(FakeTelegram.KEY).doesNotContain("*****");
    }
  }

  @Test
  void aTokenChangedOnTheRunningServiceIsUsedFromTheNextMessage() {
    String renewed = "123456789:AAFrenewedTokenNotReal-9876543210_zyx";
    t.fake.on("POST", "/bot" + renewed + "/sendMessage", s -> FakeTelegram.ok(sent(s)));
    NodeHarness.Builder b = t.node(Map.of("text", "hello"));
    try (NodeHarness h = b.start()) {
      h.send(FROM_TELEGRAM_IN);
      h.next("out");
      b.service("bot", new TelegramBot(renewed, t.base()));
      h.send(FROM_TELEGRAM_IN);
      h.next("out");
      assertThat(sends()).hasSize(1); // the old token's path once
      assertThat(t.fake.seen("POST", "/bot" + renewed + "/sendMessage")).hasSize(1);
      assertThat(h.log()).anyMatch(l -> l.contains("changed: its new settings are used"));
    }
  }

  @Test
  void aServiceThatHadNoTokenAtStartWorksOnceItHasOne() throws Exception {
    NodeHarness.Builder b =
        t.node(Map.of("text", "hello")).service("bot", new TelegramBot("", t.base()));
    try (NodeHarness h = b.start()) {
      h.advance(java.time.Duration.ZERO); // the first tick of the engine's schedule runs
      for (int i = 0; i < 100 && h.report().statusText() == null; i++) {
        Thread.sleep(50); // the node starts on its own thread: wait for its status
      }
      String words =
          "Telegram is not set up yet: the bot service 'bot' needs its bot token (from @BotFather).";
      assertThat(h.report().statusText()).isEqualTo(words); // the node's status, not an alarm
      assertThat(h.alarm()).isNull();
      h.send(FROM_TELEGRAM_IN);
      assertThat(h.nextError().error().what()).isEqualTo(words);
      assertThat(h.alarm()).isNull();
      b.service("bot", t.bot());
      h.send(FROM_TELEGRAM_IN);
      h.next("out");
      assertThat(h.alarm()).isNull();
      assertThat(h.report().statusText()).isNull(); // set up now
      assertThat(sends()).hasSize(1);
    }
  }
}
