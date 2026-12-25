// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.FakeService;
import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class PushTest {
  FakePush p;

  @BeforeEach
  void fake() throws Exception {
    p = FakePush.start();
  }

  @AfterEach
  void close() {
    p.close();
    Push.answerWithin = Duration.ofMinutes(2);
  }

  static final List<String> SERVICES = List.of("pushover", "ntfy", "gotify");

  FakeService fakeOf(String service) {
    return switch (service) {
      case "pushover" -> p.pushover;
      case "ntfy" -> p.ntfy;
      default -> p.gotify;
    };
  }

  String pathOf(String service) {
    return switch (service) {
      case "pushover" -> "/1/messages.json";
      case "ntfy" -> "/" + FakePush.TOPIC;
      default -> "/message";
    };
  }

  int sent(String service) {
    return fakeOf(service).seen("POST", pathOf(service)).size();
  }

  // ---------------------------------------------------------------- each service

  @Test
  void pushoverGetsTheFormWithItsTokensAndGivesTheIdAndReceiptBack() {
    try (NodeHarness h = p.push("pushover", Map.of("title", "Job {{payload.job}}", "text", "Done: {{payload.job}}", "priority", "urgent",
        "link", "https://example.com/job/42", "linkTitle", "Open the job")).start()) {
      h.send("{\"job\":\"backup\"}");
      JsonNode r = h.next("out").payload().path("push");
      assertThat(r.path("service").asString()).isEqualTo("pushover");
      assertThat(r.path("id").asString()).isEqualTo("po-1");
      assertThat(r.path("receipt").asString()).isEqualTo("rc-1");
      var seen = p.pushoverSends().getFirst();
      assertThat(seen.header("Content-Type")).startsWith("multipart/form-data");
      Map<String, String> f = FakePush.form(seen);
      assertThat(f).containsEntry("token", FakePush.PO_TOKEN).containsEntry("user", FakePush.PO_USER)
          .containsEntry("title", "Job backup").containsEntry("message", "Done: backup").containsEntry("priority", "2")
          .containsEntry("retry", "60").containsEntry("expire", "3600")
          .containsEntry("url", "https://example.com/job/42").containsEntry("url_title", "Open the job");
    }
  }

  @Test
  void ntfyGetsTheTextAsTheBodyAndTheRestInHeaderFields() {
    try (NodeHarness h = p.push("ntfy", Map.of("title", "Backup", "priority", "high", "link", "https://example.com/job/42")).start()) {
      h.send("{}");
      assertThat(h.next("out").payload().path("push").path("id").asString()).isEqualTo("nt-1");
      var seen = p.ntfySends().getFirst();
      assertThat(seen.text()).isEqualTo("Backup finished");
      assertThat(seen.header("Title")).isEqualTo("Backup");
      assertThat(seen.header("Priority")).isEqualTo("4");
      assertThat(seen.header("Click")).isEqualTo("https://example.com/job/42");
      assertThat(seen.header("Authorization")).isNull();
    }
  }

  @Test
  void ntfyTitlesAndTextsWithAccentsAndEmojiGoAsEncodedWords() {
    assertThat(NtfyBackend.word("plain")).isEqualTo("plain");
    String s = "Größe ✅ " + "x".repeat(100);
    String w = NtfyBackend.word(s);
    assertThat(w).startsWith("=?UTF-8?B?").doesNotContain("ö");
    for (String part : w.split(" ")) {
      assertThat(part.length()).isLessThanOrEqualTo(75);
    }
    byte[] pic = {1, 2, 3, 4, 5};
    try (NodeHarness h = p.push("ntfy", Map.of("title", "Größe ✅", "text", "Zeile 1\nZeile 2 ✅", "attachment", "p.png")).start()) {
      h.send(h.message("{}").withAttachment("p.png", "image/png", pic));
      h.next("out");
      var seen = p.ntfySends().getFirst();
      assertThat(seen.header("Title")).isEqualTo(NtfyBackend.word("Größe ✅"));
      assertThat(seen.header("Message")).startsWith("=?UTF-8?B?");
      assertThat(seen.header("Filename")).isEqualTo("p.png");
      assertThat(seen.body()).isEqualTo(pic); // the file is the body
      assertThat(seen.header("Content-Type")).isEqualTo("image/png");
    }
    try (NodeHarness h = p.push("ntfy", Map.of("title", "Größe ✅")).start()) {
      h.send("{}");
      h.next("out");
      assertThat(p.ntfySends().get(1).header("Title")).startsWith("=?UTF-8?B?");
    }
  }

  @Test
  void ntfyUsesATokenOrAUserAndPasswordAndNeverBoth() {
    NtfyServer token = new NtfyServer(p.ntfy.base(), FakePush.TOPIC, FakePush.NTFY_TOKEN, null, null);
    try (NodeHarness h = NodeHarness.of(Push.class).config(Map.of("service", "ntfy", "ntfy", "nt", "text", "t")).service("nt", token).start()) {
      h.send("{}");
      h.next("out");
      assertThat(p.ntfySends().getFirst().header("Authorization")).isEqualTo("Bearer " + FakePush.NTFY_TOKEN);
    }
    NtfyServer user = new NtfyServer(p.ntfy.base(), FakePush.TOPIC, null, "ada", "pw1");
    try (NodeHarness h = NodeHarness.of(Push.class).config(Map.of("service", "ntfy", "ntfy", "nt", "text", "t")).service("nt", user).start()) {
      h.send("{}");
      h.next("out");
      assertThat(p.ntfySends().get(1).header("Authorization")).isEqualTo("Basic " + java.util.Base64.getEncoder().encodeToString("ada:pw1".getBytes()));
    }
    for (NtfyServer bad : List.of(new NtfyServer(p.ntfy.base(), FakePush.TOPIC, "tk_x", "ada", "pw"), new NtfyServer(p.ntfy.base(), FakePush.TOPIC, null, "ada", null),
        new NtfyServer(p.ntfy.base(), "no/slash", null, null, null))) {
      try {
        new NtfyBackend(bad, "nt").prepare(new Note("", "t", Level.NORMAL, "", "", null, 1, 60, 3600));
        throw new AssertionError("should have been refused: " + bad);
      } catch (com.modcron.node.NodeError e) {
        assertThat(e.getMessage()).startsWith("The ").contains("ntfy service 'nt'").doesNotContain("pw").doesNotContain("tk_x");
      }
    }
    assertThat(p.ntfySends()).hasSize(2);
  }

  @Test
  void gotifyGetsJsonWithTheTokenInItsHeaderAndTheLinkInExtras() {
    try (NodeHarness h = p.push("gotify", Map.of("title", "Backup", "priority", "urgent", "link", "https://example.com/job/42")).start()) {
      h.send("{}");
      assertThat(h.next("out").payload().path("push").path("id").asString()).isEqualTo("1");
      var seen = p.gotifySends().getFirst();
      assertThat(seen.header("X-Gotify-Key")).isEqualTo(FakePush.GOTIFY_TOKEN);
      JsonNode b = FakePush.json(seen);
      assertThat(b.path("title").asString()).isEqualTo("Backup");
      assertThat(b.path("message").asString()).isEqualTo("Backup finished");
      assertThat(b.path("priority").asInt()).isEqualTo(10);
      assertThat(b.path("extras").path("client::notification").path("click").path("url").asString()).isEqualTo("https://example.com/job/42");
    }
  }

  @Test
  void theOnePriorityScaleBecomesEachServicesOwnNumbers() {
    String[] words = {"lowest", "low", "normal", "high", "urgent"};
    int[] pushover = {-2, -1, 0, 1, 2};
    int[] ntfy = {1, 2, 3, 4, 5};
    int[] gotify = {0, 2, 5, 8, 10};
    for (int i = 0; i < 5; i++) {
      for (String service : SERVICES) {
        try (NodeHarness h = p.push(service, Map.of("priority", words[i])).start()) {
          h.send("{}");
          h.next("out");
        }
      }
      assertThat(FakePush.form(p.pushoverSends().get(i)).get("priority")).isEqualTo(Integer.toString(pushover[i]));
      assertThat(p.ntfySends().get(i).header("Priority")).isEqualTo(Integer.toString(ntfy[i]));
      assertThat(FakePush.json(p.gotifySends().get(i)).path("priority").asInt()).isEqualTo(gotify[i]);
    }
  }

  // ---------------------------------------------------------------- attachments

  @Test
  void pushoverTakesAnImageAndRefusesWhatItCannotTake() {
    byte[] png = new byte[3000];
    new java.util.Random(3).nextBytes(png);
    try (NodeHarness h = p.push("pushover", Map.of("attachment", "chart.png")).start()) {
      h.send(h.message("{}").withAttachment("chart.png", "image/png", png));
      h.next("out");
      var seen = p.pushoverSends().getFirst();
      assertThat(seen.text()).contains("name=\"attachment\"; filename=\"chart.png\"").contains("Content-Type: image/png");
      assertThat(indexOf(seen.body(), png)).isPositive(); // its own bytes, whole
      h.send(h.message("{}").withAttachment("chart.png", "application/pdf", png));
      assertThat(h.nextError().error().what()).contains("Pushover takes an image").contains("application/pdf").endsWith("nothing was sent");
      h.send(h.message("{}").withAttachment("chart.png", "image/png", new byte[5 * 1024 * 1024 + 1]));
      assertThat(h.nextError().error().what()).contains("larger than the 5 MB Pushover takes").endsWith("nothing was sent");
      h.send(h.message("{}").withAttachment("other.png", "image/png", png));
      assertThat(h.nextError().error().what()).isEqualTo("The Modcron message has no attachment named 'chart.png' (it has other.png)");
      h.send("{}");
      assertThat(h.nextError().error().what()).isEqualTo("The Modcron message has no attachment named 'chart.png' (it has none)");
    }
    assertThat(p.pushoverSends()).hasSize(1);
  }

  static int indexOf(byte[] hay, byte[] needle) {
    outer:
    for (int i = 0; i + needle.length <= hay.length; i++) {
      for (int j = 0; j < needle.length; j++) {
        if (hay[i + j] != needle[j]) {
          continue outer;
        }
      }
      return i;
    }
    return -1;
  }

  @Test
  void ntfyTakesAnyFileUpToLargestAttachmentAndGotifyRefusesAnyInWords() {
    try (NodeHarness h = p.push("ntfy", Map.of("attachment", "r.bin", "largestAttachmentMib", 1)).start()) {
      h.send(h.message("{}").withAttachment("r.bin", "application/octet-stream", new byte[2 * 1024 * 1024]));
      assertThat(h.nextError().error().what()).contains("is 2 MB, larger than Largest attachment (1 MB)").endsWith("nothing was sent");
      h.send(h.message("{}").withAttachment("r.bin", "application/octet-stream", new byte[0]));
      assertThat(h.nextError().error().what()).contains("is empty");
    }
    // Gotify takes none: the draft check says so, and a run is refused in words too
    assertThat(new Push().validate(com.modcron.node.Configs.build(Push.Config.class, Map.of("service", "gotify", "gotify", "gf", "text", "t", "attachment", "r.bin")), null))
        .anyMatch(x -> x.field().equals("attachment") && x.message().equals("Gotify takes no attachment."));
    try (NodeHarness h = p.push("ntfy", Map.of("attachment", "r.bin", "text", "{{payload.t}}")).start()) {
      h.send(h.message("{\"t\":\"" + "ü".repeat(1100) + "\"}").withAttachment("r.bin", "text/plain", "x".getBytes()));
      assertThat(h.nextError().error().what()).contains("text is 2200 bytes").contains("at most 2048").endsWith("nothing was sent");
    }
    try (NodeHarness h = p.push("gotify", Map.of("attachment", "{{payload.name}}")).start()) {
      h.send(h.message("{\"name\":\"r.bin\"}").withAttachment("r.bin", "text/plain", "x".getBytes()));
      assertThat(h.nextError().error().what()).startsWith("Gotify takes no attachment").endsWith("nothing was sent");
    }
    assertThat(p.total()).isZero();
  }

  // ---------------------------------------------------------------- what cannot be sent

  @Test
  void whatCannotBeSentIsSaidInWordsAndNothingGoesOut() {
    record Case(String service, Map<String, Object> config, String payload, String words) {}
    List<Case> cases = List.of(
        new Case("pushover", Map.of("text", "{{payload.t}}"), "{}", "There is no text to push"),
        new Case("pushover", Map.of("text", "{{payload.t}}"), "{\"t\":\"" + "x".repeat(1025) + "\"}", "The text is 1025 characters; Pushover takes at most 1024"),
        new Case("pushover", Map.of("title", "{{payload.t}}"), "{\"t\":\"" + "x".repeat(251) + "\"}", "The title is 251 characters"),
        new Case("pushover", Map.of("linkTitle", "Open"), "{}", "There is a link title but no link"),
        new Case("ntfy", Map.of("linkTitle", "{{payload.t}}", "link", "https://e.com"), "{\"t\":\"Open\"}", "ntfy has no link title"),
        new Case("gotify", Map.of("linkTitle", "{{payload.t}}", "link", "https://e.com"), "{\"t\":\"Open\"}", "Gotify has no link title"),
        new Case("ntfy", Map.of("link", "{{payload.l}}"), "{\"l\":\"example.com/x\"}", "has no scheme"),
        new Case("ntfy", Map.of("link", "https://e.com/ü"), "{}", "characters a header field cannot carry"),
        new Case("pushover", Map.of("priority", "{{payload.p}}"), "{}", "Priority"),
        new Case("pushover", Map.of("priority", "urgent", "retry", 5), "{}", "An urgent Pushover push needs Retry every from 30 to 10800"),
        new Case("ntfy", Map.of("title", "{{nope"), "{}", "Bad path in a field"));
    int ran = 0;
    for (Case c : cases) {
      Map<String, Object> config = new java.util.HashMap<>(c.config());
      config.put("service", c.service());
      config.putIfAbsent("pushover", "po");
      config.putIfAbsent("ntfy", "nt");
      config.putIfAbsent("gotify", "gf");
      config.putIfAbsent("text", "t");
      if (!CatalogueTest.problems(config).isEmpty()) {
        continue; // the draft check says it first: the node does not even start
      }
      ran++;
      try (NodeHarness h = p.push(c.service(), c.config()).start()) {
        h.send(c.payload());
        assertThat(h.nextError().error().what()).as(c.words()).contains(c.words());
      }
    }
    assertThat(ran).isGreaterThanOrEqualTo(8);
    assertThat(p.total()).isZero();
  }

  @Test
  void aServiceThatIsNotThereOrHasTheWrongShapeOfTokenIsSaidWithoutQuotingIt() {
    try (NodeHarness h = NodeHarness.of(Push.class).config(Map.of("service", "pushover", "pushover", "po", "text", "t"))
        .service("po", new PushoverAccount("short SECRETSECRET", FakePush.PO_USER, null, p.pushover.base())).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).startsWith("The App token of the Pushover service 'po' is not one Pushover gives").doesNotContain("SECRETSECRET");
    }
    // a service that is not there, or none chosen, is the draft check's to say (the node does not start)
    assertThat(CatalogueTest.problems(Map.of("service", "ntfy", "text", "t"))).anyMatch(x -> x.field().equals("ntfy") && x.message().equals("Choose the ntfy service."));
    assertThat(CatalogueTest.problems(Map.of("service", "pager", "text", "t"))).anyMatch(x -> x.field().equals("service"));
    assertThat(p.total()).isZero();
  }

  @Test
  void aServiceWithNoAppTokenYetIsNotSetUpYetInTheStatusNotAnAlarm() throws Exception {
    try (NodeHarness h = NodeHarness.of(Push.class).config(Map.of("service", "pushover", "pushover", "po", "text", "t"))
        .service("po", new PushoverAccount("", FakePush.PO_USER, null, p.pushover.base())).start()) {
      for (int i = 0; i < 100 && h.report().statusText() == null; i++) {
        Thread.sleep(50); // the node starts on its own thread: wait for its status
      }
      assertThat(h.report().statusText()).isEqualTo("Pushover is not set up yet: the service 'po' needs its App token.");
      assertThat(h.alarm()).isNull();
      h.send("{}");
      assertThat(h.nextError().error().what()).isEqualTo("Pushover is not set up yet: the service 'po' needs its App token.");
    }
    assertThat(p.total()).isZero();
  }

  // ---------------------------------------------------------------- each service's own errors

  @Test
  void pushoverErrorsAreToldApartAndABadTokenOrUserRaisesTheAlarm() {
    p.pushover.override("POST", "/1/messages.json", x -> Answer.status(400, "{\"token\":\"invalid\",\"errors\":[\"application token is invalid\"],\"status\":0,\"request\":\"x\"}"));
    try (NodeHarness h = p.push("pushover", Map.of()).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).startsWith("Pushover refused the App token (400: application token is invalid)").endsWith("nothing was sent");
      assertThat(h.awaitAlarm().text()).contains("App token");
      p.pushover.clearOverrides();
      h.send("{}");
      h.next("out");
      assertThat(h.alarm()).isNull();
    }
    p.pushover.override("POST", "/1/messages.json", x -> Answer.status(400, "{\"user\":\"invalid\",\"errors\":[\"user identifier is invalid\"],\"status\":0}"));
    try (NodeHarness h = p.push("pushover", Map.of()).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).startsWith("Pushover refused the User key (400: user identifier is invalid)").contains("active device");
      assertThat(h.awaitAlarm().text()).contains("User key");
    }
    p.pushover.override("POST", "/1/messages.json", x -> Answer.status(400, "{\"errors\":[\"message cannot be blank\",\"title is too long\"],\"status\":0}"));
    try (NodeHarness h = p.push("pushover", Map.of()).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).isEqualTo("Pushover refused the push (400 Bad Request): message cannot be blank; title is too long; nothing was sent");
      assertThat(h.alarm()).isNull();
    }
  }

  @Test
  void ntfyErrorsAreToldApartInWords() {
    record Case(int status, String body, String words) {}
    List<Case> cases = List.of(
        new Case(401, "{\"code\":40101,\"http\":401,\"error\":\"unauthorized\"}", "ntfy refused the sign-in (401 Unauthorized: unauthorized)"),
        new Case(403, "{\"code\":40301,\"http\":403,\"error\":\"forbidden\"}", "ntfy denied access to the topic (403 Forbidden: forbidden)"),
        new Case(404, "{\"code\":40401,\"http\":404,\"error\":\"page not found\"}", "ntfy does not know this address (404 Not Found: page not found)"),
        new Case(413, "{\"code\":41301,\"http\":413,\"error\":\"attachment too large\"}", "ntfy refused the attachment as too large (413 Payload Too Large: attachment too large)"),
        new Case(400, "{\"code\":40001,\"http\":400,\"error\":\"invalid priority\"}", "ntfy refused the push (400 Bad Request: invalid priority)"));
    for (Case c : cases) {
      p.ntfy.override("POST", "/" + FakePush.TOPIC, x -> Answer.status(c.status(), c.body()));
      try (NodeHarness h = p.push("ntfy", Map.of()).start()) {
        h.send("{}");
        assertThat(h.nextError().error().what()).startsWith(c.words()).endsWith("nothing was sent");
        if (c.status() == 401 || c.status() == 403) {
          assertThat(h.awaitAlarm().text()).startsWith(c.words());
        } else {
          assertThat(h.alarm()).isNull();
        }
      }
    }
  }

  @Test
  void gotifyErrorsAreToldApartInWords() {
    p.gotify.override("POST", "/message", x -> Answer.status(401, "{\"error\":\"Unauthorized\",\"errorCode\":401,\"errorDescription\":\"you need to provide a valid access token or user credentials to access this api\"}"));
    try (NodeHarness h = p.push("gotify", Map.of()).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).startsWith("Gotify refused the App token (401 Unauthorized: you need to provide a valid access token").contains("not of a client").endsWith("nothing was sent");
      assertThat(h.awaitAlarm().text()).contains("App token");
    }
    p.gotify.override("POST", "/message", x -> Answer.status(400, "{\"error\":\"Bad Request\",\"errorCode\":400,\"errorDescription\":\"Field 'message' is required\"}"));
    try (NodeHarness h = p.push("gotify", Map.of()).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).isEqualTo("Gotify refused the push (400 Bad Request: Field 'message' is required); nothing was sent");
    }
  }

  // ---------------------------------------------------------------- never resent, never held

  @Test
  void aPushWhoseAnswerIsLostMayHaveBeenSentAndIsNeverSentAgain() {
    for (String service : SERVICES) {
      for (Answer lost : List.of(Answer.dropped(), Answer.status(502, "Bad Gateway"), Answer.status(500, "{}"))) {
        fakeOf(service).override("POST", pathOf(service), x -> lost);
        int before = sent(service);
        try (NodeHarness h = p.push(service, Map.of()).start()) {
          h.send("{}");
          String what = h.nextError().error().what();
          assertThat(what).as(service).contains("The push may have been sent").contains("before sending it again").contains("not sent again");
          assertThat(what).doesNotContain("nothing was sent");
          assertThat(sent(service) - before).as(service + " " + what).isEqualTo(1);
        }
      }
    }
  }

  @Test
  void anAnswerThatCannotBeReadAfterThePushWasSentSaysItMayHaveBeenSent() throws Exception {
    // an answer cut off after its first bytes: the push was sent, its answer could not be read
    for (String service : SERVICES) {
      try (CutOff cut = CutOff.start();
          NodeHarness h = FakePush.pushAt(cut.base(), service, Map.of()).start()) {
        h.send("{}");
        String what = h.nextError().error().what();
        assertThat(what).as(service).contains("The push may have been sent").contains("not sent again");
        assertThat(what.split("before sending it again", -1)).hasSize(2);
        assertThat(cut.requests()).as(service).isEqualTo(1);
      }
    }
  }

  @Test
  void aServiceThatNeverAnswersIsAGiveUpInWordsNotAHungWorker() {
    Push.answerWithin = Duration.ofMillis(700);
    for (String service : SERVICES) {
      fakeOf(service).override("POST", pathOf(service), x -> Answer.silent());
      try (NodeHarness h = p.push(service, Map.of()).start()) {
        h.send("{}");
        assertThat(h.nextError().error().what()).as(service).contains("did not answer within").contains("The push may have been sent");
        assertThat(sent(service)).isEqualTo(1);
      }
    }
  }

  @Test
  void aTwoXxWithAnOddBodyStillCountsAsTaken() {
    p.ntfy.override("POST", "/" + FakePush.TOPIC, x -> Answer.status(200, "not json"));
    try (NodeHarness h = p.push("ntfy", Map.of()).start()) {
      h.send("{}");
      assertThat(h.next("out").payload().path("push").path("id").asString()).isEmpty();
    }
  }

  @Test
  void a429IsWaitedOutAsTheServiceAsksAndThePushIsSentOnce() {
    AtomicInteger calls = new AtomicInteger();
    p.gotify.override("POST", "/message", x -> calls.getAndIncrement() == 0
        ? Answer.status(429, "{}").header("Retry-After", "1") : Answer.json("{\"id\":9}"));
    try (NodeHarness h = p.push("gotify", Map.of()).start()) {
      h.send("{}");
      assertThat(h.next("out").payload().path("push").path("id").asString()).isEqualTo("9");
      assertThat(calls.get()).isEqualTo(2);
    }
  }

  @Test
  void aServerThatCannotBeReachedMeansNothingWasSent() {
    String base = p.gotify.base();
    p.gotify.close();
    try (NodeHarness h = NodeHarness.of(Push.class).config(Map.of("service", "gotify", "gotify", "gf", "text", "t"))
        .service("gf", new GotifyServer(base, FakePush.GOTIFY_TOKEN)).start()) {
      h.send("{}");
      assertThat(h.next("error", Duration.ofSeconds(60)).error().what()).contains("Could not reach Gotify").contains("nothing was sent");
    }
  }

  // ---------------------------------------------------------------- simulate and secrets

  @Test
  void simulatedItBuildsAndChecksTheRequestAndSendsNothingWithEveryTokenHidden() {
    for (String service : SERVICES) {
      try (NodeHarness h = p.push(service, Map.of("title", "T", "link", "https://e.com/x")).simulating(true).start()) {
        h.send("{}");
        JsonNode r = h.next("out").payload().path("push");
        assertThat(r.path("simulated").asBoolean()).isTrue();
        assertThat(r.path("service").asString()).isEqualTo(service);
        assertThat(r.path("method").asString()).isEqualTo("POST");
        assertThat(r.path("address").asString()).isEqualTo(fakeOf(service).base() + pathOf(service));
        String shown = r.toString();
        for (String secret : List.of(FakePush.PO_TOKEN, FakePush.PO_USER, FakePush.NTFY_TOKEN, FakePush.GOTIFY_TOKEN)) {
          assertThat(shown).doesNotContain(secret);
        }
        assertThat(h.log()).anyMatch(l -> l.startsWith("Simulated: would push 'Backup finished'"));
      }
    }
    assertThat(p.total()).isZero();
  }

  @Test
  void simulatedItRefusesWhatARealRunWouldRefuse() {
    try (NodeHarness h = p.push("gotify", Map.of("attachment", "{{payload.n}}")).simulating(true).start()) {
      h.send(h.message("{\"n\":\"a\"}").withAttachment("a", "text/plain", "x".getBytes()));
      assertThat(h.nextError().error().what()).startsWith("Gotify takes no attachment");
    }
    assertThat(p.total()).isZero();
  }

  @Test
  void noTokenIsEverInWords() {
    List<String> words = new ArrayList<>();
    p.pushover.override("POST", "/1/messages.json", x -> Answer.status(500, "oops " + FakePush.PO_TOKEN + " " + FakePush.PO_USER));
    p.gotify.override("POST", "/message", x -> Answer.status(400, "{\"errorDescription\":\"oops " + FakePush.GOTIFY_TOKEN + "\"}"));
    NtfyServer withToken = new NtfyServer(p.ntfy.base(), FakePush.TOPIC, FakePush.NTFY_TOKEN, null, null);
    p.ntfy.override("POST", "/" + FakePush.TOPIC, x -> Answer.status(403, "{\"error\":\"oops " + FakePush.NTFY_TOKEN + "\"}"));
    List<NodeHarness.Builder> builders = List.of(p.push("pushover", Map.of()), p.push("gotify", Map.of()),
        NodeHarness.of(Push.class).config(Map.of("service", "ntfy", "ntfy", "nt", "text", "t")).service("nt", withToken));
    for (NodeHarness.Builder b : builders) {
      try (NodeHarness h = b.start()) {
        h.send("{}");
        Message err = h.nextError();
        words.add(err.error().what());
        words.add(err.payload().toString());
        words.addAll(h.log());
        var alarm = h.alarm();
        if (alarm != null) {
          words.add(alarm.text());
        }
      }
    }
    assertThat(words).isNotEmpty();
    for (String w : words) {
      for (String secret : List.of(FakePush.PO_TOKEN, FakePush.PO_USER, FakePush.NTFY_TOKEN, FakePush.GOTIFY_TOKEN)) {
        assertThat(w).doesNotContain(secret);
      }
    }
  }

  @Test
  void theResultGoesWhereTheResultPathSaysAndTheRestOfTheMessageIsKept() {
    try (NodeHarness h = p.push("gotify", Map.of("resultPath", "payload.sent.gotify")).start()) {
      h.send("{\"keep\":1}");
      Message out = h.next("out");
      assertThat(out.payload().path("keep").asInt()).isEqualTo(1);
      assertThat(out.payload().path("sent").path("gotify").path("service").asString()).isEqualTo("gotify");
    }
  }
}
