// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import com.modcron.kit.CallFailed;
import com.modcron.kit.NotSetUp;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitHttp;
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
import com.modcron.node.Overloaded;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Push: one notification per Modcron message, through Pushover, ntfy or Gotify. A push is sent once:
 * once it may have reached the service it is never sent again (none of the three can tell a repeat), so
 * a lost answer is an error that says it may have been sent, to check before sending it again. A 429
 * (nothing was taken) is waited out and tried again, only before anything was accepted.
 */
@NodeType(
    id = "push",
    name = "Push",
    category = "messaging",
    icon = "bell",
    simulateSafe = true,
    description =
        "Sends a push notification for each Modcron message through Pushover, ntfy or Gotify: choose the"
            + " service, then give a title, the text, a priority on one scale (lowest, low, normal, high,"
            + " urgent, which each service gets in its own numbers), a link to open, and an attachment"
            + " where the service takes one (Pushover: an image up to 5 MiB; ntfy: any file, streamed, so a"
            + " large one costs no more working memory than a small one; Gotify: none, and a flow that gives"
            + " one gets a refusal in words). Each field may use {{path}}. The service's id for the push"
            + " is written to the result path. Push never sends again once the service may have taken the"
            + " push: a lost answer goes to the error output saying it may have been sent and to check"
            + " before sending it again, and the flow decides. A 429 (too many requests) is waited out as"
            + " the service asks and tried again, as nothing was sent. What a service refuses goes to the"
            + " error output in its own words. When simulated nothing is sent: the result shows the request"
            + " as it would be sent, with every token hidden. The service has two minutes to answer"
            + " (the time limit is not a field): after that the push is said to be maybe sent."
            + Help.NOT_TRIED)
public class Push implements ProcessNode<Push.Config> {

  static final String RESULT_PATH = "payload.push";
  static final String PUSHOVER = "pushover";
  static final String NTFY = "ntfy";
  static final String GOTIFY = "gotify";

  /** The time limit for the service's answer: an upload is part of it. Tests make it shorter. */
  static volatile Duration answerWithin = Duration.ofMinutes(2);

  static final int MOST_ATTACHMENT_MIB = 50;

