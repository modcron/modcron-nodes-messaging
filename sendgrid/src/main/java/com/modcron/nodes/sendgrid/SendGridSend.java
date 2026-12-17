// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

import com.modcron.kit.CallFailed;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitHttp;
import com.modcron.kit.KitRequest;
import com.modcron.kit.Why;
import com.modcron.node.Attachment;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.Path;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * SendGrid Send: one email per Modcron message, through SendGrid's web API. An email is sent once:
 * once it may have reached SendGrid it is never sent again (the API has no way to tell a repeat), so
 * a lost answer is an error that says it may have been sent, to check before sending it again. A 429
 * (SendGrid took nothing) is waited out and tried again, only before anything was accepted.
 */
@NodeType(
    id = "sendgrid-send",
    name = "SendGrid Send",
    category = "messaging",
    icon = "mail-forward",
    simulateSafe = true,
    description =
        "Sends one email for each Modcron message through a SendGrid account, as Send Email does"
            + " through SMTP: To, Cc and Bcc, a subject, a text and/or an HTML body, attachments from"
            + " the Modcron message, From and Reply-To, and header fields of your own. Each field may"
            + " use {{path}}. It also takes a dynamic template (its id and the data for it),"
            + " categories, and a time to send at (up to 72 hours ahead). Attachments are streamed"
            + " into the request as they are sent, so a large one costs no more working memory than a"
            + " small one; an email over Largest email is refused before anything is sent. SendGrid's"
            + " X-Message-Id is written to the result path as messageId: SendGrid has taken the email"
            + " (accepted), which is not yet delivered. SendGrid Send never sends again once SendGrid"
            + " may have taken the email: a lost answer goes to the error output saying it may have"
            + " been sent and to check before sending it again, and the flow decides. A 429 (too"
            + " many requests) is waited out as SendGrid asks and tried again, as nothing was sent."
            + " Anything SendGrid refuses goes to the error output in words, field by field. When"
            + " simulated nothing is sent: the result shows the request as it would be sent, with the"
            + " API key hidden."
            + Help.NOT_TRIED)
public class SendGridSend implements ProcessNode<SendGridSend.Config> {

  /** Where the result goes when no result path is set (Send Email's, so one can replace the other). */
  static final String RESULT_PATH = "payload.email";

  /** The largest Largest email, in MiB: SendGrid takes 30 MB in all. */
  static final int MOST_MIB = 30;

  /** The most recipients of one email (To, Cc and Bcc together). */
  static final int MOST_RECIPIENTS = 1000;

  /** The most categories SendGrid takes on one email. */
  static final int MOST_CATEGORIES = 10;

  /** How far ahead SendGrid can send later. */
  static final Duration MOST_AHEAD = Duration.ofHours(72);

  /** The time limit for SendGrid's answer: an upload of 30 MB is part of it. Tests make it shorter. */
  static volatile Duration answerWithin = Duration.ofMinutes(2);

  /** Header fields SendGrid or the node sets itself. */
  static final Set<String> OWN_HEADERS =
      Set.of(
          "from", "sender", "to", "cc", "bcc", "reply-to", "subject", "date", "message-id",
          "mime-version", "content-type", "content-transfer-encoding", "content-disposition",
          "content-id", "x-sg-id", "x-sg-eid", "received", "dkim-signature");

