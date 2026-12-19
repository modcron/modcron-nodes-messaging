// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.Engine;
import com.modcron.engine.NodeTypeInfo;
import com.modcron.node.Configs;
import com.modcron.node.Problem;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** What the configuration window and bots see of this plugin's types, and their draft checks. */
class CatalogueTest {

  /**
   * A bare "message": not "Telegram message" or "Modcron message", and not part of a name such as
   * edited_message, messageId or the operation "send message", nor the verb ("message a bot").
   */
  static final Pattern BARE_MESSAGE =
      Pattern.compile(
          "(?i)(?<!telegram )(?<!modcron )(?<!send )(?<!edit )(?<!delete )(?<![-._])"
              + "\\bmessages?\\b(?![-._:]|Id| (a|the) bot)");

  static List<NodeTypeInfo> load() {
    Engine engine =
        Engine.builder()
            .classPathNodeTypes(false)
            .nodeTypes(TelegramIn.class, Telegram.class, TelegramBot.class)
            .build();
    engine.start();
    try {
      return engine.monitor().nodeTypes();
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
  }

  @Test
  void everyTypeIsDescribedAndEveryFieldHasHelp() {
    List<NodeTypeInfo> types = load();
    assertThat(types).extracting(NodeTypeInfo::id).containsExactlyInAnyOrder("telegram-in", "telegram");
    for (NodeTypeInfo t : types) {
      assertThat(t.category()).as(t.id()).isEqualTo("messaging");
      assertThat(t.icon()).as(t.id()).isEqualTo("brand-telegram");
      assertThat(t.description()).as(t.id()).contains("Not yet tried against the real Telegram");
      var bot = t.fields().stream().filter(f -> f.name().equals("bot")).findFirst().orElseThrow();
      assertThat(bot.kind()).isEqualTo("service");
      assertThat(bot.serviceType()).isEqualTo("telegram-bot");
      assertThat(bot.required()).isTrue();
      for (var f : t.fields()) {
        assertThat(f.label()).as(t.id() + "." + f.name()).isNotBlank();
        assertThat(f.help()).as(t.id() + "." + f.name()).isNotBlank();
        if (f.templates()) {
          assertThat(f.help()).as(t.id() + "." + f.name() + " says {{path}}").contains("{{path}}");
        }
      }
    }
  }

  @Test
  void telegramInTakesOutsideInputAndAsksForUpdatesByMultiselect() {
    NodeTypeInfo in = load().stream().filter(t -> t.id().equals("telegram-in")).findFirst().get();
    assertThat(in.kind()).isEqualTo("trigger");
    assertThat(in.triggerable()).isTrue();
    var updates = in.fields().stream().filter(f -> f.name().equals("updates")).findFirst().get();
    assertThat(updates.kind()).isEqualTo("multiselect");
    assertThat(updates.options())
        .containsExactly("message", "edited_message", "channel_post", "callback_query");
    assertThat(updates.defaultValue().toString()).isEqualTo("[\"message\",\"callback_query\"]");
    assertThat(in.description()).contains("Anyone can message a bot");
  }

  @Test
  void theServiceHoldsTheTokenAsASecret() {
    Engine engine = Engine.builder().classPathNodeTypes(false).nodeTypes(TelegramBot.class).build();
    engine.start();
    try {
      var bot =
          engine.monitor().serviceTypes().stream()
              .filter(s -> s.id().equals("telegram-bot"))
              .findFirst()
              .orElseThrow();
      assertThat(bot.fields()).extracting("name").containsExactly("token", "apiServer");
      assertThat(bot.fields().get(0).kind()).isEqualTo("secret");
      assertThat(bot.fields().get(0).required()).isTrue();
      assertThat(bot.fields().get(1).defaultValue().asString()).isEqualTo(TelegramBot.TELEGRAM);
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
    assertThat(new TelegramBot(FakeTelegram.TOKEN, null).toString())
        .doesNotContain(FakeTelegram.KEY)
        .contains("https://api.telegram.org");
  }

  @Test
  void textsSayWhichMessageTheyMean() {
    for (NodeTypeInfo t : load()) {
      check(t.id(), t.description());
      for (var f : t.fields()) {
        check(t.id() + "." + f.name(), f.label() + " / " + f.help());
        if (f.fields() != null) {
          for (var g : f.fields()) {
            check(t.id() + "." + f.name() + "." + g.name(), g.label() + " / " + g.help());
          }
        }
      }
    }
  }

  private static void check(String where, String text) {
    var m = BARE_MESSAGE.matcher(text.replace("message:", "").replace("'message'", ""));
    if (m.find()) {
      int at = m.start();
      throw new AssertionError(
          where
              + ": a bare 'message' (say Telegram message or Modcron message) in ..."
              + text.substring(Math.max(0, at - 40), Math.min(text.length(), at + 30))
              + "...");
    }
  }

  // ---------------------------------------------------------------- draft checks

  static List<Problem> problems(Map<String, ?> config) {
    return new Telegram().validate(Configs.build(Telegram.Config.class, config), null);
  }

  @Test
  void theDraftCheckRefusesWhatCannotWork() {
    assertThat(problems(Map.of("bot", "b", "text", "hi"))).isEmpty();
    assertThat(problems(Map.of("bot", "b"))).extracting(Problem::field).contains("text");
    assertThat(problems(Map.of("bot", "b", "text", "x".repeat(5000))))
        .anyMatch(p -> p.field().equals("text") && p.message().contains("Split long text"));
    assertThat(
            problems(
                Map.of("bot", "b", "text", "hi", "splitLongText", true, "parseMode", "HTML")))
        .extracting(Problem::field)
        .contains("splitLongText");
    assertThat(problems(Map.of("bot", "b", "operation", "send photo")))
        .extracting(Problem::field)
        .contains("attachment");
    assertThat(
            problems(
                Map.of(
                    "bot", "b", "operation", "send photo", "attachment", "a", "file", "https://x")))
        .extracting(Problem::field)
        .contains("file");
    assertThat(
            problems(
                Map.of(
                    "bot",
                    "b",
                    "text",
                    "hi",
                    "buttons",
                    List.of(Map.of("label", "both", "data", "d", "url", "https://x")))))
        .extracting(Problem::field)
        .contains("buttons");
    assertThat(problems(Map.of("bot", "b", "operation", "get file", "downloadLimitMib", 50)))
        .extracting(Problem::field)
        .contains("downloadLimitMib");
    assertThat(problems(Map.of("bot", "b", "text", "hi", "resultPath", "flow.x")))
        .extracting(Problem::field)
        .contains("resultPath");
  }

  @Test
  void telegramInRefusesAChatThatIsNeitherIdNorUsername() {
    var c =
        Configs.build(
            TelegramIn.Config.class,
            Map.of("bot", "b", "allowedChats", List.of("123", "-100123", "@chan", "not a chat")));
    assertThat(new TelegramIn().validate(c, null))
        .singleElement()
        .satisfies(p -> assertThat(p.message()).startsWith("'not a chat' is neither"));
  }

  @Test
  void sizesAreSaidInMbAndKbNeverMibOrKib() {
    for (NodeTypeInfo t : load()) {
      org.assertj.core.api.Assertions.assertThat(String.valueOf(t.description()))
          .as(t.id())
          .doesNotContainPattern("[KMG]iB");
      unitsOf(t.id(), t.fields());
    }
  }

  private static void unitsOf(String where, java.util.List<com.modcron.engine.FieldInfo> fields) {
    if (fields == null) {
      return;
    }
    for (var f : fields) {
      org.assertj.core.api.Assertions.assertThat(f.label() + " / " + f.help())
          .as(where + "." + f.name())
          .doesNotContainPattern("[KMG]iB");
      unitsOf(where + "." + f.name(), f.fields());
    }
  }
}
