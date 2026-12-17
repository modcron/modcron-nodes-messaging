// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

import com.modcron.kit.CallFailed;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitHttp;
import com.modcron.kit.KitRequest;
import com.modcron.kit.Why;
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
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Twilio Send: one SMS or WhatsApp message per Modcron message, through Twilio's web API. A Twilio
 * message is sent once: once it may have reached Twilio it is never sent again (the API has no way
 * to tell a repeat), so a lost answer is an error that says it may have been sent, to check before
 * sending it again. A 429 (Twilio took nothing) is waited out and tried again, only before anything
 * was accepted.
 */
@NodeType(
    id = "twilio-send",
    name = "Twilio Send",
    category = "messaging",
    icon = "message-circle",
    simulateSafe = true,
    description =
        "Sends one Twilio message (an SMS or a WhatsApp text) for each Modcron message through a Twilio account: To, and"
            + " From or a Messaging service, a Body (up to 1600 characters), up to 10 media URLs (one on"
            + " WhatsApp), and a Status callback URL Twilio calls as the Twilio message moves on (queued,"
            + " sent, delivered, failed). Each field may use {{path}}, so Twilio Check Signature's from"
            + " answers an incoming Twilio message. For WhatsApp, choose the channel and write plain"
            + " numbers: whatsapp: is put in front of them. The Twilio message's SID and status are"
            + " written to the result path: Twilio has taken the Twilio message (queued), which is not"
            + " yet delivered. Twilio Send never sends again once Twilio may have taken the Twilio"
            + " message: a lost answer goes to the error output saying it may have been sent and to"
            + " check before sending it again, and the flow decides. A 429 (too many requests) is"
            + " waited out and tried again, as nothing was sent. Anything Twilio refuses goes to the"
            + " error output in words, naming Twilio's error code and what it means (21211 invalid To"
            + " number, 21608 a trial account's unverified number, and so on). When simulated nothing is"
            + " sent: the result shows the request as it would be sent, with the secrets hidden."
            + Help.NOT_TRIED)
public class TwilioSend implements ProcessNode<TwilioSend.Config> {

  /** Where the result goes when no result path is set. */
  static final String RESULT_PATH = "payload.twilio";

  static final String SMS = "SMS";
  static final String WHATSAPP = "WhatsApp";

  /** The most characters Twilio takes in a Body. */
  static final int MOST_BODY = 1600;

  /** The most media URLs Twilio takes on one Twilio message. */
  static final int MOST_MEDIA = 10;

  /** The longest media or callback URL taken. */
  static final int MOST_URL = 2000;

  /** The most of Twilio's answer read (it is a few KiB). */
  static final long ANSWER_CAP = 1024L * 1024L;

  /** The time limit for Twilio's answer. Tests make it shorter. */
  static volatile Duration answerWithin = Duration.ofSeconds(60);

  private static final Pattern E164 = Pattern.compile("\\+[1-9][0-9]{6,14}");
  private static final Pattern SHORT_CODE = Pattern.compile("[0-9]{3,8}");
  private static final Pattern SENDER_NAME = Pattern.compile("(?=.*[A-Za-z])[A-Za-z0-9 ]{1,11}");
  private static final Pattern SERVICE = Pattern.compile("MG[0-9a-fA-F]{32}");

