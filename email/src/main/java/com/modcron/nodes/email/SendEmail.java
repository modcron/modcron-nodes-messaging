// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.kit.Why;
import com.modcron.node.Attachment;
import com.modcron.node.ConnectionLease;
import com.modcron.node.ConnectionNeed;
import com.modcron.node.ConnectionsFull;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import com.modcron.node.ServiceView;
import com.modcron.node.TlsTrust;
import jakarta.mail.Address;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.Session;
import jakarta.mail.URLName;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPTransport;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Send Email: one email per Modcron message, over SMTP. An email is sent once: from the moment its
 * sender was named to the server it is never sent again (SMTP has no way to tell a repeat), so a
 * lost answer is an error that says it may have been sent, to check before sending it again. Only a
 * connection that failed before anything was said is tried again.
 */
@NodeType(
    id = "email-send",
    name = "Send Email",
    category = "messaging",
    icon = "mail-forward",
    simulateSafe = true,
    description =
        "Sends one email for each Modcron message, through the SMTP server of an email account:"
            + " To, Cc and Bcc, a subject, a text and/or an HTML body, attachments from the Modcron"
            + " message, Reply-To and header fields of your own. Each field may use {{path}}, so"
            + " Mail In followed by Send Email can answer the sender. The email's Message-ID and"
            + " the recipients the server took (accepted) are written to the result path; any it"
            + " refused while taking the others are listed there under rejected, each with the"
            + " server's words, and the email still went to the others. Send Email never retries"
            + " once the server may have taken the email: a lost answer goes to the error output"
            + " saying it may have been sent and to check before sending it again, and the flow"
            + " decides."
            + " Anything the server refuses goes to the error output in its words. An email over"
            + " Largest email is refused before anything is sent. When simulated nothing is sent"
            + " and no connection is made: the result shows who it would go to, the subject and"
            + " its size."
            + Help.NOT_TRIED)
public class SendEmail implements ProcessNode<SendEmail.Config> {

  /** Where the result goes when no result path is set. */
  static final String RESULT_PATH = "payload.email";

  /** The largest Largest email, in MiB. */
  static final int MOST_MIB = 128;

  /**
   * What one SMTP connection holds while it sends, measured ({@code SmtpBytesMeasure}, heap after a
   * full collection, a mail with a 1 MiB attachment held in the middle of sending): 39 KiB plain, 79
   * KiB with TLS. Rounded up past the next 16 KiB, which the figures came within 2 KiB of.
   */
  static final long SMTP_BYTES = 96 * 1024;

  /** The word for Send Email's connections in the server's connections share. */
  static final String SMTP = "email-smtp";

  /** How often a connection that failed before anything was said is tried, and the waits between. */
  static final int CONNECT_TRIES = 3;

  /** Milliseconds in a second of the wait between connection tries: tests make it shorter. */
  static volatile long secondMillis = 1000;

