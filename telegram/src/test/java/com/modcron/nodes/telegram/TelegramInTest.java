// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.PollingTrigger;
import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.node.Context;
import com.modcron.node.Message;
import com.modcron.node.NodeType;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;

class TelegramInTest {
  FakeTelegram t;

  @BeforeEach
  void fake() throws Exception {
    t = FakeTelegram.start();
  }

  @AfterEach
  void close() {
    t.close();
  }

  static List<Long> ids(NodeHarness h) {
    h.awaitHandled(0);
    return h.received("out").stream().map(m -> m.payload().path("updateId").asLong()).toList();
  }

  @Test
  void aBurstArrivesInOrderPageByPageFromTheSavedOffset() {
    for (int i = 0; i < 250; i++) {
      t.message(111, "hello " + i);
    }
    try (NodeHarness h = Rounds.started(t.in(Map.of()))) {
      List<Long> ids = ids(h);
      assertThat(ids).hasSize(250);
      for (int i = 0; i < 250; i++) {
        assertThat(ids.get(i)).isEqualTo(1000L + i);
      }
      // the first run asks from the start; each page is confirmed by asking from after it, at once
      assertThat(t.offsets()).startsWith("-", "1100", "1200", "1250");
      assertThat(t.offsets().subList(4, t.offsets().size())).allMatch(o -> o.equals("1250"));
      assertThat(TelegramIn.offset(h.context(Context.Level.NODE).get(PollingTrigger.PLACE_KEY)))
          .isEqualTo(1250);
      var asked = t.fake.seen("GET", FakeTelegram.BOT + "/getUpdates").getFirst();
      assertThat(asked.q("timeout")).isEqualTo("50");
      assertThat(asked.q("limit")).isEqualTo("100");
      assertThat(asked.q("allowed_updates")).isEqualTo("[\"message\",\"callback_query\"]");
    }
  }

  @Test
  void aServiceWithNoTokenYetIsNotSetUpNotAFailureAndReadsOnceItHasOne() {
    t.message(111, "waiting");
    NodeHarness.Builder b = t.in(Map.of()).service("bot", new TelegramBot("", t.base()));
    try (NodeHarness h = Rounds.started(b)) {
      String words =
          "Telegram is not set up yet: the bot service 'bot' needs its bot token (from @BotFather).";
      assertThat(h.report().statusText()).isEqualTo(words);
      assertThat(h.alarm()).isNull();
      assertThat(h.report().crashes()).isZero();
      assertThat(h.log()).noneMatch(l -> l.contains("NodeError") || l.contains("start failed"));
      b.service("bot", t.bot());
      for (int i = 0; i < 20 && h.received("out").isEmpty(); i++) {
        Rounds.advance(h, Duration.ofSeconds(60));
      }
      assertThat(ids(h)).containsExactly(1000L);
      assertThat(h.report().statusText()).isNull();
    }
  }

  @Test
  void aRestartLosesAndRepeatsNothing() {
    for (int i = 0; i < 3; i++) {
      t.message(111, "before " + i);
    }
    try (NodeHarness h = Rounds.started(t.in(Map.of()))) {
      assertThat(ids(h)).containsExactly(1000L, 1001L, 1002L);
      h.restart(); // as a server restart or an upgrade does: node context stays
      h.advance(java.time.Duration.ZERO); // the poll at start is a tick of the engine's schedule
      Rounds.quiet();
      t.message(111, "after 1");
      t.message(111, "after 2");
      Rounds.until(() -> h.received("out").size() >= 5); // the long poll, with no tick
      Rounds.quiet();
      assertThat(ids(h)).containsExactly(1000L, 1001L, 1002L, 1003L, 1004L);
      // after the restart it went on from the saved place, never from the start
      List<String> offsets = t.offsets();
      assertThat(offsets.subList(offsets.indexOf("1003"), offsets.size())).doesNotContain("-");
      assertThat(offsets.stream().filter(o -> o.equals("-")).count()).isEqualTo(1);
    }
  }

