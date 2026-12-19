// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.slack;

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
   * A bare "message": not "Slack message" or "Modcron message", and not part of a name such as
   * app_mention's "message" event kind in quotes, the operation "post message", or the verb.
   */
  static final Pattern BARE_MESSAGE =
      Pattern.compile(
          "(?i)(?<!slack )(?<!modcron )(?<!post )(?<![-._`'])\\bmessages?\\b(?![-._:'`])");

  static List<NodeTypeInfo> load() {
    Engine engine =
        Engine.builder()
            .classPathNodeTypes(false)
            .nodeTypes(SlackIn.class, SlackSend.class, SlackBot.class)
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
    assertThat(types).extracting(NodeTypeInfo::id).containsExactlyInAnyOrder("slack-in", "slack-send");
    for (NodeTypeInfo t : types) {
      assertThat(t.category()).as(t.id()).isEqualTo("messaging");
      assertThat(t.icon()).as(t.id()).isEqualTo("brand-slack");
      assertThat(t.description()).as(t.id()).contains("Not yet tried against the real Slack");
      var bot = t.fields().stream().filter(f -> f.name().equals("bot")).findFirst().orElseThrow();
      assertThat(bot.kind()).isEqualTo("service");
      assertThat(bot.serviceType()).isEqualTo("slack-bot");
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
  void slackInTakesOutsideInputAndAsksForEventsByMultiselect() {
    NodeTypeInfo in = load().stream().filter(t -> t.id().equals("slack-in")).findFirst().get();
    assertThat(in.kind()).isEqualTo("trigger");
    var events = in.fields().stream().filter(f -> f.name().equals("events")).findFirst().get();
    assertThat(events.kind()).isEqualTo("multiselect");
    assertThat(events.options()).containsExactly("message", "app_mention");
    assertThat(events.defaultValue().toString()).isEqualTo("[\"message\",\"app_mention\"]");
    var listener = in.fields().stream().filter(f -> f.name().equals("listener")).findFirst().get();
    assertThat(listener.kind()).isEqualTo("listener");
    assertThat(in.description()).contains("Anyone in a channel can talk to the bot").contains("signed");
  }

  @Test
  void theServiceHoldsBothSecretsAsSecrets() {
    Engine engine = Engine.builder().classPathNodeTypes(false).nodeTypes(SlackBot.class).build();
    engine.start();
    try {
      var bot =
          engine.monitor().serviceTypes().stream()
              .filter(s -> s.id().equals("slack-bot"))
              .findFirst()
              .orElseThrow();
      assertThat(bot.fields()).extracting("name").containsExactly("token", "signingSecret", "apiServer");
      assertThat(bot.fields().get(0).kind()).isEqualTo("secret");
      assertThat(bot.fields().get(0).required()).isTrue();
      assertThat(bot.fields().get(1).kind()).isEqualTo("secret");
      assertThat(bot.fields().get(1).required()).isFalse();
      assertThat(bot.fields().get(2).defaultValue().asString()).isEqualTo(SlackBot.SLACK);
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
    assertThat(new SlackBot(FakeSlack.TOKEN, FakeSlack.SIGNING, null).toString())
        .doesNotContain("testTokenNotReal")
        .doesNotContain("0123456789abcdef")
        .contains("https://slack.com/api");
  }

  @Test
  void textsSayWhichMessageTheyMean() {
    for (NodeTypeInfo t : load()) {
      check(t.id(), t.description());
      for (var f : t.fields()) {
        check(t.id() + "." + f.name(), f.label() + " / " + f.help());
      }
    }
  }

  private static void check(String where, String text) {
    var m = BARE_MESSAGE.matcher(text);
    if (m.find()) {
      int at = m.start();
      throw new AssertionError(
          where
              + ": a bare 'message' (say Slack message or Modcron message) in ..."
              + text.substring(Math.max(0, at - 40), Math.min(text.length(), at + 30))
              + "...");
    }
  }

  // ---------------------------------------------------------------- draft checks

  static List<Problem> problems(Map<String, ?> config) {
    return new SlackSend().validate(Configs.build(SlackSend.Config.class, config), null);
  }

  static List<Problem> inProblems(Map<String, ?> config) {
    return new SlackIn().validate(Configs.build(SlackIn.Config.class, config), null);
  }

  @Test
  void theDraftCheckOfSlackSendRefusesWhatCannotWork() {
    assertThat(problems(Map.of("bot", "b", "channel", "C1", "text", "hi"))).isEmpty();
    assertThat(problems(Map.of("bot", "b", "channel", "C1"))).extracting(Problem::field).contains("text");
    assertThat(problems(Map.of("bot", "b", "text", "hi", "channel", ""))).extracting(Problem::field).contains("channel");
    assertThat(problems(Map.of("bot", "b", "channel", "C1", "text", "x".repeat(40_001))))
        .anyMatch(p -> p.field().equals("text") && p.message().contains("40000"));
    assertThat(problems(Map.of("bot", "b", "channel", "C1", "text", "hi", "blocks", "[{oops")))
        .anyMatch(p -> p.field().equals("blocks") && p.message().equals("Not valid JSON."));
    assertThat(problems(Map.of("bot", "b", "channel", "C1", "text", "hi", "blocks", "{\"a\":1}")))
        .anyMatch(p -> p.field().equals("blocks"));
    assertThat(problems(Map.of("bot", "b", "channel", "C1", "text", "hi", "blocks", "payload.layout"))).isEmpty();
    assertThat(problems(Map.of("bot", "b", "channel", "C1", "text", "hi", "replyBroadcast", true)))
        .anyMatch(p -> p.field().equals("threadTs"));
    assertThat(problems(Map.of("bot", "b", "channel", "C1", "text", "{{nope}}")))
        .anyMatch(p -> p.field().equals("text"));
    assertThat(problems(Map.of("bot", "b", "channel", "C1", "operation", "upload file")))
        .anyMatch(p -> p.field().equals("attachment"));
    assertThat(problems(Map.of("bot", "b", "channel", "C1", "text", "hi", "resultPath", "tags")))
        .anyMatch(p -> p.field().equals("resultPath"));
  }

  @Test
  void theDraftCheckOfSlackInRefusesWhatCannotWork() {
    assertThat(inProblems(Map.of("bot", "b", "path", "/slack/events", "events", List.of("message")))).isEmpty();
    assertThat(inProblems(Map.of("bot", "b", "path", "", "events", List.of("message")))).extracting(Problem::field).contains("path");
    assertThat(inProblems(Map.of("bot", "b", "path", "/x", "events", List.of()))).extracting(Problem::field).contains("events");
    assertThat(inProblems(Map.of("bot", "b", "path", "/x", "events", List.of("reaction_added"))))
        .anyMatch(p -> p.field().equals("events"));
    assertThat(
            inProblems(Map.of("bot", "b", "path", "/x", "events", List.of("message"), "allowedChannels", List.of("C0123ABCD", "#general"))))
        .singleElement()
        .satisfies(p -> {
          assertThat(p.field()).isEqualTo("allowedChannels");
          assertThat(p.message()).contains("'#general' is not a Slack ID");
        });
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
