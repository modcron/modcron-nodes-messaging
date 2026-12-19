// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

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
   * A bare "message": not "Discord message" or "Modcron message", and not part of a name such as
   * messageId or the operations "send message", "edit message", "delete message".
   */
  static final Pattern BARE_MESSAGE =
      Pattern.compile(
          "(?i)(?<!discord )(?<!modcron )(?<!send )(?<!edit )(?<!delete )(?<![-._])"
              + "\\bmessages?\\b(?![-._:]|Id)");

  static List<NodeTypeInfo> load() {
    Engine engine =
        Engine.builder()
            .classPathNodeTypes(false)
            .nodeTypes(DiscordIn.class, Discord.class, DiscordWebhook.class, DiscordBot.class, DiscordApp.class)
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
    assertThat(types).extracting(NodeTypeInfo::id).containsExactlyInAnyOrder("discord-in", "discord");
    for (NodeTypeInfo t : types) {
      assertThat(t.category()).as(t.id()).isEqualTo("messaging");
      assertThat(t.icon()).as(t.id()).isEqualTo("brand-discord");
      assertThat(t.description()).as(t.id()).contains("Not yet tried against the real Discord");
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
  void theHelpOfDiscordInSaysWhatItIsAndIsNot() {
    NodeTypeInfo in = load().stream().filter(t -> t.id().equals("discord-in")).findFirst().get();
    assertThat(in.kind()).isEqualTo("trigger");
    assertThat(in.description())
        .contains("Interactions Endpoint URL")
        .contains("Ed25519")
        .contains("does not use Discord's Gateway")
        .contains("refused 401");
    var hear = in.fields().stream().filter(f -> f.name().equals("hear")).findFirst().get();
    assertThat(hear.kind()).isEqualTo("multiselect");
    assertThat(hear.options()).containsExactly("command", "button or menu", "form");
    var listener = in.fields().stream().filter(f -> f.name().equals("listener")).findFirst().get();
    assertThat(listener.kind()).isEqualTo("listener");
    var app = in.fields().stream().filter(f -> f.name().equals("app")).findFirst().get();
    assertThat(app.serviceType()).isEqualTo("discord-app");
    assertThat(app.required()).isTrue();
  }

  @Test
  void theSendNodeNamesItsServicesBySendingWay() {
    NodeTypeInfo d = load().stream().filter(t -> t.id().equals("discord")).findFirst().get();
    Map<String, String> services = new java.util.LinkedHashMap<>();
    d.fields().stream()
        .filter(f -> "service".equals(f.kind()))
        .forEach(f -> services.put(f.name(), f.serviceType()));
    assertThat(services)
        .containsExactly(
            Map.entry("webhook", "discord-webhook"),
            Map.entry("bot", "discord-bot"),
            Map.entry("app", "discord-app"));
    assertThat(d.description()).contains("never repeated").contains("Gateway");
  }

  @Test
  void theServicesHoldTheirSecretsAsSecrets() {
    Engine engine =
        Engine.builder()
            .classPathNodeTypes(false)
            .nodeTypes(DiscordWebhook.class, DiscordBot.class, DiscordApp.class)
            .build();
    engine.start();
    try {
      var services = engine.monitor().serviceTypes();
      var hook = services.stream().filter(s -> s.id().equals("discord-webhook")).findFirst().orElseThrow();
      assertThat(hook.fields()).extracting("name").containsExactly("url");
      assertThat(hook.fields().get(0).kind()).isEqualTo("secret");
      var bot = services.stream().filter(s -> s.id().equals("discord-bot")).findFirst().orElseThrow();
      assertThat(bot.fields()).extracting("name").containsExactly("token", "apiServer");
      assertThat(bot.fields().get(0).kind()).isEqualTo("secret");
      assertThat(bot.fields().get(1).defaultValue().asString()).isEqualTo(DiscordBot.DISCORD);
      var app = services.stream().filter(s -> s.id().equals("discord-app")).findFirst().orElseThrow();
      assertThat(app.fields()).extracting("name").containsExactly("publicKey", "applicationId", "apiServer");
      assertThat(app.fields().get(0).kind()).isEqualTo("secret");
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
    assertThat(new DiscordWebhook(FakeDiscord.HOOK_TOKEN).toString()).doesNotContain(FakeDiscord.HOOK_TOKEN);
    assertThat(new DiscordBot(FakeDiscord.BOT_TOKEN, null).toString())
        .doesNotContain(FakeDiscord.BOT_TOKEN)
        .contains("https://discord.com/api/v10");
    assertThat(new DiscordApp("ab".repeat(32), null, null).toString()).doesNotContain("abab");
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
    var m = BARE_MESSAGE.matcher(text);
    if (m.find()) {
      int at = m.start();
      throw new AssertionError(
          where
              + ": a bare 'message' (say Discord message or Modcron message) in ..."
              + text.substring(Math.max(0, at - 40), Math.min(text.length(), at + 30))
              + "...");
    }
  }

  // ---------------------------------------------------------------- draft checks

  static List<Problem> problems(Map<String, ?> config) {
    return new Discord().validate(Configs.build(Discord.Config.class, config), null);
  }

  @Test
  void theDraftCheckRefusesWhatCannotWork() {
    assertThat(problems(Map.of("webhook", "w", "content", "hi"))).isEmpty();
    assertThat(problems(Map.of("content", "hi"))).extracting(Problem::field).contains("webhook");
    assertThat(problems(Map.of("via", "bot", "bot", "b", "content", "hi", "channel", "{{payload.channelId}}"))).isEmpty();
    assertThat(problems(Map.of("via", "bot", "content", "hi", "channel", ""))).extracting(Problem::field).contains("bot", "channel");
    assertThat(problems(Map.of("via", "interaction", "content", "hi"))).extracting(Problem::field).contains("app");
    assertThat(problems(Map.of("via", "email", "content", "hi"))).extracting(Problem::field).contains("via");
    assertThat(problems(Map.of("webhook", "w"))).extracting(Problem::field).contains("content");
    assertThat(problems(Map.of("webhook", "w", "content", "x".repeat(2001))))
        .anyMatch(p -> p.field().equals("content") && p.message().contains("at most 2000"));
    assertThat(problems(Map.of("webhook", "w", "operation", "delete message", "messageId", ""))).extracting(Problem::field).contains("messageId");
    assertThat(problems(Map.of("via", "interaction", "app", "a", "operation", "delete message", "messageId", ""))).isEmpty();
    assertThat(problems(Map.of("webhook", "w", "operation", "edit message", "content", "x"))).isEmpty();
    assertThat(problems(Map.of("webhook", "w", "content", "x", "fileLimitMib", 500))).extracting(Problem::field).contains("fileLimitMib");
    assertThat(problems(Map.of("webhook", "w", "content", "x", "mentions", "all"))).extracting(Problem::field).contains("mentions");
    assertThat(problems(Map.of("webhook", "w", "content", "x", "resultPath", "flow.x"))).extracting(Problem::field).contains("resultPath");
    assertThat(problems(Map.of("webhook", "w", "embeds", List.of(Map.of("title", "t", "color", "red")))))
        .anyMatch(p -> p.field().equals("embeds") && p.message().startsWith("Embed 1: the colour"));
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