  @Test
  void anUpdateBecomesOnePayloadShape() {
    t.message(111, "hi there");
    t.callback(111, "yes");
    try (NodeHarness h = Rounds.started(t.in(Map.of()))) {
      h.awaitHandled(0);
      List<Message> got = h.received("out");
      JsonNode m = got.get(0).payload();
      assertThat(m.path("updateId").asLong()).isEqualTo(1000);
      assertThat(m.path("kind").asString()).isEqualTo("message");
      assertThat(m.path("messageId").asLong()).isEqualTo(1);
      assertThat(m.path("chat").path("id").asLong()).isEqualTo(111);
      assertThat(m.path("chat").path("type").asString()).isEqualTo("private");
      assertThat(m.path("chat").path("title").asString()).isEqualTo("Ada Lovelace");
      assertThat(m.path("from").path("username").asString()).isEqualTo("ada");
      assertThat(m.path("from").path("name").asString()).isEqualTo("Ada Lovelace");
      assertThat(m.path("text").asString()).isEqualTo("hi there");
      assertThat(m.path("date").asString()).isEqualTo("2025-12-06T05:46:40Z");
      assertThat(m.path("files").isArray()).isTrue();
      assertThat(m.path("update").path("message").path("text").asString()).isEqualTo("hi there");
      JsonNode cb = got.get(1).payload();
      assertThat(cb.path("kind").asString()).isEqualTo("callback_query");
      assertThat(cb.path("callbackQueryId").asString()).isEqualTo("cbq-1001");
      assertThat(cb.path("data").asString()).isEqualTo("yes");
      assertThat(cb.path("messageId").asLong()).isEqualTo(77);
      assertThat(cb.path("chat").path("id").asLong()).isEqualTo(111);
      assertThat(h.log()).anyMatch(l -> l.contains("Telegram bot @modcron_test_bot"));
    }
  }

  @Test
  void onlyTheChosenKindsAreAskedForAndSent() {
    t.message(111, "a message");
    t.callback(111, "a press");
    try (NodeHarness h =
        Rounds.started(t.in(Map.of("updates", List.of("callback_query", "edited_message"))))) {
      assertThat(ids(h)).containsExactly(1001L); // Telegram would not send it; the node drops it
      assertThat(
              t.fake.seen("GET", FakeTelegram.BOT + "/getUpdates").getFirst().q("allowed_updates"))
          .isEqualTo("[\"callback_query\",\"edited_message\"]");
    }
  }

  @Test
  void allowedChatsDropTheRestAndCountThemInTheLog() {
    t.message(111, "from an allowed person");
    t.message(222, "from a stranger");
    t.groupMessage(-100123, "TheGroup", "in an allowed group");
    t.groupMessage(-100456, null, "in another group");
    try (NodeHarness h =
        Rounds.started(t.in(Map.of("allowedChats", List.of("111", "@thegroup"))))) {
      assertThat(ids(h)).containsExactly(1000L, 1002L);
      assertThat(h.log())
          .anyMatch(
              l ->
                  l.contains("Dropped an update from chat 222 (private)")
                      && l.contains("1 update dropped"))
          .anyMatch(
              l ->
                  l.contains("Dropped an update from chat -100456 (supergroup)")
                      && l.contains("2 updates dropped"));
      // dropped updates are confirmed too: the place is past them
      assertThat(TelegramIn.offset(h.context(Context.Level.NODE).get(PollingTrigger.PLACE_KEY)))
          .isEqualTo(1004);
    }
  }