  public record Config(
      @Field(
              label = "Account",
              kind = FieldKind.SERVICE,
              serviceType = "email-account",
              required = true,
              help = Help.ACCOUNT)
          String account,
      @Field(
              label = "To",
              templates = true,
              help =
                  "The recipients: addresses separated by commas, such as ada@example.com, Bob"
                      + " <bob@example.com>; or a {{path}} to a list of them, or to Mail In's"
                      + " {address, name}, such as {{payload.from}} to answer a mail. At most 500"
                      + " recipients in To, Cc and Bcc together.")
          String to,
      @Field(label = "Cc", templates = true, help = "Optional. Addresses as in To. May use {{path}}.")
          String cc,
      @Field(
              label = "Bcc",
              templates = true,
              help =
                  "Optional. Addresses as in To, which receive the email without the others"
                      + " seeing them. May use {{path}}.")
          String bcc,
      @Field(
              label = "Subject",
              templates = true,
              help = "The subject. Line breaks become spaces. May use {{path}}.")
          String subject,
      @Field(
              label = "Text",
              kind = FieldKind.MULTILINE,
              templates = true,
              help =
                  "The text of the email (text/plain). Give this, HTML or both: with both, mail"
                      + " programs show the HTML and fall back to the text. May use {{path}}.")
          String text,
      @Field(
              label = "HTML",
              kind = FieldKind.MULTILINE,
              templates = true,
              help =
                  "Optional. The email as HTML (text/html). Text from outside put into it should"
                      + " be escaped, or it can change the HTML. May use {{path}}.")
          String html,
      @Field(
              label = "Attachments",
              kind = FieldKind.LIST,
              help =
                  "Optional. The names of the Modcron message's attachments to attach, one per"
                      + " line. A name the Modcron message does not have is refused in words.")
          List<String> attachments,
      @Field(
              label = "All attachments",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              help = "On: every attachment of the Modcron message is attached (Attachments is then not used).")
          Boolean allAttachments,
      @Field(
              label = "From",
              templates = true,
              help =
                  "Optional. The address to send from, such as Ada <ada@example.com>. Empty: the"
                      + " account's From address. Many servers send only from the account's own"
                      + " addresses. May use {{path}}.")
          String from,
      @Field(
              label = "Reply-To",
              templates = true,
              help = "Optional. Where answers should go, if not to the sender. May use {{path}}.")
          String replyTo,
      @Field(
              label = "Header fields",
              kind = FieldKind.ROWS,
              help =
                  "Optional. Header fields of your own, such as In-Reply-To and References with"
                      + " {{payload.messageId}} to answer a mail in its thread, or"
                      + " List-Unsubscribe. The fields the node sets itself (From, To, Subject,"
                      + " Message-ID, Content-Type and the like) cannot be set here.")
          List<HeaderRow> headers,
      @Field(
              label = "Largest email (MB)",
              kind = FieldKind.NUMBER,
              defaultValue = "25",
              help =
                  "The largest email sent, with its attachments as they are written in it (about"
                      + " a third larger than the files): 1 to 128 MB. A larger one is refused in"
                      + " words before anything is sent. Most providers take 20 to 35 MB.")
          Integer largestEmailMib,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + RESULT_PATH + "\"",
              help =
                  "Where the result is written: the Message-ID, the recipients the server took"
                      + " (accepted) and those it refused (rejected, with its words), and the"
                      + " server's answer. Must be under payload. When simulated, what would be"
                      + " sent.")
          String resultPath) {}

  /** One header field of the user's own. */
  public record HeaderRow(
      @Field(label = "Name", help = "The field's name, such as In-Reply-To.") String name,
      @Field(label = "Value", templates = true, help = "Its value. May use {{path}}.") String value) {}

  // ---------------------------------------------------------------- the config

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    if (Support.OTHER_MAIL_LIBRARIES != null) {
      problems.add(Problem.error("account", Support.OTHER_MAIL_LIBRARIES));
    }
    if (Support.blank(c.to()) && Support.blank(c.cc()) && Support.blank(c.bcc())) {
      problems.add(Problem.error("to", "Give at least one recipient in To, Cc or Bcc."));
    }
    if (Support.blank(c.text()) && Support.blank(c.html())
        && (c.attachments() == null || c.attachments().isEmpty())
        && !Boolean.TRUE.equals(c.allAttachments())) {
      problems.add(Problem.error("text", "Give the text, the HTML or an attachment to send."));
    }
    for (String f : List.of("to", "cc", "bcc", "subject", "text", "html", "from", "replyTo")) {
      Support.checkTemplate(f, field(c, f), problems);
    }
    if (c.headers() != null) {
      int n = 0;
      for (HeaderRow h : c.headers()) {
        n++;
        String why = h == null ? "is empty" : headerNameProblem(h.name());
        if (why != null) {
          problems.add(Problem.error("headers", "Header field " + n + " " + why));
        } else {
          Support.checkTemplate("headers", h.value(), problems);
        }
      }
    }
    Integer mib = c.largestEmailMib();
    if (mib != null && (mib < 1 || mib > MOST_MIB)) {
      problems.add(Problem.error("largestEmailMib", "From 1 to " + MOST_MIB + " MB."));
    }
    Support.checkResultPath(c.resultPath(), problems);
    return problems;
  }

  private static String field(Config c, String f) {
    return switch (f) {
      case "to" -> c.to();
      case "cc" -> c.cc();
      case "bcc" -> c.bcc();
      case "subject" -> c.subject();
      case "text" -> c.text();
      case "html" -> c.html();
      case "from" -> c.from();
      default -> c.replyTo();
    };
  }

  /** Why a header field's name cannot be used, or null if it can. */
  static String headerNameProblem(String name) {
    if (Support.blank(name)) {
      return "has no name";
    }
    String n = name.strip();
    if (!n.matches("[!-9;-~]+")) {
      return "'" + Support.cut(n, 40) + "' is not a header field name (letters, digits and - , no spaces or colon)";
    }
    if (Composing.OWN_HEADERS.contains(n.toLowerCase(Locale.ROOT))) {
      return n + " is set by the node itself: use its own field";
    }
    return null;
  }

  static long largest(Config c) {
    int mib = c.largestEmailMib() == null ? 25 : c.largestEmailMib();
    return Math.max(1, Math.min(MOST_MIB, mib)) * Support.MIB;
  }

  @Override
  public List<ConnectionNeed> connections(Config c, ServiceView services) {
    EmailAccount a = EmailAccount.of(services, c.account());
    if (a == null) {
      return List.of();
    }
    try {
      return List.of(need(a, c.account()));
    } catch (NodeError notUsable) {
      return List.of();
    }
  }

  @Override
  public boolean skipsTlsChecks(Config c, ServiceView services) {
    EmailAccount a = EmailAccount.of(services, c.account());
    if (a == null || a.checksCertificates()) {
      return false;
    }
    try {
      return a.smtp(c.account()).encrypted();
    } catch (NodeError e) {
      return false;
    }
  }

  static ConnectionNeed need(EmailAccount a, String name) throws NodeError {
    EmailAccount.Server s = a.smtp(name);
    String key =
        Support.keyed("smtp", s.host().toLowerCase(Locale.ROOT), String.valueOf(s.port()), s.security(), a.userName());
    return new ConnectionNeed(key, SMTP, SMTP_BYTES, 0);
  }

  // ---------------------------------------------------------------- a message

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    EmailAccount account = EmailAccount.of(host, c.account());
    EmailAccount.Server server = account.smtp(c.account());
    Composing.Mail mail = mail(in, c, account);
    String id = Composing.messageId(mail.from());
    MimeMessage msg;
    long size;
    try {
      msg = Composing.message(mail, id, Date.from(host.now()));
      size = Composing.size(msg);
    } catch (MessagingException | IOException e) {
      throw new NodeError("The email could not be put together: " + Why.of(e), e);
    }
    long limit = largest(c);
    if (size > limit) {
      throw new NodeError(
          "The email is "
              + Support.size(size)
              + " as it would be sent, larger than Largest email ("
              + Support.size(limit)
              + "); nothing was sent");
    }
    sayChangedNames(host, mail.attachments());
    ObjectNode r = Support.F.objectNode();
    r.put("messageId", id);
    if (host.simulating()) {
      r.put("simulated", true);
      r.set("from", address(mail.from()));
      r.set("to", addresses(mail.to()));
      r.set("cc", addresses(mail.cc()));
      r.set("bcc", addresses(mail.bcc()));
      r.put("subject", mail.subject());
      r.put("size", size);
      ArrayNode atts = r.putArray("attachments");
      for (Attachment a : mail.attachments()) {
        atts.addObject().put("name", PartName.clean(a.name())).put("size", a.size());
      }
      host.log().info("Simulated: would send the email '" + Support.cut(mail.subject(), 60) + "' to "
          + Support.count(mail.recipients().size(), "recipient") + " through " + server.where() + "; nothing was sent");
      return Outputs.to("out", Support.write(in, c.resultPath(), RESULT_PATH, r));
    }
    send(host, account, c.account(), server, msg, mail, r);
    r.put("size", size);
    return Outputs.to("out", Support.write(in, c.resultPath(), RESULT_PATH, r));
  }

  /** One line in the node log for the Modcron message, naming the attachments the email names otherwise. */
  private static void sayChangedNames(NodeHost<Config> host, List<Attachment> attachments) {
    List<String> changed = new ArrayList<>();
    int count = 0;
    for (Attachment a : attachments) {
      String clean = PartName.clean(a.name());
      if (!clean.equals(a.name()) && ++count <= NAMES_SAID) {
        changed.add("'" + Support.cut(visible(a.name()), 60) + "' is named '" + Support.cut(clean, 60) + "'");
      }
    }
    if (count == 0) {
      return;
    }
    host.log().warn("Attachment names in the email were changed (control characters and line breaks become _, at most "
        + PartName.MOST_BYTES + " bytes): " + String.join(", ", changed)
        + (count > NAMES_SAID ? " and " + (count - NAMES_SAID) + " more" : ""));
  }

  /** The most changed names one log line spells out. */
  private static final int NAMES_SAID = 5;

  /** The text on one line, with what cannot be seen written as an escape. */
  private static String visible(String s) {
    StringBuilder b = new StringBuilder(s.length());
    s.chars().forEach(c -> {
      switch (c) {
        case '\n' -> b.append("\\n");
        case '\r' -> b.append("\\r");
        case '\t' -> b.append("\\t");
        default -> {
          if (Character.isISOControl(c) || c == 0x2028 || c == 0x2029) b.append(String.format("\\u%04x", c));
          else b.append((char) c);
        }
      }
    });
    return b.toString();
  }

  /** The email from the config and the Modcron message, checked; nothing is sent here. */
  static Composing.Mail mail(Message in, Config c, EmailAccount account) throws NodeError {
    List<InternetAddress> to = Composing.addresses(Support.text(c.to(), in), "To");
    List<InternetAddress> cc = Composing.addresses(Support.text(c.cc(), in), "Cc");
    List<InternetAddress> bcc = Composing.addresses(Support.text(c.bcc(), in), "Bcc");
    int count = to.size() + cc.size() + bcc.size();
    if (count == 0) {
      throw new NodeError("There is no recipient: To, Cc and Bcc are all empty");
    }
    if (count > Composing.MOST_RECIPIENTS) {
      throw new NodeError(
          "The email has " + count + " recipients; at most " + Composing.MOST_RECIPIENTS + " are sent to at once");
    }
    InternetAddress from = from(Support.text(c.from(), in), account);
    List<InternetAddress> replyTo = Composing.addresses(Support.text(c.replyTo(), in), "Reply-To");
    String subject = Support.text(c.subject(), in);
    String text = Support.render(c.text(), in);
    String html = Support.render(c.html(), in);
    List<String[]> headers = new ArrayList<>();
    if (c.headers() != null) {
      int n = 0;
      for (HeaderRow h : c.headers()) {
        n++;
        String why = h == null ? "is empty" : headerNameProblem(h.name());
        if (why != null) {
          throw new NodeError("Header field " + n + " " + why);
        }
        String v = Support.text(h.value(), in);
        if (v.indexOf('\r') >= 0 || v.indexOf('\n') >= 0) {
          throw new NodeError(
              "The value of the header field " + h.name().strip() + " has a line break; a header field's value is one line");
        }
        if (!v.isEmpty()) {
          headers.add(new String[] {h.name().strip(), v});
        }
      }
    }
    List<Attachment> atts = attachments(in, c);
    if (text.isBlank() && html.isBlank() && atts.isEmpty()) {
      throw new NodeError("There is nothing to send: the text and the HTML are empty, and nothing is attached");
    }
    return new Composing.Mail(from, to, cc, bcc, replyTo, subject, text, html, atts, headers);
  }

  private static InternetAddress from(String given, EmailAccount account) throws NodeError {
    if (!given.isEmpty()) {
      List<InternetAddress> f = Composing.addresses(given, "From");
      if (f.size() != 1) {
        throw new NodeError("From is one address, not " + f.size());
      }
      return f.getFirst();
    }
    String addr = Support.blank(account.fromAddress()) ? account.userName() : account.fromAddress().strip();
    if (addr.indexOf('@') <= 0) {
      throw new NodeError(
          "There is no address to send from: give the account a From address, or the node a From");
    }
    return Composing.one(addr, account.fromName(), "The account's From address");
  }

  private static List<Attachment> attachments(Message in, Config c) throws NodeError {
    if (Boolean.TRUE.equals(c.allAttachments())) {
      return new ArrayList<>(in.attachments().values());
    }
    List<Attachment> out = new ArrayList<>();
    if (c.attachments() == null) {
      return out;
    }
    for (String n : c.attachments()) {
      if (Support.blank(n)) {
        continue;
      }
      Attachment a = in.attachments().get(n.strip());
      if (a == null) {
        throw new NodeError(
            "The Modcron message has no attachment named '"
                + Support.cut(n.strip(), 60)
                + "'"
                + (in.attachments().isEmpty()
                    ? " (it has none)"
                    : " (it has " + String.join(", ", in.attachments().keySet()) + ")"));
      }
      out.add(a);
    }
    return out;
  }

  // ---------------------------------------------------------------- sending

  private void send(
      NodeHost<Config> host,
      EmailAccount account,
      String service,
      EmailAccount.Server server,
      MimeMessage msg,
      Composing.Mail mail,
      ObjectNode r)
      throws NodeError {
    String where = "The SMTP server " + server.where();
    String password = account.secret();
    ConnectionLease lease;
    try {
      lease = host.connections().open(need(account, service));
    } catch (ConnectionsFull e) {
      throw new NodeError("The server has no room for another connection now; nothing was sent: " + Why.of(e), e);
    }
    TlsTrust trust = account.checksCertificates() ? TlsTrust.VERIFIED : TlsTrust.UNVERIFIED;
    javax.net.ssl.SSLSocketFactory tls =
        server.encrypted()
            ? host.tlsSocketFactory(trust)
            : (javax.net.ssl.SSLSocketFactory) javax.net.ssl.SSLSocketFactory.getDefault();
    try (lease;
        Sockets sockets = new Sockets(tls)) {
      String user = account.userName();
      Session session = Sessions.smtp(server, sockets, account.checksCertificates(), !user.isEmpty());
      SMTPTransport t = new SMTPTransport(session, new URLName("smtp", server.host(), server.port(), null, null, null));
      try {
        connect(host, t, server, user, password, where, service);
        // From here the email may reach the server: it is never sent again.
        Address[] all = mail.recipients().toArray(new Address[0]);
        try {
          t.sendMessage(msg, all);
          ArrayNode accepted = r.putArray("accepted");
          for (Address a : all) accepted.add(((InternetAddress) a).getAddress());
          r.putArray("rejected");
          r.put("serverAnswer", MailFailure.blank(answer(t), password));
        } catch (SendFailedException e) {
          refused(e, all, r, where, password);
        } catch (MessagingException e) {
          throw new NodeError(MailFailure.blank(where + ": " + lost(e) + MAY_HAVE_BEEN_SENT, password), e);
        }
      } finally {
        try {
          t.close();
        } catch (MessagingException | RuntimeException ignored) {
          // the answer to QUIT changes nothing
        }
      }
    }
  }

  /** Connects and signs in; a connection that failed before anything was said is tried again. */
  static void connect(
      NodeHost<Config> host,
      SMTPTransport t,
      EmailAccount.Server server,
      String user,
      String password,
      String where,
      String service)
      throws NodeError {
    for (int tryNo = 1; ; tryNo++) {
      try {
        t.connect(server.host(), server.port(), user.isEmpty() ? null : user, user.isEmpty() ? null : password);
        ServiceReport.connected(host, service);
        return;
      } catch (MessagingException | RuntimeException e) {
        MailFailure f = MailFailure.of(e, where, password);
        boolean again = f.kind() == MailFailure.Kind.OUTAGE && tryNo < CONNECT_TRIES && neverConnected(e);
        if (!again) {
          ServiceReport.connectFailed(host, service, f);
          throw new NodeError(f.getMessage() + "; nothing was sent", f);
        }
        host.log().warn(f.getMessage() + " (try " + tryNo + " of " + CONNECT_TRIES + "); trying again");
        host.sleep(Duration.ofMillis(tryNo * secondMillis));
      }
    }
  }

  /** Whether the failure came before a connection was made (nothing was said to the server). */
  private static boolean neverConnected(Throwable e) {
    for (Throwable x = e; x != null; x = x instanceof MessagingException m && m.getNextException() != null ? m.getNextException() : x.getCause()) {
      if (x instanceof java.net.ConnectException || x instanceof java.net.NoRouteToHostException
          || x.getClass().getSimpleName().equals("SocketConnectException")) {
        return true;
      }
    }
    return false;
  }

  /**
   * The server refused the sender, some recipients or the email. Recipients it took got the email:
   * that is a result, with the refused ones named; if it took none, nothing was sent.
   */
  private static void refused(SendFailedException e, Address[] all, ObjectNode r, String where, String password)
      throws NodeError {
    Address[] sent = e.getValidSentAddresses();
    Map<String, String> why = new LinkedHashMap<>();
    for (Exception x = e; x != null; x = x instanceof MessagingException m ? m.getNextException() : null) {
      if (x instanceof SMTPAddressFailedException a) {
        why.put(a.getAddress().getAddress(), answerWords(a.getReturnCode(), a.getMessage()));
      }
    }
    if (sent != null && sent.length > 0) {
      ArrayNode accepted = r.putArray("accepted");
      for (Address a : sent) accepted.add(((InternetAddress) a).getAddress());
      ArrayNode rejected = r.putArray("rejected");
      for (Address a : all) {
        String addr = ((InternetAddress) a).getAddress();
        boolean took = false;
        for (Address s : sent) took |= ((InternetAddress) s).getAddress().equalsIgnoreCase(addr);
        if (!took) {
          rejected.addObject().put("address", addr).put("reason", MailFailure.blank(why.getOrDefault(addr, "refused"), password));
        }
      }
      return;
    }
    // The server answered with a refusal (4xx or 5xx): it did not take the email. No answer at
    // all (the connection lost, "[EOF]") says nothing about whether it did.
    SMTPSendFailedException answer = null;
    for (Exception x = e; x != null; x = x instanceof MessagingException m ? m.getNextException() : null) {
      if (x instanceof SMTPSendFailedException s && s.getReturnCode() >= 400) {
        answer = s;
        break;
      }
    }
    String words = null;
    if (!why.isEmpty() && why.size() >= all.length) {
      List<String> parts = new ArrayList<>();
      why.forEach((a, w) -> parts.add(a + " (" + w + ")"));
      words = "refused every recipient: " + String.join(", ", parts);
    } else if (answer != null) {
      words = "refused the email: " + answerWords(answer.getReturnCode(), answer.getMessage());
    }
    if (words != null) {
      throw new NodeError(MailFailure.blank(where + " " + words + "; it was not sent", password), e);
    }
    throw new NodeError(
        MailFailure.blank(
            where + ": " + lost(e) + MAY_HAVE_BEEN_SENT,
            password),
        e);
  }

  private static String answerWords(int code, String message) {
    String m = message == null ? "" : message.strip();
    return m.startsWith(String.valueOf(code)) || code <= 0 ? m : code + " " + m;
  }

  /**
   * What a lost or unreadable answer means once the email may have reached the server: it may have
   * been sent, so check before sending it again; never sent again by the node.
   */
  static final String MAY_HAVE_BEEN_SENT =
      ": the email may have been sent: check the recipients' mailboxes (or the server's log) before"
          + " sending it again; it was not sent again, as that is not safe to repeat";

  /** What went wrong when no answer came, in words. */
  private static String lost(Exception e) {
    for (Exception x = e; x != null; x = x instanceof MessagingException m ? m.getNextException() : null) {
      if (x instanceof SMTPSendFailedException s && s.getReturnCode() <= 0) {
        return "the connection was lost before the server answered";
      }
    }
    MailFailure f = MailFailure.of(e, "", "");
    String w = f.getMessage();
    return w.startsWith(": ") ? w.substring(2) : w.strip();
  }

  private static String answer(SMTPTransport t) {
    String a = t.getLastServerResponse();
    return a == null ? "" : a.strip();
  }

  private static ObjectNode address(InternetAddress a) {
    ObjectNode o = Support.F.objectNode();
    o.put("address", a.getAddress());
    o.put("name", a.getPersonal());
    return o;
  }

  private static ArrayNode addresses(List<InternetAddress> as) {
    ArrayNode out = Support.F.arrayNode();
    as.forEach(a -> out.add(address(a)));
    return out;
  }
}
