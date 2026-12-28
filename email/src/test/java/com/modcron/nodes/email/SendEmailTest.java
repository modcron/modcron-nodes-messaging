// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import jakarta.mail.Address;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class SendEmailTest {
  TestMail t;

  @BeforeEach
  void server() {
    t = TestMail.start();
    SendEmail.secondMillis = 0;
  }

  @AfterEach
  void close() {
    t.close();
    SendEmail.secondMillis = 1000;
  }

  static Map<String, Object> send(Object... kv) {
    Map<String, Object> c = new HashMap<>();
    c.put("account", "mail");
    c.put("to", "bob@example.com");
    c.put("subject", "Hello");
    c.put("text", "Hi Bob");
    for (int i = 0; i < kv.length; i += 2) {
      c.put((String) kv[i], kv[i + 1]);
    }
    return c;
  }

  NodeHarness.Builder node(Map<String, Object> config) {
    return NodeHarness.of(SendEmail.class).config(config).service("mail", t.account(TestMail.ADA));
  }

  NodeHarness.Builder fake(FakeSmtp f, Map<String, Object> config) {
    EmailAccount a =
        new EmailAccount(null, null, null, "127.0.0.1", "none", f.port(), TestMail.ADA, TestMail.PASSWORD, null, null, false);
    return NodeHarness.of(SendEmail.class).config(config).service("mail", a);
  }

  @Test
  void anEmailGoesOutWithEverythingItWasGiven() throws Exception {
    Map<String, Object> c =
        send(
            "to", "Bob <bob@example.com>",
            "cc", "carol@example.net",
            "bcc", "dave@example.net",
            "replyTo", "replies@example.com",
            "subject", "Order {{payload.order}} ✓",
            "text", "Your order {{payload.order}}\nis on its way.",
            "html", "<p>Your order <b>{{payload.order}}</b></p>",
            "attachments", List.of("invoice.pdf"),
            "headers", List.of(Map.of("name", "In-Reply-To", "value", "<earlier@example.org>")));
    try (NodeHarness h = node(c).start()) {
      Message in =
          h.message("{\"order\": 4711}")
              .withAttachment("invoice.pdf", "application/pdf", "%PDF fake".getBytes(StandardCharsets.US_ASCII));
      h.send(in);
      JsonNode r = h.next("out").payload().path("email");
      assertThat(r.path("accepted").toString()).contains("bob@example.com", "carol@example.net", "dave@example.net");
      assertThat(r.path("rejected").isEmpty()).isTrue();
      assertThat(r.path("serverAnswer").asString()).startsWith("250");
      assertThat(t.gm.waitForIncomingEmail(5000, 3)).isTrue();
      MimeMessage got = t.gm.getReceivedMessages()[0];
      assertThat(got.getMessageID()).isEqualTo(r.path("messageId").asString());
      assertThat(r.path("messageId").asString()).endsWith("@example.com>");
      assertThat(got.getSubject()).isEqualTo("Order 4711 ✓");
      assertThat(Arrays.toString(got.getFrom())).isEqualTo("[ada@example.com]");
      assertThat(got.getHeader("Bcc")).isNull();
      assertThat(Arrays.stream(got.getReplyTo()).map(Address::toString)).containsExactly("replies@example.com");
      assertThat(got.getHeader("In-Reply-To")[0]).isEqualTo("<earlier@example.org>");
      Multipart mixed = (Multipart) got.getContent();
      assertThat(mixed.getContentType()).startsWith("multipart/mixed");
      Multipart alt = (Multipart) mixed.getBodyPart(0).getContent();
      assertThat(alt.getBodyPart(0).getContent().toString().replace("\r\n", "\n")).isEqualTo("Your order 4711\nis on its way.");
      assertThat(alt.getBodyPart(1).getContent().toString()).isEqualTo("<p>Your order <b>4711</b></p>");
      Part pdf = mixed.getBodyPart(1);
      assertThat(pdf.getFileName()).isEqualTo("invoice.pdf");
      assertThat(pdf.getInputStream().readAllBytes()).isEqualTo("%PDF fake".getBytes(StandardCharsets.US_ASCII));
      // dave got it too, and no copy names him
      assertThat(t.gm.getReceivedMessages()).hasSize(3);
      for (MimeMessage m : t.gm.getReceivedMessages()) {
        assertThat(m.getHeader("Bcc")).isNull();
        assertThat(java.util.Collections.list(m.getAllHeaderLines()).toString()).doesNotContain("dave");
      }
    }
  }

  @Test
  void aLineBreakInAnAttachmentNameAddsNoHeaderLine() throws Exception {
    assertNameGoesOutAs("a\nX-Injected: yes", "a_X-Injected: yes");
  }

  @Test
  void aCarriageReturnAndLineFeedInAnAttachmentNameAreReplaced() throws Exception {
    assertNameGoesOutAs("a\r\n\r\nbody.txt", "a____body.txt");
  }

  @Test
  void aTabInAnAttachmentNameIsReplaced() throws Exception {
    assertNameGoesOutAs("a\tb.txt", "a_b.txt");
  }

  @Test
  void aLineSeparatorInAnAttachmentNameIsReplaced() throws Exception {
    assertNameGoesOutAs("\u00e9\u2028b\u0085c", "\u00e9_b_c");
  }

  @Test
  void anAttachmentNameOf300BytesIsCutTo255BetweenCharacters() throws Exception {
    assertNameGoesOutAs("n".repeat(300), "n".repeat(255));
    assertNameGoesOutAs("\u00e9".repeat(150), "\u00e9".repeat(127));
    assertNameGoesOutAs("n".repeat(252) + "\ud83d\ude00", "n".repeat(252));
  }

  @Test
  void aQuoteInAnAttachmentNameKeepsTheHeadersWellFormed() throws Exception {
    assertNameGoesOutAs("a\"b.txt", "a\"b.txt");
  }

  @Test
  void severalChangedNamesOfOneModcronMessageAreSaidInOneLogLine() throws Exception {
    try (NodeHarness h = node(send("allAttachments", true)).start()) {
      Message in = h.message("{}");
      for (int i = 0; i < 7; i++) {
        in = in.withAttachment("f" + i + "\n", "text/plain", "x".getBytes(StandardCharsets.US_ASCII));
      }
      h.send(in);
      h.next("out");
      assertThat(h.log()).filteredOn(l -> l.contains("were changed")).singleElement().asString()
          .contains("'f0\\n' is named 'f0_'", "'f4\\n' is named 'f4_'", "and 2 more")
          .doesNotContain("\n", "'f5");
    }
  }

  @Test
  void aContentTypeWithALineBreakAddsNoHeaderLineAndAnUnreadableOneStillGoesOut() throws Exception {
    try (NodeHarness h = node(send("allAttachments", true)).start()) {
      h.send(h.message("{}")
          .withAttachment("quoted.txt", "text/plain; a=\"b\nX-Injected: yes\"", "x".getBytes(StandardCharsets.US_ASCII))
          .withAttachment("bad\n.bin", "nonsense\r\nX-Injected: yes", "y".getBytes(StandardCharsets.US_ASCII)));
      h.next("out");
      assertThat(t.gm.waitForIncomingEmail(5000, 1)).isTrue();
      Multipart mixed = (Multipart) t.gm.getReceivedMessages()[0].getContent();
      assertThat(mixed.getCount()).isEqualTo(3);
      for (int i = 1; i < 3; i++) {
        jakarta.mail.internet.MimeBodyPart part = (jakarta.mail.internet.MimeBodyPart) mixed.getBodyPart(i);
        assertThat(java.util.Collections.list(part.getAllHeaderLines()).stream().flatMap(String::lines))
            .noneMatch(l -> l.startsWith("X-Injected"));
      }
      assertThat(new jakarta.mail.internet.ContentType(((Part) mixed.getBodyPart(1)).getContentType()).getParameter("a"))
          .isEqualTo("b_X-Injected: yes");
      assertThat(new jakarta.mail.internet.ContentType(((Part) mixed.getBodyPart(2)).getContentType()).getBaseType())
          .isEqualToIgnoringCase("application/octet-stream");
      assertThat(h.log()).filteredOn(l -> l.contains("were changed")).singleElement().asString()
          .contains("'bad\\n.bin' is named 'bad_.bin'", "is written as 'application/octet-stream'")
          .doesNotContain("\n");
    }
  }

  @Test
  void aTabInAContentTypeGoesOutAsASpace() throws Exception {
    try (NodeHarness h = node(send("allAttachments", true)).start()) {
      h.send(h.message("{}").withAttachment("t.txt", "text/plain; a=\"b\tc\"", "x".getBytes(StandardCharsets.US_ASCII)));
      h.next("out");
      assertThat(t.gm.waitForIncomingEmail(5000, 1)).isTrue();
      Part part = ((Multipart) t.gm.getReceivedMessages()[0].getContent()).getBodyPart(1);
      assertThat(new jakarta.mail.internet.ContentType(part.getContentType()).getParameter("a")).isEqualTo("b c");
    }
  }

  @Test
  void aSimulatedSendNamesTheAttachmentsAsTheyWouldGoOut() throws Exception {
    try (NodeHarness h = node(send("allAttachments", true)).simulating(true).start()) {
      h.send(h.message("{}").withAttachment("a\nb.txt", "text/plain", "x".getBytes(StandardCharsets.US_ASCII)));
      JsonNode atts = h.next("out").payload().path("email").path("attachments");
      assertThat(atts.valueStream().map(a -> a.path("name").asString())).containsExactly("a_b.txt");
    }
  }

  /** Sends one attachment of this name: one part, its headers as expected, the change said once if there is one. */
  private void assertNameGoesOutAs(String name, String expected) throws Exception {
    t.close();
    t = TestMail.start();
    try (NodeHarness h = node(send("allAttachments", true)).start()) {
      h.send(h.message("{}").withAttachment(name, "application/pdf", "%PDF".getBytes(StandardCharsets.US_ASCII)));
      h.next("out");
      assertThat(t.gm.waitForIncomingEmail(5000, 1)).isTrue();
      Multipart mixed = (Multipart) t.gm.getReceivedMessages()[0].getContent();
      assertThat(mixed.getCount()).isEqualTo(2);
      jakarta.mail.internet.MimeBodyPart part = (jakarta.mail.internet.MimeBodyPart) mixed.getBodyPart(1);
      assertThat(java.util.Collections.list(part.getAllHeaders()).stream().map(jakarta.mail.Header::getName))
          .containsExactlyInAnyOrder("Content-Type", "Content-Transfer-Encoding", "Content-Disposition");
      assertThat(part.getFileName()).isEqualTo(expected);
      assertThat(new jakarta.mail.internet.ContentType(part.getContentType()).getParameter("name")).isEqualTo(expected);
      assertThat(part.getInputStream().readAllBytes()).isEqualTo("%PDF".getBytes(StandardCharsets.US_ASCII));
      assertThat(h.log().stream().filter(l -> l.contains("were changed"))).hasSize(name.equals(expected) ? 0 : 1);
    }
  }

  @Test
  void mailInFollowedBySendEmailAnswersTheSender() throws Exception {
    Map<String, Object> c =
        send(
            "to", "{{payload.from}}",
            "subject", "Re: {{payload.subject}}",
            "headers", List.of(Map.of("name", "In-Reply-To", "value", "{{payload.messageId}}")));
    try (NodeHarness h = node(c).start()) {
      h.send("{\"from\": {\"address\": \"grace@example.org\", \"name\": \"Grace Hopper\"}, \"subject\": \"Question\", \"messageId\": \"<q1@example.org>\"}");
      h.next("out");
      assertThat(t.gm.waitForIncomingEmail(5000, 1)).isTrue();
      MimeMessage got = t.gm.getReceivedMessages()[0];
      assertThat(got.getAllRecipients()[0].toString()).isEqualTo("Grace Hopper <grace@example.org>");
      assertThat(got.getSubject()).isEqualTo("Re: Question");
      assertThat(got.getHeader("In-Reply-To")[0]).isEqualTo("<q1@example.org>");
    }
  }

  @Test
  void simulatedNothingIsSentAndNoConnectionIsMade() throws Exception {
    try (FakeSmtp f = new FakeSmtp();
        NodeHarness h = fake(f, send("cc", "carol@example.net")).simulating(true).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("email");
      assertThat(r.path("simulated").asBoolean()).isTrue();
      assertThat(r.path("to").get(0).path("address").asString()).isEqualTo("bob@example.com");
      assertThat(r.path("cc").get(0).path("address").asString()).isEqualTo("carol@example.net");
      assertThat(r.path("subject").asString()).isEqualTo("Hello");
      assertThat(r.path("size").asLong()).isPositive();
      assertThat(f.connections.get()).isZero();
      assertThat(h.log()).anyMatch(l -> l.contains("Simulated: would send the email 'Hello' to 2 recipients") && l.contains("nothing was sent"));
    }
  }

  @Test
  void aLostAnswerAfterTheMailIsNeverSentAgain() throws Exception {
    try (FakeSmtp f = new FakeSmtp(); NodeHarness h = fake(f, send()).start()) {
      f.afterData = null;
      h.send("{}");
      Message e = h.nextError();
      assertThat(e.error().what())
          .contains(
              "The SMTP server 127.0.0.1:"
                  + f.port()
                  + " (no encryption): the connection was lost before the server answered")
          .doesNotContain("(none)")
          .contains("may have been sent: check the recipients' mailboxes (or the server's log) before sending it again");
      Rounds.pause(300);
      assertThat(f.mails.get()).isEqualTo(1);
      assertThat(f.connections.get()).isEqualTo(1);
      assertThat(e.error().what()).doesNotContain(TestMail.PASSWORD);
    }
  }

  @Test
  void refusedRecipientsAreNamedAndTheRestGetTheMail() throws Exception {
    try (FakeSmtp f = new FakeSmtp(); NodeHarness h = fake(f, send("to", "bob@example.com, nobody@example.com")).start()) {
      f.refuse = java.util.Set.of("nobody@example.com");
      h.send("{}");
      JsonNode r = h.next("out").payload().path("email");
      assertThat(r.path("accepted").toString()).isEqualTo("[\"bob@example.com\"]");
      assertThat(r.path("rejected").get(0).path("address").asString()).isEqualTo("nobody@example.com");
      assertThat(r.path("rejected").get(0).path("reason").asString()).contains("550").contains("no such user");
      assertThat(f.mails.get()).isEqualTo(1);
    }
  }

  @Test
  void anAccountWithoutAnSmtpServerIsNamedInTheWords() throws Exception {
    EmailAccount noSmtp =
        new EmailAccount("imap.example.com", null, null, "", null, null, TestMail.ADA, TestMail.PASSWORD, null, null, false);
    try (NodeHarness h =
        NodeHarness.of(SendEmail.class).config(send("account", "mail-out")).service("mail-out", noSmtp).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what())
          .isEqualTo("Email is not set up yet: the account 'mail-out' needs an SMTP server (for Send Email).");
    }
  }

  @Test
  void everyRecipientRefusedSendsNothingAndSaysWhy() throws Exception {
    try (FakeSmtp f = new FakeSmtp(); NodeHarness h = fake(f, send()).start()) {
      f.refuse = java.util.Set.of("bob@example.com");
      h.send("{}");
      assertThat(h.nextError().error().what())
          .contains("refused every recipient: bob@example.com (")
          .contains("no such user")
          .endsWith("it was not sent");
      assertThat(f.mails.get()).isZero();
    }
  }

  @Test
  void aMailTheServerRefusesIsSaidInItsWords() throws Exception {
    try (FakeSmtp f = new FakeSmtp(); NodeHarness h = fake(f, send()).start()) {
      f.afterData = "554 5.7.1 Message rejected as spam";
      h.send("{}");
      assertThat(h.nextError().error().what())
          .contains("refused the email: 554 5.7.1 Message rejected as spam")
          .endsWith("it was not sent");
    }
  }

  @Test
  void anEmailOverLargestEmailIsRefusedBeforeAnythingIsSent() throws Exception {
    try (FakeSmtp f = new FakeSmtp();
        NodeHarness h = fake(f, send("largestEmailMib", 1, "allAttachments", true)).start()) {
      h.send(h.message("{}").withAttachment("big.bin", "application/octet-stream", new byte[1_000_000]));
      assertThat(h.nextError().error().what())
          .matches("The email is 1\\.3 MB as it would be sent, larger than Largest email \\(1 MB\\); nothing was sent");
      assertThat(f.connections.get()).isZero();
    }
  }

  @Test
  void aServerThatCannotBeReachedIsTriedThreeTimesAndNothingIsSent() throws Exception {
    int nobody = TestMail.freePort();
    EmailAccount a =
        new EmailAccount(null, null, null, "127.0.0.1", "none", nobody, TestMail.ADA, TestMail.PASSWORD, null, null, false);
    try (NodeHarness h = NodeHarness.of(SendEmail.class).config(send()).service("mail", a).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what())
          .contains(
              "The SMTP server 127.0.0.1:"
                  + nobody
                  + " (no encryption) cannot be reached: the connection was refused; nothing was sent");
      assertThat(h.log().stream().filter(l -> l.contains("trying again")).count()).isEqualTo(2);
    }
  }

  @Test
  void startTlsChosenButNotOfferedSendsNothingInTheClear() throws Exception {
    try (FakeSmtp f = new FakeSmtp()) {
      EmailAccount a =
          new EmailAccount(null, null, null, "127.0.0.1", "STARTTLS", f.port(), TestMail.ADA, TestMail.PASSWORD, null, null, false);
      try (NodeHarness h = NodeHarness.of(SendEmail.class).config(send()).service("mail", a).start()) {
        h.send("{}");
        assertThat(h.nextError().error().what()).contains("does not offer STARTTLS, so the connection was not made");
        assertThat(f.mails.get()).isZero();
        assertThat(f.commands).noneMatch(c -> c.toUpperCase().startsWith("AUTH") || c.toUpperCase().startsWith("MAIL"));
      }
    }
  }

  @Test
  void wordsForWhatCannotBeSent() throws Exception {
    try (NodeHarness h =
        node(send(
                "to", "{{payload.to}}",
                "attachments", List.of("{{nothing}}"),
                "headers", List.of(Map.of("name", "X-Note", "value", "{{payload.note}}"))))
            .start()) {
      h.send("{\"to\": \"not an address\"}");
      assertThat(h.nextError().error().what()).startsWith("To: 'not an address' is not an email address");
      h.send("{\"to\": \"bob@example.com\", \"note\": \"a\\r\\nBcc: everyone@example.com\"}");
      assertThat(h.nextError().error().what()).contains("has a line break");
      h.send("{\"to\": \"bob@example.com\", \"note\": \"fine\"}");
      assertThat(h.nextError().error().what()).startsWith("The Modcron message has no attachment named '{{nothing}}' (it has none)");
    }
  }

  @Test
  void theAccountsFromAddressAndNameAreUsed() throws Exception {
    EmailAccount a =
        new EmailAccount(null, null, null, "127.0.0.1", "none", t.smtpPort, TestMail.ADA, TestMail.PASSWORD, "orders@example.com", "Order desk", false);
    try (NodeHarness h = NodeHarness.of(SendEmail.class).config(send()).service("mail", a).start()) {
      h.send("{}");
      h.next("out");
      assertThat(t.gm.waitForIncomingEmail(5000, 1)).isTrue();
      assertThat(t.gm.getReceivedMessages()[0].getFrom()[0].toString()).isEqualTo("Order desk <orders@example.com>");
    }
  }

  @Test
  void theDraftCheckSaysWhatIsWrong() {
    var c =
        new SendEmail.Config(
            "mail", " ", null, null, "s", null, null, null, false, null, null,
            List.of(new SendEmail.HeaderRow("Subject", "x"), new SendEmail.HeaderRow("Bad Name", "y")),
            0, "payload..x");
    List<String> problems =
        new SendEmail().validate(c, null).stream().map(p -> p.field() + ": " + p.message()).toList();
    assertThat(problems)
        .containsExactlyInAnyOrder(
            "to: Give at least one recipient in To, Cc or Bcc.",
            "text: Give the text, the HTML or an attachment to send.",
            "headers: Header field 1 Subject is set by the node itself: use its own field",
            "headers: Header field 2 'Bad Name' is not a header field name (letters, digits and - , no spaces or colon)",
            "largestEmailMib: From 1 to 128 MB.",
            "resultPath: Not a valid path.");
  }

  @Test
  void aRefusedSignInIsSaidAgainstTheServiceAndAGoodSendSaysNothingBad() throws Exception {
    EmailAccount wrong =
        new EmailAccount(null, null, null, "127.0.0.1", "none", t.smtpPort, TestMail.ADA, "Wrong-Pw-0815", null, null, false);
    try (NodeHarness h = NodeHarness.of(SendEmail.class).config(send()).service("mail", wrong).start()) {
      h.send(h.message("{}"));
      h.nextError();
      assertThat(h.serviceStatus("mail")).isPresent();
      assertThat(h.serviceStatus("mail").get().text()).contains("refused the sign-in");
      assertThat(h.serviceReports().toString()).doesNotContain("Wrong-Pw-0815");
    }
    try (NodeHarness h = node(send()).start()) {
      h.send(h.message("{}"));
      h.next("out");
      assertThat(h.serviceStatus("mail")).isEmpty();
      assertThat(h.serviceReports()).noneMatch(r -> r.health() != com.modcron.node.ServiceHealth.OK);
    }
  }

  @Test
  void aRefusedRecipientSaysNothingAgainstTheService() throws Exception {
    try (FakeSmtp f = new FakeSmtp()) {
      f.refuse = java.util.Set.of("bob@example.com");
      try (NodeHarness h = fake(f, send()).start()) {
        h.send(h.message("{}"));
        h.nextError(); // every recipient refused: the message's error
        assertThat(h.serviceStatus("mail")).isEmpty();
        assertThat(h.serviceReports()).noneMatch(r -> r.health() != com.modcron.node.ServiceHealth.OK);
      }
    }
  }
}