  @Test
  void anotherReaderOfTheBotIsSaidInWordsAndTriedUntilItEnds() {
    t.message(111, "hi");
    t.fake.override(
        "GET",
        FakeTelegram.BOT + "/getUpdates",
        s ->
            FakeTelegram.error(
                409,
                "Conflict: terminated by other getUpdates request; make sure that only one bot"
                    + " instance is running"));
    try (NodeHarness h = Rounds.started(t.in(Map.of()))) {
      assertThat(h.log())
          .anyMatch(
              l ->
                  l.contains("Telegram answered 409: Conflict: terminated by other getUpdates")
                      && l.contains("Something else is reading this bot's updates")
                      && l.contains("Only one may read a bot's updates at a time"));
      for (int n = 0; n < 8; n++) {
        Rounds.advance(h, Duration.ofMinutes(20));
      }
      assertThat(h.report().crashes()).isZero();
      assertThat(h.alarm().text()).contains("Telegram answered 409");
      t.fake.clearOverrides();
      Rounds.advance(h, Duration.ofMinutes(20));
      Rounds.until(() -> h.received("out").size() == 1);
      Rounds.quiet();
      assertThat(h.alarm()).isNull();
    }
  }

  // guards a token tried for ever against a service that refuses it
  @Test
  void aTokenRefusedFiveTimesIsNotTriedAgain() {
    t.fake.override(
        "GET", FakeTelegram.BOT + "/getMe", s -> FakeTelegram.error(401, "Unauthorized"));
    try (NodeHarness h = Rounds.started(t.in(Map.of()))) {
      for (int n = 0; n < 20; n++) {
        Rounds.advance(h, Duration.ofMinutes(20));
      }
      assertThat(t.fake.seen("GET", FakeTelegram.BOT + "/getMe")).hasSize(5);
      assertThat(h.alarm().text()).contains("Telegram refused the sign-in 5 times");
      // the engine cuts a long alarm at its end: what to do must come before the cut
      assertThat(h.alarm().text().indexOf("Correct the bot token in Settings")).isBetween(0, 120);
    }
  }

  // guards a stopped trigger that stays stopped after the token was put right, or tries the old one again
  @Test
  void aCorrectedTokenIsTriedByItselfAndTheRefusedOneNoMore() {
    String corrected = "123456789:AAFcorrectedTokenNotReal-9876543210_qrs";
    String bot2 = "/bot" + corrected;
    t.fake.override(
        "GET", FakeTelegram.BOT + "/getMe", s -> FakeTelegram.error(401, "Unauthorized"));
    t.fake.on("GET", bot2 + "/getMe", s -> FakeTelegram.ok(FakeTelegram.me()));
    t.fake.on("GET", bot2 + "/getUpdates", t::getUpdates);
    t.message(111, "waiting");
    NodeHarness.Builder b = t.in(Map.of());
    try (NodeHarness h = Rounds.started(b)) {
      for (int n = 0; n < 20; n++) {
        Rounds.advance(h, Duration.ofMinutes(20));
      }
      assertThat(t.fake.seen("GET", FakeTelegram.BOT + "/getMe")).hasSize(5);
      b.service("bot", new TelegramBot(corrected, t.base()));
      Rounds.advance(h, TelegramIn.RETRY_STEP);
      Rounds.until(() -> h.received("out").size() == 1);
      Rounds.quiet();
      assertThat(t.fake.seen("GET", FakeTelegram.BOT + "/getMe")).hasSize(5);
      assertThat(h.alarm()).isNull();
    }
  }

