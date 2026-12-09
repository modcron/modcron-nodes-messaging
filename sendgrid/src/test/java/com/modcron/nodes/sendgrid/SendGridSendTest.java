// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class SendGridSendTest {
  FakeSendGrid s;

  /** What Mail In sends for a mail from Ada. */
  static final String FROM_MAIL_IN =
      "{\"from\":{\"address\":\"ada@example.com\",\"name\":\"Ada Lovelace\"},\"subject\":\"Question\","
          + "\"messageId\":\"<abc@example.com>\"}";

  /** The harness clock starts here, so a time to send at is worked out from it. */
  static final java.time.Instant NOW = java.time.Instant.parse("2026-12-09T06:00:00Z");

  @BeforeEach
  void fake() throws Exception {
    s = FakeSendGrid.start();
  }

  @AfterEach
  void close() {
    s.close();
    SendGridSend.answerWithin = Duration.ofMinutes(2);
  }

  @Test
  void anEmailGoesOutAsSendGridTakesItAndTheMessageIdComesBack() {
    try (NodeHarness h =
        s.send(Map.of("to", "{{payload.from}}", "subject", "Re: {{payload.subject}}", "text", "Thanks", "html", "<p>Thanks</p>",
                "cc", "Bob <bob@example.com>; carol@example.com", "bcc", "dave@example.com", "replyTo", "help@example.com",
                "categories", List.of("receipts", "ada"), "headers", List.of(Map.of("name", "In-Reply-To", "value", "{{payload.messageId}}"))))
            .start()) {
      h.send(FROM_MAIL_IN);
      Message out = h.next("out");
      assertThat(out.payload().path("email").path("messageId").asString()).isEqualTo("msg-1");
      assertThat(out.payload().path("subject").asString()).isEqualTo("Question"); // kept
      JsonNode b = s.sends().getFirst();
      JsonNode p = b.path("personalizations").get(0);
      assertThat(p.path("to").get(0).path("email").asString()).isEqualTo("ada@example.com");
      assertThat(p.path("to").get(0).path("name").asString()).isEqualTo("Ada Lovelace");
      assertThat(p.path("cc")).hasSize(2);
      assertThat(p.path("cc").get(0).path("name").asString()).isEqualTo("Bob");
      assertThat(p.path("bcc").get(0).path("email").asString()).isEqualTo("dave@example.com");
      assertThat(b.path("from").path("email").asString()).isEqualTo("notices@example.com");
      assertThat(b.path("from").path("name").asString()).isEqualTo("Notices");
      assertThat(b.path("reply_to").path("email").asString()).isEqualTo("help@example.com");
      assertThat(b.path("subject").asString()).isEqualTo("Re: Question");
      assertThat(b.path("content").get(0).path("type").asString()).isEqualTo("text/plain"); // first, as SendGrid wants
      assertThat(b.path("content").get(1).path("type").asString()).isEqualTo("text/html");
      assertThat(b.path("categories").toString()).isEqualTo("[\"receipts\",\"ada\"]");
      assertThat(b.path("headers").path("In-Reply-To").asString()).isEqualTo("<abc@example.com>");
      assertThat(b.has("send_at")).isFalse();
      var seen = s.fake.seen("POST", "/v3/mail/send").getFirst();
      assertThat(seen.header("Authorization")).isEqualTo("Bearer " + FakeSendGrid.KEY);
      assertThat(seen.header("Content-Type")).startsWith("application/json");
    }
  }

  @Test
  void theFromOfTheNodeBeatsTheDefaultSender() {
    try (NodeHarness h = s.send(Map.of("from", "\"Sales\" <sales@example.com>")).start()) {
      h.send("{}");
      h.next("out");
      assertThat(s.sends().getFirst().path("from").path("email").asString()).isEqualTo("sales@example.com");
      assertThat(s.sends().getFirst().path("from").path("name").asString()).isEqualTo("Sales");
    }
  }

  @Test
  void aDynamicTemplateWithItsDataAndATimeToSendAt() {
    long at = NOW.plusSeconds(3600).getEpochSecond();
    try (NodeHarness h =
        s.send(Map.of("subject", "", "text", "", "templateId", FakeSendGrid.TEMPLATE, "templateData", "payload.order", "sendAt", "" + at))
            .startingAt(NOW)
            .start()) {
      h.send("{\"order\":{\"id\":42,\"items\":[\"a\",\"b\"]}}");
      h.next("out");
      JsonNode b = s.sends().getFirst();
      assertThat(b.path("template_id").asString()).isEqualTo(FakeSendGrid.TEMPLATE);
      assertThat(b.path("personalizations").get(0).path("dynamic_template_data").path("id").asInt()).isEqualTo(42);
      assertThat(b.path("send_at").asLong()).isEqualTo(at);
      assertThat(b.has("content")).isFalse();
      assertThat(b.has("subject")).isFalse();
    }
    // the data as JSON text, and written in the field
    try (NodeHarness h = s.send(Map.of("templateId", FakeSendGrid.TEMPLATE, "templateData", "payload.order")).start()) {
      h.send("{\"order\":\"{\\\"id\\\":7}\"}");
      h.next("out");
      assertThat(s.sends().get(1).path("personalizations").get(0).path("dynamic_template_data").path("id").asInt()).isEqualTo(7);
    }
    try (NodeHarness h = s.send(Map.of("templateId", FakeSendGrid.TEMPLATE, "templateData", "{\"name\":\"Ada\"}")).start()) {
      h.send("{}");
      h.next("out");
      assertThat(s.sends().get(2).path("personalizations").get(0).path("dynamic_template_data").path("name").asString()).isEqualTo("Ada");
    }
  }

  @Test
  void sendAtIsRefusedInWordsWhenPastTooFarAheadOrNotATime() {
    try (NodeHarness h = s.send(Map.of("sendAt", "{{payload.at}}")).startingAt(NOW).start()) {
      h.send("{\"at\":\"2020-01-01T00:00:00Z\"}");
      assertThat(h.nextError().error().what()).contains("is in the past");
      h.send("{\"at\":\"" + NOW.plus(Duration.ofHours(80)) + "\"}");
      assertThat(h.nextError().error().what()).contains("more than 72 hours ahead");
      h.send("{\"at\":\"tomorrow\"}");
      assertThat(h.nextError().error().what()).contains("neither Unix seconds nor a date and time");
      h.send("{\"at\":\"" + NOW.plus(Duration.ofHours(2)).atOffset(java.time.ZoneOffset.ofHours(1)) + "\"}");
      h.next("out");
    }
    assertThat(s.sends()).hasSize(1);
  }

  @Test
  void attachmentsAreBase64InTheRequestAndTheirOwnBytesComeBack() {
    byte[] one = "%PDF-1 the report".getBytes(StandardCharsets.UTF_8);
    byte[] two = new byte[100_003]; // not a multiple of 3, nor of a block
    new java.util.Random(7).nextBytes(two);
    try (NodeHarness h = s.send(Map.of("allAttachments", true)).start()) {
      h.send(h.message("{}").withAttachment("r.pdf", "application/pdf", one).withAttachment("d \"x\".bin", null, two));
      h.next("out");
      JsonNode a = s.sends().getFirst().path("attachments");
      assertThat(a).hasSize(2);
      assertThat(a.get(0).path("filename").asString()).isEqualTo("r.pdf");
      assertThat(a.get(0).path("type").asString()).isEqualTo("application/pdf");
      assertThat(a.get(0).path("disposition").asString()).isEqualTo("attachment");
      assertThat(Base64.getDecoder().decode(a.get(0).path("content").asString())).isEqualTo(one);
      assertThat(a.get(1).path("filename").asString()).isEqualTo("d \"x\".bin");
      assertThat(a.get(1).path("type").asString()).isEqualTo("application/octet-stream");
      assertThat(Base64.getDecoder().decode(a.get(1).path("content").asString())).isEqualTo(two);
      assertThat(s.sends().getFirst().path("subject").asString()).isEqualTo("Hello"); // the rest is as without them
    }
  }

  @Test
  void onlyTheNamedAttachmentsAreAttachedAndAMissingOneIsSaid() {
    try (NodeHarness h = s.send(Map.of("attachments", List.of("b"))).start()) {
      h.send(h.message("{}").withAttachment("a", "text/plain", "AAA".getBytes()).withAttachment("b", "text/plain", "BBB".getBytes()));
      h.next("out");
      assertThat(s.sends().getFirst().path("attachments")).hasSize(1);
      assertThat(s.sends().getFirst().path("attachments").get(0).path("filename").asString()).isEqualTo("b");
      h.send(h.message("{}").withAttachment("a", "text/plain", "AAA".getBytes()));
      assertThat(h.nextError().error().what()).isEqualTo("The Modcron message has no attachment named 'b' (it has a)");
      h.send("{}");
      assertThat(h.nextError().error().what()).isEqualTo("The Modcron message has no attachment named 'b' (it has none)");
      h.send(h.message("{}").withAttachment("b", "text/plain", new byte[0]));
      assertThat(h.nextError().error().what()).isEqualTo("The attachment 'b' is empty: SendGrid does not take an empty file");
    }
    assertThat(s.sends()).hasSize(1);
  }

  @Test
  void anEmailOverLargestEmailIsRefusedBeforeAnythingIsSent() {
    try (NodeHarness h = s.send(Map.of("allAttachments", true, "largestEmailMib", 1)).start()) {
      h.send(h.message("{}").withAttachment("big", "application/octet-stream", new byte[850 * 1024])); // 1.1 MiB as base64
      String what = h.nextError().error().what();
      assertThat(what).startsWith("The email is 1.1 MiB as it would be sent").contains("larger than Largest email (1 MiB)").endsWith("nothing was sent");
      h.send(h.message("{}").withAttachment("ok", "application/octet-stream", new byte[700 * 1024]));
      h.next("out");
    }
    assertThat(s.sends()).hasSize(1);
  }

  @Test
  void whatCannotBeSentIsSaidInWordsAndNothingGoesOut() {
    record Case(Map<String, Object> config, String payload, String words) {}
    List<Case> cases = List.of(
        new Case(Map.of("to", "{{payload.to}}"), "{}", "There is no recipient: To, Cc and Bcc are all empty"),
        new Case(Map.of("to", "{{payload.to}}"), "{\"to\":\"not-an-address\"}", "To: 'not-an-address' is not an email address"),
        new Case(Map.of("to", "a@example.com", "cc", "A@example.com"), "{}", "A@example.com is given more than once among To, Cc and Bcc (in Cc)"),
        new Case(Map.of("subject", "{{payload.s}}"), "{}", "There is no subject"),
        new Case(Map.of("text", "{{payload.t}}"), "{}", "There is nothing to send"),
        new Case(Map.of("from", "a@example.com, b@example.com"), "{}", "From is one address, not 2"),
        new Case(Map.of("templateId", "{{payload.t}}"), "{\"t\":\"123\"}", "The Template ID '123' is not a dynamic template's id"),
        new Case(Map.of("templateData", "payload.d", "templateId", FakeSendGrid.TEMPLATE), "{\"d\":[1]}", "The template data must be a JSON object, not array"),
        new Case(Map.of("templateData", "payload.d", "templateId", FakeSendGrid.TEMPLATE), "{\"d\":\"{oops\"}", "The template data at payload.d is not valid JSON"),
        new Case(Map.of("headers", List.of(Map.of("name", "X-A", "value", "{{payload.v}}"))), "{\"v\":\"a\\nb\"}", "has a line break"));
    for (Case c : cases) {
      try (NodeHarness h = s.send(c.config()).start()) {
        h.send(c.payload());
        assertThat(h.nextError().error().what()).as(c.config().toString()).contains(c.words());
      }
    }
    assertThat(s.sends()).isEmpty();
  }

  @Test
  void tooManyRecipientsAreRefused() {
    StringBuilder many = new StringBuilder();
    for (int i = 0; i < 1001; i++) {
      many.append("u").append(i).append("@example.com,");
    }
    try (NodeHarness h = s.send(Map.of("to", many.toString())).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).isEqualTo("The email has 1001 recipients; SendGrid takes at most 1000 on one email");
    }
    assertThat(s.sends()).isEmpty();
  }

  @Test
  void a400NamesEveryFieldSendGridRefusedByTheNodesOwnLabel() {
    s.fake.override("POST", "/v3/mail/send", x -> Answer.status(400,
        "{\"errors\":[{\"message\":\"Does not contain a valid address.\",\"field\":\"personalizations.0.to.0.email\",\"help\":\"x\"},"
            + "{\"message\":\"The from object must be provided for every email send.\",\"field\":\"from.email\"},"
            + "{\"message\":\"Unknown thing\",\"field\":\"zzz\"},{\"message\":\"No field\"}]}"));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what())
          .isEqualTo("SendGrid refused the email (400 Bad Request), field by field: To (personalizations.0.to.0.email): Does not contain a valid address.;"
              + " From (from.email): The from object must be provided for every email send.; zzz: Unknown thing; No field; nothing was sent");
    }
  }

  @Test
  void aRefusedKeyAndAnUnverifiedSenderAreToldApartAndOnlyTheKeyRaisesTheAlarm() {
    s.fake.override("POST", "/v3/mail/send", x -> FakeSendGrid.refused(401, "The provided authorization grant is invalid, expired, or revoked", null));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).startsWith("SendGrid refused the API key (401 Unauthorized: The provided authorization grant is invalid").endsWith("nothing was sent");
      assertThat(h.awaitAlarm().text()).contains("SendGrid refused the API key");
      s.fake.clearOverrides();
      h.send("{}");
      h.next("out");
      assertThat(h.alarm()).isNull(); // SendGrid took the key again
    }
    s.fake.override("POST", "/v3/mail/send", x -> FakeSendGrid.refused(403,
        "The from address does not match a verified Sender Identity. Mail cannot be sent until this error is resolved.", "from"));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).startsWith("SendGrid refused the sender (403 Forbidden): the From address is not a verified sender").contains("Sender Authentication");
      assertThat(h.alarm()).isNull();
    }
    s.fake.override("POST", "/v3/mail/send", x -> FakeSendGrid.refused(403, "access forbidden", null));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).startsWith("SendGrid refused the account's right to send (403 Forbidden: access forbidden)").contains("Mail Send permission");
      assertThat(h.awaitAlarm().text()).contains("Mail Send permission");
    }
    s.fake.override("POST", "/v3/mail/send", x -> Answer.status(413, "too big"));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).startsWith("SendGrid refused the email as too large (413 Payload Too Large)").endsWith("nothing was sent");
    }
  }

  @Test
  void a429IsWaitedOutAsSendGridAsksAndTheEmailIsSentOnce() {
    AtomicInteger calls = new AtomicInteger();
    s.fake.override("POST", "/v3/mail/send", x -> calls.getAndIncrement() == 0 ? FakeSendGrid.throttled(1) : Answer.status(202, "").header("X-Message-Id", "after"));
    try (NodeHarness h = s.send(Map.of("allAttachments", true)).start()) {
      h.send(h.message("{}").withAttachment("a", "text/plain", "hello".getBytes()));
      assertThat(h.next("out").payload().path("email").path("messageId").asString()).isEqualTo("after");
      assertThat(calls.get()).isEqualTo(2);
      // the attachment went whole the second time too
      var second = FakeSendGrid.body(s.fake.seen("POST", "/v3/mail/send").get(1));
      assertThat(new String(Base64.getDecoder().decode(second.path("attachments").get(0).path("content").asString()))).isEqualTo("hello");
      assertThat(h.log()).anyMatch(l -> l.contains("waiting 1 s"));
    }
  }

  @Test
  void aThrottleLongerThanAMinuteIsSaidWithTheWaitAndNothingWasSent() {
    s.fake.override("POST", "/v3/mail/send", x -> FakeSendGrid.throttled(300));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).contains("429").contains("5 min").contains("longer than a call waits").endsWith("nothing was sent");
      assertThat(s.sends()).hasSize(1);
    }
  }

  @Test
  void anEmailWhoseAnswerIsLostMayHaveBeenSentAndIsNeverSentAgain() {
    for (Answer lost : List.of(Answer.dropped(), Answer.status(502, "Bad Gateway"), Answer.status(500, "{\"errors\":[]}"))) {
      s.fake.override("POST", "/v3/mail/send", x -> lost);
      int before = s.sends().size();
      try (NodeHarness h = s.send(Map.of("allAttachments", true)).start()) {
        h.send(h.message("{}").withAttachment("a", "text/plain", "data".getBytes()));
        String what = h.nextError().error().what();
        assertThat(what).contains("The email may have been sent").contains("before sending it again").contains("not sent again");
        assertThat(what).doesNotContain("nothing was sent");
        assertThat(s.sends().size() - before).as(what).isEqualTo(1);
      }
    }
  }

  @Test
  void anAnswerThatCannotBeReadAfterTheEmailWasSentSaysItMayHaveBeenSent() {
    // a 202 whose body is past what a node reads: the email was sent, its answer was not read
    s.fake.override("POST", "/v3/mail/send", x -> Answer.generated("", 11L << 20, "").withLength());
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).contains("was sent and may have been carried out").contains("its answer could not be read")
          .contains("The email may have been sent").contains("not sent again");
      assertThat(what.split("before sending it again", -1)).hasSize(2); // said once
      assertThat(s.sends()).hasSize(1);
    }
  }

  @Test
  void anAnswerThatNeverComesIsAGiveUpInWordsNotAHungWorker() {
    SendGridSend.answerWithin = Duration.ofMillis(700);
    s.fake.override("POST", "/v3/mail/send", x -> Answer.silent());
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).contains("did not answer within").contains("The email may have been sent");
      assertThat(s.sends()).hasSize(1);
    }
  }

  @Test
  void aServerThatCannotBeReachedMeansNothingWasSent() {
    String base = s.base();
    s.close();
    SendGridAccount gone = new SendGridAccount(FakeSendGrid.KEY, "global", "n@example.com", null, base);
    try (NodeHarness h = NodeHarness.of(SendGridSend.class).config(Map.of("account", "sg", "to", "a@example.com", "subject", "s", "text", "t"))
        .service("sg", gone).start()) {
      h.send("{}");
      // the kit tries a connection that was never made five times, 1, 2, 4 and 8 seconds apart
      assertThat(h.next("error", Duration.ofSeconds(60)).error().what()).contains("Could not reach SendGrid").endsWith("nothing was sent");
    } finally {
      try {
        s = FakeSendGrid.start();
      } catch (java.io.IOException e) {
        throw new IllegalStateException(e);
      }
    }
  }

  @Test
  void anAnswerWithNoMessageIdStillCountsAsTaken() {
    s.fake.override("POST", "/v3/mail/send", x -> Answer.status(202, ""));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      assertThat(h.next("out").payload().path("email").path("messageId").asString()).isEmpty();
    }
  }

  @Test
  void simulatedItBuildsAndChecksTheRequestAndSendsNothingWithTheKeyHidden() {
    try (NodeHarness h = s.send(Map.of("allAttachments", true, "templateId", FakeSendGrid.TEMPLATE, "templateData", "{\"a\":1}")).simulating(true).start()) {
      h.send(h.message("{}").withAttachment("r.pdf", "application/pdf", new byte[5000]));
      JsonNode p = h.next("out").payload().path("email");
      assertThat(p.path("simulated").asBoolean()).isTrue();
      assertThat(p.path("method").asString()).isEqualTo("POST");
      assertThat(p.path("address").asString()).isEqualTo(s.base() + "/v3/mail/send");
      assertThat(p.path("headers").path("Authorization").asString()).isEqualTo("Bearer SG.••••••••");
      assertThat(p.path("body").path("personalizations").get(0).path("to").get(0).path("email").asString()).isEqualTo("ada@example.com");
      assertThat(p.path("body").path("attachments").get(0).path("size").asInt()).isEqualTo(5000);
      assertThat(p.path("body").path("attachments").get(0).path("content").asString()).isEqualTo("(5000 bytes, sent as base64)");
      assertThat(p.path("body").path("template_id").asString()).isEqualTo(FakeSendGrid.TEMPLATE);
      assertThat(p.toString()).doesNotContain("testKeyNotReal");
      assertThat(h.log()).anyMatch(l -> l.startsWith("Simulated: would send the email 'Hello' to 1 recipient through SendGrid"));
      // the same checks as a real run
      h.send(h.message("{\"x\":1}").withAttachment("e", "text/plain", new byte[0]));
      assertThat(h.nextError().error().what()).contains("is empty");
    }
    assertThat(s.fake.seen()).isEmpty();
  }

  @Test
  void theRegionPicksTheServerAndAGatewayReplacesIt() {
    assertThat(new SendGridAccount("k", "global", null, null, null).server()).isEqualTo("https://api.sendgrid.com");
    assertThat(new SendGridAccount("k", null, null, null, null).server()).isEqualTo("https://api.sendgrid.com");
    assertThat(new SendGridAccount("k", "EU", null, null, null).server()).isEqualTo("https://api.eu.sendgrid.com");
    assertThat(new SendGridAccount("k", "EU", null, null, " https://gw.example.com ").server()).isEqualTo("https://gw.example.com");
  }

  @Test
  void aKeyOfTheWrongShapeIsSaidWithoutQuotingItAndNothingIsSent() {
    try (NodeHarness h = NodeHarness.of(SendGridSend.class)
        .config(Map.of("account", "sg", "to", "a@example.com", "subject", "s", "text", "t"))
        .service("sg", new SendGridAccount("not a key SECRETSECRETSECRET", null, "n@example.com", null, s.base())).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).startsWith("The API key of the SendGrid account service 'sg' is not one SendGrid gives");
      assertThat(what).doesNotContain("SECRETSECRETSECRET");
      assertThat(s.fake.seen()).isEmpty();
    }
  }

  @Test
  void noDefaultSenderAndNoFromIsSaid() {
    try (NodeHarness h = NodeHarness.of(SendGridSend.class)
        .config(Map.of("account", "sg", "to", "a@example.com", "subject", "s", "text", "t"))
        .service("sg", new SendGridAccount(FakeSendGrid.KEY, null, null, null, s.base())).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).startsWith("There is no address to send from");
    }
  }

  @Test
  void theKeyIsNeverInWords() {
    List<String> words = new java.util.ArrayList<>();
    s.fake.override("POST", "/v3/mail/send", x -> Answer.status(500, "oops " + FakeSendGrid.KEY));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      Message err = h.nextError();
      words.add(err.error().what());
      words.add(err.payload().toString());
      words.addAll(h.log());
    }
    s.fake.override("POST", "/v3/mail/send", x -> FakeSendGrid.refused(401, "bad " + FakeSendGrid.KEY, null));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      words.add(h.nextError().error().what());
      words.add(h.awaitAlarm().text());
      words.addAll(h.log());
    }
    assertThat(words).isNotEmpty();
    for (String w : words) {
      assertThat(w).doesNotContain("testKeyNotReal").doesNotContain("abcdefghijklmnopqrstuvwxyz0123");
    }
  }
}