  public record Config(
      @Field(
              label = "Account",
              kind = FieldKind.SERVICE,
              serviceType = "twilio-account",
              required = true,
              help = Help.ACCOUNT)
          String account,
      @Field(
              label = "Channel",
              kind = FieldKind.SELECT,
              options = {SMS, WHATSAPP},
              defaultValue = "\"" + SMS + "\"",
              help =
                  "SMS, or WhatsApp: with WhatsApp, whatsapp: is put in front of To and From when it is"
                      + " not there, so write plain numbers such as +14155550100. WhatsApp needs a"
                      + " WhatsApp sender of the account (or Twilio's sandbox).")
          String channel,
      @Field(
              label = "To",
              templates = true,
              help =
                  "The recipient's phone number in international form: + and the country code, such as"
                      + " +14155550100. One recipient per Twilio message. Spaces, dashes and brackets are"
                      + " dropped. May use {{path}}, such as {{payload.twilio.from}} to answer a Twilio"
                      + " Check Signature message.")
          String to,
      @Field(
              label = "From",
              templates = true,
              help =
                  "Optional. A number of the account (+15005550006), a short code, or for SMS in some"
                      + " countries a sender name of up to 11 letters and digits. Give From or a"
                      + " Messaging service, not both; with neither, the account's Default sender is used."
                      + " May use {{path}}.")
          String from,
      @Field(
              label = "Messaging service",
              templates = true,
              help =
                  "Optional. The SID of a Twilio Messaging service (MG and 32 letters or digits), which"
                      + " chooses the sender from its pool. Give this or From, not both. May use {{path}}.")
          String messagingService,
      @Field(
              label = "Body",
              kind = FieldKind.MULTILINE,
              templates = true,
              help =
                  "The text, up to 1600 characters. Needed unless there is a media URL. Texts over 160"
                      + " characters (70 with non-Latin letters) are split into segments, which Twilio"
                      + " charges for each. May use {{path}}.")
          String body,
      @Field(
              label = "Media URLs",
              kind = FieldKind.LIST,
              templates = true,
              help =
                  "Optional. Addresses of files to send as a picture or file (MMS or WhatsApp media), one"
                      + " per line, each a public http or https address Twilio can fetch. At most 10; on"
                      + " WhatsApp one. Twilio fetches them: this node uploads nothing. Each may use"
                      + " {{path}}.")
          List<String> mediaUrls,
      @Field(
              label = "Status callback URL",
              templates = true,
              help =
                  "Optional. An http or https address Twilio calls each time the Twilio message's status"
                      + " changes (sent, delivered, failed...). To take those calls, point it at an HTTP In"
                      + " node and check them with Twilio Check Signature. May use {{path}}.")
          String statusCallback,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + RESULT_PATH + "\"",
              help =
                  "Where the result is written: the Twilio message's SID (sid) and status, and the To,"
                      + " From and number of segments Twilio gave. Must be under payload. When simulated,"
                      + " the request as it would be sent.")
          String resultPath) {}

  private volatile KitHttp keeper; // holds the plugin's shared connections while the node runs
  private volatile boolean alarmRaised;

  /** Holds a share of the plugin's HTTP connections, so a quiet node keeps its warm ones. */
  @Override
  public void start(NodeHost<Config> host) throws Exception {
    try {
      TwilioAccount a = account(host, host.config().account());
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
    if (Support.blank(c.to())) {
      problems.add(Problem.error("to", "Give the recipient's phone number in To."));
    }
    boolean media = c.mediaUrls() != null && c.mediaUrls().stream().anyMatch(s -> !Support.blank(s));
    if (Support.blank(c.body()) && !media) {
      problems.add(Problem.error("body", "Give a Body, or a media URL, to send."));
    }
    if (!Support.blank(c.from()) && !Support.blank(c.messagingService())
        && !c.from().contains("{{") && !c.messagingService().contains("{{")) {
      problems.add(Problem.error("messagingService", "Give From or a Messaging service, not both."));
    }
    if (!Support.blank(c.channel()) && !c.channel().equals(SMS) && !c.channel().equals(WHATSAPP)) {
      problems.add(Problem.error("channel", "SMS or WhatsApp."));
    }
    for (String f : List.of("to", "from", "messagingService", "body", "statusCallback")) {
      Support.checkTemplate(f, field(c, f), problems);
    }
    if (c.mediaUrls() != null) {
      for (String u : c.mediaUrls()) {
        Support.checkTemplate("mediaUrls", u, problems);
      }
    }
    if (!Support.blank(c.messagingService())
        && !c.messagingService().contains("{{")
        && !SERVICE.matcher(c.messagingService().strip()).matches()) {
      problems.add(Problem.error("messagingService", serviceWords(c.messagingService().strip())));
    }
    if (!Support.blank(c.body()) && !c.body().contains("{{") && c.body().codePointCount(0, c.body().length()) > MOST_BODY) {
      problems.add(Problem.error("body", "Twilio takes at most " + MOST_BODY + " characters in a Body."));
    }
    // a URL that is a {{path}} may come out empty, so only written ones are counted
    long written = media ? c.mediaUrls().stream().filter(s -> !Support.blank(s) && !s.contains("{{")).count() : 0;
    if (written > MOST_MEDIA) {
      problems.add(Problem.error("mediaUrls", "Twilio takes at most " + MOST_MEDIA + " media URLs on one Twilio message."));
    }
    if (WHATSAPP.equals(c.channel()) && written > 1) {
      problems.add(Problem.error("mediaUrls", "WhatsApp takes one media URL on a Twilio message."));
    }
    Support.checkResultPath(c.resultPath(), problems);
    return problems;
  }

  private static String field(Config c, String f) {
    return switch (f) {
      case "to" -> c.to();
      case "from" -> c.from();
      case "messagingService" -> c.messagingService();
      case "body" -> c.body();
      default -> c.statusCallback();
    };
  }

  private static String serviceWords(String id) {
    return "'" + Support.cut(id, 40) + "' is not a Messaging service SID: it is MG and 32 letters or digits.";
  }

  // ---------------------------------------------------------------- a message

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    TwilioAccount account = account(host, c.account());
    String[] login = account.login(c.account());
    Request r = request(in, c, account);
    String address = account.server() + path(account);
    ObjectNode result = Support.F.objectNode();
    if (host.simulating()) {
      result.put("simulated", true);
      result.put("method", "POST");
      result.put("address", address);
      result.putObject("headers").put("Authorization", "Basic ••••••••").put("Content-Type", FORM);
      ObjectNode form = result.putObject("form");
      for (String[] f : r.fields()) {
        if (f[0].equals("MediaUrl")) {
          ((ArrayNode) (form.has("MediaUrl") ? form.get("MediaUrl") : form.putArray("MediaUrl"))).add(f[1]);
        } else {
          form.put(f[0], f[1]);
        }
      }
      host.log()
          .info(
              "Simulated: would send a Twilio message to "
                  + r.to()
                  + " through Twilio ("
                  + account.server()
                  + "); nothing was sent");
      return Outputs.to("out", Support.write(in, c.resultPath(), RESULT_PATH, result));
    }
    JsonNode twilio = send(host, account, login, r);
    result.put("sid", twilio.path("sid").asString());
    result.put("status", twilio.path("status").asString(""));
    for (String[] f : new String[][] {{"to", "to"}, {"from", "from"}, {"messagingServiceSid", "messagingServiceSid"}}) {
      String src = f[0].equals("messagingServiceSid") ? "messaging_service_sid" : f[0];
      if (twilio.path(src).isString()) {
        result.put(f[1], twilio.path(src).asString());
      }
    }
    String segments = twilio.path("num_segments").asString("");
    if (segments.matches("[0-9]{1,6}")) {
      result.put("numSegments", Integer.parseInt(segments));
    }
    if (alarmRaised) {
      alarmRaised = false;
      host.clearAlarm(); // Twilio took the sign-in after all
    }
    return Outputs.to("out", Support.write(in, c.resultPath(), RESULT_PATH, result));
  }

  static final String FORM = "application/x-www-form-urlencoded";

  static String path(TwilioAccount a) {
    return "/2010-04-01/Accounts/" + a.sid() + "/Messages.json";
  }

  /** The account a node names, as its settings are now (a changed token is seen at once). */
  static TwilioAccount account(NodeHost<?> host, String service) throws NodeError {
    if (Support.blank(service)) {
      throw new NodeError("Choose a Twilio account service");
    }
    TwilioAccount a = host.service(service, TwilioAccount.class);
    if (a == null) {
      throw new NodeError("There is no Twilio account service named '" + service + "'");
    }
    return a;
  }

  private static KitHttp client(NodeHost<?> host, TwilioAccount a, String service, int tries) throws NodeError {
    String[] login = a.login(service);
    KitHttp.Builder kit;
    try {
      kit = KitHttp.of(host, a.server());
    } catch (IllegalArgumentException e) {
      throw new NodeError("The API server of the Twilio account service: " + Why.of(e));
    }
    String basic = TwilioAccount.basic(login);
    return kit.service("Twilio")
        .secretHeader("Authorization", basic)
        .secret(login[1])
        .secret(basic.substring("Basic ".length()))
        .maxTries(tries)
        .timeout(answerWithin)
        .answerCap(ANSWER_CAP)
        .errorWords(Words::of)
        .build();
  }

  // ---------------------------------------------------------------- the Twilio message

  /** What is sent: the form fields in order, checked; nothing is sent here. */
  record Request(String to, List<String[]> fields) {
    byte[] encoded() {
      StringBuilder b = new StringBuilder();
      for (String[] f : fields) {
        if (!b.isEmpty()) {
          b.append('&');
        }
        b.append(URLEncoder.encode(f[0], StandardCharsets.UTF_8)).append('=').append(URLEncoder.encode(f[1], StandardCharsets.UTF_8));
      }
      return b.toString().getBytes(StandardCharsets.UTF_8);
    }
  }

  /** The request from the config and the Modcron message, checked. */
  static Request request(Message in, Config c, TwilioAccount account) throws NodeError {
    boolean whatsapp = WHATSAPP.equals(c.channel() == null ? "" : c.channel().strip());
    String to = number(Support.text(c.to(), in), "To", whatsapp, false);
    String from = Support.text(c.from(), in);
    String service = Support.text(c.messagingService(), in);
    if (!from.isEmpty() && !service.isEmpty()) {
      throw new NodeError("Give From or a Messaging service, not both (From is '" + Support.cut(from, 40) + "' and the Messaging service is set)");
    }
    if (from.isEmpty() && service.isEmpty() && !Support.blank(account.defaultFrom())) {
      from = account.defaultFrom().strip();
    }
    if (from.isEmpty() && service.isEmpty()) {
      throw new NodeError("There is no sender: give a From or a Messaging service, or the account a Default sender");
    }
    if (!service.isEmpty() && !SERVICE.matcher(service).matches()) {
      throw new NodeError("The Messaging service " + serviceWords(service));
    }
    if (!from.isEmpty()) {
      from = number(from, "From", whatsapp, true);
    }
    String body = Support.render(c.body(), in);
    if (body.codePointCount(0, body.length()) > MOST_BODY) {
      throw new NodeError(
          "The Body has " + body.codePointCount(0, body.length()) + " characters; Twilio takes at most " + MOST_BODY + "; nothing was sent");
    }
    List<String> media = new ArrayList<>();
    if (c.mediaUrls() != null) {
      for (String raw : c.mediaUrls()) {
        String u = Support.text(raw, in);
        if (!u.isEmpty()) {
          media.add(url(u, "A media URL"));
        }
      }
    }
    if (media.size() > MOST_MEDIA) {
      throw new NodeError("There are " + media.size() + " media URLs; Twilio takes at most " + MOST_MEDIA + " on one Twilio message");
    }
    if (whatsapp && media.size() > 1) {
      throw new NodeError("There are " + media.size() + " media URLs; WhatsApp takes one on a Twilio message");
    }
    if (body.isBlank() && media.isEmpty()) {
      throw new NodeError("There is nothing to send: the Body is empty and there is no media URL");
    }
    String callback = Support.text(c.statusCallback(), in);
    if (!callback.isEmpty()) {
      callback = url(callback, "The Status callback URL");
    }
    List<String[]> fields = new ArrayList<>();
    fields.add(new String[] {"To", to});
    if (!from.isEmpty()) {
      fields.add(new String[] {"From", from});
    } else {
      fields.add(new String[] {"MessagingServiceSid", service});
    }
    if (!body.isBlank()) {
      fields.add(new String[] {"Body", body});
    }
    for (String m : media) {
      fields.add(new String[] {"MediaUrl", m});
    }
    if (!callback.isEmpty()) {
      fields.add(new String[] {"StatusCallback", callback});
    }
    return new Request(to, fields);
  }

  /** A phone number as Twilio takes it, with whatsapp: for the WhatsApp channel; refused in words. */
  static String number(String given, String what, boolean whatsapp, boolean sender) throws NodeError {
    if (given.isEmpty()) {
      throw new NodeError("There is no " + what + (what.equals("To") ? " (the recipient's phone number)" : ""));
    }
    String rest = given;
    boolean prefixed = rest.regionMatches(true, 0, "whatsapp:", 0, 9);
    if (prefixed) {
      rest = rest.substring(9).strip();
    }
    if (prefixed && !whatsapp) {
      throw new NodeError(what + " '" + Support.cut(given, 40) + "' starts with whatsapp: but the Channel is SMS: choose the WhatsApp channel");
    }
    String digits = rest.replaceAll("[ ()\\-.]", "");
    boolean ok;
    if (E164.matcher(digits).matches()) {
      rest = digits;
      ok = true;
    } else if (sender && !whatsapp && SHORT_CODE.matcher(digits).matches()) {
      rest = digits;
      ok = true;
    } else if (sender && !whatsapp && SENDER_NAME.matcher(rest).matches()) {
      ok = true;
    } else {
      ok = false;
    }
    if (!ok) {
      throw new NodeError(
          what + " '" + Support.cut(given, 40) + "' is not a phone number in international form: + and the country code, such as +14155550100"
              + (sender && !whatsapp ? " (a From may also be a short code or a sender name of up to 11 letters and digits)" : ""));
    }
    return whatsapp ? "whatsapp:" + rest : rest;
  }

  private static String url(String u, String what) throws NodeError {
    if (u.length() > MOST_URL) {
      throw new NodeError(what + " is " + u.length() + " characters; at most " + MOST_URL + " are taken");
    }
    try {
      URI uri = URI.create(u);
      String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
      if ((scheme.equals("http") || scheme.equals("https")) && uri.getHost() != null) {
        return u;
      }
    } catch (IllegalArgumentException e) {
      // said below
    }
    throw new NodeError(what + " '" + Support.cut(u, 60) + "' is not an http or https address");
  }

  // ---------------------------------------------------------------- sending

  /** What a lost or unreadable answer means once the Twilio message may have reached Twilio. */
  static final String MAY_HAVE_BEEN_SENT =
      ". The Twilio message may have been sent: check the Messaging logs in the Twilio Console (or the"
          + " recipient's phone) before sending it again; it was not sent again, as that is not safe to repeat";

  /**
   * Sends the Twilio message once; returns Twilio's answer. Only a 429 (Twilio took nothing) or a
   * connection never made is tried again, by the kit.
   */
  private JsonNode send(NodeHost<Config> host, TwilioAccount account, String[] login, Request r) throws NodeError {
    byte[] form = r.encoded();
    try (KitHttp http = client(host, account, host.config().account(), KitHttp.MAX_TRIES);
        KitAnswer a =
            http.send(KitRequest.post(path(account)).header("Accept", "application/json").body(form, FORM))) {
      if (a.status() / 100 != 2) {
        throw new NodeError(
            http.scrub(
                "Twilio answered " + a.status() + ", which is not the 201 Created it gives for a Twilio message it took"
                    + MAY_HAVE_BEEN_SENT));
      }
      JsonNode j = a.json();
      if (!j.isObject() || !j.path("sid").isString() || j.path("sid").asString().isBlank()) {
        throw new NodeError(
            CallFailed.sentWords("The Twilio message request", "Twilio's answer has no message SID").replace("; check before sending it again", "")
                + MAY_HAVE_BEEN_SENT);
      }
      return j;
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
      case SIGN_IN_REFUSED, REFUSED -> {
        if (Words.accountRefused(f.status(), f.answer())) {
          alarmRaised = true;
          host.alarm(what);
        }
        return new NodeError(what + "; nothing was sent", f);
      }
      case UNREACHABLE, THROTTLED, TOO_LARGE, NOT_JSON, NOT_ON_SERVICE -> {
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
