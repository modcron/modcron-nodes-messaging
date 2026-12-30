// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.kit.Page;
import com.modcron.kit.PollingTrigger;
import com.modcron.kit.Why;
import com.modcron.node.ConnectionLease;
import com.modcron.node.ConnectionNeed;
import com.modcron.node.ConnectionsFull;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.MemoryLease;
import com.modcron.node.NodeError;
import com.modcron.node.NodeType;
import com.modcron.node.Overloaded;
import com.modcron.node.Problem;
import com.modcron.node.ServiceView;
import com.modcron.node.TlsTrust;
import com.modcron.node.TriggerHost;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Mail In: the new mail in a folder of an IMAP account, one Modcron message per mail, oldest
 * first. It waits for mail with IDLE where the server offers it, and looks every interval where
 * not. Its saved place is the folder's UIDVALIDITY and the highest UID read, so a restart, an
 * upgrade or a dropped connection loses and repeats nothing; a mail is marked read or moved only
 * after it was emitted and the place saying so was saved.
 */
@NodeType(
    id = "email-in",
    name = "Mail In",
    category = "messaging",
    icon = "mail",
    takesOutsideInput = true,
    description =
        "Receives the new mail in a folder of an email account (IMAP): one Modcron message per"
            + " mail, oldest first, with its sender, recipients, subject, text, HTML and header"
            + " fields, and its attachments as attachments of the Modcron message. It waits for"
            + " mail with IDLE where the server offers it (mail arrives in seconds), and looks"
            + " every 'Check every' seconds where not. After a mail was emitted it is marked"
            + " read, moved to another folder, or left as it is, as chosen; only mail that was"
            + " emitted is ever marked read or moved, and reading a mail never marks it read by"
            + " itself. On its first start it reads the mail that arrives from then on (or also"
            + " the unread mail already there, if chosen). The place it has read to is saved, so"
            + " a restart, an upgrade or a dropped connection loses and repeats nothing; a crash"
            + " just after a mail was emitted can emit it again (each Modcron message carries the"
            + " mail's messageId, uid and uidValidity, to tell a repeat). If the connection drops it"
            + " connects again, at most a minute after the last try, and raises the node's alarm"
            + " until it is back; a server that answers it cannot do it now is asked again after"
            + " at most 15 minutes, and a missing folder is looked for again every 5 minutes or"
            + " so. Only a refused sign-in ends its polling: it tries 5 times, over about 8 minutes,"
            + " then makes no more calls and keeps its alarm, because an account can be locked"
            + " after wrong sign-ins. It goes on by itself, at once, when the account is changed;"
            + " if the account was right all along, reset the node. The node still shows as"
            + " Enabled then: Enabled with this alarm means it has ended its polling. A deploy that changes the"
            + " node, an enable, a server restart or an update of the plugin starts it again"
            + " too: while the sign-in is still"
            + " refused, each costs 5 more tries. Mail larger"
            + " than Largest email, or than this server can hold, is emitted with its header"
            + " fields only (notFetched says why) and left as it is. Anyone can send mail to an"
            + " address: check the sender before a flow acts on what a mail says."
            + Help.NOT_TRIED)
public class MailIn extends PollingTrigger<MailIn.Config> {

  static final String MARK_READ = "mark read";
  static final String MOVE = "move";
  static final String LEAVE = "leave";

  static final String NEW_ONLY = "new mail only";
  static final String UNREAD_TOO = "unread mail too";

  /** The step of the retries in trouble; while all is well the next look follows at once. */
  static final Duration RETRY_STEP = Duration.ofSeconds(10);

  /** The most mails read in one page. */
  static final int PAGE = 50;

  /** A page ends after a mail once the mails read in it are this large. */
  static final long PAGE_BYTES = 4 * Support.MIB;

  /** The most UIDs queued to be read first (on a first start, after a renumbering). */
  static final int MOST_QUEUED = 5_000;

  /** The most header bytes read of a mail whose body is not read. */
  static final int HEADER_CAP = 256 * 1024;

  /** The largest Largest email, in MiB. */
  static final int MOST_MIB = 128;

