// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

import com.modcron.kit.Why;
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
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Twilio Check Signature: for a request Twilio made to a standard HTTP In node. It checks the
 * {@code X-Twilio-Signature} header against the account's Auth token, and puts what Twilio sent (an
 * incoming SMS or WhatsApp message, or a status callback) into the result path in a shape of its
 * own. A valid one leaves by {@code out}; one that is not leaves by {@code refused}, with the reason
 * in words. This node opens no listener of its own.
 */
@NodeType(
    id = "twilio-check-signature",
    name = "Twilio Check Signature",
    category = "messaging",
    icon = "shield-check",
    outputs = {"out", "refused"},
    simulateSafe = true,
    description =
        "Checks that a request came from Twilio, for a flow that begins with an HTTP In node Twilio is"
            + " pointed at (Twilio Console: the number's or the Messaging service's webhook, or a Twilio"
            + " message's Status callback URL). It opens no listener of its own. It computes Twilio's"
            + " signature (HMAC-SHA1 over the URL Twilio called and the form fields, with the account's"
            + " Auth token) and compares it with the X-Twilio-Signature header. A valid request goes to"
            + " out with what Twilio sent written to the result path: the Twilio message's SID, From, To,"
            + " Body, media, WhatsApp profile name and number, and a status callback's status and error"
            + " code, with every field Twilio sent under params. An invalid one goes to refused with the"
            + " reason in words: no header, a signature that does not match (with what to check), or a"
            + " body that is not Twilio's form. The URL must be the one Twilio calls, exactly: behind a"
            + " proxy, write it in the URL field. Twilio's signature has no time in it, so a request that"
            + " was recorded can be played again: use the Twilio message's SID to ignore one you have"
            + " seen. Checking changes nothing outside Modcron, so it works the same when simulated."
            + Help.NOT_TRIED)
public class TwilioCheckSignature implements ProcessNode<TwilioCheckSignature.Config> {

  static final String RESULT_PATH = "payload.twilio";
  static final String URL = "{{payload.url}}";
  static final String SIGNATURE = "{{payload.headers.x-twilio-signature}}";
  static final String BODY = "payload.body";

  /** How many refusals are written to the node log one by one; after that every 100th. */
  static final int LOGGED = 5;

