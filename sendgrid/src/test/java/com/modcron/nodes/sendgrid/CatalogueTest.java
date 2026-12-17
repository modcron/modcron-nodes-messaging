// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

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

  /** A bare "message": not "Modcron message", and not part of a name such as X-Message-Id. */
  static final Pattern BARE_MESSAGE =
      Pattern.compile("(?i)(?<!modcron )(?<![-._`'])\\bmessages?\\b(?![-._:'`])");

  static NodeTypeInfo load() {
    Engine engine = Engine.builder().classPathNodeTypes(false).nodeTypes(SendGridSend.class, SendGridAccount.class).build();
    engine.start();
    try {
      List<NodeTypeInfo> types = engine.monitor().nodeTypes();
      assertThat(types).extracting(NodeTypeInfo::id).containsExactly("sendgrid-send");
      return types.getFirst();
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
  }

  @Test
  void theTypeIsDescribedAndEveryFieldHasHelp() {
    NodeTypeInfo t = load();
    assertThat(t.category()).isEqualTo("messaging");
    assertThat(t.description()).contains("Not yet tried against the real SendGrid").contains("never sends again");
    var account = t.fields().stream().filter(f -> f.name().equals("account")).findFirst().orElseThrow();
    assertThat(account.kind()).isEqualTo("service");
    assertThat(account.serviceType()).isEqualTo("sendgrid-account");
    assertThat(account.required()).isTrue();
    for (var f : t.fields()) {
      assertThat(f.label()).as(f.name()).isNotBlank();
      assertThat(f.help()).as(f.name()).isNotBlank();
      if (f.templates()) {
        assertThat(f.help()).as(f.name() + " says {{path}}").contains("{{path}}");
      }
    }
  }

  @Test
  void itKeepsSendEmailsFieldNamesSoOneCanReplaceTheOther() {
    NodeTypeInfo t = load();
    assertThat(t.fields()).extracting("name")
        .contains("to", "cc", "bcc", "subject", "text", "html", "attachments", "allAttachments", "from", "replyTo",
            "headers", "largestEmailMib", "resultPath");
    var largest = t.fields().stream().filter(f -> f.name().equals("largestEmailMib")).findFirst().get();
    assertThat(largest.defaultValue().toString()).isEqualTo("25");
    var result = t.fields().stream().filter(f -> f.name().equals("resultPath")).findFirst().get();
    assertThat(result.defaultValue().asString()).isEqualTo("payload.email");
  }

  @Test
  void theServiceHoldsTheKeyAsASecret() {
    Engine engine = Engine.builder().classPathNodeTypes(false).nodeTypes(SendGridAccount.class).build();
    engine.start();
    try {
      var account = engine.monitor().serviceTypes().stream().filter(s -> s.id().equals("sendgrid-account")).findFirst().orElseThrow();
      assertThat(account.fields()).extracting("name").containsExactly("apiKey", "region", "fromAddress", "fromName", "apiServer");
      assertThat(account.fields().get(0).kind()).isEqualTo("secret");
      assertThat(account.fields().get(0).required()).isTrue();
      assertThat(account.fields().get(1).kind()).isEqualTo("select");
      assertThat(account.fields().get(1).options()).containsExactly("global", "EU");
      assertThat(account.fields().get(1).defaultValue().asString()).isEqualTo("global");
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
    assertThat(new SendGridAccount(FakeSendGrid.KEY, "EU", "a@example.com", null, null).toString())
        .doesNotContain("testKeyNotReal")
        .contains("https://api.eu.sendgrid.com");
  }

  @Test
  void textsSayWhichMessageTheyMean() {
    NodeTypeInfo t = load();
    check("description", t.description());
    for (var f : t.fields()) {
      check(f.name(), f.label() + " / " + f.help());
    }
  }

  private static void check(String where, String text) {
    var m = BARE_MESSAGE.matcher(text);
    if (m.find()) {
      int at = m.start();
      throw new AssertionError(where + ": a bare 'message' (say Modcron message) in ..."
          + text.substring(Math.max(0, at - 40), Math.min(text.length(), at + 30)) + "...");
    }
  }

  static List<Problem> problems(Map<String, ?> config) {
    return new SendGridSend().validate(Configs.build(SendGridSend.Config.class, config), null);
  }

  @Test
  void theDraftCheckRefusesWhatCannotWork() {
    assertThat(problems(Map.of("account", "a", "to", "a@example.com", "subject", "s", "text", "t"))).isEmpty();
    assertThat(problems(Map.of("account", "a", "subject", "s", "text", "t"))).extracting(Problem::field).contains("to");
    assertThat(problems(Map.of("account", "a", "to", "a@example.com", "text", "t"))).extracting(Problem::field).contains("subject");
    assertThat(problems(Map.of("account", "a", "to", "a@example.com", "subject", "s"))).extracting(Problem::field).contains("text");
    assertThat(problems(Map.of("account", "a", "to", "a@example.com", "templateId", FakeSendGrid.TEMPLATE))).isEmpty();
    assertThat(problems(Map.of("account", "a", "to", "a@example.com", "templateId", "abc"))).extracting(Problem::field).contains("templateId");
    assertThat(problems(Map.of("account", "a", "to", "a@example.com", "subject", "s", "text", "t", "templateData", "{}")))
        .extracting(Problem::field).contains("templateId");
    assertThat(problems(Map.of("account", "a", "to", "a@example.com", "templateId", FakeSendGrid.TEMPLATE, "templateData", "{oops")))
        .anyMatch(p -> p.field().equals("templateData") && p.message().equals("Not valid JSON."));
    assertThat(problems(Map.of("account", "a", "to", "{{nope}}", "subject", "s", "text", "t"))).extracting(Problem::field).contains("to");
    assertThat(problems(Map.of("account", "a", "to", "a@example.com", "subject", "s", "text", "t", "largestEmailMib", 31)))
        .extracting(Problem::field).contains("largestEmailMib");
    assertThat(problems(Map.of("account", "a", "to", "a@example.com", "subject", "s", "text", "t", "categories", List.of("a,b"))))
        .extracting(Problem::field).contains("categories");
    assertThat(problems(Map.of("account", "a", "to", "a@example.com", "subject", "s", "text", "t", "resultPath", "tags")))
        .extracting(Problem::field).contains("resultPath");
    assertThat(problems(Map.of("account", "a", "to", "a@example.com", "subject", "s", "text", "t",
            "headers", List.of(Map.of("name", "X-SG-ID", "value", "x")))))
        .extracting(Problem::field).contains("headers");
  }
}
