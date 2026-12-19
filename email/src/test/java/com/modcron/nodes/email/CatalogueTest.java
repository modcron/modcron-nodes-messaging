// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.Engine;
import com.modcron.engine.NodeTypeInfo;
import com.modcron.node.Configs;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** What the configuration window and bots see of this plugin's types, and their draft checks. */
class CatalogueTest {

  /**
   * A bare "message": not "Modcron message", and not part of a name such as messageId, nor the
   * library's or the protocol's words ("message/rfc822").
   */
  static final Pattern BARE_MESSAGE =
      Pattern.compile("(?i)(?<!modcron )(?<![-._/])\\bmessages?\\b(?![-._:/]|Id)");

  static List<NodeTypeInfo> load() {
    Engine engine =
        Engine.builder()
            .classPathNodeTypes(false)
            .nodeTypes(MailIn.class, SendEmail.class, EmailAccount.class)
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
    assertThat(types).extracting(NodeTypeInfo::id).containsExactlyInAnyOrder("email-in", "email-send");
    for (NodeTypeInfo t : types) {
      assertThat(t.category()).as(t.id()).isEqualTo("messaging");
      assertThat(t.description()).as(t.id()).contains("Not yet tried against a real mail provider");
      var account = t.fields().stream().filter(f -> f.name().equals("account")).findFirst().orElseThrow();
      assertThat(account.kind()).isEqualTo("service");
      assertThat(account.serviceType()).isEqualTo("email-account");
      assertThat(account.required()).isTrue();
      for (var f : t.fields()) {
        assertThat(f.label()).as(t.id() + "." + f.name()).isNotBlank();
        assertThat(f.help()).as(t.id() + "." + f.name()).isNotBlank();
        if (f.templates()) {
          assertThat(f.help()).as(t.id() + "." + f.name() + " says {{path}}").contains("{{path}}");
        }
        if (f.fields() != null) {
          for (var g : f.fields()) {
            assertThat(g.help()).as(t.id() + "." + f.name() + "." + g.name()).isNotBlank();
          }
        }
      }
    }
  }

  @Test
  void mailInTakesOutsideInputAndCanBeTriggeredByHand() {
    NodeTypeInfo in = load().stream().filter(t -> t.id().equals("email-in")).findFirst().get();
    assertThat(in.kind()).isEqualTo("trigger");
    assertThat(in.triggerable()).isTrue();
    var after = in.fields().stream().filter(f -> f.name().equals("afterEmitting")).findFirst().get();
    assertThat(after.options()).containsExactly("mark read", "move", "leave");
    assertThat(after.defaultValue().asString()).isEqualTo("mark read");
    assertThat(in.description()).contains("Anyone can send mail to an address");
  }

  @Test
  void theAccountHoldsThePasswordAsASecret() {
    Engine engine = Engine.builder().classPathNodeTypes(false).nodeTypes(EmailAccount.class).build();
    engine.start();
    try {
      var account =
          engine.monitor().serviceTypes().stream()
              .filter(s -> s.id().equals("email-account"))
              .findFirst()
              .orElseThrow();
      var password = account.fields().stream().filter(f -> f.name().equals("password")).findFirst().orElseThrow();
      assertThat(password.kind()).isEqualTo("secret");
      var skip = account.fields().stream().filter(f -> f.name().equals("skipTlsChecks")).findFirst().orElseThrow();
      assertThat(skip.label()).isEqualTo("Don't check the server's certificate");
      assertThat(skip.defaultValue().asBoolean()).isFalse();
      for (var f : account.fields()) {
        assertThat(f.help()).as(f.name()).isNotBlank();
      }
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
    assertThat(new EmailAccount("i", null, null, "s", null, null, "ada", "Secret-Pw-4711", null, null, false).toString())
        .doesNotContain("Secret-Pw-4711");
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
              + ": a bare 'message' (say email or Modcron message) in ..."
              + text.substring(Math.max(0, at - 40), Math.min(text.length(), at + 30))
              + "...");
    }
  }

  @Test
  void theServersOfAnAccountAreCheckedInWords() throws Exception {
    EmailAccount a = new EmailAccount("imap.example.com:993", null, null, "", null, null, "u", "p", null, null, false);
    assertThat(org.assertj.core.api.Assertions.catchThrowable(a::imap))
        .hasMessage("The Email account's IMAP server is a host name or address only, such as imap.example.com (the port has a field of its own)");
    assertThat(org.assertj.core.api.Assertions.catchThrowable(a::smtp)).isInstanceOf(com.modcron.kit.NotSetUp.class).hasMessage("Email is not set up yet: the account needs an SMTP server (for Send Email).");
    assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> a.smtp(" mail-out ")))
        .isInstanceOf(com.modcron.kit.NotSetUp.class)
        .hasMessage("Email is not set up yet: the account 'mail-out' needs an SMTP server (for Send Email).");
    EmailAccount none = new EmailAccount("", null, null, null, null, null, "u", "p", null, null, false);
    assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> none.imap("mail-in")))
        .hasMessage("Email is not set up yet: the account 'mail-in' needs an IMAP server (for Mail In).");
    EmailAccount b = new EmailAccount("imap.example.com", "SSL", null, "smtp.example.com", null, 70000, "u", "p", null, null, false);
    assertThat(org.assertj.core.api.Assertions.catchThrowable(b::imap))
        .hasMessage("The Email account's IMAP security is TLS, STARTTLS or none, not 'SSL'");
    assertThat(org.assertj.core.api.Assertions.catchThrowable(b::smtp)).hasMessage("The Email account's SMTP port is 1 to 65535");
    EmailAccount c = new EmailAccount("imap.example.com", null, null, "smtp.example.com", null, null, "u", "p", null, null, false);
    assertThat(c.imap().where()).isEqualTo("imap.example.com:993 (TLS)");
    assertThat(c.smtp().where()).isEqualTo("smtp.example.com:587 (STARTTLS)");
    EmailAccount d = new EmailAccount("[::1]", "none", null, "smtp.example.com", "TLS", null, "u", "p", null, null, false);
    assertThat(d.imap().where()).contains("[::1]:143").contains("(no encryption)").doesNotContain("(none)");
    assertThat(d.smtp().where()).isEqualTo("smtp.example.com:465 (TLS)");
  }

  @Test
  void configsFromJsonUseTheDefaults() {
    var c = Configs.build(MailIn.Config.class, Map.of("account", "mail"));
    assertThat(MailIn.folder(c)).isEqualTo("INBOX");
    assertThat(MailIn.after(c)).isEqualTo("mark read");
    assertThat(MailIn.largest(c)).isEqualTo(25L * 1024 * 1024);
    var s = Configs.build(SendEmail.Config.class, Map.of("account", "mail", "to", "a@b.c", "text", "x"));
    assertThat(new SendEmail().validate(s, null)).isEmpty();
    assertThat(SendEmail.largest(s)).isEqualTo(25L * 1024 * 1024);
  }

  @Test
  void theMailLibrariesInUseAreTheOnesBesideThePluginOrNamedInWords() {
    // here the plugin's classes and the mail libraries come from the same class path
    assertThat(Support.OTHER_MAIL_LIBRARIES).isNull();
    // as a plugin whose class loader is not the one the libraries came from
    assertThat(Support.otherMailLibraries(new ClassLoader(null) {}))
        .startsWith("The Modcron server has its own copy of Jakarta Mail (jakarta.mail-api-2.1.5.jar), Angus Mail (angus-mail-2.0.5.jar)")
        .endsWith("nothing was sent or read");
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