  public record Config(
      @Field(
              label = "Account",
              kind = FieldKind.SERVICE,
              serviceType = "twilio-account",
              required = true,
              help =
                  Help.ACCOUNT
                      + " Its Auth token must be filled in: Twilio signs webhooks with the Auth token, and"
                      + " an API key's secret cannot check them.")
          String account,
      @Field(
              label = "URL",
              templates = true,
              defaultValue = "\"" + URL + "\"",
              help =
                  "The address Twilio called, exactly as it is set in the Twilio Console: scheme, host, port"
                      + " if any, path and query. Default {{payload.url}}, which HTTP In takes from the"
                      + " request; behind a reverse proxy that is the proxy's address for this server, not"
                      + " Twilio's, so write the public address here. May use {{path}}.")
          String url,
      @Field(
              label = "Signature",
              templates = true,
              defaultValue = "\"" + SIGNATURE + "\"",
              help =
                  "The X-Twilio-Signature header's value. Default {{payload.headers.x-twilio-signature}},"
                      + " where HTTP In puts it. May use {{path}}.")
          String signature,
      @Field(
              label = "Body path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + BODY + "\"",
              help =
                  "Where the request's form text is in the Modcron message. Default payload.body, where"
                      + " HTTP In puts a form body as text. Empty or missing is a request with no form fields"
                      + " (a GET: its fields are in the URL).")
          String bodyPath,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + RESULT_PATH + "\"",
              help =
                  "Where what Twilio sent is written (out), or the reason (refused, as refused). Must be"
                      + " under payload. The rest of the Modcron message, HTTP In's request included, is kept.")
          String resultPath) {}

  private final AtomicLong refused = new AtomicLong();

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    Support.checkTemplate("url", c.url(), problems);
    Support.checkTemplate("signature", c.signature(), problems);
    if (!Support.blank(c.bodyPath()) && !Path.isValid(c.bodyPath().strip())) {
      problems.add(Problem.error("bodyPath", "Not a valid path."));
    }
    if (!Support.blank(c.url()) && !c.url().contains("{{")) {
      String why = urlProblem(c.url().strip());
      if (why != null) {
        problems.add(Problem.error("url", why));
      }
    }
    Support.checkResultPath(c.resultPath(), problems);
    return problems;
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    TwilioAccount account = TwilioSend.account(host, c.account());
    String token = account.token();
    if (token.isEmpty()) {
      throw new NodeError(
          "The Twilio account service '" + c.account() + "' has no Auth token: Twilio signs its webhooks with the"
              + " Auth token of the account, and an API key's secret cannot check them");
    }
    String url = Support.text(Support.blank(c.url()) ? URL : c.url(), in);
    if (url.isEmpty()) {
      throw new NodeError(
          "There is no URL to check against: the Modcron message has no payload.url (does it come from an HTTP"
              + " Request In?). Write the address Twilio calls in the URL field");
    }
    String bad = urlProblem(url);
    if (bad != null) {
      throw new NodeError("The URL " + bad);
    }
    String given = Support.text(Support.blank(c.signature()) ? SIGNATURE : c.signature(), in);
    String bodyPath = Support.blank(c.bodyPath()) ? BODY : c.bodyPath().strip();
    JsonNode body;
    try {
      body = Path.parse(bodyPath).read(in);
    } catch (IllegalArgumentException e) {
      throw new NodeError("Body path: " + Why.of(e), e);
    }
    if (given.isEmpty()) {
      return refuse(in, host, "the request has no X-Twilio-Signature header, so it did not come from Twilio (or a proxy took the header away)");
    }
    Map<String, List<String>> fields;
    if (body == null || body.isNull() || body.isMissingNode() || (body.isString() && body.asString().isEmpty())) {
      fields = Map.of();
    } else if (body.isString()) {
      try {
        fields = Signature.form(body.asString());
      } catch (IllegalArgumentException e) {
        return refuse(in, host, "the body is not form fields as Twilio sends them: " + Why.of(e));
      }
    } else {
      return refuse(
          in,
          host,
          "the body was read as " + (body.isObject() ? "JSON" : "a " + body.getNodeType().name().toLowerCase(Locale.ROOT))
              + ", not the form fields Twilio sends for messages and status callbacks (Twilio's JSON webhooks are signed another way, which"
              + " this node does not check)");
    }
    if (!Signature.valid(token, url, fields, given)) {
      return refuse(
          in,
          host,
          "the X-Twilio-Signature does not match. Check that the URL is exactly the address Twilio calls (scheme, host, port, path and query as"
              + " set in the Twilio Console; behind a proxy, write it in the URL field), that the account's Auth token is the one of the"
              + " account Twilio sends for (a subaccount has its own), and that nothing changes the form body on its way");
    }
    return Outputs.to("out", Support.write(in, c.resultPath(), RESULT_PATH, parsed(fields)));
  }

  private Outputs refuse(Message in, NodeHost<Config> host, String why) throws NodeError {
    long n = refused.incrementAndGet();
    if (n <= LOGGED || n % 100 == 0) {
      host.log().warn("Refused a request: " + why + " (" + n + " refused so far)");
    }
    ObjectNode r = Support.F.objectNode();
    r.put("valid", false);
    r.put("refused", Character.toUpperCase(why.charAt(0)) + why.substring(1));
    return Outputs.to("refused", Support.write(in, host.config().resultPath(), RESULT_PATH, r));
  }

  static String urlProblem(String url) {
    try {
      URI u = URI.create(url);
      String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
      if ((scheme.equals("http") || scheme.equals("https")) && u.getHost() != null) {
        return null;
      }
    } catch (IllegalArgumentException e) {
      // said below
    }
    return "'" + Support.cut(url, 60) + "' is not a whole http or https address (such as https://example.com/twilio)";
  }

  // ---------------------------------------------------------------- what Twilio sent

  /** What Twilio sent, as the node writes it: the usual fields by name, all of them under params. */
  static ObjectNode parsed(Map<String, List<String>> f) {
    ObjectNode r = Support.F.objectNode();
    r.put("valid", true);
    String from = first(f, "From");
    boolean whatsapp = from != null && from.regionMatches(true, 0, "whatsapp:", 0, 9);
    boolean statusCallback = f.containsKey("MessageStatus") || f.containsKey("SmsStatus");
    r.put("kind", statusCallback && !f.containsKey("Body") ? "status" : "message");
    if (from != null) {
      r.put("channel", whatsapp ? "whatsapp" : "sms");
    }
    put(r, "messageSid", first(f, "MessageSid") != null ? first(f, "MessageSid") : first(f, "SmsSid"));
    put(r, "accountSid", first(f, "AccountSid"));
    put(r, "messagingServiceSid", first(f, "MessagingServiceSid"));
    put(r, "from", from);
    put(r, "to", first(f, "To"));
    put(r, "body", first(f, "Body"));
    String num = first(f, "NumMedia");
    if (num != null && num.matches("[0-9]{1,3}")) {
      int n = Integer.parseInt(num);
      r.put("numMedia", n);
      ArrayNode media = r.putArray("media");
      for (int i = 0; i < n; i++) {
        String url = first(f, "MediaUrl" + i);
        if (url != null) {
          ObjectNode m = media.addObject().put("url", url);
          put(m, "contentType", first(f, "MediaContentType" + i));
        }
      }
    }
    put(r, "profileName", first(f, "ProfileName"));
    put(r, "waId", first(f, "WaId"));
    put(r, "status", first(f, "MessageStatus") != null ? first(f, "MessageStatus") : first(f, "SmsStatus"));
    put(r, "errorCode", first(f, "ErrorCode"));
    ObjectNode params = r.putObject("params");
    for (Map.Entry<String, List<String>> e : f.entrySet()) {
      if (e.getValue().size() == 1) {
        params.put(e.getKey(), e.getValue().getFirst());
      } else {
        ArrayNode a = params.putArray(e.getKey());
        e.getValue().forEach(a::add);
      }
    }
    return r;
  }

  private static String first(Map<String, List<String>> f, String name) {
    List<String> v = f.get(name);
    return v == null || v.isEmpty() ? null : v.getFirst();
  }

  private static void put(ObjectNode o, String name, String value) {
    if (value != null && !value.isEmpty()) {
      o.put(name, value);
    }
  }
}
