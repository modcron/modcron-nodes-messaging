// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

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

  /** A bare "message": not "Modcron message" or "Twilio message", and not part of a name. */
  static final Pattern BARE_MESSAGE =
      Pattern.compile("(?i)(?<!modcron )(?<!twilio )(?<![-._`'])\\bmessages?\\b(?![-._:'`])");

  static List<NodeTypeInfo> load() {
    Engine engine = Engine.builder().classPathNodeTypes(false).nodeTypes(TwilioSend.class, TwilioCheckSignature.class, TwilioAccount.class).build();
    engine.start();
    try {
      List<NodeTypeInfo> types = engine.monitor().nodeTypes();
      assertThat(types).extracting(NodeTypeInfo::id).containsExactlyInAnyOrder("twilio-send", "twilio-check-signature");
      return types;
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
  }

  static NodeTypeInfo type(String id) {
    return load().stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
  }

  @Test
  void theTypesAreDescribedAndEveryFieldHasHelp() {
    for (NodeTypeInfo t : load()) {
      assertThat(t.category()).isEqualTo("messaging");
      assertThat(t.description()).contains("Not yet tried against the real Twilio");
      var account = t.fields().stream().filter(f -> f.name().equals("account")).findFirst().orElseThrow();
      assertThat(account.kind()).isEqualTo("service");
      assertThat(account.serviceType()).isEqualTo("twilio-account");
      assertThat(account.required()).isTrue();
      for (var f : t.fields()) {
        assertThat(f.label()).as(f.name()).isNotBlank();
        assertThat(f.help()).as(f.name()).isNotBlank();
        if (f.templates()) {
          assertThat(f.help()).as(f.name() + " says {{path}}").contains("{{path}}");
        }
      }
    }
    assertThat(type("twilio-send").description()).contains("never sends again").contains("21211").contains("21608");
    assertThat(type("twilio-check-signature").description()).contains("opens no listener of its own");
  }

  @Test
  void checkSignatureHasTheOutputsOutAndRefusedAndSendJustOut() {
    assertThat(type("twilio-check-signature").outputs()).containsExactly("out", "refused");
    assertThat(type("twilio-send").outputs()).containsExactly("out");
    var send = type("twilio-send");
    var result = send.fields().stream().filter(f -> f.name().equals("resultPath")).findFirst().get();
    assertThat(result.defaultValue().asString()).isEqualTo("payload.twilio");
    var url = type("twilio-check-signature").fields().stream().filter(f -> f.name().equals("url")).findFirst().get();
    assertThat(url.defaultValue().asString()).isEqualTo("{{payload.url}}");
  }

  @Test
  void theServiceHoldsTheTokenAndTheKeySecretAsSecrets() {
    Engine engine = Engine.builder().classPathNodeTypes(false).nodeTypes(TwilioAccount.class).build();
    engine.start();
    try {
      var account = engine.monitor().serviceTypes().stream().filter(s -> s.id().equals("twilio-account")).findFirst().orElseThrow();
      assertThat(account.fields()).extracting("name").containsExactly("accountSid", "authToken", "apiKeySid", "apiKeySecret", "defaultFrom", "apiServer");
      assertThat(account.fields().get(0).required()).isTrue();
      assertThat(account.fields().get(1).kind()).isEqualTo("secret");
      assertThat(account.fields().get(3).kind()).isEqualTo("secret");
      for (var f : account.fields()) {
        assertThat(f.help()).as(f.name()).isNotBlank();
      }
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
    assertThat(new TwilioAccount(FakeTwilio.SID, FakeTwilio.TOKEN, FakeTwilio.KEY_SID, FakeTwilio.KEY_SECRET, "+1", null).toString())
        .doesNotContain("NotReal")
        .contains("https://api.twilio.com");
  }

  @Test
  void textsSayWhichMessageTheyMean() {
    for (NodeTypeInfo t : load()) {
      check("description", t.description());
      for (var f : t.fields()) {
        check(f.name(), f.label() + " / " + f.help());
      }
    }
  }

  private static void check(String where, String text) {
    var m = BARE_MESSAGE.matcher(text);
    if (m.find()) {
      int at = m.start();
      throw new AssertionError(where + ": a bare 'message' (say Modcron message or Twilio message) in ..."
          + text.substring(Math.max(0, at - 40), Math.min(text.length(), at + 30)) + "...");
    }
  }

  static List<Problem> sendProblems(Map<String, ?> config) {
    return new TwilioSend().validate(Configs.build(TwilioSend.Config.class, config), null);
  }

  static List<Problem> checkProblems(Map<String, ?> config) {
    return new TwilioCheckSignature().validate(Configs.build(TwilioCheckSignature.Config.class, config), null);
  }

  @Test
  void theDraftCheckOfSendRefusesWhatCannotWork() {
    assertThat(sendProblems(Map.of("account", "a", "to", "+14155550100", "body", "t"))).isEmpty();
    assertThat(sendProblems(Map.of("account", "a", "to", "+14155550100", "mediaUrls", List.of("https://e.com/a")))).isEmpty();
    assertThat(sendProblems(Map.of("account", "a", "body", "t"))).extracting(Problem::field).contains("to");
    assertThat(sendProblems(Map.of("account", "a", "to", "+1"))).extracting(Problem::field).contains("body");
    assertThat(sendProblems(Map.of("account", "a", "to", "+1", "body", "t", "from", "+2", "messagingService", FakeTwilio.SERVICE)))
        .extracting(Problem::field).contains("messagingService");
    assertThat(sendProblems(Map.of("account", "a", "to", "+1", "body", "t", "messagingService", "MG1"))).extracting(Problem::field).contains("messagingService");
    assertThat(sendProblems(Map.of("account", "a", "to", "+1", "body", "x".repeat(1601)))).extracting(Problem::field).contains("body");
    assertThat(sendProblems(Map.of("account", "a", "to", "{{nope}}", "body", "t"))).extracting(Problem::field).contains("to");
    assertThat(sendProblems(Map.of("account", "a", "to", "+1", "body", "t", "channel", "Fax"))).extracting(Problem::field).contains("channel");
    assertThat(sendProblems(Map.of("account", "a", "to", "+1", "body", "t", "resultPath", "tags"))).extracting(Problem::field).contains("resultPath");
    assertThat(sendProblems(Map.of("account", "a", "to", "+1", "channel", "WhatsApp", "mediaUrls", List.of("https://e.com/a", "https://e.com/b"))))
        .extracting(Problem::field).contains("mediaUrls");
  }

  @Test
  void theDraftCheckOfCheckSignatureRefusesWhatCannotWork() {
    assertThat(checkProblems(Map.of("account", "a"))).isEmpty();
    assertThat(checkProblems(Map.of("account", "a", "url", "https://hooks.example.com/twilio"))).isEmpty();
    assertThat(checkProblems(Map.of("account", "a", "url", "hooks.example.com/twilio"))).extracting(Problem::field).contains("url");
    assertThat(checkProblems(Map.of("account", "a", "url", "{{nope}}"))).extracting(Problem::field).contains("url");
    assertThat(checkProblems(Map.of("account", "a", "bodyPath", "not a path"))).extracting(Problem::field).contains("bodyPath");
    assertThat(checkProblems(Map.of("account", "a", "resultPath", "tags"))).extracting(Problem::field).contains("resultPath");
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