  public record Config(
      @Field(
              label = "Service",
              kind = FieldKind.SELECT,
              options = {PUSHOVER, NTFY, GOTIFY},
              required = true,
              defaultValue = "\"" + PUSHOVER + "\"",
              help = "The push service to send through. Its own service (below) holds the tokens or the sign-in.")
          String service,
      @Field(
              label = "Pushover",
              kind = FieldKind.SERVICE,
              serviceType = "pushover-account",
              showWhen = "service=" + PUSHOVER,
              help =
                  "The Pushover service to push through: it holds the App token and the User key. Create it"
                      + " under Services. Nodes hold no secret.")
          String pushover,
      @Field(
              label = "ntfy",
              kind = FieldKind.SERVICE,
              serviceType = "ntfy-server",
              showWhen = "service=" + NTFY,
              help =
                  "The ntfy service to push through: it holds the server, the topic and the sign-in, if any."
                      + " Create it under Services. Nodes hold no secret.")
          String ntfy,
      @Field(
              label = "Gotify",
              kind = FieldKind.SERVICE,
              serviceType = "gotify-server",
              showWhen = "service=" + GOTIFY,
              help =
                  "The Gotify service to push through: it holds the server and the application's token."
                      + " Create it under Services. Nodes hold no secret.")
          String gotify,
      @Field(
              label = "Title",
              templates = true,
              help =
                  "Optional. The title of the notification. Pushover takes at most 250 characters, and shows"
                      + " the application's name when there is none. May use {{path}}.")
          String title,
      @Field(
              label = "Text",
              kind = FieldKind.MULTILINE,
              templates = true,
              required = true,
              help =
                  "The text of the notification. Pushover takes at most 1024 characters, which is refused"
                      + " in words when longer. May use {{path}}.")
          String text,
      @Field(
              label = "Priority",
              kind = FieldKind.SELECT,
              options = {"lowest", "low", "normal", "high", "urgent"},
              defaultValue = "\"normal\"",
              help =
                  "One scale for all services: lowest, low, normal, high, urgent. Pushover gets -2 to 2"
                      + " (lowest is no notification at all, only an entry in the app; urgent repeats until"
                      + " acknowledged, see Retry every and Expire after), ntfy 1 to 5, Gotify 0, 2, 5, 8"
                      + " and 10.")
          String priority,
      @Field(
              label = "Retry every (seconds)",
              kind = FieldKind.NUMBER,
              defaultValue = "60",
              showWhen = "priority=urgent",
              help =
                  "Pushover only, for an urgent push: how often it repeats the notification until someone"
                      + " acknowledges it, 30 to 10800 seconds. The other services ignore it.")
          Integer retry,
      @Field(
              label = "Expire after (seconds)",
              kind = FieldKind.NUMBER,
              defaultValue = "3600",
              showWhen = "priority=urgent",
              help =
                  "Pushover only, for an urgent push: when it stops repeating, at most 10800 seconds (3 hours)"
                      + " and not before Retry every. The other services ignore it.")
          Integer expire,
      @Field(
              label = "Link",
              templates = true,
              help =
                  "Optional. An address to open from the notification, such as https://example.com/job/42."
                      + " Pushover shows it as a link, ntfy and Gotify open it on a tap. Pushover takes at most"
                      + " 512 characters. May use {{path}}.")
          String link,
      @Field(
              label = "Link title",
              templates = true,
              help =
                  "Optional, Pushover only (at most 100 characters): the words shown for the link. ntfy and"
                      + " Gotify have none, and refuse one in words. May use {{path}}.")
          String linkTitle,
      @Field(
              label = "Attachment",
              templates = true,
              help =
                  "Optional. The name of one of the Modcron message's attachments to push along: an image for"
                      + " Pushover (up to 5 MiB), any file for ntfy (its text then goes in a header field: at most 2048"
                      + " bytes, refused in words when longer). Gotify takes none and refuses in words."
                      + " A name the Modcron message does not have is refused in words. May use {{path}}.")
          String attachment,
      @Field(
              label = "Largest attachment (MiB)",
              kind = FieldKind.NUMBER,
              defaultValue = "15",
              help =
                  "The largest attachment pushed, 1 to 50 MiB; a larger one is refused in words before anything is"
                      + " sent. ntfy's own limit is 15 MiB unless its server says otherwise; Pushover's is 5 MiB.")
          Integer largestAttachmentMib,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + RESULT_PATH + "\"",
              help =
                  "Where the result is written: the service and the id it gave the push (and Pushover's"
                      + " receipt for an urgent one). Must be under payload. When simulated, the request as it"
                      + " would be sent.")
          String resultPath) {}

  private volatile KitHttp keeper; // holds the plugin's shared connections while the node runs
  private volatile boolean alarmRaised;
  private volatile boolean statusSaid;

  @Override
  public void start(NodeHost<Config> host) throws Exception {
    try {
      keeper = backend(host).client(host, 1);
    } catch (NotSetUp e) {
      host.statusText(e.getMessage()); // waiting for a person, nothing is wrong: no alarm
      statusSaid = true;
    } catch (NodeError | IllegalArgumentException e) {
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
    String s = c.service() == null ? "" : c.service().strip();
    switch (s) {
      case PUSHOVER -> need(c.pushover(), "pushover", "Choose the Pushover service.", problems);
      case NTFY -> need(c.ntfy(), "ntfy", "Choose the ntfy service.", problems);
      case GOTIFY -> need(c.gotify(), "gotify", "Choose the Gotify service.", problems);
      default -> problems.add(Problem.error("service", "Choose Pushover, ntfy or Gotify."));
    }
    if (Support.blank(c.text())) {
      problems.add(Problem.error("text", "Give the text of the notification."));
    }
    if (Level.of(c.priority()) == null) {
      problems.add(Problem.error("priority", "Priority is one of lowest, low, normal, high, urgent."));
    }
    if (Level.of(c.priority()) == Level.URGENT && PUSHOVER.equals(s)) {
      Integer retry = c.retry() == null ? Integer.valueOf(60) : c.retry();
      Integer expire = c.expire() == null ? Integer.valueOf(3600) : c.expire();
      if (retry < 30 || retry > 10800) {
        problems.add(Problem.error("retry", "From 30 to 10800 seconds."));
      }
      if (expire < 1 || expire > 10800) {
        problems.add(Problem.error("expire", "From 1 to 10800 seconds (3 hours)."));
      } else if (expire < retry) {
        problems.add(Problem.error("expire", "Not before Retry every."));
      }
    }
    if (GOTIFY.equals(s) && !Support.blank(c.attachment()) && !c.attachment().contains("{{")) {
      problems.add(Problem.error("attachment", "Gotify takes no attachment."));
    }
    if (!PUSHOVER.equals(s) && !Support.blank(c.linkTitle()) && !c.linkTitle().contains("{{")) {
      problems.add(Problem.error("linkTitle", "Only Pushover has a link title."));
    }
    for (String f : List.of("title", "text", "link", "linkTitle", "attachment")) {
      Support.checkTemplate(f, field(c, f), problems);
    }
    Integer mib = c.largestAttachmentMib();
    if (mib != null && (mib < 1 || mib > MOST_ATTACHMENT_MIB)) {
      problems.add(Problem.error("largestAttachmentMib", "From 1 to " + MOST_ATTACHMENT_MIB + " MiB."));
    }
    Support.checkResultPath(c.resultPath(), problems);
    return problems;
  }

  private static void need(String service, String field, String words, List<Problem> problems) {
    if (Support.blank(service)) {
      problems.add(Problem.error(field, words));
    }
  }

  private static String field(Config c, String f) {
    return switch (f) {
      case "title" -> c.title();
      case "text" -> c.text();
      case "link" -> c.link();
      case "linkTitle" -> c.linkTitle();
      default -> c.attachment();
    };
  }

  // ---------------------------------------------------------------- a message

  /** The service the node is set to, with its settings as they are now (a changed token is seen at once). */
  static Backend backend(NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    String s = c.service() == null ? "" : c.service().strip();
    switch (s) {
      case PUSHOVER -> {
        PushoverAccount a = service(host, c.pushover(), PushoverAccount.class, "Pushover");
        return new PushoverBackend(a, c.pushover().strip());
      }
      case NTFY -> {
        NtfyServer n = service(host, c.ntfy(), NtfyServer.class, "ntfy");
        return new NtfyBackend(n, c.ntfy().strip());
      }
      case GOTIFY -> {
        GotifyServer g = service(host, c.gotify(), GotifyServer.class, "Gotify");
        return new GotifyBackend(g, c.gotify().strip());
      }
      default -> throw new NodeError("Choose a service: Pushover, ntfy or Gotify");
    }
  }

  private static <T extends Record> T service(NodeHost<?> host, String name, Class<T> type, String what) throws NodeError {
    if (Support.blank(name)) {
      throw new NodeError("Choose a " + what + " service");
    }
    T t = host.service(name.strip(), type);
    if (t == null) {
      throw new NodeError("There is no " + what + " service named '" + name.strip() + "'");
    }
    return t;
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    Backend backend = backend(host);
    Note note = note(in, c);
    Outgoing out = backend.prepare(note);
    if (host.simulating()) {
      host.log().info("Simulated: would push '" + Support.cut(note.text(), 60) + "' through " + backend.name()
          + "; nothing was sent");
      return Outputs.to("out", Support.write(in, c.resultPath(), out.shown()));
    }
    ObjectNode r = send(host, backend, out);
    if (statusSaid) {
      statusSaid = false;
      host.statusText(null); // it is set up now
    }
    if (alarmRaised) {
      alarmRaised = false;
      host.clearAlarm();
    }
    return Outputs.to("out", Support.write(in, c.resultPath(), r));
  }

  static Note note(Message in, Config c) throws NodeError {
    String text = Support.render(c.text(), in);
    if (text.isBlank()) {
      throw new NodeError("There is no text to push: Text is empty");
    }
    Level level = Level.of(c.priority());
    if (level == null) {
      throw new NodeError("Priority '" + Support.cut(String.valueOf(c.priority()), 40)
          + "' is none of lowest, low, normal, high, urgent");
    }
    int retry = c.retry() == null ? 60 : c.retry();
    int expire = c.expire() == null ? 3600 : c.expire();
    if (level == Level.URGENT && PUSHOVER.equals(c.service() == null ? "" : c.service().strip())) {
      if (retry < 30 || retry > 10800 || expire < retry || expire > 10800) {
        throw new NodeError("An urgent Pushover push needs Retry every from 30 to 10800 seconds and Expire after"
            + " not before it and at most 10800");
      }
    }
    String name = Support.text(c.attachment(), in);
    Attachment attachment = null;
    if (!name.isEmpty()) {
      attachment = in.attachments().get(name);
      if (attachment == null) {
        throw new NodeError("The Modcron message has no attachment named '" + Support.cut(name, 60) + "'"
            + (in.attachments().isEmpty() ? " (it has none)" : " (it has " + String.join(", ", in.attachments().keySet()) + ")"));
      }
    }
    int mib = c.largestAttachmentMib() == null ? 15 : Math.max(1, Math.min(MOST_ATTACHMENT_MIB, c.largestAttachmentMib()));
    String title = Support.text(c.title(), in).replaceAll("\\s*[\\r\\n]+\\s*", " ");
    String link = Support.text(c.link(), in);
    if (!link.isEmpty() && !link.matches("(?i)[a-z][a-z0-9+.-]*:.+")) {
      throw new NodeError("The link '" + Support.cut(link, 60) + "' has no scheme: write it as https://example.com/...");
    }
    return new Note(title, text, level, link, Support.text(c.linkTitle(), in), attachment, mib * Support.MIB, retry, expire);
  }

  // ---------------------------------------------------------------- sending

  /** What a lost or unreadable answer means once the push may have reached the service. */
  static final String MAY_HAVE_BEEN_SENT =
      ". The push may have been sent: check the receiving device or the service before sending it again; it was not"
          + " sent again, as that is not safe to repeat";

  /** The answer's JSON, or null when it cannot be read: the push was taken by then (a 2xx). */
  static JsonNode read(KitAnswer a, String service) {
    try {
      JsonNode j = a.json();
      return j.isMissingNode() ? null : j;
    } catch (CallFailed | Overloaded e) {
      return null;
    }
  }

  /** Sends the push once; only a 429 or a connection never made is tried again, by the kit. */
  private ObjectNode send(NodeHost<Config> host, Backend backend, Outgoing out) throws NodeError {
    try (KitHttp http = backend.client(host, KitHttp.MAX_TRIES);
        KitAnswer a = http.send(out.request())) {
      if (a.status() / 100 != 2) {
        throw new NodeError(http.scrub(backend.name() + " answered " + a.status() + ", which is not a success for a push"
            + MAY_HAVE_BEEN_SENT));
      }
      return backend.result(a);
    } catch (CallFailed f) {
      throw failure(host, backend, f);
    }
  }

  private NodeError failure(NodeHost<Config> host, Backend backend, CallFailed f) {
    String what = f.getMessage();
    if (f.mayHaveBeenCarriedOut()) {
      int i = what.indexOf(KitHttp.NOT_REPEATED);
      String said = (i >= 0 ? what.substring(0, i) : what).replace("; check before sending it again", "");
      return new NodeError(said + MAY_HAVE_BEEN_SENT, f);
    }
    if (backend.signInRefused(f)) {
      alarmRaised = true;
      host.alarm(what);
      return new NodeError(what + "; nothing was sent", f);
    }
    return switch (f.kind()) {
      case REFUSED, UNREACHABLE, THROTTLED, TOO_LARGE, NOT_JSON, NOT_ON_SERVICE, SIGN_IN_REFUSED, CERTIFICATE ->
          new NodeError(what.contains("nothing was sent") ? what : what + "; nothing was sent", f);
      default -> new NodeError(what, f);
    };
  }
}
