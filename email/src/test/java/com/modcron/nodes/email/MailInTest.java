// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import jakarta.activation.DataHandler;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class MailInTest {
  TestMail t;

  @BeforeEach
  void server() {
    t = TestMail.start();
    MailIn.secondMillis = 1000;
    Mailbox.idleWindow = Mailbox.IDLE_WINDOW;
    Mailbox.firstIdleWindow = Mailbox.FIRST_IDLE_WINDOW;
    Mailbox.idleEndGrace = Duration.ofSeconds(30);
  }

  @AfterEach
  void close() {
    t.close();
    MailIn.secondMillis = 1000;
    Mailbox.idleWindow = Mailbox.IDLE_WINDOW;
    Mailbox.firstIdleWindow = Mailbox.FIRST_IDLE_WINDOW;
    Mailbox.idleEndGrace = Duration.ofSeconds(30);
    Sessions.readMillis = 60_000;
  }

  NodeHarness.Builder in(Map<String, Object> config) {
    return NodeHarness.of(MailIn.class).config(config).service("mail", t.account(TestMail.ADA));
  }

  static List<String> subjects(NodeHarness h) {
    return h.received("out").stream().map(m -> m.payload().path("subject").asString()).toList();
  }

  static boolean check(Callable<Boolean> c) {
    try {
      return c.call();
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  /** Moves the harness clock a tick on, until done: the retries after trouble follow its ticks. */
  static void tickUntil(NodeHarness h, java.util.function.BooleanSupplier done) {
    long end = System.nanoTime() + Duration.ofSeconds(60).toNanos();
    while (!done.getAsBoolean()) {
      if (System.nanoTime() > end) {
        throw new AssertionError("Not done within 60 s; log: " + h.log());
      }
      h.advance(MailIn.RETRY_STEP);
      Rounds.pause(150);
    }
  }

  static String threads() {
    StringBuilder b = new StringBuilder();
    Thread.getAllStackTraces().forEach((th, st) -> {
      b.append(th).append('\n');
      for (StackTraceElement e : st) b.append("    ").append(e).append('\n');
    });
    return b.toString();
  }

  @Test
  void aFirstStartReadsTheMailThatArrivesFromThenOnAndMarksItReadOnceEmitted() throws Exception {
    t.deliver(TestMail.ADA, 2, "before");
    try (NodeHarness h = Rounds.started(in(TestMail.in()))) {
      t.deliver(TestMail.ADA, 3, "after");
      Rounds.out(h, 3);
      assertThat(subjects(h)).containsExactly("after 0", "after 1", "after 2");
      Rounds.until(() -> check(() -> t.seen(TestMail.ADA, "INBOX").get("after 2")));
      assertThat(t.seen(TestMail.ADA, "INBOX"))
          .containsExactly(
              Map.entry("before 0", false),
              Map.entry("before 1", false),
              Map.entry("after 0", true),
              Map.entry("after 1", true),
              Map.entry("after 2", true));
      Message m = h.received("out").getFirst();
      assertThat(m.payload().path("from").path("address").asString()).isEqualTo("someone@example.org");
      assertThat(m.payload().path("text").asString()).isEqualTo("text 0");
      assertThat(m.payload().path("flags").toString()).doesNotContain("seen");
      assertThat(h.log()).anyMatch(l -> l.contains("waiting for mail with IDLE"));
      assertThat(h.log()).anyMatch(l -> l.contains("First start: reading folder INBOX from UID 3 on"));
    }
  }

  @Test
  void aMailBecomesOnePayloadWithItsTextHtmlAndAttachments() throws Exception {
    try (NodeHarness h = Rounds.started(in(TestMail.in()))) {
      MimeMessage m = new MimeMessage(Session.getInstance(new Properties()));
      m.setFrom(new InternetAddress("Grace Hopper <grace@example.org>"));
      m.setRecipients(jakarta.mail.Message.RecipientType.TO, "Ada <ada@example.com>, bob@example.com");
      m.setRecipients(jakarta.mail.Message.RecipientType.CC, "carol@example.net");
      m.setReplyTo(InternetAddress.parse("replies@example.org"));
      m.setSubject("Rechnung März ✓", "UTF-8");
      m.setHeader("In-Reply-To", "<earlier@example.org>");
      m.setHeader("X-Order", "4711");
      MimeMultipart alt = new MimeMultipart("alternative");
      MimeBodyPart text = new MimeBodyPart();
      text.setText("Grüße\nzweite Zeile", "UTF-8");
      MimeBodyPart html = new MimeBodyPart();
      html.setContent("<p>Grüße</p>", "text/html; charset=UTF-8");
      alt.addBodyPart(text);
      alt.addBodyPart(html);
      MimeBodyPart body = new MimeBodyPart();
      body.setContent(alt);
      MimeMultipart mixed = new MimeMultipart("mixed");
      mixed.addBodyPart(body);
      MimeBodyPart pdf = new MimeBodyPart();
      pdf.setDataHandler(new DataHandler(new ByteArrayDataSource("%PDF-1.4 fake".getBytes(StandardCharsets.US_ASCII), "application/pdf")));
      pdf.setFileName("Rechnung März.pdf");
      mixed.addBodyPart(pdf);
      MimeBodyPart pdf2 = new MimeBodyPart();
      pdf2.setDataHandler(new DataHandler(new ByteArrayDataSource("second".getBytes(StandardCharsets.US_ASCII), "application/pdf")));
      pdf2.setFileName("../../etc/Rechnung März.pdf");
      mixed.addBodyPart(pdf2);
      m.setContent(mixed);
      m.saveChanges();
      t.deliver(TestMail.ADA, m);
      Rounds.out(h, 1);
      Message got = h.received("out").getFirst();
      JsonNode p = got.payload();
      assertThat(p.path("subject").asString()).isEqualTo("Rechnung März ✓");
      assertThat(p.path("from").path("address").asString()).isEqualTo("grace@example.org");
      assertThat(p.path("from").path("name").asString()).isEqualTo("Grace Hopper");
      assertThat(p.path("to").size()).isEqualTo(2);
      assertThat(p.path("to").get(0).path("name").asString()).isEqualTo("Ada");
      assertThat(p.path("cc").get(0).path("address").asString()).isEqualTo("carol@example.net");
      assertThat(p.path("replyTo").get(0).path("address").asString()).isEqualTo("replies@example.org");
      assertThat(p.path("text").asString()).isEqualTo("Grüße\nzweite Zeile");
      assertThat(p.path("html").asString()).isEqualTo("<p>Grüße</p>");
      assertThat(p.path("inReplyTo").asString()).isEqualTo("<earlier@example.org>");
      assertThat(p.path("headers").path("x-order").get(0).asString()).isEqualTo("4711");
      assertThat(p.path("messageId").asString()).isEqualTo(m.getMessageID());
      assertThat(p.path("uid").asLong()).isEqualTo(1);
      assertThat(p.path("uidValidity").asLong()).isPositive();
      assertThat(p.path("folder").asString()).isEqualTo("INBOX");
      assertThat(p.path("receivedAt").asString()).isNotEmpty();
      assertThat(p.path("date").asString()).isNotEmpty();
      JsonNode atts = p.path("attachments");
      assertThat(atts.size()).isEqualTo(2);
      assertThat(atts.get(0).path("name").asString()).isEqualTo("Rechnung März.pdf");
      assertThat(atts.get(0).path("contentType").asString()).isEqualTo("application/pdf");
      assertThat(atts.get(0).path("size").asLong()).isEqualTo(13);
      assertThat(atts.get(1).path("name").asString()).isEqualTo("2-Rechnung März.pdf");
      assertThat(got.attachments().get("Rechnung März.pdf").copyBytes())
          .isEqualTo("%PDF-1.4 fake".getBytes(StandardCharsets.US_ASCII));
      assertThat(got.attachments().get("2-Rechnung März.pdf").contentType()).isEqualTo("application/pdf");
    }
  }

  @Test
  void aSameNamedAttachmentKeepsItsOriginalNameBesideTheNewOne() throws Exception {
    try (NodeHarness h = Rounds.started(in(TestMail.in()))) {
      t.deliver(TestMail.ADA, mailWithFiles("image.png", "image.png", "other.png", "image.png"));
      Rounds.out(h, 1);
      JsonNode atts = h.received("out").getFirst().payload().path("attachments");
      assertThat(atts.valueStream().map(a -> a.path("name").asString()))
          .containsExactly("image.png", "2-image.png", "other.png", "3-image.png");
      assertThat(atts.valueStream().map(a -> a.path("originalName").asString("-")))
          .containsExactly("-", "image.png", "-", "image.png");
    }
  }

  @Test
  void renamedSameNamedAttachmentsAreSaidInOneLogLinePerMail() throws Exception {
    try (NodeHarness h = Rounds.started(in(TestMail.in("attachments", false)))) {
      t.deliver(TestMail.ADA, mailWithFiles("a.png", "b.png"));
      t.deliver(TestMail.ADA, mailWithFiles("image.png", "image.png", "image.png"));
      Rounds.out(h, 2);
      assertThat(h.log()).filteredOn(l -> l.contains("with the same name")).singleElement().asString()
          .contains("Email UID 2 has", "'image.png' is named '2-image.png', 'image.png' is named '3-image.png'");
    }
  }

  private static MimeMessage mailWithFiles(String... names) throws Exception {
    MimeMessage m = TestMail.mail("grace@example.org", TestMail.ADA, "files", "x");
    MimeMultipart mixed = new MimeMultipart();
    for (String name : names) {
      MimeBodyPart p = new MimeBodyPart();
      p.setDataHandler(new DataHandler(new ByteArrayDataSource(name.getBytes(StandardCharsets.UTF_8), "image/png")));
      p.setFileName(name);
      mixed.addBodyPart(p);
    }
    m.setContent(mixed);
    m.saveChanges();
    return m;
  }

  @Test
  void attachmentsOffListsThemOnly() throws Exception {
    try (NodeHarness h = Rounds.started(in(TestMail.in("attachments", false)))) {
      t.deliver(TestMail.ADA, TestMail.big(TestMail.ADA, "with a file", 50_000));
      Rounds.out(h, 1);
      Message got = h.received("out").getFirst();
      assertThat(got.attachments()).isEmpty();
      assertThat(got.payload().path("attachments").get(0).path("size").asLong()).isEqualTo(50_000);
      assertThat(got.payload().path("attachments").get(0).has("attachment")).isFalse();
    }
  }

  @Test
  void unreadMailTooReadsTheUnreadMailAlreadyThereFirst() throws Exception {
    t.deliver(TestMail.ADA, 3, "old");
    try (jakarta.mail.Store s = t.client(TestMail.ADA)) {
      jakarta.mail.Folder f = s.getFolder("INBOX");
      f.open(jakarta.mail.Folder.READ_WRITE);
      f.getMessage(2).setFlag(jakarta.mail.Flags.Flag.SEEN, true); // "old 1" was read
      f.close(false);
    }
    try (NodeHarness h = Rounds.started(in(TestMail.in("firstStart", MailIn.UNREAD_TOO)))) {
      Rounds.out(h, 2);
      t.deliver(TestMail.ADA, 1, "new");
      Rounds.out(h, 3);
      assertThat(subjects(h)).containsExactly("old 0", "old 2", "new 0");
      assertThat(h.log()).anyMatch(l -> l.contains("after the 2 unread emails already there"));
    }
  }

  @Test
  void moveTakesEmittedMailToTheOtherFolder() throws Exception {
    t.createFolder(TestMail.ADA, "Processed");
    try (NodeHarness h =
        Rounds.started(in(TestMail.in("afterEmitting", MailIn.MOVE, "moveTo", "Processed")))) {
      t.deliver(TestMail.ADA, 2, "move me");
      Rounds.out(h, 2);
      Rounds.until(() -> check(() -> t.subjects(TestMail.ADA, "Processed").size() == 2));
      assertThat(t.subjects(TestMail.ADA, "INBOX")).isEmpty();
      assertThat(t.seen(TestMail.ADA, "Processed")).containsExactly(Map.entry("move me 0", false), Map.entry("move me 1", false));
    }
  }

  @Test
  void aMissingFolderToMoveToIsSaidInWords() throws Exception {
    try (NodeHarness h = in(TestMail.in("afterEmitting", MailIn.MOVE, "moveTo", "Nowhere")).start()) {
      Rounds.firstLook(h);
      Rounds.until(() -> h.log().stream().anyMatch(l -> l.contains("There is no folder 'Nowhere' to move mail to")));
    }
  }

  @Test
  void leaveChangesNothingInTheFolder() throws Exception {
    try (NodeHarness h = Rounds.started(in(TestMail.in("afterEmitting", MailIn.LEAVE)))) {
      t.deliver(TestMail.ADA, 2, "keep");
      Rounds.out(h, 2);
      Rounds.pause(500);
      assertThat(t.seen(TestMail.ADA, "INBOX")).containsExactly(Map.entry("keep 0", false), Map.entry("keep 1", false));
      assertThat(Rounds.place(h).toAct()).isEmpty();
    }
  }

  @Test
  void aMailLargerThanLargestEmailIsEmittedWithItsHeaderOnlyAndLeftUnread() throws Exception {
    try (NodeHarness h = Rounds.started(in(TestMail.in("largestEmailMib", 1)))) {
      t.deliver(TestMail.ADA, TestMail.mail("a@example.org", TestMail.ADA, "small 1", "hi"));
      t.deliver(TestMail.ADA, TestMail.big(TestMail.ADA, "too big", 2_000_000));
      t.deliver(TestMail.ADA, TestMail.mail("a@example.org", TestMail.ADA, "small 2", "hi"));
      Rounds.out(h, 3);
      assertThat(subjects(h)).containsExactly("small 1", "too big", "small 2");
      JsonNode big = h.received("out").get(1).payload();
      assertThat(big.path("notFetched").asString())
          .startsWith("The email is 2.6 MB, larger than Largest email (1 MB): its header fields only")
          .endsWith("it is left as it is (not marked read or moved)");
      assertThat(big.path("text").isNull()).isTrue();
      assertThat(big.path("from").path("address").asString()).isEqualTo("sender@example.org");
      Rounds.until(() -> check(() -> t.seen(TestMail.ADA, "INBOX").get("small 2")));
      assertThat(t.seen(TestMail.ADA, "INBOX"))
          .containsExactly(Map.entry("small 1", true), Map.entry("too big", false), Map.entry("small 2", true));
    }
  }

  @Test
  void aMailLargerThanTheServerCanHoldIsSaidInWordsAtTheSmallestServer() throws Exception {
    try (NodeHarness h = Rounds.started(in(TestMail.in()).smallestServer())) {
      t.deliver(TestMail.ADA, TestMail.big(TestMail.ADA, "huge", 9_000_000));
      Rounds.out(h, 1);
      assertThat(h.received("out").getFirst().payload().path("notFetched").asString())
          .contains("larger than this server can hold to read one email (reading it needs about")
          .contains("the server's working memory is 16 MB)");
    }
  }

  @Test
  void anAccountWithoutAnImapServerIsNamedInTheWords() throws Exception {
    EmailAccount noImap =
        new EmailAccount("", null, null, "smtp.example.com", null, null, TestMail.ADA, TestMail.PASSWORD, null, null, false);
    try (NodeHarness h =
        NodeHarness.of(MailIn.class).config(TestMail.in("account", "mail-in")).service("mail-in", noImap).start()) {
      Rounds.firstLook(h);
      tickUntil(h, () -> h.report().statusText() != null);
      assertThat(h.report().statusText())
          .isEqualTo("Email is not set up yet: the account 'mail-in' needs an IMAP server (for Mail In).");
    }
  }

  @Test
  void aStopAndAStartLoseAndRepeatNothing() throws Exception {
    try (NodeHarness h = Rounds.started(in(TestMail.in()))) {
      t.deliver(TestMail.ADA, 2, "first");
      Rounds.out(h, 2);
      h.disable();
      t.deliver(TestMail.ADA, 2, "while stopped");
      h.enable();
      Rounds.nextLook(h); // enabled, its first look is one interval on
      t.deliver(TestMail.ADA, 1, "after");
      Rounds.out(h, 5);
      Rounds.pause(500);
      assertThat(subjects(h))
          .containsExactly("first 0", "first 1", "while stopped 0", "while stopped 1", "after 0");
      Rounds.until(() -> check(() -> !t.seen(TestMail.ADA, "INBOX").containsValue(false)));
    }
  }

  /**
   * The saved place in the form this plugin writes it (form 1), written by hand as an earlier run
   * left it: a later version goes on from it, and does what it says (here: mark UID 2 read).
   */
  @Test
  void theSavedPlaceOfAnEarlierRunIsTakenAsItIsWritten() throws Exception {
    t.deliver(TestMail.ADA, 3, "old");
    long validity = t.uidValidity(TestMail.ADA, "INBOX");
    try (NodeHarness h = Rounds.started(in(TestMail.in()))) {
      h.disable();
      String place =
          "{\"form\":1,\"mailbox\":\"ada@example.com@127.0.0.1:" + t.imapPort + "/INBOX\","
              + "\"uidValidity\":" + validity + ",\"last\":2,\"toAct\":[2],\"queue\":[],"
              + "\"lastReceived\":\"2026-12-01T10:00:00Z\",\"lastIds\":[]}";
      h.engine().operate().setContext("test", com.modcron.node.Context.Level.NODE, NodeHarness.NODE_ID,
          com.modcron.kit.PollingTrigger.PLACE_KEY, tools.jackson.databind.json.JsonMapper.builder().build().readTree(place));
      h.enable();
      Rounds.nextLook(h); // enabled, its first look is one interval on
      Rounds.out(h, 1);
      Rounds.until(() -> check(() -> t.seen(TestMail.ADA, "INBOX").get("old 2")));
      assertThat(subjects(h)).containsExactly("old 2");
      assertThat(t.seen(TestMail.ADA, "INBOX"))
          .containsExactly(Map.entry("old 0", false), Map.entry("old 1", true), Map.entry("old 2", true));
    }
  }

  @Test
  void aDropMidFetchReconnectsWithAnAlarmAndEmitsTheMailOnceMarkingNothingBefore() throws Exception {
    try (Cutter cut = new Cutter(t.imapPort);
        NodeHarness h =
            Rounds.started(NodeHarness.of(MailIn.class).config(TestMail.in()).service("mail", t.account(TestMail.ADA, cut.port())))) {
      cut.drop(); // the connection after this one is cut while the mail comes
      cut.cutAfter(300_000);
      t.deliver(TestMail.ADA, TestMail.big(TestMail.ADA, "large", 1_000_000));
      Rounds.until(() -> !h.alarmHistory().isEmpty());
      assertThat(h.received("out")).isEmpty();
      assertThat(t.seen(TestMail.ADA, "INBOX")).containsExactly(Map.entry("large", false));
      tickUntil(h, () -> h.received("out").size() == 1);
      assertThat(cut.cuts.get()).isEqualTo(1);
      assertThat(h.received("out").getFirst().attachments().get("data.bin").size()).isEqualTo(1_000_000);
      Rounds.until(() -> check(() -> t.seen(TestMail.ADA, "INBOX").get("large")));
      t.deliver(TestMail.ADA, 1, "next");
      Rounds.out(h, 2);
      assertThat(subjects(h)).containsExactly("large", "next 0");
      assertThat(h.log()).anyMatch(l -> l.contains("Has not reached the IMAP server of the account 'mail'"));
      assertThat(h.log()).anyMatch(l -> l.contains("Connected again to"));
      assertThat(h.report().toString()).doesNotContain(TestMail.PASSWORD);
    }
  }

  @Test
  void theServerRestartingRaisesTheAlarmUntilItIsBack() throws Exception {
    try (NodeHarness h = Rounds.started(in(TestMail.in()))) {
      t.deliver(TestMail.ADA, 1, "before");
      Rounds.out(h, 1);
      t.stop();
      Rounds.until(() -> !h.alarmHistory().isEmpty());
      // a try while it is down: refused (a tick can fall before the loop has ended: tick on)
      tickUntil(h, () -> h.log().stream().anyMatch(l -> l.contains("cannot be reached: the connection was refused")));
      t.startAgain(); // a new store: its UIDs start again under another UIDVALIDITY
      t.deliver(TestMail.ADA, 1, "after");
      tickUntil(h, () -> h.received("out").size() == 2);
      assertThat(subjects(h)).containsExactly("before 0", "after 0");
      assertThat(h.log()).anyMatch(l -> l.contains("Reached the IMAP server of the account 'mail' again"));
    }
  }

  @Test
  void aChangedUidValidityFindsTheMailAgainByItsDateWithoutRepeating() throws Exception {
    t.createFolder(TestMail.ADA, "Orders");
    Instant t0 = Instant.parse("2026-12-01T10:00:00Z");
    MimeMessage a = TestMail.mail("x@example.org", TestMail.ADA, "order a", "a");
    MimeMessage b = TestMail.mail("x@example.org", TestMail.ADA, "order b", "b");
    try (NodeHarness h = Rounds.started(in(TestMail.in("folder", "Orders")))) {
      Map<MimeMessage, Instant> first = new LinkedHashMap<>();
      first.put(a, t0);
      first.put(b, t0.plusSeconds(60));
      t.append(TestMail.ADA, "Orders", first);
      Rounds.out(h, 2);
      Rounds.until(() -> Rounds.place(h).toAct().isEmpty() && Rounds.place(h).last() == 2);
      long before = t.uidValidity(TestMail.ADA, "Orders");
      h.disable();
      // the folder is made again: the same two mails, and one received later
      t.deleteFolder(TestMail.ADA, "Orders");
      Rounds.pause(1100); // GreenMail's UIDVALIDITY is a clock in seconds
      t.createFolder(TestMail.ADA, "Orders");
      Map<MimeMessage, Instant> again = new LinkedHashMap<>();
      again.put(TestMail.mail("x@example.org", TestMail.ADA, "order c", "c"), t0.plusSeconds(120));
      again.put(a, t0);
      again.put(b, t0.plusSeconds(60));
      t.append(TestMail.ADA, "Orders", again);
      assertThat(t.uidValidity(TestMail.ADA, "Orders")).isNotEqualTo(before);
      h.enable();
      Rounds.nextLook(h); // enabled, its first look is one interval on
      Rounds.out(h, 3);
      Rounds.pause(500);
      assertThat(subjects(h)).containsExactly("order a", "order b", "order c");
      assertThat(h.log()).anyMatch(l -> l.contains("The UIDVALIDITY of folder Orders changed from " + before));
    }
  }

  @Test
  void aConnectionThatGoesSilentIsTakenForDeadAndMadeAgain() throws Exception {
    Mailbox.idleWindow = Duration.ofSeconds(1);
    Mailbox.idleEndGrace = Duration.ofSeconds(1);
    Sessions.readMillis = 2_000;
    try (Cutter cut = new Cutter(t.imapPort);
        NodeHarness h =
            Rounds.started(NodeHarness.of(MailIn.class).config(TestMail.in()).service("mail", t.account(TestMail.ADA, cut.port())))) {
      cut.silent(true);
      try {
        // the alarm and the log line are written one after the other: both are waited for
        Rounds.until(
            () -> !h.alarmHistory().isEmpty()
                && h.log().stream().anyMatch(l -> l.contains("did not answer within 1 s when asked to end its IDLE: the connection was lost")));
      } catch (AssertionError e) {
        throw new AssertionError(h.log() + "\n" + threads(), e);
      }
      cut.silent(false);
      cut.drop();
      t.deliver(TestMail.ADA, 1, "after the silence");
      tickUntil(h, () -> h.received("out").size() == 1);
    }
  }

  @Test
  void aRefusedSignInRaisesTheAlarmInWordsWithoutThePassword() throws Exception {
    EmailAccount wrong =
        new EmailAccount("127.0.0.1", "none", t.imapPort, null, null, null, TestMail.ADA, "Wrong-Pw-0815", null, null, false);
    try (NodeHarness h = NodeHarness.of(MailIn.class).config(TestMail.in()).service("mail", wrong).start()) {
      Rounds.firstLook(h);
      // the alarm and the log line are written one after the other: both are waited for
      Rounds.until(() -> !h.alarmHistory().isEmpty() && h.log().stream().anyMatch(l -> l.contains("refused the sign-in")));
      assertThat(String.join("\n", h.log())).doesNotContain("Wrong-Pw-0815");
      assertThat(h.alarmHistory().toString()).doesNotContain("Wrong-Pw-0815");
    }
  }

  /** What the node said of its service, as (health, words), oldest first. */
  static List<NodeHarness.ServiceReport> saidByNode(NodeHarness h) {
    return h.serviceReports().stream().filter(r -> r.from().equals("node")).toList();
  }

  @Test
  void theServiceIsSaidToFailWhenSignInIsRefusedAndToWorkOnceItIsTaken() throws Exception {
    Mailbox.idleWindow = Duration.ofSeconds(2);
    EmailAccount wrong =
        new EmailAccount("127.0.0.1", "none", t.imapPort, null, null, null, TestMail.ADA, "Wrong-Pw-0815", null, null, false);
    try (NodeHarness h = NodeHarness.of(MailIn.class).config(TestMail.in()).service("mail", wrong).start()) {
      Rounds.firstLook(h);
      Rounds.until(() -> !saidByNode(h).isEmpty());
      var first = saidByNode(h).getFirst();
      assertThat(first.service()).isEqualTo("mail");
      assertThat(first.health()).isEqualTo(com.modcron.node.ServiceHealth.ERROR);
      assertThat(first.words()).contains("refused the sign-in").hasSizeLessThanOrEqualTo(300);
      assertThat(h.serviceStatus("mail")).isPresent();
      t.gm.setUser(TestMail.ADA, TestMail.ADA, "Wrong-Pw-0815"); // now the server takes it
      tickUntil(h, () -> h.serviceStatus("mail").isEmpty());
      assertThat(saidByNode(h).getLast().health()).isEqualTo(com.modcron.node.ServiceHealth.OK);
      assertThat(h.serviceReports().toString()).doesNotContain("Wrong-Pw-0815");
    }
  }

  @Test
  void aStoppedServerIsSaidToFailAndAGoodConnectClearsIt() throws Exception {
    Mailbox.idleWindow = Duration.ofSeconds(2);
    try (NodeHarness h = Rounds.started(in(TestMail.in()))) {
      assertThat(h.serviceStatus("mail")).isEmpty();
      t.stop();
      Rounds.until(() -> !h.alarmHistory().isEmpty());
      // a try while it is down: refused (a tick can fall before the loop has ended: tick on)
      tickUntil(h, () -> h.serviceStatus("mail").isPresent());
      assertThat(h.serviceStatus("mail").get().text()).contains("cannot be reached");
      t.startAgain();
      tickUntil(h, () -> h.serviceStatus("mail").isEmpty());
      assertThat(saidByNode(h).getLast().health()).isEqualTo(com.modcron.node.ServiceHealth.OK);
    }
  }

  @Test
  void aFolderThatIsNotThereSaysNothingAgainstTheService() throws Exception {
    Map<String, Object> c = new LinkedHashMap<>(TestMail.in());
    c.put("folder", "No/Such/Folder");
    try (NodeHarness h = in(c).start()) {
      Rounds.firstLook(h);
      Rounds.until(() -> !h.alarmHistory().isEmpty() || h.log().stream().anyMatch(l -> l.contains("no folder")));
      Rounds.pause(300);
      assertThat(h.serviceStatus("mail")).isEmpty();
      assertThat(saidByNode(h)).noneMatch(r -> r.health() != com.modcron.node.ServiceHealth.OK);
    }
  }

  @Test
  void triggeredByHandItLooksAtOnceAndKeepsItsConnection() throws Exception {
    // A short window: the test mail server does not announce a mail that arrives just as an IDLE
    // begins, and the next look finds it.
    Mailbox.idleWindow = Duration.ofSeconds(1);
    try (NodeHarness h = Rounds.started(in(TestMail.in()))) {
      long start = System.nanoTime();
      h.trigger();
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
      t.deliver(TestMail.ADA, 1, "after the trigger");
      Rounds.out(h, 1);
      assertThat(h.log().stream().filter(l -> l.contains("Connected")).count()).isEqualTo(1);
    }
  }

  private NodeHarness.Builder behind(Cutter cut) {
    return NodeHarness.of(MailIn.class).config(TestMail.in()).service("mail", t.account(TestMail.ADA, cut.port()));
  }

  /** The read me promises these two times. */
  @Test
  void theIdleIsRenewedEveryMinuteAndFirstAfterFiveSeconds() {
    assertThat(Mailbox.IDLE_WINDOW).isEqualTo(Duration.ofMinutes(1));
    assertThat(Mailbox.FIRST_IDLE_WINDOW).isEqualTo(Duration.ofSeconds(5));
  }

  /** A mail the server leaves unsaid as an IDLE begins must not wait for the whole window. */
  @Test
  void aMailTheServerDoesNotAnnounceIsFoundSoonAfterConnectingAndAfterAMail() throws Exception {
    Mailbox.idleWindow = Duration.ofMinutes(30);
    Mailbox.firstIdleWindow = Duration.ofSeconds(3);
    try (Cutter cut = new Cutter(t.imapPort);
        NodeHarness h = Rounds.started(behind(cut))) {
      cut.unannounced(true);
      t.deliver(TestMail.ADA, 1, "after connecting");
      Rounds.out(h, 1);
      t.deliver(TestMail.ADA, 1, "after a mail");
      Rounds.out(h, 2);
      assertThat(subjects(h)).containsExactly("after connecting 0", "after a mail 0");
    }
  }

  @Test
  void aMailReadByItsHeaderOnlyIsFollowedByAShortIdleToo() throws Exception {
    Mailbox.idleWindow = Duration.ofMinutes(30);
    try (Cutter cut = new Cutter(t.imapPort);
        NodeHarness h = Rounds.started(behind(cut).config(TestMail.in("largestEmailMib", 1)))) {
      cut.unannounced(true);
      t.deliver(TestMail.ADA, TestMail.big(TestMail.ADA, "too big", 3 * 512 * 1024));
      Rounds.out(h, 1);
      t.deliver(TestMail.ADA, 1, "after it");
      Rounds.out(h, 2);
      assertThat(subjects(h)).containsExactly("too big", "after it 0");
    }
  }

  /** A short IDLE every time would renew many times as often as the read me says. */
  @Test
  void onlyTheFirstIdleIsAShortOne() throws Exception {
    Mailbox.idleWindow = Duration.ofMinutes(30);
    Mailbox.firstIdleWindow = Duration.ofSeconds(1);
    try (Cutter cut = new Cutter(t.imapPort);
        NodeHarness h = Rounds.started(behind(cut))) {
      Rounds.until(() -> cut.idles.get() >= 2);
      Rounds.pause(4_000); // several short windows: none of them may end an IDLE
      assertThat(cut.idles.get()).isEqualTo(2);
    }
  }

  @Test
  void renewingTheIdleReadsNoMailTwice() throws Exception {
    Mailbox.idleWindow = Duration.ofMillis(200);
    try (Cutter cut = new Cutter(t.imapPort);
        NodeHarness h = Rounds.started(behind(cut).config(TestMail.in("afterEmitting", "leave")))) {
      t.deliver(TestMail.ADA, 3, "once");
      Rounds.out(h, 3);
      int before = cut.idles.get();
      int connections = cut.connections.get();
      // ten renewals, or sooner a mail read again
      Rounds.until(() -> cut.idles.get() >= before + 10 || h.received("out").size() > 3);
      assertThat(subjects(h)).containsExactly("once 0", "once 1", "once 2");
      assertThat(cut.connections.get()).isEqualTo(connections);
    }
  }

  @Test
  void withoutIdleItLooksEveryInterval() throws Exception {
    MailIn.secondMillis = 20; // "Check every 10 s" is 200 ms here
    try (NodeHarness h = Rounds.started(in(TestMail.in("useIdle", false, "checkEverySeconds", 10)))) {
      assertThat(h.log()).anyMatch(l -> l.contains("looking for mail every 10 s"));
      t.deliver(TestMail.ADA, 2, "polled");
      Rounds.out(h, 2);
      assertThat(subjects(h)).containsExactly("polled 0", "polled 1");
    }
  }

  @Test
  void theDraftCheckSaysWhatIsWrong() {
    var c =
        new MailIn.Config("mail", " ", MailIn.MOVE, null, "sometimes", true, 500, true, 5);
    List<String> problems =
        new MailIn().validate(c, null).stream().map(p -> p.field() + ": " + p.message()).toList();
    assertThat(problems)
        .containsExactlyInAnyOrder(
            "folder: Give the folder to read, such as INBOX.",
            "moveTo: Give the folder to move mail to.",
            "firstStart: Choose new mail only or unread mail too.",
            "largestEmailMib: From 1 to 128 MB.",
            "checkEverySeconds: From 10 to 3600 seconds.");
  }
}
