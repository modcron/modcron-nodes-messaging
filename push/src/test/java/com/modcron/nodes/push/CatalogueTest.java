// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.Engine;
import com.modcron.engine.NodeTypeInfo;
import com.modcron.node.Configs;
import com.modcron.node.Problem;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** What the configuration window and bots see of this plugin's types, and their draft checks. */
class CatalogueTest {

  /** A bare "message": not "Modcron message", and not part of a name such as X-Message-Id. */
  static final Pattern BARE_MESSAGE =
      Pattern.compile("(?i)(?<!modcron )(?<![-._`'])\\bmessages?\\b(?![-._:'`])");

  static Engine engine() {
    Engine engine =
        Engine.builder().classPathNodeTypes(false).nodeTypes(Push.class, PushoverAccount.class, NtfyServer.class, GotifyServer.class).build();
    engine.start();
    return engine;
  }

  static NodeTypeInfo load() {
    Engine engine = engine();
    try {
      List<NodeTypeInfo> types = engine.monitor().nodeTypes();
      assertThat(types).extracting(NodeTypeInfo::id).containsExactly("push");
      return types.getFirst();
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
  }

  @Test
  void theTypeIsDescribedAndEveryFieldHasHelp() {
    NodeTypeInfo t = load();
    assertThat(t.category()).isEqualTo("messaging");
    assertThat(t.description()).contains("Not yet tried against the real Pushover, ntfy or Gotify").contains("never sends again");
    for (var f : t.fields()) {
      assertThat(f.label()).as(f.name()).isNotBlank();
      assertThat(f.help()).as(f.name()).isNotBlank();
      if (f.templates()) {
        assertThat(f.help()).as(f.name() + " says {{path}}").contains("{{path}}");
      }
    }
    assertThat(t.fields()).extracting("name").contains("service", "pushover", "ntfy", "gotify", "title", "text", "priority", "link", "attachment", "resultPath");
    var service = t.fields().stream().filter(f -> f.name().equals("service")).findFirst().orElseThrow();
    assertThat(service.options()).containsExactly("pushover", "ntfy", "gotify");
    var priority = t.fields().stream().filter(f -> f.name().equals("priority")).findFirst().orElseThrow();
    assertThat(priority.options()).containsExactly("lowest", "low", "normal", "high", "urgent");
    for (String[] f : new String[][] {{"pushover", "pushover-account"}, {"ntfy", "ntfy-server"}, {"gotify", "gotify-server"}}) {
      var field = t.fields().stream().filter(x -> x.name().equals(f[0])).findFirst().orElseThrow();
      assertThat(field.kind()).isEqualTo("service");
      assertThat(field.serviceType()).isEqualTo(f[1]);
    }
  }

  @Test
  void theServicesHoldEverySecretAsASecretAndPrintNone() {
    Engine engine = engine();
    try {
      var types = engine.monitor().serviceTypes();
      assertThat(types).extracting("id").containsExactlyInAnyOrder("pushover-account", "ntfy-server", "gotify-server");
      for (var s : types) {
        for (var f : s.fields()) {
          boolean secretName = f.name().toLowerCase().contains("token") && !f.name().equals("topic")
              || f.name().equals("userKey") || f.name().equals("password");
          if (secretName) {
            assertThat(f.kind()).as(s.id() + "." + f.name()).isEqualTo("secret");
          }
          assertThat(f.help()).as(s.id() + "." + f.name()).isNotBlank();
        }
      }
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
    assertThat(new PushoverAccount(FakePush.PO_TOKEN, FakePush.PO_USER, "phone", null).toString()).doesNotContain("NotReal").contains("api.pushover.net");
    assertThat(new NtfyServer("https://ntfy.example.com", "t", FakePush.NTFY_TOKEN, "u", "pw").toString()).doesNotContain("notareal").doesNotContain("pw");
    assertThat(new GotifyServer("https://g.example.com", FakePush.GOTIFY_TOKEN).toString()).doesNotContain("notareal");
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
    return new Push().validate(Configs.build(Push.Config.class, config), null);
  }

  @Test
  void theDraftCheckRefusesWhatCannotWork() {
    assertThat(problems(Map.of("service", "pushover", "pushover", "a", "text", "t"))).isEmpty();
    assertThat(problems(Map.of("service", "ntfy", "ntfy", "a", "text", "t", "link", "https://e.com", "attachment", "x"))).isEmpty();
    assertThat(problems(Map.of("service", "gotify", "gotify", "a", "text", "t"))).isEmpty();
    assertThat(problems(Map.of("service", "pushover", "text", "t"))).extracting(Problem::field).contains("pushover");
    assertThat(problems(Map.of("service", "pushover", "pushover", "a"))).extracting(Problem::field).contains("text");
    assertThat(problems(Map.of("service", "pager", "text", "t"))).extracting(Problem::field).contains("service");
    assertThat(problems(Map.of("service", "pushover", "pushover", "a", "text", "t", "priority", "loud"))).extracting(Problem::field).contains("priority");
    assertThat(problems(Map.of("service", "pushover", "pushover", "a", "text", "t", "priority", "urgent", "retry", 10))).extracting(Problem::field).contains("retry");
    assertThat(problems(Map.of("service", "pushover", "pushover", "a", "text", "t", "priority", "urgent", "retry", 600, "expire", 300))).extracting(Problem::field).contains("expire");
    // retry and expire are Pushover's: other services ignore them
    assertThat(problems(Map.of("service", "ntfy", "ntfy", "a", "text", "t", "priority", "urgent", "retry", 10))).isEmpty();
    assertThat(problems(Map.of("service", "gotify", "gotify", "a", "text", "t", "attachment", "f"))).extracting(Problem::field).contains("attachment");
    assertThat(problems(Map.of("service", "ntfy", "ntfy", "a", "text", "t", "linkTitle", "Open"))).extracting(Problem::field).contains("linkTitle");
    assertThat(problems(Map.of("service", "ntfy", "ntfy", "a", "text", "{{nope"))).extracting(Problem::field).contains("text");
    assertThat(problems(Map.of("service", "ntfy", "ntfy", "a", "text", "t", "largestAttachmentMib", 51))).extracting(Problem::field).contains("largestAttachmentMib");
    assertThat(problems(Map.of("service", "ntfy", "ntfy", "a", "text", "t", "resultPath", "tags"))).extracting(Problem::field).contains("resultPath");
  }

  @Test
  void theLicenceAndNoticeTravelInTheJarsResources() throws Exception {
    for (String name : List.of("META-INF/LICENSE", "META-INF/NOTICE")) {
      String want = name.endsWith("LICENSE") ? "Apache License" : "Luumo Factory Limited";
      boolean found = false;
      var urls = Push.class.getClassLoader().getResources(name); // other jars have their own on the class path
      while (urls.hasMoreElements()) {
        try (InputStream in = urls.nextElement().openStream()) {
          found |= new String(in.readAllBytes()).contains(want);
        }
      }
      assertThat(found).as(name + " with " + want).isTrue();
    }
  }
}