  /**
   * What one IMAP connection holds, measured ({@code ConnectionBytesMeasure}, heap after a full
   * collection): 20 KiB plain and 33 KiB with TLS waiting in IDLE; 77 KiB plain and 100 KiB with TLS
   * in the middle of a fetch (one 64 KiB chunk read). The largest, rounded up to the next 16 KiB.
   */
  static final long IMAP_BYTES = 112 * 1024;

  /** The word for Mail In's connection in the server's connections share. */
  static final String IMAP = "email-imap";

  /** Milliseconds in a second of the wait between looks without IDLE: tests make it shorter. */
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
              label = "Folder",
              defaultValue = "\"INBOX\"",
              help =
                  "The folder to read, as the server names it: INBOX, or a folder such as"
                      + " INBOX.Orders or Orders (servers differ in how they write folders inside"
                      + " folders).")
          String folder,
      @Field(
              label = "After emitting",
              kind = FieldKind.SELECT,
              options = {MARK_READ, MOVE, LEAVE},
              defaultValue = "\"" + MARK_READ + "\"",
              help =
                  "What happens to a mail once it was emitted. mark read: it is marked read."
                      + " move: it is moved to the folder below. leave: nothing; the folder is"
                      + " opened read-only, so nothing in it can change. Only mail that was"
                      + " emitted is ever marked read or moved, just after its place was saved."
                      + " With move, do not let two Mail In nodes read one folder: the first"
                      + " moves the mail away before the second sees it.")
          String afterEmitting,
      @Field(
              label = "Move to folder",
              showWhen = "afterEmitting=" + MOVE,
              help =
                  "The folder mail is moved to after it was emitted, such as Processed or"
                      + " INBOX.Processed. It must exist.")
          String moveTo,
      @Field(
              label = "On first start",
              kind = FieldKind.SELECT,
              options = {NEW_ONLY, UNREAD_TOO},
              defaultValue = "\"" + NEW_ONLY + "\"",
              help =
                  "new mail only: the mail that arrives from the first start on. unread mail"
                      + " too: also the mail not yet read that is in the folder already, oldest"
                      + " first (at most the newest 5,000). Only the first start counts: later"
                      + " starts go on from the saved place.")
          String firstStart,
      @Field(
              label = "Attachments",
              kind = FieldKind.BOOLEAN,
              defaultValue = "true",
              help =
                  "On: each attachment of a mail becomes an attachment of the Modcron message"
                      + " (attachments[n].attachment names it). Off: they are listed only (name,"
                      + " type, size). Where a name is taken already in the mail, the next one is"
                      + " named 2-<name>, 3-<name> and so on, and originalName says the name it had.")
          Boolean attachments,
      @Field(
              label = "Largest email (MB)",
              kind = FieldKind.NUMBER,
              defaultValue = "25",
              help =
                  "The largest mail read whole, with its attachments, in MB: 1 to 128. A larger"
                      + " one, or one larger than this server's working memory can hold, is"
                      + " emitted with its header fields only, notFetched saying why, and is left"
                      + " as it is (not marked read or moved) for a person to look at.")
          Integer largestEmailMib,
      @Field(
              label = "Use IDLE",
              kind = FieldKind.BOOLEAN,
              defaultValue = "true",
              help =
                  "On: where the server offers IDLE, it tells the node of new mail at once. Off,"
                      + " or where it does not: the node looks every 'Check every' seconds.")
          Boolean useIdle,
      @Field(
              label = "Check every (seconds)",
              kind = FieldKind.NUMBER,
              defaultValue = "60",
              help =
                  "How often to look for new mail without IDLE: 10 to 3600 seconds. Many"
                      + " providers refuse accounts that look more often than once a minute.")
          Integer checkEverySeconds) {}

  private volatile Mailbox mailbox;
  private volatile EmailAccount connectedWith;
  private volatile ConnectionLease place;
  private volatile boolean stopped;
  private volatile boolean connectedBefore;
  private volatile boolean toldNoMove;

  // ---------------------------------------------------------------- the config

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    if (Support.OTHER_MAIL_LIBRARIES != null) {
      problems.add(Problem.error("account", Support.OTHER_MAIL_LIBRARIES));
    }
    if (Support.blank(c.folder())) {
      problems.add(Problem.error("folder", "Give the folder to read, such as INBOX."));
    }
    String after = after(c);
    if (!List.of(MARK_READ, MOVE, LEAVE).contains(after)) {
      problems.add(Problem.error("afterEmitting", "Choose mark read, move or leave."));
    }
    if (after.equals(MOVE)) {
      if (Support.blank(c.moveTo())) {
        problems.add(Problem.error("moveTo", "Give the folder to move mail to."));
      } else if (!Support.blank(c.folder()) && c.moveTo().strip().equals(c.folder().strip())) {
        problems.add(Problem.error("moveTo", "Mail cannot be moved to the folder it is read from."));
      }
    }
    if (c.firstStart() != null && !List.of(NEW_ONLY, UNREAD_TOO).contains(c.firstStart())) {
      problems.add(Problem.error("firstStart", "Choose new mail only or unread mail too."));
    }
    Integer mib = c.largestEmailMib();
    if (mib != null && (mib < 1 || mib > MOST_MIB)) {
      problems.add(Problem.error("largestEmailMib", "From 1 to " + MOST_MIB + " MB."));
    }
    Integer every = c.checkEverySeconds();
    if (every != null && (every < 10 || every > 3600)) {
      problems.add(Problem.error("checkEverySeconds", "From 10 to 3600 seconds."));
    }
    return problems;
  }

  static String after(Config c) {
    return Support.blank(c.afterEmitting()) ? MARK_READ : c.afterEmitting().strip();
  }

  static String folder(Config c) {
    return Support.blank(c.folder()) ? "INBOX" : c.folder().strip();
  }

  static long largest(Config c) {
    int mib = c.largestEmailMib() == null ? 25 : c.largestEmailMib();
    return Math.max(1, Math.min(MOST_MIB, mib)) * Support.MIB;
  }

  static Duration checkEvery(Config c) {
    int s = c.checkEverySeconds() == null ? 60 : c.checkEverySeconds();
    return Duration.ofMillis(Math.max(10, Math.min(3600, s)) * secondMillis);
  }

  @Override
  public List<ConnectionNeed> connections(Config c, ServiceView services) {
    EmailAccount a = EmailAccount.of(services, c.account());
    if (a == null) {
      return List.of();
    }
    try {
      return List.of(need(a, c));
    } catch (NodeError notUsable) {
      return List.of(); // the node says so when it starts
    }
  }

  @Override
  public boolean skipsTlsChecks(Config c, ServiceView services) {
    EmailAccount a = EmailAccount.of(services, c.account());
    if (a == null || a.checksCertificates()) {
      return false;
    }
    try {
      return a.imap(c.account()).encrypted();
    } catch (NodeError e) {
      return false;
    }
  }

  /** The one connection a node of this config holds: keyed by the server, user and folder. */
  static ConnectionNeed need(EmailAccount a, Config c) throws NodeError {
    EmailAccount.Server s = a.imap(c.account());
    String key =
        Support.keyed(
            "imap", s.host().toLowerCase(Locale.ROOT), String.valueOf(s.port()), s.security(),
            a.userName(), folder(c));
    return new ConnectionNeed(key, IMAP, IMAP_BYTES, 0);
  }

  // ---------------------------------------------------------------- the kit's trigger

  @Override
  protected Duration interval(Config c) {
    return RETRY_STEP;
  }

  /** IDLE (or the wait between looks) is held inside a poll: the kit's long-poll mode. */
  @Override
  protected boolean longPolls(Config c) {
    return true;
  }

  @Override
  protected String serviceName(Config c) {
    // short: the kit's alarm puts what to do after this name, and Modcron cuts it at its end
    return "the IMAP server of '" + (c.account() == null ? "" : c.account().strip()) + "'";
  }

  /** The whole account, read anew at each poll: any change of it is a new thing to sign in with. */
  @Override
  protected Record signsInWith(TriggerHost<Config> host) throws Exception {
    return EmailAccount.of(host, host.config().account());
  }

  @Override
  protected String credentialName(Config c) {
    return "password";
  }

  @Override
  protected String describe(JsonNode place) {
    Place p = Place.of(place);
    return p == null ? "the first run" : p.words();
  }

  @Override
  protected Trouble trouble(Throwable e) {
    if (e instanceof MailFailure f) {
      return switch (f.kind()) {
        // a certificate that fails the check is an outage too: it is the server's to put right
        // (an expired certificate renewed), and the node finds the server again by itself
        case OUTAGE, TLS -> Trouble.UNREACHABLE;
        case NOT_NOW -> Trouble.OUTAGE;
        case SIGN_IN -> Trouble.SIGN_IN;
        case REFUSED -> Trouble.OPERATOR_MUST_CHANGE;
      };
    }
    if (e instanceof ConnectionsFull) {
      return Trouble.BUSY;
    }
    if (e.getClass() == NodeError.class) {
      return Trouble.OPERATOR_MUST_CHANGE; // the account's or the node's settings cannot be used
    }
    return super.trouble(e);
  }

  @Override
  protected void stopping(TriggerHost<Config> host) {
    stopped = true;
    disconnect();
  }

  @Override
  protected Page poll(Poll<Config> poll) throws Exception {
    TriggerHost<Config> host = poll.host();
    Config c = poll.config();
    EmailAccount account = EmailAccount.of(host, c.account());
    Mailbox mb = connect(host, account, c, poll);
    try {
      return look(poll, mb, account, c);
    } catch (InterruptedException e) {
      if (!mb.isOpen()) {
        disconnect();
      }
      throw e; // a stop or a trigger by hand: the connection stays for the next look
    } catch (Overloaded e) {
      throw e; // the server is short of memory or the flow is busy: the connection stays
    } catch (MailFailure e) {
      disconnect();
      throw e;
    } catch (RuntimeException e) {
      disconnect();
      throw MailFailure.of(e, "The IMAP server", account.secret());
    }
  }

  private Mailbox connect(TriggerHost<Config> host, EmailAccount account, Config c, Poll<Config> poll)
      throws Exception {
    Mailbox mb = mailbox;
    if (mb != null && account.equals(connectedWith) && mb.isOpen()) {
      return mb;
    }
    boolean changed = mb != null && connectedWith != null && !account.equals(connectedWith);
    disconnect();
    if (changed) {
      host.log().info("The account '" + c.account().strip() + "' changed: connecting with its new settings");
    }
    EmailAccount.Server server = account.imap(c.account());
    ConnectionLease lease = host.connections().open(need(account, c));
    place = lease;
    String after = after(c);
    try {
      TlsTrust trust = account.checksCertificates() ? TlsTrust.VERIFIED : TlsTrust.UNVERIFIED;
      javax.net.ssl.SSLSocketFactory tls =
          server.encrypted()
              ? host.tlsSocketFactory(trust)
              : (javax.net.ssl.SSLSocketFactory) javax.net.ssl.SSLSocketFactory.getDefault();
      mb =
          Mailbox.open(
              account,
              folder(c),
              !after.equals(LEAVE),
              after.equals(MOVE) ? c.moveTo().strip() : null,
              tls);
      ServiceReport.connected(host, c.account());
    } catch (Exception e) {
      disconnect();
      if (!(e instanceof InterruptedException)) {
        ServiceReport.connectFailed(
            host, c.account(), MailFailure.of(e, "The IMAP server " + server.where(), account.secret()));
      }
      throw e;
    }
    mailbox = mb;
    connectedWith = account;
    if (stopped) {
      disconnect();
      poll.checkNotStopped();
    }
    boolean idle = mb.idleOffered() && !Boolean.FALSE.equals(c.useIdle());
    host.log()
        .info(
            (connectedBefore ? "Connected again to " : "Connected to ")
                + server.where()
                + ", folder "
                + folder(c)
                + (idle
                    ? ": waiting for mail with IDLE"
                    : ": looking for mail every "
                        + checkEvery(c).toMillis() / secondMillis
                        + " s"
                        + (mb.idleOffered() ? "" : " (the server offers no IDLE)")));
    connectedBefore = true;
    return mb;
  }

  private void disconnect() {
    Mailbox mb = mailbox;
    mailbox = null;
    connectedWith = null;
    if (mb != null) {
      mb.close();
    }
    ConnectionLease l = place;
    place = null;
    if (l != null) {
      l.close();
    }
  }

  /** Who and where a place belongs to: user, server and folder (no secret). */
  static String mailboxOf(EmailAccount a, Config c) throws NodeError {
    EmailAccount.Server s = a.imap(c.account());
    return a.userName() + "@" + s.host().toLowerCase(Locale.ROOT) + ":" + s.port() + "/" + folder(c);
  }

  private Page look(Poll<Config> poll, Mailbox mb, EmailAccount account, Config c)
      throws Exception {
    TriggerHost<Config> host = poll.host();
    String id = mailboxOf(account, c);
    Place p = Place.of(poll.place());
    if (p == null || !p.mailbox().equals(id)) {
      return Page.more(List.of(), begin(host, mb, id, c, poll.place() != null).json());
    }
    if (p.uidValidity() != mb.uidValidity()) {
      return Page.more(List.of(), renumbered(host, mb, p, c).json());
    }
    if (!p.toAct().isEmpty()) {
      act(host, mb, p.toAct(), c);
      return Page.more(List.of(), p.withToAct(List.of()).json());
    }
    List<Long> next =
        !p.queue().isEmpty()
            ? new ArrayList<>(p.queue().subList(0, Math.min(PAGE, p.queue().size())))
            : mb.uidsAfter(p.last(), PAGE);
    if (next.isEmpty()) {
      if (!poll.byHand()) {
        await(poll, mb, c);
      }
      return Page.last(List.of(), null);
    }
    poll.answered(); // from here a trigger by hand waits for these, rather than ending the look
    return read(poll, mb, p, next, c);
  }

  /** Waits for mail: IDLE where offered and wanted, else the time between looks. */
  private void await(Poll<Config> poll, Mailbox mb, Config c) throws Exception {
    if (mb.idleOffered() && !Boolean.FALSE.equals(c.useIdle())) {
      mb.idle();
    } else {
      poll.waits().sleep(checkEvery(c));
    }
  }

  private Page read(Poll<Config> poll, Mailbox mb, Place p, List<Long> next, Config c)
      throws Exception {
    TriggerHost<Config> host = poll.host();
    Map<Long, Mailbox.Info> infos = new HashMap<>();
    for (Mailbox.Info i : mb.info(next)) {
      infos.put(i.uid(), i);
    }
    List<Page.Item> items = new ArrayList<>();
    List<Long> read = new ArrayList<>();
    List<Long> act = new ArrayList<>();
    Instant newest = null;
    List<String> ids = new ArrayList<>();
    long bytes = 0;
    boolean more = next.size() == PAGE;
    for (long uid : next) {
      Mailbox.Info info = infos.get(uid);
      if (info == null) {
        read.add(uid); // gone since it was found: nothing to read
        continue;
      }
      if (!items.isEmpty() && bytes >= PAGE_BYTES) {
        more = true;
        break;
      }
      Built b;
      try {
        b = build(host, mb, info, c, mb.uidValidity());
      } catch (Overloaded e) {
        if (items.isEmpty()) {
          throw e; // busy: the place stays, and the next look tries again
        }
        more = true; // the page ends here; the next one reserves again
        break;
      }
      items.add(b.item());
      read.add(uid);
      if (b.whole()) {
        act.add(uid);
      }
      bytes += info.size();
      Instant r = info.receivedAt();
      if (r != null) {
        if (newest == null || r.isAfter(newest)) {
          newest = r;
          ids = new ArrayList<>();
        }
        if (r.equals(newest) && info.messageId() != null) {
          ids.add(info.messageId());
        }
      }
    }
    Place after = p.after(read, after(c).equals(LEAVE) ? List.of() : act, newest, ids);
    more |= !after.queue().isEmpty();
    return more ? Page.more(items, after.json()) : Page.last(items, after.json());
  }

  /** One mail as an item, and whether it was read whole (and so may be marked read or moved). */
  record Built(Page.Item item, boolean whole) {}

  private Built build(TriggerHost<Config> host, Mailbox mb, Mailbox.Info info, Config c, long validity)
      throws Exception {
    String key = validity + ":" + info.uid();
    long limit = largest(c);
    long share = host.memory().share();
    String tooLarge = null;
    if (info.size() > limit) {
      tooLarge =
          "The email is "
              + Support.size(info.size())
              + ", larger than Largest email ("
              + Support.size(limit)
              + ")";
    } else if (share > 0 && readingNeeds(info.size()) > share) {
      tooLarge = tooLargeForServer(info.size(), readingNeeds(info.size()), share);
    }
    if (tooLarge != null) {
      return headerOnly(host, mb, info, c, validity, key, tooLarge);
    }
    long first = info.size() + 64 * 1024;
    try (MemoryLease lease = host.memory().reserve(first)) {
      byte[] raw = mb.raw(info, limit);
      ObjectNode payload = base(info, c, validity);
      Reading.Read r;
      try {
        r = Reading.whole(raw, !Boolean.FALSE.equals(c.attachments()), lease, first, share);
      } catch (Overloaded e) {
        throw e;
      } catch (Reading.TooLarge e) {
        raw = null;
        lease.close();
        return headerOnly(host, mb, info, c, validity, key, tooLargeForServer(info.size(), e.needed, share));
      } catch (Exception broken) {
        // a mail the library cannot take apart: emitted as it came, whole, so nothing is lost
        ObjectNode h = Reading.header(headerOf(raw));
        payload.setAll(h);
        String why = "The email could not be taken apart (" + Why.of(broken) + "): it is attached whole as email.eml";
        payload.put("notRead", why);
        ArrayNode list = payload.putArray("attachments");
        list.addObject().put("name", "email.eml").put("contentType", "message/rfc822").put("size", raw.length).put("attachment", "email.eml");
        host.log().warn("Email UID " + info.uid() + ": " + why);
        return new Built(
            Page.Item.of(key, payload).with(lease.attachment("email.eml", "message/rfc822", raw)), true);
      }
      payload.setAll(r.payload());
      sayRenamed(host, info.uid(), payload);
      Page.Item item = Page.Item.of(key, payload);
      for (var a : r.attachments()) {
        item = item.with(a);
      }
      return new Built(item, true);
    }
  }

  /** One line in the node log for a mail whose attachments had the same name. */
  private static void sayRenamed(TriggerHost<Config> host, long uid, ObjectNode payload) {
    List<String[]> renamed = new ArrayList<>();
    for (var a : payload.path("attachments")) {
      if (a.has("originalName")) {
        renamed.add(new String[] {a.path("originalName").asString(), a.path("name").asString()});
      }
    }
    if (!renamed.isEmpty()) {
      host.log().info("Email UID " + uid + " has attachments with the same name: " + Support.renames(renamed));
    }
  }

  /**
   * What reading a mail of this size needs at least: the mail, and what is decoded from it (an
   * attachment in base64 is three quarters of what it is written in). What it needs at most is
   * counted as it is read.
   */
  static long readingNeeds(long size) {
    return size + size * 3 / 4 + 64 * 1024;
  }

  private static String tooLargeForServer(long size, long needed, long share) {
    return "The email is "
        + Support.size(size)
        + ", larger than this server can hold to read one email (reading it needs about "
        + Support.size(needed)
        + "; the server's working memory is "
        + Support.size(share)
        + ")";
  }

  private Built headerOnly(
      TriggerHost<Config> host, Mailbox mb, Mailbox.Info info, Config c, long validity, String key, String why)
      throws Exception {
    ObjectNode p = Reading.header(mb.header(info, HEADER_CAP));
    ObjectNode payload = base(info, c, validity);
    payload.setAll(p);
    payload.put("notFetched", why + ": its header fields only; it is left as it is (not marked read or moved)");
    host.log().warn("Email UID " + info.uid() + " was not read whole: " + why);
    return new Built(Page.Item.of(key, payload), false);
  }

  /** The header of a whole mail: up to its first empty line. */
  static byte[] headerOf(byte[] raw) {
    for (int i = 0; i + 3 < raw.length && i < HEADER_CAP; i++) {
      if (raw[i] == '\r' && raw[i + 1] == '\n' && raw[i + 2] == '\r' && raw[i + 3] == '\n') {
        return java.util.Arrays.copyOf(raw, i + 4);
      }
      if (raw[i] == '\n' && raw[i + 1] == '\n') {
        return java.util.Arrays.copyOf(raw, i + 2);
      }
    }
    return java.util.Arrays.copyOf(raw, Math.min(raw.length, HEADER_CAP));
  }

  private static ObjectNode base(Mailbox.Info info, Config c, long validity) {
    ObjectNode p = Support.F.objectNode();
    p.put("uid", info.uid());
    p.put("uidValidity", validity);
    p.put("folder", folder(c));
    p.put("receivedAt", info.receivedAt() == null ? null : info.receivedAt().toString());
    p.put("size", info.size());
    ArrayNode flags = p.putArray("flags");
    info.flags().forEach(flags::add);
    return p;
  }

  /** Marks read or moves the mails emitted, as the config says. */
  private void act(TriggerHost<Config> host, Mailbox mb, List<Long> uids, Config c) throws MailFailure {
    switch (after(c)) {
      case MARK_READ -> mb.markRead(uids);
      case MOVE -> {
        if (!mb.move(uids) && !toldNoMove) {
          toldNoMove = true;
          host.log()
              .warn(
                  "The server offers neither MOVE nor UIDPLUS: emitted mail is copied to "
                      + c.moveTo().strip()
                      + " and marked deleted in "
                      + folder(c)
                      + ", but not removed from it (removing it could remove other mail marked"
                      + " deleted)");
        }
      }
      default -> {} // leave: nothing (an earlier config's actions are dropped)
    }
  }

  /** A first start (or a start in another account or folder). */
  private Place begin(TriggerHost<Config> host, Mailbox mb, String id, Config c, boolean hadPlace)
      throws MailFailure {
    long last = mb.uidNext() - 1;
    List<Long> queue = new ArrayList<>();
    if (UNREAD_TOO.equals(c.firstStart())) {
      for (long uid : mb.unseen()) {
        if (uid <= last) {
          queue.add(uid);
        }
      }
      if (queue.size() > MOST_QUEUED) {
        host.log()
            .warn(
                queue.size()
                    + " unread emails are in the folder: the newest "
                    + MOST_QUEUED
                    + " are read, the older ones are left as they are");
        queue = new ArrayList<>(queue.subList(queue.size() - MOST_QUEUED, queue.size()));
      }
    }
    host.log()
        .info(
            (hadPlace
                    ? "The account or folder is another than before: reading folder "
                    : "First start: reading folder ")
                + folder(c)
                + " from UID "
                + (last + 1)
                + " on (new mail)"
                + (queue.isEmpty() ? "" : ", after the " + Support.count(queue.size(), "unread email") + " already there"));
    return Place.start(id, mb.uidValidity(), last, queue);
  }

  /** The folder's UIDVALIDITY changed: its UIDs mean other mail now. */
  private Place renumbered(TriggerHost<Config> host, Mailbox mb, Place p, Config c) throws MailFailure {
    long last = mb.uidNext() - 1;
    List<Long> queue = new ArrayList<>();
    Instant since = p.lastReceived();
    if (since != null) {
      Set<String> emitted = Set.copyOf(p.lastIds());
      List<Long> found = mb.receivedSince(since);
      for (int i = 0; i < found.size(); i += 500) {
        for (Mailbox.Info info : mb.info(found.subList(i, Math.min(found.size(), i + 500)))) {
          Instant r = info.receivedAt();
          boolean newer =
              r == null
                  || r.isAfter(since)
                  || (r.equals(since) && (info.messageId() == null || !emitted.contains(info.messageId())));
          if (newer && info.uid() <= last) {
            queue.add(info.uid());
          }
        }
      }
      queue.sort(null);
      if (queue.size() > MOST_QUEUED) {
        queue = new ArrayList<>(queue.subList(queue.size() - MOST_QUEUED, queue.size()));
      }
    }
    host.log()
        .warn(
            "The UIDVALIDITY of folder "
                + folder(c)
                + " changed from "
                + p.uidValidity()
                + " to "
                + mb.uidValidity()
                + ": the server numbered its mail anew (the folder was made again or restored)."
                + (since == null
                    ? " No email was emitted before, so reading goes on with the mail that"
                        + " arrives from now on."
                    : " The mail received after the last one emitted ("
                        + since
                        + ") is read again by the time it was received: "
                        + Support.count(queue.size(), "email")
                        + ".")
                + (p.toAct().isEmpty()
                    ? ""
                    : " "
                        + Support.count(p.toAct().size(), "email")
                        + " emitted just before were not yet "
                        + (after(c).equals(MOVE) ? "moved" : "marked read")
                        + " and are left as they are."));
    return new Place(p.mailbox(), mb.uidValidity(), last, List.of(), queue, p.lastReceived(), p.lastIds());
  }
}
