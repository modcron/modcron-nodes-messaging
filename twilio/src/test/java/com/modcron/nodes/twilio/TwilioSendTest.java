// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class TwilioSendTest {
  FakeTwilio s;

  @BeforeEach
  void fake() throws Exception {
    s = FakeTwilio.start();
  }

  @AfterEach
  void close() {
    s.close();
    TwilioSend.answerWithin = Duration.ofSeconds(60);
  }

  @Test
  void anSmsGoesOutAsTwilioTakesItAndTheSidAndStatusComeBack() {
    try (NodeHarness h = s.send(Map.of("to", "{{payload.phone}}", "body", "Hi {{payload.name}} 😀 & more=1", "from", "+15005550006")).start()) {
      h.send("{\"phone\":\"+1 (415) 555-0100\",\"name\":\"Ada\",\"keep\":1}");
      Message out = h.next("out");
      JsonNode r = out.payload().path("twilio");
      assertThat(r.path("sid").asString()).isEqualTo("SM00000000000000000000000000000001");
      assertThat(r.path("status").asString()).isEqualTo("queued");
      assertThat(r.path("to").asString()).isEqualTo("+14155550100");
      assertThat(r.path("from").asString()).isEqualTo("+15005550006");
      assertThat(r.path("numSegments").asInt()).isEqualTo(1);
      assertThat(out.payload().path("keep").asInt()).isEqualTo(1);
      var f = s.sends().getFirst();
      assertThat(f.get("To")).containsExactly("+14155550100");
      assertThat(f.get("From")).containsExactly("+15005550006");
      assertThat(f.get("Body")).containsExactly("Hi Ada 😀 & more=1");
      assertThat(f).containsOnlyKeys("To", "From", "Body");
      var seen = s.fake.seen("POST", FakeTwilio.PATH).getFirst();
      assertThat(seen.header("Authorization")).isEqualTo("Basic " + Base64.getEncoder().encodeToString((FakeTwilio.SID + ":" + FakeTwilio.TOKEN).getBytes()));
      assertThat(seen.header("Content-Type")).startsWith("application/x-www-form-urlencoded");
    }
  }

  @Test
  void theDefaultSenderServesWhenNeitherFromNorMessagingServiceIsGiven() {
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      h.next("out");
      assertThat(s.sends().getFirst().get("From")).containsExactly("+15005550006");
    }
  }

  @Test
  void aMessagingServiceReplacesFromAndGoesInItsOwnField() {
    try (NodeHarness h = s.send(Map.of("messagingService", FakeTwilio.SERVICE)).start()) {
      h.send("{}");
      Message out = h.next("out");
      var f = s.sends().getFirst();
      assertThat(f.get("MessagingServiceSid")).containsExactly(FakeTwilio.SERVICE);
      assertThat(f).doesNotContainKey("From");
      assertThat(out.payload().path("twilio").path("messagingServiceSid").asString()).isEqualTo(FakeTwilio.SERVICE);
    }
  }

  @Test
  void whatsappPutsItsPrefixInFrontOfPlainNumbersAndKeepsOneThatIsThere() {
    try (NodeHarness h = s.send(Map.of("channel", "WhatsApp", "to", "+14155550100", "from", "whatsapp:+14155238886")).start()) {
      h.send("{}");
      h.next("out");
      var f = s.sends().getFirst();
      assertThat(f.get("To")).containsExactly("whatsapp:+14155550100");
      assertThat(f.get("From")).containsExactly("whatsapp:+14155238886");
    }
    try (NodeHarness h = s.send(Map.of("channel", "WhatsApp", "to", "WhatsApp:+14155550100")).start()) {
      h.send("{}"); // the account's default sender gets the prefix too
      h.next("out");
      assertThat(s.sends().get(1).get("To")).containsExactly("whatsapp:+14155550100");
      assertThat(s.sends().get(1).get("From")).containsExactly("whatsapp:+15005550006");
    }
  }

  @Test
  void mediaUrlsAndAStatusCallbackGoIntoTheForm() {
    try (NodeHarness h = s.send(Map.of("body", "", "mediaUrls", List.of("https://example.com/a.png?x=1&y=2", "{{payload.pic}}"),
        "statusCallback", "https://hooks.example.com/twilio/status")).start()) {
      h.send("{\"pic\":\"http://example.com/b.jpg\"}");
      h.next("out");
      var f = s.sends().getFirst();
      assertThat(f.get("MediaUrl")).containsExactly("https://example.com/a.png?x=1&y=2", "http://example.com/b.jpg");
      assertThat(f.get("StatusCallback")).containsExactly("https://hooks.example.com/twilio/status");
      assertThat(f).doesNotContainKey("Body");
    }
  }

  @Test
  void anApiKeySignsInInsteadOfTheAuthToken() {
    TwilioAccount keyed = new TwilioAccount(FakeTwilio.SID, FakeTwilio.TOKEN, FakeTwilio.KEY_SID, FakeTwilio.KEY_SECRET, "+15005550006", s.base());
    try (NodeHarness h = NodeHarness.of(TwilioSend.class).config(Map.of("account", "tw", "to", "+14155550100", "body", "x")).service("tw", keyed).start()) {
      h.send("{}");
      h.next("out");
      assertThat(s.fake.seen("POST", FakeTwilio.PATH).getFirst().header("Authorization"))
          .isEqualTo("Basic " + Base64.getEncoder().encodeToString((FakeTwilio.KEY_SID + ":" + FakeTwilio.KEY_SECRET).getBytes()));
    }
    // an API key alone, with no Auth token, is enough to send
    TwilioAccount keyOnly = new TwilioAccount(FakeTwilio.SID, null, FakeTwilio.KEY_SID, FakeTwilio.KEY_SECRET, "+15005550006", s.base());
    try (NodeHarness h = NodeHarness.of(TwilioSend.class).config(Map.of("account", "tw", "to", "+14155550100", "body", "x")).service("tw", keyOnly).start()) {
      h.send("{}");
      h.next("out");
    }
  }

  @Test
  void whatCannotBeSentIsSaidInWordsAndNothingGoesOut() {
    record Case(Map<String, Object> config, String payload, String words) {}
    String body1601 = "x".repeat(1601);
    List<Case> cases = List.of(
        new Case(Map.of("to", "{{payload.to}}"), "{}", "There is no To (the recipient's phone number)"),
        new Case(Map.of("to", "{{payload.to}}"), "{\"to\":\"0155 1234\"}", "To '0155 1234' is not a phone number in international form"),
        new Case(Map.of("to", "{{payload.to}}"), "{\"to\":\"+0123456789\"}", "is not a phone number in international form"),
        new Case(Map.of("to", "whatsapp:+14155550100"), "{}", "starts with whatsapp: but the Channel is SMS"),
        new Case(Map.of("from", "{{payload.f}}"), "{\"f\":\"12\"}", "From '12' is not a phone number in international form"),
        new Case(Map.of("from", "+15005550006", "messagingService", "{{payload.m}}"), "{\"m\":\"" + FakeTwilio.SERVICE + "\"}", "Give From or a Messaging service, not both"),
        new Case(Map.of("messagingService", "{{payload.m}}"), "{\"m\":\"MG123\"}", "The Messaging service 'MG123' is not a Messaging service SID"),
        new Case(Map.of("body", "{{payload.b}}"), "{\"b\":\"" + body1601 + "\"}", "The Body has 1601 characters; Twilio takes at most 1600"),
        new Case(Map.of("body", "{{payload.b}}"), "{}", "There is nothing to send"),
        new Case(Map.of("mediaUrls", List.of("ftp://example.com/a.png")), "{}", "A media URL 'ftp://example.com/a.png' is not an http or https address"),
        new Case(Map.of("mediaUrls", List.of("{{payload.u}}")), "{\"u\":\"https://example.com/" + "a".repeat(2000) + "\"}", "A media URL is 2020 characters; at most 2000"),
        new Case(Map.of("statusCallback", "example.com/hook"), "{}", "The Status callback URL 'example.com/hook' is not an http or https address"),
        new Case(Map.of("channel", "WhatsApp", "mediaUrls", List.of("{{payload.a}}", "{{payload.b}}")), "{\"a\":\"https://e.com/a\",\"b\":\"https://e.com/b\"}", "WhatsApp takes one on a Twilio message"),
        new Case(Map.of("channel", "WhatsApp", "from", "Shop"), "{}", "From 'Shop' is not a phone number in international form"),
        new Case(Map.of("mediaUrls", elevenUrls()), "{\"u\":\"https://example.com/x\"}", "There are 11 media URLs; Twilio takes at most 10"));
    for (Case c : cases) {
      try (NodeHarness h = s.send(c.config()).start()) {
        h.send(c.payload());
        assertThat(h.nextError().error().what()).as(c.config().toString()).contains(c.words());
      }
    }
    assertThat(s.sends()).isEmpty();
  }

  private static List<String> elevenUrls() {
    List<String> l = new ArrayList<>();
    for (int i = 0; i < 11; i++) {
      l.add("{{payload.u}}");
    }
    return l;
  }

  @Test
  void aShortCodeAndASenderNameAreTakenAsFromForSmsOnly() {
    try (NodeHarness h = s.send(Map.of("from", "{{payload.f}}")).start()) {
      h.send("{\"f\":\"894546\"}");
      h.next("out");
      h.send("{\"f\":\"MyShop 24\"}");
      h.next("out");
    }
    assertThat(s.sends().get(0).get("From")).containsExactly("894546");
    assertThat(s.sends().get(1).get("From")).containsExactly("MyShop 24");
  }

  @Test
  void noSenderAtAllIsSaid() {
    TwilioAccount none = new TwilioAccount(FakeTwilio.SID, FakeTwilio.TOKEN, null, null, null, s.base());
    try (NodeHarness h = NodeHarness.of(TwilioSend.class).config(Map.of("account", "tw", "to", "+14155550100", "body", "x")).service("tw", none).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).startsWith("There is no sender: give a From or a Messaging service");
    }
  }

  @Test
  void twilioErrorCodesAreNamedWithTheirMeaning() {
    record Case(int status, int code, String message, String words) {}
    List<Case> cases = List.of(
        new Case(400, 21211, "The 'To' number +1415 is not a valid phone number.", "error 21211): invalid To phone number"),
        new Case(400, 21608, "The number +14155550100 is unverified. Trial accounts cannot send messages to unverified numbers",
            "error 21608): a trial account can only send to verified numbers: verify the number"),
        new Case(400, 21610, "Attempt to send to unsubscribed recipient", "error 21610): the recipient has unsubscribed"),
        new Case(400, 21614, "'To' number is not a valid mobile number", "error 21614): the To number is not a valid mobile number"),
        new Case(400, 21408, "Permission to send an SMS has not been enabled for the region indicated by the 'To' number", "Geo permissions"),
        new Case(400, 21606, "The From phone number is not a valid", "error 21606): the From number is not a valid, SMS-capable number"),
        new Case(400, 63016, "Failed to send freeform message because you are outside the allowed window", "error 63016): WhatsApp only allows a free-form message within 24 hours"),
        new Case(400, 99999, "Something new", "error 99999). Twilio said: Something new More: https://www.twilio.com/docs/errors/99999"));
    for (Case c : cases) {
      s.fake.override("POST", FakeTwilio.PATH, x -> FakeTwilio.refused(c.status(), c.code(), c.message()));
      try (NodeHarness h = s.send(Map.of()).start()) {
        h.send("{}");
        String what = h.nextError().error().what();
        assertThat(what).as("" + c.code()).startsWith("Twilio refused the request (" + c.status() + ", error " + c.code()).contains(c.words()).endsWith("nothing was sent");
        assertThat(h.alarm()).as("" + c.code() + " is about one Twilio message, not the account").isNull();
      }
    }
  }

  @Test
  void aRefusedSignInAndAnUnknownAccountRaiseTheAlarmAndOnlyThose() {
    s.fake.override("POST", FakeTwilio.PATH, x -> FakeTwilio.refused(401, 20003, "Authenticate"));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).startsWith("Twilio refused the sign-in (401, error 20003, authentication failed: check the Account SID and the Auth token").endsWith("nothing was sent");
      assertThat(h.awaitAlarm().text()).contains("Twilio refused the sign-in");
      s.fake.clearOverrides();
      h.send("{}");
      h.next("out");
      assertThat(h.alarm()).isNull(); // Twilio took the sign-in again
    }
    s.fake.override("POST", FakeTwilio.PATH, x -> FakeTwilio.refused(404, 20404, "The requested resource was not found"));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("error 20404): not found: check the Account SID");
      assertThat(h.awaitAlarm().text()).contains("20404");
    }
  }

  @Test
  void a429IsWaitedOutAndTheTwilioMessageIsSentOnce() {
    AtomicInteger calls = new AtomicInteger();
    s.fake.override("POST", FakeTwilio.PATH, x -> calls.getAndIncrement() == 0 ? FakeTwilio.throttled(1) : FakeTwilio.created(x, "SMafter"));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      assertThat(h.next("out").payload().path("twilio").path("sid").asString()).isEqualTo("SMafter");
      assertThat(calls.get()).isEqualTo(2);
      assertThat(h.log()).anyMatch(l -> l.contains("waiting 1 s"));
    }
  }

  @Test
  void aThrottleLongerThanAMinuteIsSaidWithTheWaitAndNothingWasSent() {
    s.fake.override("POST", FakeTwilio.PATH, x -> FakeTwilio.throttled(300));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).contains("429").contains("5 min").contains("longer than a call waits").endsWith("nothing was sent");
      assertThat(s.sends()).hasSize(1);
    }
  }

  @Test
  void aTwilioMessageWhoseAnswerIsLostMayHaveBeenSentAndIsNeverSentAgain() {
    for (Answer lost : List.of(Answer.dropped(), Answer.status(502, "Bad Gateway"), Answer.status(500, "{\"code\":20500,\"message\":\"Internal\"}"),
        Answer.status(503, ""))) {
      s.fake.override("POST", FakeTwilio.PATH, x -> lost);
      int before = s.sends().size();
      try (NodeHarness h = s.send(Map.of()).start()) {
        h.send("{}");
        String what = h.nextError().error().what();
        assertThat(what).contains("The Twilio message may have been sent").contains("before sending it again").contains("not sent again");
        assertThat(what).doesNotContain("nothing was sent");
        assertThat(s.sends().size() - before).as(what).isEqualTo(1);
      }
    }
  }

  @Test
  void anAnswerThatCannotBeReadAfterTheSendSaysItMayHaveBeenSent() {
    // a 201 whose body is past what a node reads: the Twilio message was sent, its answer was not read
    s.fake.override("POST", FakeTwilio.PATH, x -> Answer.generated("", 11L << 20, "").withLength());
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).contains("was sent and may have been carried out").contains("its answer could not be read")
          .contains("The Twilio message may have been sent").contains("not sent again");
      assertThat(what.split("before sending it again", -1)).hasSize(2); // said once
      assertThat(s.sends()).hasSize(1);
    }
    // and one that is not JSON, or has no SID, likewise
    for (Answer odd : List.of(Answer.status(201, "<html>ok</html>"), Answer.status(201, "{\"status\":\"queued\"}"), Answer.status(201, "[]"))) {
      s.fake.override("POST", FakeTwilio.PATH, x -> odd);
      try (NodeHarness h = s.send(Map.of()).start()) {
        h.send("{}");
        String what = h.nextError().error().what();
        assertThat(what).contains("may have been sent").contains("before sending it again").contains("not sent again");
        assertThat(what.split("before sending it again", -1)).hasSize(2);
      }
    }
    // a 3xx or other 2xx that is not what Twilio gives for a Twilio message it took
    s.fake.override("POST", FakeTwilio.PATH, x -> Answer.status(204, ""));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("has no message SID").contains("may have been sent");
    }
    s.fake.override("POST", FakeTwilio.PATH, x -> Answer.status(302, "").header("Location", "https://elsewhere.example.com/"));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("not the 201 Created").contains("may have been sent");
    }
  }

  @Test
  void anAnswerThatNeverComesIsAGiveUpInWordsNotAHungWorker() {
    TwilioSend.answerWithin = Duration.ofMillis(700);
    s.fake.override("POST", FakeTwilio.PATH, x -> Answer.silent());
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).contains("did not answer within").contains("The Twilio message may have been sent");
      assertThat(s.sends()).hasSize(1);
    }
  }

  @Test
  void aServerThatCannotBeReachedMeansNothingWasSent() {
    String base = s.base();
    s.close();
    TwilioAccount gone = new TwilioAccount(FakeTwilio.SID, FakeTwilio.TOKEN, null, null, "+15005550006", base);
    try (NodeHarness h = NodeHarness.of(TwilioSend.class).config(Map.of("account", "tw", "to", "+14155550100", "body", "x")).service("tw", gone).start()) {
      h.send("{}");
      assertThat(h.next("error", Duration.ofSeconds(60)).error().what()).contains("Could not reach Twilio").endsWith("nothing was sent");
    } finally {
      try {
        s = FakeTwilio.start();
      } catch (java.io.IOException e) {
        throw new IllegalStateException(e);
      }
    }
  }

  @Test
  void simulatedItBuildsAndChecksTheRequestAndSendsNothingWithTheSecretsHidden() {
    try (NodeHarness h = s.send(Map.of("channel", "WhatsApp", "mediaUrls", List.of("https://example.com/a.png"), "statusCallback", "https://h.example.com/s"))
        .simulating(true).start()) {
      h.send("{}");
      JsonNode p = h.next("out").payload().path("twilio");
      assertThat(p.path("simulated").asBoolean()).isTrue();
      assertThat(p.path("method").asString()).isEqualTo("POST");
      assertThat(p.path("address").asString()).isEqualTo(s.base() + FakeTwilio.PATH);
      assertThat(p.path("headers").path("Authorization").asString()).isEqualTo("Basic ••••••••");
      assertThat(p.path("form").path("To").asString()).isEqualTo("whatsapp:+14155550100");
      assertThat(p.path("form").path("From").asString()).isEqualTo("whatsapp:+15005550006");
      assertThat(p.path("form").path("Body").asString()).isEqualTo("Hi Ada");
      assertThat(p.path("form").path("MediaUrl").get(0).asString()).isEqualTo("https://example.com/a.png");
      assertThat(p.path("form").path("StatusCallback").asString()).isEqualTo("https://h.example.com/s");
      assertThat(p.toString()).doesNotContain(FakeTwilio.TOKEN).doesNotContain(Base64.getEncoder().encodeToString((FakeTwilio.SID + ":" + FakeTwilio.TOKEN).getBytes()));
      assertThat(h.log()).anyMatch(l -> l.startsWith("Simulated: would send a Twilio message to whatsapp:+14155550100 through Twilio"));
      // the same checks as a real run
      h.send("{}");
      h.next("out");
    }
    try (NodeHarness h = s.send(Map.of("to", "nope")).simulating(true).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("is not a phone number in international form");
    }
    assertThat(s.fake.seen()).isEmpty();
  }

  @Test
  void theAccountServiceIsCheckedInWords() {
    record Case(TwilioAccount account, String words) {}
    String base = s.base();
    List<Case> cases = List.of(
        new Case(new TwilioAccount("AC123", FakeTwilio.TOKEN, null, null, null, base), "is not one Twilio gives (AC followed by 32"),
        new Case(new TwilioAccount(FakeTwilio.SID, null, null, null, null, base), "has no Auth token and no API key"),
        new Case(new TwilioAccount(FakeTwilio.SID, FakeTwilio.TOKEN, FakeTwilio.KEY_SID, null, null, base), "an API key SID but no API key secret"),
        new Case(new TwilioAccount(FakeTwilio.SID, FakeTwilio.TOKEN, null, FakeTwilio.KEY_SECRET, null, base), "an API key secret but no API key SID"),
        new Case(new TwilioAccount(FakeTwilio.SID, FakeTwilio.TOKEN, "SK1", FakeTwilio.KEY_SECRET, null, base), "API key SID of the Twilio account service 'tw' is not one Twilio gives"));
    for (Case c : cases) {
      try (NodeHarness h = NodeHarness.of(TwilioSend.class).config(Map.of("account", "tw", "to", "+14155550100", "body", "x", "from", "+15005550006"))
          .service("tw", c.account()).start()) {
        h.send("{}");
        String what = h.nextError().error().what();
        assertThat(what).contains(c.words());
        assertThat(what).doesNotContain(FakeTwilio.TOKEN).doesNotContain(FakeTwilio.KEY_SECRET);
      }
    }
    assertThat(s.fake.seen()).isEmpty();
    assertThatThrownBy(() -> new TwilioAccount(" ", FakeTwilio.TOKEN, null, null, null, base).login("tw")).hasMessage("The Twilio account service 'tw' has no Account SID");
    assertThat(new TwilioAccount(FakeTwilio.SID, "t", null, null, null, null).server()).isEqualTo("https://api.twilio.com");
    assertThat(new TwilioAccount(FakeTwilio.SID, "t", null, null, null, " https://api.dublin.ie1.twilio.com ").server()).isEqualTo("https://api.dublin.ie1.twilio.com");
  }

  @Test
  void theSecretsAreNeverInWords() {
    List<String> words = new ArrayList<>();
    s.fake.override("POST", FakeTwilio.PATH, x -> Answer.status(500, "oops " + FakeTwilio.TOKEN + " " + FakeTwilio.KEY_SECRET));
    TwilioAccount both = new TwilioAccount(FakeTwilio.SID, FakeTwilio.TOKEN, FakeTwilio.KEY_SID, FakeTwilio.KEY_SECRET, "+15005550006", s.base());
    try (NodeHarness h = NodeHarness.of(TwilioSend.class).config(Map.of("account", "tw", "to", "+14155550100", "body", "x")).service("tw", both).start()) {
      h.send("{}");
      Message err = h.nextError();
      words.add(err.error().what());
      words.add(err.payload().toString());
      words.addAll(h.log());
    }
    s.fake.override("POST", FakeTwilio.PATH, x -> FakeTwilio.refused(401, 20003, "bad " + FakeTwilio.TOKEN));
    try (NodeHarness h = s.send(Map.of()).start()) {
      h.send("{}");
      words.add(h.nextError().error().what());
      words.add(h.awaitAlarm().text());
      words.addAll(h.log());
    }
    assertThat(words).isNotEmpty();
    String basic = Base64.getEncoder().encodeToString((FakeTwilio.SID + ":" + FakeTwilio.TOKEN).getBytes());
    for (String w : words) {
      assertThat(w).doesNotContain(FakeTwilio.TOKEN).doesNotContain(FakeTwilio.KEY_SECRET).doesNotContain(basic);
    }
  }
}