  // guards an alarm that calls a setting nobody can use an outage
  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "token of the wrong form, abc, http://127.0.0.1:9",
    "Bot API server without a scheme, 123456789:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA, example.invalid",
  })
  void aSettingThatCannotBeUsedAsksForAChange(String row, String token, String server) {
    NodeHarness.Builder b = t.in(Map.of()).service("bot", new TelegramBot(token, server));
    try (NodeHarness h = Rounds.started(b)) {
      for (int n = 0; n < 8; n++) {
        Rounds.advance(h, Duration.ofMinutes(20));
      }
      assertThat(h.report().crashes()).isZero();
      assertThat(h.alarm().text()).contains("needs a change by an operator");
    }
  }

  // guards an answer with no stop of its own since the kit dropped its default one
  @Test
  void anAnswerOverTenMegabytesIsRefusedInWords() {
    t.fake.override(
        "GET",
        FakeTelegram.BOT + "/getUpdates",
        s -> Answer.status(
            200, "{\"ok\":true,\"result\":[],\"pad\":\"" + "x".repeat(11 * 1024 * 1024) + "\"}"));
    try (NodeHarness h = Rounds.started(t.in(Map.of()))) {
      assertThat(h.awaitAlarm().text()).contains("10 MB");
    }
  }

  @Test
  void aRefusedTokenRaisesTheSignInAlarmAtOnce() {
    t.fake.override(
        "GET", FakeTelegram.BOT + "/getMe", s -> FakeTelegram.error(401, "Unauthorized"));
    try (NodeHarness h = Rounds.started(t.in(Map.of()))) {
      String alarm = h.awaitAlarm().text();
      assertThat(alarm).contains("Telegram refused the sign-in").contains("401: Unauthorized");
      t.fake.clearOverrides();
      Rounds.advance(h, TelegramIn.RETRY_STEP);
      assertThat(h.alarm()).isNull();
    }
  }

  @Test
  void aThrottledPollWaitsAsLongAsTelegramAsks() {
    t.message(111, "hi");
    AtomicInteger calls = new AtomicInteger();
    t.fake.override(
        "GET",
        FakeTelegram.BOT + "/getUpdates",
        s -> calls.getAndIncrement() == 0 ? FakeTelegram.throttled(3) : t.getUpdates(s));
    try (NodeHarness h = Rounds.started(t.in(Map.of()))) {
      assertThat(ids(h)).containsExactly(1000L);
      assertThat(h.log()).anyMatch(l -> l.contains("429") && l.contains("waiting 3 s"));
      assertThat(h.alarm()).isNull();
    }
  }

  @Test
  void filesAreReferencesUnlessDownloadingIsOn() {
    t.document(111, "report.pdf", 1000L);
    try (NodeHarness h = Rounds.started(t.in(Map.of()))) {
      h.awaitHandled(0);
      Message m = h.received("out").getFirst();
      JsonNode f = m.payload().path("files").get(0);
      assertThat(f.path("kind").asString()).isEqualTo("document");
      assertThat(f.path("fileId").asString()).isEqualTo("doc-1000");
      assertThat(f.path("size").asLong()).isEqualTo(1000);
      assertThat(f.path("name").asString()).isEqualTo("report.pdf");
      assertThat(m.payload().path("text").asString()).isEqualTo("the report");
      assertThat(m.attachments()).isEmpty();
      assertThat(t.fake.seen("GET", FakeTelegram.BOT + "/getFile")).isEmpty();
    }
  }

  @Test
  void downloadingKeepsToTheLimitAndSaysWhyAFileWasNot() {
    long mib = 1024 * 1024;
    t.document(111, "small.pdf", 1000L);
    t.document(111, "big.pdf", 2 * mib); // Telegram says its size: never asked for
    t.document(111, "unsized.pdf", null); // no size given: its answer is over the cap
    t.fake.on(
        "GET",
        FakeTelegram.BOT + "/getFile",
        s ->
            FakeTelegram.ok(
                FakeTelegram.F
                    .objectNode()
                    .put("file_id", s.q("file_id"))
                    .put("file_path", "documents/" + s.q("file_id") + ".pdf")));
    t.fake.on(
        "GET", FakeTelegram.FILES + "/documents/doc-1000.pdf", s -> Answer.status(200, "%PDF-1"));
    t.fake.on(
        "GET",
        FakeTelegram.FILES + "/documents/doc-1002.pdf",
        s -> Answer.generated("%PDF", 2 * mib, "").withLength());
    try (NodeHarness h =
        Rounds.started(t.in(Map.of("downloadFiles", true, "downloadLimitMib", 1)))) {
      h.awaitHandled(0);
      List<Message> got = h.received("out");
      assertThat(got).hasSize(3);
      Message small = got.get(0);
      assertThat(small.attachments()).containsKey("small.pdf");
      assertThat(small.attachments().get("small.pdf").size()).isEqualTo(6);
      assertThat(small.payload().path("files").get(0).path("attachment").asString())
          .isEqualTo("small.pdf");
      JsonNode big = got.get(1).payload().path("files").get(0);
      assertThat(big.path("notDownloaded").asString())
          .isEqualTo("It is 2 MB, larger than the 1 MB limit");
      assertThat(got.get(1).attachments()).isEmpty();
      JsonNode unsized = got.get(2).payload().path("files").get(0);
      assertThat(unsized.path("notDownloaded").asString())
          .isEqualTo("It is larger than the 1 MB limit");
      assertThat(t.fake.seen("GET", FakeTelegram.BOT + "/getFile"))
          .extracting(s -> s.q("file_id"))
          .containsExactly("doc-1000", "doc-1002");
    }
  }

  @Test
  void aStrangersFileIsNeverDownloaded() {
    t.document(222, "from-a-stranger.pdf", 1000L);
    try (NodeHarness h =
        Rounds.started(
            t.in(Map.of("downloadFiles", true, "allowedChats", List.of("111"))))) {
      assertThat(ids(h)).isEmpty();
      assertThat(t.fake.seen("GET", FakeTelegram.BOT + "/getFile")).isEmpty();
    }
  }

  @Test
  void triggeredByHandItEndsTheHeldPollAndLooksAtOnceLosingAndDoublingNothing() {
    try (NodeHarness h = Rounds.started(t.in(Map.of()))) {
      // Telegram holds the next poll open (as it does for 50 s when nothing is new)
      int before = t.fake.seen("GET", FakeTelegram.BOT + "/getUpdates").size();
      t.fake.override("GET", FakeTelegram.BOT + "/getUpdates", s -> Answer.silent());
      Rounds.until(() -> t.fake.seen("GET", FakeTelegram.BOT + "/getUpdates").size() > before);
      Rounds.sleep(200);
      t.fake.clearOverrides();
      t.message(111, "now");
      long t0 = System.nanoTime();
      var made = h.trigger();
      long ms = (System.nanoTime() - t0) / 1_000_000;
      // a hang bound only: the held poll would end by itself much later
      assertThat(ms).as("ms for the trigger by hand").isLessThan(30_000);
      assertThat(made).hasSize(1);
      var seen = t.fake.seen("GET", FakeTelegram.BOT + "/getUpdates");
      assertThat(seen.subList(before, seen.size()))
          .as("by hand: no waiting at Telegram")
          .anyMatch(s -> "0".equals(s.q("timeout")));
      // the loop goes on after it
      t.message(111, "later");
      Rounds.until(() -> h.received("out").size() == 2);
      Rounds.quiet();
      assertThat(ids(h)).containsExactly(1000L, 1001L);
      assertThat(h.alarm()).isNull();
    }
  }

  @Test
  void triggeredByHandWhileAnAnsweredPollDownloadsItsFilesItWaitsForThem() {
    t.fake.on(
        "GET",
        FakeTelegram.BOT + "/getFile",
        s ->
            FakeTelegram.ok(
                FakeTelegram.F
                    .objectNode()
                    .put("file_id", s.q("file_id"))
                    .put("file_path", "documents/" + s.q("file_id") + ".pdf")));
    java.util.concurrent.atomic.AtomicInteger files =
        new java.util.concurrent.atomic.AtomicInteger();
    for (String id : List.of("doc-1000", "doc-1001")) {
      t.fake.on(
          "GET",
          FakeTelegram.FILES + "/documents/" + id + ".pdf",
          s -> {
            files.incrementAndGet();
            Rounds.sleep(500);
            return Answer.status(200, "%PDF-1");
          });
    }
    try (NodeHarness h = Rounds.started(t.in(Map.of("downloadFiles", true)))) {
      t.document(111, "a.pdf", 6L);
      t.document(111, "b.pdf", 6L);
      Rounds.until(() -> files.get() == 1); // answered; downloading the first file
      // waits for the first (a page holds one update's files), then looks and gets the second
      var made = h.trigger();
      assertThat(made).hasSizeLessThanOrEqualTo(1);
      Rounds.quiet();
      assertThat(ids(h)).containsExactly(1000L, 1001L);
      assertThat(files.get()).as("each file downloaded once").isEqualTo(2);
      assertThat(h.received("out")).allMatch(m -> m.attachments().size() == 1);
    }
  }

  @Test
  void theBotTokenIsNeverInWords() {
    t.message(111, "hi");
    t.fake.override(
        "GET",
        FakeTelegram.BOT + "/getUpdates",
        s -> FakeTelegram.error(409, "Conflict: terminated by other getUpdates request"));
    List<String> words = new ArrayList<>();
    try (NodeHarness h = Rounds.started(t.in(Map.of()))) {
      for (int i = 0; i < 8 && h.report().crashes() == 0; i++) {
        Rounds.advance(h, Duration.ofMinutes(5));
      }
      words.addAll(h.log());
      h.alarmHistory().forEach(e -> words.add(e.toString()));
    }
    t.fake.override(
        "GET", FakeTelegram.BOT + "/getMe", s -> FakeTelegram.error(401, "Unauthorized"));
    try (NodeHarness h = Rounds.started(t.in(Map.of()))) {
      words.add(h.awaitAlarm().text());
      words.addAll(h.log());
    }
    assertThat(words).isNotEmpty();
    for (String w : words) {
      assertThat(w).doesNotContain(FakeTelegram.KEY).doesNotContain("*****");
    }
  }

  /** The type is marked as taking outside input, so nodes after it can warn. */
  @Test
  void itIsMarkedAsTakingOutsideInput() {
    assertThat(TelegramIn.class.getAnnotation(NodeType.class).takesOutsideInput()).isTrue();
    assertThat(Telegram.class.getAnnotation(NodeType.class).takesOutsideInput()).isFalse();
  }

  @Test
  void aNewTokenForTheSameBotIsUsedFromTheNextPollWithoutAReset() {
    // the token revoked at @BotFather and a new one given to the running service: a secret, so
    // no deploy restarts the node
    String renewed = "123456789:AAFrenewedTokenNotReal-9876543210_zyx";
    String bot2 = "/bot" + renewed;
    t.fake.on("GET", bot2 + "/getMe", s -> FakeTelegram.ok(FakeTelegram.me()));
    t.fake.on("GET", bot2 + "/getUpdates", t::getUpdates);
    t.message(111, "before");
    NodeHarness.Builder b = t.in(Map.of());
    try (NodeHarness h = Rounds.started(b)) {
      Rounds.until(() -> h.received("out").size() == 1);
      // the old token stops working, as at Telegram once it is revoked
      t.fake.override("GET", FakeTelegram.BOT + "/getUpdates", s -> FakeTelegram.error(401, "Unauthorized"));
      b.service("bot", new TelegramBot(renewed, t.base()));
      t.message(111, "after");
      Rounds.until(() -> h.received("out").size() == 2);
      Rounds.quiet();
      assertThat(ids(h)).containsExactly(1000L, 1001L); // from the same place: nothing lost or doubled
      assertThat(t.fake.seen("GET", bot2 + "/getUpdates")).isNotEmpty();
      assertThat(h.alarm()).isNull();
    }
  }

  @Test
  void anotherBotsTokenReadsThatBotsUpdatesAsOnAFirstRun() {
    anotherBot(0);
  }

  @Test
  void anotherBotsTokenWhoseFirstPollFailsNeverSendsTheOldBotsPlace() {
    // the first polls with the other bot's token fail (Telegram down): the next must still send
    // no offset, or Telegram would drop that bot's updates below the old bot's place
    anotherBot(6);
  }

  /** The service given another bot's token; that bot's first {@code failing} getUpdates fail. */
  void anotherBot(int failing) {
    String other = "987654321:AAFotherBotTokenNotReal-0123456789_ab";
    String bot2 = "/bot" + other;
    AtomicInteger asked = new AtomicInteger();
    t.fake.on("GET", bot2 + "/getMe", s -> FakeTelegram.ok(FakeTelegram.me()));
    t.fake.on(
        "GET",
        bot2 + "/getUpdates",
        s -> {
          if (asked.incrementAndGet() <= failing) {
            return FakeTelegram.error(502, "Bad Gateway");
          }
          // the other bot's own update ids are lower than the first bot's place
          var r = FakeTelegram.F.arrayNode();
          if (s.q("offset") == null || Long.parseLong(s.q("offset")) <= 5) {
            r.addObject()
                .put("update_id", 5)
                .putObject("message")
                .put("message_id", 1)
                .put("date", 0)
                .put("text", "to the other bot")
                .putObject("chat")
                .put("id", 111)
                .put("type", "private");
          }
          return FakeTelegram.ok(r);
        });
    t.message(111, "before");
    NodeHarness.Builder b = t.in(Map.of());
    try (NodeHarness h = Rounds.started(b)) {
      Rounds.until(() -> h.received("out").size() == 1);
      b.service("bot", new TelegramBot(other, t.base()));
      if (failing > 0) {
        Rounds.until(() -> asked.get() >= 1);
        for (int i = 0; i < 10 && h.received("out").size() < 2; i++) {
          Rounds.advance(h, Duration.ofMinutes(16)); // the outage's waits
        }
      }
      Rounds.until(() -> h.received("out").size() == 2);
      Rounds.quiet();
      assertThat(ids(h)).containsExactly(1000L, 5L);
      var seen = t.fake.seen("GET", bot2 + "/getUpdates");
      assertThat(seen.subList(0, failing + 1)).allMatch(s -> s.q("offset") == null);
      JsonNode place = h.context(Context.Level.NODE).get(PollingTrigger.PLACE_KEY);
      assertThat(TelegramIn.botOf(place)).isEqualTo("987654321");
      assertThat(TelegramIn.offset(place)).isEqualTo(6);
      // read as on a first run (the backlog Telegram keeps), and said once in the node log
      assertThat(h.log().stream().filter(l -> l.contains("token of another bot")).count())
          .isEqualTo(1);
    }
  }

  /**
   * Telegram In whose stop leaves its place as 0.1.0 saved it: the next update id alone, with no
   * bot number.
   */
  @NodeType(id = "telegram-in-from-0-1-0", name = "Telegram In", category = "telegram")
  public static class As010 extends FakeTelegram.TestIn {
    @Override
    protected void stopping(com.modcron.node.TriggerHost<Config> host) {
      var ctx = host.context(Context.Level.NODE);
      JsonNode place = ctx.get(PollingTrigger.PLACE_KEY);
      if (place != null) {
        ctx.set(PollingTrigger.PLACE_KEY, tools.jackson.databind.node.LongNode.valueOf(
            TelegramIn.offset(place))); // the update id alone, as 0.1.0 saved it
      }
      super.stopping(host);
    }
  }

  @Test
  void anUpgradeFrom010KeepsItsPlaceAndAdoptsTheBotItHas() {
    for (int i = 0; i < 3; i++) {
      t.message(111, "before " + i);
    }
    var b =
        NodeHarness.of(As010.class).config(Map.of("bot", "bot")).service("bot", t.bot());
    try (NodeHarness h = Rounds.started(b)) {
      assertThat(ids(h)).containsExactly(1000L, 1001L, 1002L);
      h.restart(); // the stop leaves a place and no bot number, as 0.1.0 did; then 0.2 starts
      h.advance(java.time.Duration.ZERO); // the poll at start is a tick of the engine's schedule
      Rounds.quiet();
      t.message(111, "after");
      Rounds.until(() -> h.received("out").size() >= 4);
      Rounds.quiet();
      assertThat(ids(h)).containsExactly(1000L, 1001L, 1002L, 1003L); // none again, none lost
      List<String> offsets = t.offsets();
      assertThat(offsets.stream().filter(o -> o.equals("-")).count())
          .as("from the start only on the first run")
          .isEqualTo(1);
      assertThat(TelegramIn.botOf(h.context(Context.Level.NODE).get(PollingTrigger.PLACE_KEY)))
          .isEqualTo("123456789"); // adopted
      assertThat(h.log()).noneMatch(l -> l.contains("another bot"));
    }
  }
}