  private static final Pattern TEMPLATE = Pattern.compile("d-[0-9a-fA-F]{32}");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  public record Config(
      @Field(
              label = "Account",
              kind = FieldKind.SERVICE,
              serviceType = "sendgrid-account",
              required = true,
              help = Help.ACCOUNT)
          String account,
      @Field(
              label = "To",
              templates = true,
              help =
                  "The recipients: addresses separated by commas, such as ada@example.com, Bob"
                      + " <bob@example.com>; or a {{path}} to a list of them, or to Mail In's"
                      + " {address, name}, such as {{payload.from}} to answer a mail. At most 1000"
                      + " recipients in To, Cc and Bcc together, each address once.")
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
              help =
                  "The subject. Line breaks become spaces. Needed unless a dynamic template holds"
                      + " the subject. May use {{path}}.")
          String subject,
      @Field(
              label = "Text",
              kind = FieldKind.MULTILINE,
              templates = true,
              help =
                  "The text of the email (text/plain). Give this, HTML or both: with both, mail"
                      + " programs show the HTML and fall back to the text. Not needed with a dynamic"
                      + " template. May use {{path}}.")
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
              help =
                  "On: every attachment of the Modcron message is attached (Attachments is then not"
                      + " used).")
          Boolean allAttachments,
      @Field(
              label = "From",
              templates = true,
              help =
                  "Optional. The address to send from, such as Ada <ada@example.com>. Empty: the"
                      + " account's default sender. SendGrid sends only from a verified sender or"
                      + " domain. May use {{path}}.")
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
                      + " List-Unsubscribe. The fields the node or SendGrid sets itself (From, To,"
                      + " Subject, Message-ID, Content-Type and the like) cannot be set here.")
          List<HeaderRow> headers,
      @Field(
              label = "Template ID",
              templates = true,
              help =
                  "Optional. The id of a SendGrid dynamic template, such as"
                      + " d-0123456789abcdef0123456789abcdef (from SendGrid's Dynamic Templates"
                      + " page). The template then gives the content, and the subject unless one is"
                      + " given here. May use {{path}}.")
          String templateId,
      @Field(
              label = "Template data",
              kind = FieldKind.MULTILINE,
              help =
                  "Optional. The values the dynamic template uses: either a JSON object written here"
                      + " (starting with {), used as it is, or a path to one in the Modcron message,"
                      + " such as payload.order, where it may be an object or a JSON text. Build it"
                      + " with a node before this one when it has to hold values, so a quote in a"
                      + " value cannot break it.")
          String templateData,
      @Field(
              label = "Categories",
              kind = FieldKind.LIST,
              help =
                  "Optional. Up to 10 categories, one per line, which SendGrid's statistics group"
                      + " emails by. Each at most 255 characters, no comma.")
          List<String> categories,
      @Field(
              label = "Send at",
              templates = true,
              help =
                  "Optional. When SendGrid should send the email: a date and time with its offset,"
                      + " such as 2026-12-24T08:00:00+01:00 or ...Z, or Unix seconds. Not in the"
                      + " past and at most 72 hours ahead. Empty sends at once. A scheduled email"
                      + " can be cancelled in SendGrid only with a batch id, which this node does"
                      + " not use. May use {{path}}.")
          String sendAt,
      @Field(
              label = "Largest email (MiB)",
              kind = FieldKind.NUMBER,
              defaultValue = "25",
              help =
                  "The largest email sent, with its attachments as they are written in the request"
                      + " (base64: about a third larger than the files): 1 to 30 MiB. A larger one is"
                      + " refused in words before anything is sent. SendGrid itself takes 30 MB.")
          Integer largestEmailMib,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + RESULT_PATH + "\"",
              help =
                  "Where the result is written: the X-Message-Id SendGrid gave (messageId) and the"
                      + " size of the request. Must be under payload. When simulated, the request as"
                      + " it would be sent.")
          String resultPath) {}

  /** One header field of the user's own. */
  public record HeaderRow(
      @Field(label = "Name", help = "The field's name, such as In-Reply-To.") String name,
      @Field(label = "Value", templates = true, help = "Its value. May use {{path}}.") String value) {}

  private volatile KitHttp keeper; // holds the plugin's shared connections while the node runs
  private volatile boolean alarmRaised;

  /** Holds a share of the plugin's HTTP connections, so a quiet node keeps its warm ones. */
  @Override
  public void start(NodeHost<Config> host) throws Exception {
    try {
      SendGridAccount a = account(host, host.config().account());
      keeper = client(host, a, host.config().account(), 1);
    } catch (NodeError | IllegalArgumentException e) {
      // each Modcron message says so itself; the alarm tells the person now
      host.alarm(Why.of(e));
      host.log().error(Why.of(e));
      alarmRaised = true;
    }
  }

  @Override
  public void stop(NodeHost<Config> host) {
    KitHttp k = keeper;
    if (k != null) {
      k.close();
    }
  }

  // ---------------------------------------------------------------- the config

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    boolean templated = !Support.blank(c.templateId());
    if (Support.blank(c.to()) && Support.blank(c.cc()) && Support.blank(c.bcc())) {
      problems.add(Problem.error("to", "Give at least one recipient in To, Cc or Bcc."));
    }
    if (!templated
        && Support.blank(c.text())
        && Support.blank(c.html())
        && (c.attachments() == null || c.attachments().isEmpty())
        && !Boolean.TRUE.equals(c.allAttachments())) {
      problems.add(Problem.error("text", "Give the text, the HTML or an attachment to send, or a Template ID."));
    }
    if (!templated && Support.blank(c.subject())) {
      problems.add(Problem.error("subject", "Give the subject, or a Template ID of a template that holds it."));
    }
    for (String f : List.of("to", "cc", "bcc", "subject", "text", "html", "from", "replyTo", "templateId", "sendAt")) {
      Support.checkTemplate(f, field(c, f), problems);
    }
    if (templated && !c.templateId().contains("{{") && !TEMPLATE.matcher(c.templateId().strip()).matches()) {
      problems.add(Problem.error("templateId", templateWords(c.templateId().strip())));
    }
    if (!Support.blank(c.templateData())) {
      String f = c.templateData().strip();
      if (f.startsWith("{")) {
        try {
          if (!JSON.readTree(f).isObject()) {
            problems.add(Problem.error("templateData", "Template data must be a JSON object."));
          }
        } catch (RuntimeException e) {
          problems.add(Problem.error("templateData", "Not valid JSON."));
        }
      } else if (!Path.isValid(f)) {
        problems.add(Problem.error("templateData", "Neither a JSON object (starting with {) nor a valid path."));
      }
      if (!templated) {
        problems.add(Problem.error("templateId", "Template data needs a Template ID."));
      }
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
    String why = categoriesProblem(c.categories());
    if (why != null) {
      problems.add(Problem.error("categories", why));
    }
    Integer mib = c.largestEmailMib();
    if (mib != null && (mib < 1 || mib > MOST_MIB)) {
      problems.add(Problem.error("largestEmailMib", "From 1 to " + MOST_MIB + " MiB."));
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
      case "templateId" -> c.templateId();
      case "sendAt" -> c.sendAt();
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
    if (OWN_HEADERS.contains(n.toLowerCase(Locale.ROOT))) {
      return n + " is set by the node or SendGrid itself: use its own field";
    }
    return null;
  }

  static String categoriesProblem(List<String> categories) {
    if (categories == null) {
      return null;
    }
    List<String> given = categories.stream().filter(s -> !Support.blank(s)).map(String::strip).toList();
    if (given.size() > MOST_CATEGORIES) {
      return "SendGrid takes at most " + MOST_CATEGORIES + " categories on an email, not " + given.size() + ".";
    }
    for (String s : given) {
      if (s.length() > 255) {
        return "A category is at most 255 characters: '" + Support.cut(s, 40) + "' has " + s.length() + ".";
      }
      if (s.contains(",")) {
        return "A category has no comma in it: '" + Support.cut(s, 40) + "'.";
      }
    }
    return null;
  }

  private static String templateWords(String id) {
    return "'" + Support.cut(id, 40) + "' is not a dynamic template's id: it is d- and 32 letters or digits,"
        + " such as d-0123456789abcdef0123456789abcdef (a legacy template's id is not taken).";
  }

  static long largest(Config c) {
    int mib = c.largestEmailMib() == null ? 25 : c.largestEmailMib();
    return Math.max(1, Math.min(MOST_MIB, mib)) * Support.MIB;
  }

  // ---------------------------------------------------------------- a message

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    SendGridAccount account = account(host, c.account());
    String key = key(account, c.account());
    Mail mail = mail(in, c, account, host.now());
    Mail.Body body = mail.body();
    long size = body.length();
    long limit = largest(c);
    if (size > limit) {
      throw new NodeError(
          "The email is "
              + Support.mib(size)
              + " as it would be sent (attachments as base64), larger than Largest email ("
              + Support.mib(limit)
              + "); nothing was sent");
    }
    ObjectNode r = Support.F.objectNode();
    if (host.simulating()) {
      r.put("simulated", true);
      r.put("method", "POST");
      r.put("address", account.server() + SEND);
      ObjectNode h = r.putObject("headers");
      h.put("Authorization", "Bearer " + masked(key));
      h.put("Content-Type", "application/json");
      r.set("body", mail.shown());
      r.put("size", size);
      host.log()
          .info(
              "Simulated: would send the email '"
                  + Support.cut(mail.subject(), 60)
                  + "' to "
                  + Support.count(mail.recipients().size(), "recipient")
                  + " through SendGrid ("
                  + account.server()
                  + "); nothing was sent");
      return Outputs.to("out", Support.write(in, c.resultPath(), r));
    }
    String id = send(host, account, key, body, size);
    r.put("messageId", id);
    r.put("size", size);
    if (alarmRaised) {
      alarmRaised = false;
      host.clearAlarm(); // SendGrid took the key after all
    }
    return Outputs.to("out", Support.write(in, c.resultPath(), r));
  }

  static final String SEND = "/v3/mail/send";

  /** The key as it is shown: its first three characters ("SG.") and nothing more. */
  static String masked(String key) {
    return (key.startsWith("SG.") ? "SG." : "") + "••••••••";
  }

  /** The account a node names, as its settings are now (a changed key is seen at once). */
  static SendGridAccount account(NodeHost<?> host, String service) throws NodeError {
    if (Support.blank(service)) {
      throw new NodeError("Choose a SendGrid account service");
    }
    SendGridAccount a = host.service(service, SendGridAccount.class);
    if (a == null) {
      throw new NodeError("There is no SendGrid account service named '" + service + "'");
    }
    return a;
  }

  /** The account's API key, checked for its shape; never the key itself in a refusal. */
  static String key(SendGridAccount a, String service) throws NodeError {
    String k = a.key();
    if (k.isEmpty()) {
      throw new NodeError("The SendGrid account service '" + service + "' has no API key");
    }
    if (!k.startsWith("SG.") || !k.matches("[A-Za-z0-9._-]{10,300}")) {
      throw new NodeError(
          "The API key of the SendGrid account service '"
              + service
              + "' is not one SendGrid gives (it starts with SG. and holds only letters, digits,"
              + " dots, dashes and underscores): create a key in SendGrid under Settings, API Keys");
    }
    return k;
  }

  private static KitHttp client(NodeHost<?> host, SendGridAccount a, String service, int tries)
      throws NodeError {
    String key = key(a, service);
    KitHttp.Builder kit;
    try {
      kit = KitHttp.of(host, a.server());
    } catch (IllegalArgumentException e) {
      throw new NodeError("The API server of the SendGrid account service: " + Why.of(e));
    }
    return kit.service("SendGrid")
        .secretHeader("Authorization", "Bearer " + key)
        .secret(key)
        .maxTries(tries)
        .timeout(answerWithin)
        .errorWords(Words::of)
        .build();
  }

  // ---------------------------------------------------------------- the email

  /** The email from the config and the Modcron message, checked; nothing is sent here. */
  static Mail mail(Message in, Config c, SendGridAccount account, Instant now) throws NodeError {
    List<Addresses.Address> to = Addresses.parse(Support.text(c.to(), in), "To");
    List<Addresses.Address> cc = Addresses.parse(Support.text(c.cc(), in), "Cc");
    List<Addresses.Address> bcc = Addresses.parse(Support.text(c.bcc(), in), "Bcc");
    int count = to.size() + cc.size() + bcc.size();
    if (count == 0) {
      throw new NodeError("There is no recipient: To, Cc and Bcc are all empty");
    }
    if (count > MOST_RECIPIENTS) {
      throw new NodeError(
          "The email has " + count + " recipients; SendGrid takes at most " + MOST_RECIPIENTS + " on one email");
    }
    // SendGrid refuses an address that appears twice on one email
    Set<String> seen = new HashSet<>();
    for (var group : List.of(List.of("To", to), List.of("Cc", cc), List.of("Bcc", bcc))) {
      @SuppressWarnings("unchecked")
      List<Addresses.Address> as = (List<Addresses.Address>) group.get(1);
      for (Addresses.Address a : as) {
        if (!seen.add(a.email().toLowerCase(Locale.ROOT))) {
          throw new NodeError(
              a.email() + " is given more than once among To, Cc and Bcc (in " + group.get(0)
                  + "); SendGrid takes each address once on an email");
        }
      }
    }
    Addresses.Address from = from(Support.text(c.from(), in), account);
    List<Addresses.Address> replyTo = Addresses.parse(Support.text(c.replyTo(), in), "Reply-To");
    String subject = Support.text(c.subject(), in).replaceAll("\\s*[\\r\\n]+\\s*", " ");
    String text = Support.render(c.text(), in);
    String html = Support.render(c.html(), in);
    String templateId = Support.text(c.templateId(), in);
    if (!templateId.isEmpty() && !TEMPLATE.matcher(templateId).matches()) {
      throw new NodeError("The Template ID " + templateWords(templateId));
    }
    JsonNode data = templateData(c.templateData(), in);
    if (data != null && templateId.isEmpty()) {
      throw new NodeError("There is Template data but no Template ID");
    }
    List<String> categories = new ArrayList<>(new LinkedHashSet<>(
        (c.categories() == null ? List.<String>of() : c.categories()).stream()
            .filter(s -> !Support.blank(s)).map(String::strip).toList()));
    String why = categoriesProblem(categories);
    if (why != null) {
      throw new NodeError(why.replaceFirst("\\.$", ""));
    }
    Long sendAt = sendAt(Support.text(c.sendAt(), in), now);
    List<String[]> headers = new ArrayList<>();
    if (c.headers() != null) {
      int n = 0;
      for (HeaderRow h : c.headers()) {
        n++;
        String bad = h == null ? "is empty" : headerNameProblem(h.name());
        if (bad != null) {
          throw new NodeError("Header field " + n + " " + bad);
        }
        String v = Support.text(h.value(), in);
        if (v.indexOf('\r') >= 0 || v.indexOf('\n') >= 0) {
          throw new NodeError(
              "The value of the header field " + h.name().strip()
                  + " has a line break; a header field's value is one line");
        }
        if (!v.isEmpty()) {
          headers.add(new String[] {h.name().strip(), v});
        }
      }
    }
    List<Attachment> atts = attachments(in, c);
    if (templateId.isEmpty()) {
      if (subject.isEmpty()) {
        throw new NodeError("There is no subject: Subject is empty and there is no Template ID");
      }
      if (text.isBlank() && html.isBlank() && atts.isEmpty()) {
        throw new NodeError("There is nothing to send: the text and the HTML are empty, and nothing is attached");
      }
    }
    for (Attachment a : atts) {
      if (a.size() <= 0) {
        throw new NodeError("The attachment '" + a.name() + "' is empty: SendGrid does not take an empty file");
      }
    }
    if (text.isBlank() && html.isBlank() && !atts.isEmpty() && templateId.isEmpty()) {
      // SendGrid wants content; attachments alone are not an email body
      throw new NodeError("SendGrid needs a text or an HTML body (or a Template ID) as well as the attachments");
    }
    return new Mail(from, to, cc, bcc, replyTo, subject, text, html, templateId, data, categories, sendAt, headers, atts);
  }

  private static Addresses.Address from(String given, SendGridAccount account) throws NodeError {
    if (!given.isEmpty()) {
      List<Addresses.Address> f = Addresses.parse(given, "From");
      if (f.size() != 1) {
        throw new NodeError("From is one address, not " + f.size());
      }
      return f.getFirst();
    }
    if (Support.blank(account.fromAddress())) {
      throw new NodeError(
          "There is no address to send from: give the account a Default sender, or the node a From");
    }
    return Addresses.one(account.fromAddress(), account.fromName(), "The account's Default sender");
  }

  /** The dynamic template's data: a JSON object written in the field, or one at a path; null for none. */
  static JsonNode templateData(String field, Message in) throws NodeError {
    if (Support.blank(field)) {
      return null;
    }
    String f = field.strip();
    JsonNode v;
    if (f.startsWith("{")) {
      v = parse(f, "The template data in the field");
    } else {
      Path path;
      try {
        path = Path.parse(f);
      } catch (IllegalArgumentException e) {
        throw new NodeError("Template data is neither a JSON object nor a path: " + Why.of(e), e);
      }
      v = path.read(in);
      if (v == null || v.isNull()) {
        return null;
      }
      if (v.isString()) {
        v = parse(v.asString(), "The template data at " + f);
      }
    }
    if (!v.isObject()) {
      throw new NodeError("The template data must be a JSON object, not " + v.getNodeType().name().toLowerCase(Locale.ROOT));
    }
    return v;
  }

  private static JsonNode parse(String json, String what) throws NodeError {
    try {
      return JSON.readTree(json);
    } catch (RuntimeException e) {
      throw new NodeError(what + " is not valid JSON");
    }
  }

  /** The time to send at, in Unix seconds, or null for at once. */
  static Long sendAt(String given, Instant now) throws NodeError {
    if (given.isEmpty()) {
      return null;
    }
    long at;
    if (given.matches("\\d{1,12}")) {
      at = Long.parseLong(given);
    } else {
      try {
        at = OffsetDateTime.parse(given).toEpochSecond();
      } catch (DateTimeParseException e) {
        throw new NodeError(
            "Send at '" + Support.cut(given, 40)
                + "' is neither Unix seconds nor a date and time with its offset, such as 2026-12-24T08:00:00+01:00");
      }
    }
    if (at < now.getEpochSecond()) {
      throw new NodeError("Send at '" + Support.cut(given, 40) + "' is in the past: leave it empty to send now");
    }
    if (at > now.plus(MOST_AHEAD).getEpochSecond()) {
      throw new NodeError(
          "Send at '" + Support.cut(given, 40) + "' is more than 72 hours ahead, which SendGrid does not take");
    }
    return at;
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

  /** What a lost or unreadable answer means once the email may have reached SendGrid. */
  static final String MAY_HAVE_BEEN_SENT =
      ". The email may have been sent: check SendGrid's Email Activity (or the recipients' mailboxes)"
          + " before sending it again; it was not sent again, as that is not safe to repeat";

  /**
   * Sends the email once; returns SendGrid's X-Message-Id. Only a 429 (SendGrid took nothing) or a
   * connection never made is tried again, by the kit.
   */
  private String send(NodeHost<Config> host, SendGridAccount account, String key, Mail.Body body, long size)
      throws NodeError {
    try (KitHttp http = client(host, account, host.config().account(), KitHttp.MAX_TRIES);
        KitAnswer a =
            http.send(
                KitRequest.post(SEND)
                    .header("Accept", "application/json")
                    .body(body::open, size, "application/json"))) {
      if (a.status() / 100 != 2) {
        throw new NodeError(
            http.scrub("SendGrid answered " + a.status() + ", which is not the 202 Accepted it gives for an email it took"
                + MAY_HAVE_BEEN_SENT));
      }
      String id = a.header("x-message-id");
      return id == null ? "" : id.strip();
    } catch (CallFailed f) {
      throw failure(host, f);
    }
  }

  /** A failed call in words, saying whether anything was sent. */
  private NodeError failure(NodeHost<Config> host, CallFailed f) {
    String what = f.getMessage();
    if (f.mayHaveBeenCarriedOut()) {
      // the kit's own closing words are said once, in ours
      String said = withoutTail(what).replace("; check before sending it again", "");
      return new NodeError(said + MAY_HAVE_BEEN_SENT, f);
    }
    switch (f.kind()) {
      case SIGN_IN_REFUSED -> {
        if (f.status() == 401 || !Words.senderNotVerified(f.answer())) {
          alarmRaised = true;
          host.alarm(what);
        }
        return new NodeError(what + "; nothing was sent", f);
      }
      case REFUSED, UNREACHABLE, THROTTLED, TOO_LARGE, NOT_JSON, NOT_ON_SERVICE -> {
        return new NodeError(what + "; nothing was sent", f);
      }
      default -> {
        return new NodeError(what, f);
      }
    }
  }

  private static String withoutTail(String what) {
    int i = what.indexOf(KitHttp.NOT_REPEATED);
    return i >= 0 ? what.substring(0, i) : what;
  }
}
