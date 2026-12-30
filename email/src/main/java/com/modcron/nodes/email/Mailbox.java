// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import jakarta.mail.FetchProfile;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.UIDFolder;
import jakarta.mail.URLName;
import jakarta.mail.event.MessageCountAdapter;
import jakarta.mail.event.MessageCountEvent;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.FlagTerm;
import jakarta.mail.search.ReceivedDateTerm;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLSocketFactory;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.eclipse.angus.mail.imap.IMAPInputStream;
import org.eclipse.angus.mail.imap.IMAPMessage;
import org.eclipse.angus.mail.imap.IMAPStore;

/**
 * One open folder of an IMAP account, on one connection: what Mail In reads through. Its mail is
 * named by UID only. Bodies are only ever peeked at, so reading a mail never marks it read; a
 * folder opened to leave its mail as it is is opened read-only. Every failure is a {@link
 * MailFailure} in words. {@link #close} may come from any thread and ends whatever is waiting on
 * the server at once.
 */
final class Mailbox implements AutoCloseable {

  /**
   * How long an IDLE is left open before it is renewed. The renewal and the look after it are what
   * notice a server that went away without closing, and mail the server did not announce.
   */
  static final Duration IDLE_WINDOW = Duration.ofMinutes(1);

  /** {@link #IDLE_WINDOW}, unless a test sets another. */
  static volatile Duration idleWindow = IDLE_WINDOW;

  /**
   * The same for the first IDLE on a connection and the first after mail was read, when shorter
   * than {@link #idleWindow}: a server may leave unsaid a mail that lands as an IDLE begins.
   */
  static final Duration FIRST_IDLE_WINDOW = Duration.ofSeconds(5);

  /** {@link #FIRST_IDLE_WINDOW}, unless a test sets another. */
  static volatile Duration firstIdleWindow = FIRST_IDLE_WINDOW;

  /** How long the server has to end an IDLE when asked, before the connection is taken as dead. */
  static volatile Duration idleEndGrace = Duration.ofSeconds(30);

  /** What one mail's details are, as fetched before its body. */
  record Info(
      long uid, long size, Instant receivedAt, String messageId, List<String> flags, IMAPMessage m) {}

  private final Sockets sockets;
  private final IMAPStore store;
  private final IMAPFolder folder;
  private final String where;
  private final String password;
  private final long uidValidity;
  private final boolean idleOffered;
  private final boolean moveOffered;
  private final boolean uidPlus;
  private final Folder moveTo;

  /**
   * Counted down when the server says new mail is there. An IDLE ends by itself only on what the
   * server says after it has begun; what it says as the IDLE begins (mail that came in just
   * before) the library takes in silently, and only this tells of it.
   */
  private volatile CountDownLatch wake;

  /** Whether the next IDLE is a short one ({@link #firstIdleWindow}). */
  private volatile boolean lookSoon = true;

  private Mailbox(
      Sockets sockets,
      IMAPStore store,
      IMAPFolder folder,
      String where,
      String password,
      long uidValidity,
      boolean idleOffered,
      boolean moveOffered,
      boolean uidPlus,
      Folder moveTo) {
    this.sockets = sockets;
    this.store = store;
    this.folder = folder;
    this.where = where;
    this.password = password;
    this.uidValidity = uidValidity;
    this.idleOffered = idleOffered;
    this.moveOffered = moveOffered;
    this.uidPlus = uidPlus;
    this.moveTo = moveTo;
  }

  /** A mailbox on a folder already open (or a stand-in for one), for the tests. */
  static Mailbox of(IMAPStore store, IMAPFolder folder, String where) {
    return new Mailbox(new Sockets(null), store, folder, where, "", 1, true, false, false, null);
  }

  /**
   * Connects, signs in and opens the folder.
   *
   * @param tls the host's TLS socket factory (checking the certificate or not, as the account says)
   * @param readWrite false to open it read-only (EXAMINE): nothing in it can be changed then
   * @param moveTo the folder mail is moved to after it is emitted, or null
   * @throws MailFailure in words: unreachable, the sign-in refused, TLS failed, no such folder
   */
  static Mailbox open(
      EmailAccount account,
      String folderName,
      boolean readWrite,
      String moveTo,
      SSLSocketFactory tls)
      throws MailFailure {
    EmailAccount.Server server;
    try {
      server = account.imap();
    } catch (com.modcron.node.NodeError e) {
      throw new MailFailure(MailFailure.Kind.REFUSED, e.getMessage(), e);
    }
    String where = "The IMAP server " + server.where();
    String password = account.secret();
    Sockets sockets = new Sockets(tls);
    IMAPStore store = null;
    try {
      Session session = Sessions.imap(server, sockets, account.checksCertificates());
      store = new IMAPStore(session, new URLName("imap", server.host(), server.port(), null, null, null));
      String user = account.userName();
      store.connect(server.host(), server.port(), user.isEmpty() ? null : user, user.isEmpty() ? null : password);
      boolean idle = store.hasCapability("IDLE");
      boolean move = store.hasCapability("MOVE");
      boolean uidPlus = store.hasCapability("UIDPLUS");
      Folder target = null;
      if (moveTo != null) {
        target = store.getFolder(moveTo);
        if (!target.exists()) {
          throw new MailFailure(
              MailFailure.Kind.REFUSED,
              "There is no folder '" + moveTo + "' to move mail to at " + lower(where)
                  + ": make it, or choose another",
              null);
        }
      }
      IMAPFolder f = (IMAPFolder) store.getFolder(folderName);
      if (!f.exists()) {
        throw new MailFailure(
            MailFailure.Kind.REFUSED,
            "There is no folder '" + folderName + "' at " + lower(where)
                + " (folder names are as the server gives them, such as INBOX or INBOX.Orders)",
            null);
      }
      f.open(readWrite ? Folder.READ_WRITE : Folder.READ_ONLY);
      long validity = f.getUIDValidity();
      Mailbox mb = new Mailbox(sockets, store, f, where, password, validity, idle, move, uidPlus, target);
      f.addMessageCountListener(
          new MessageCountAdapter() {
            @Override
            public void messagesAdded(MessageCountEvent e) {
              CountDownLatch w = mb.wake;
              if (w != null) {
                w.countDown();
              }
            }
          });
      return mb;
    } catch (MailFailure e) {
      quietly(store, sockets);
      throw e;
    } catch (MessagingException | RuntimeException e) {
      quietly(store, sockets);
      throw MailFailure.of(e, where, password);
    }
  }

  private static String lower(String where) {
    return Character.toLowerCase(where.charAt(0)) + where.substring(1);
  }

  long uidValidity() {
    return uidValidity;
  }

  boolean idleOffered() {
    return idleOffered;
  }

  boolean moveOffered() {
    return moveOffered;
  }

  boolean uidPlus() {
    return uidPlus;
  }

  /** The UID the next mail will have; the highest UID there plus one when the server says none. */
  long uidNext() throws MailFailure {
    try {
      long n = folder.getUIDNext();
      if (n > 0) {
        return n;
      }
      int count = folder.getMessageCount();
      if (count == 0) {
        return 1;
      }
      Message last = folder.getMessage(count);
      return folder.getUID(last) + 1;
    } catch (MessagingException | RuntimeException e) {
      throw failure(e);
    }
  }

  /** The UIDs above {@code last}, oldest first, at most {@code max}. */
  List<Long> uidsAfter(long last, int max) throws MailFailure {
    try {
      // "last+1:*" also gives the newest mail when nothing is above: those are left out
      Message[] ms = folder.getMessagesByUID(last + 1, UIDFolder.LASTUID);
      List<Long> uids = new ArrayList<>();
      for (Message m : ms) {
        if (m == null) {
          continue;
        }
        long uid = folder.getUID(m);
        if (uid > last) {
          uids.add(uid);
        }
      }
      uids.sort(null);
      return uids.size() > max ? new ArrayList<>(uids.subList(0, max)) : uids;
    } catch (MessagingException | RuntimeException e) {
      throw failure(e);
    }
  }

  /** The UIDs of the mail not yet read, oldest first. */
  List<Long> unseen() throws MailFailure {
    try {
      return uids(folder.search(new FlagTerm(new Flags(Flags.Flag.SEEN), false)));
    } catch (MessagingException | RuntimeException e) {
      throw failure(e);
    }
  }

  /** The UIDs of the mail received on or after this day (IMAP searches by day), oldest first. */
  List<Long> receivedSince(Instant from) throws MailFailure {
    try {
      // a day earlier: the server reads the day in its own time zone
      Date day = Date.from(from.minus(Duration.ofDays(1)));
      return uids(folder.search(new ReceivedDateTerm(ComparisonTerm.GE, day)));
    } catch (MessagingException | RuntimeException e) {
      throw failure(e);
    }
  }

  private List<Long> uids(Message[] ms) throws MessagingException {
    if (ms.length > 0) {
      FetchProfile fp = new FetchProfile();
      fp.add(UIDFolder.FetchProfileItem.UID);
      folder.fetch(ms, fp);
    }
    List<Long> uids = new ArrayList<>();
    for (Message m : ms) {
      uids.add(folder.getUID(m));
    }
    uids.sort(null);
    return uids;
  }

  /** The details of these mails (those still there), in the order of the UIDs given. */
  List<Info> info(List<Long> uids) throws MailFailure {
    if (uids.isEmpty()) {
      return List.of();
    }
    try {
      Message[] found = folder.getMessagesByUID(uids.stream().mapToLong(Long::longValue).toArray());
      Message[] ms = Arrays.stream(found).filter(m -> m != null).toArray(Message[]::new);
      FetchProfile fp = new FetchProfile();
      fp.add(UIDFolder.FetchProfileItem.UID);
      fp.add(FetchProfile.Item.ENVELOPE); // with the size and the time it was received
      fp.add(FetchProfile.Item.FLAGS);
      folder.fetch(ms, fp);
      List<Info> out = new ArrayList<>();
      for (Message m : ms) {
        IMAPMessage im = (IMAPMessage) m;
        Date received = im.getReceivedDate();
        out.add(
            new Info(
                folder.getUID(m),
                Math.max(0, im.getSizeLong()),
                received == null ? null : received.toInstant(),
                im.getMessageID(),
                flags(im.getFlags()),
                im));
      }
      out.sort((a, b) -> Long.compare(a.uid(), b.uid()));
      return out;
    } catch (MessagingException | RuntimeException e) {
      throw failure(e);
    }
  }

  private static List<String> flags(Flags f) {
    List<String> out = new ArrayList<>();
    for (Flags.Flag s : f.getSystemFlags()) {
      if (s == Flags.Flag.SEEN) out.add("seen");
      else if (s == Flags.Flag.ANSWERED) out.add("answered");
      else if (s == Flags.Flag.FLAGGED) out.add("flagged");
      else if (s == Flags.Flag.DRAFT) out.add("draft");
      else if (s == Flags.Flag.DELETED) out.add("deleted");
    }
    out.addAll(Arrays.asList(f.getUserFlags()));
    return out;
  }

  /**
   * The whole mail as the server keeps it, peeked at (it stays unread), read into an array of the
   * size the server gave.
   *
   * @throws MailFailure if it is larger than {@code cap} after all, or the connection fails
   */
  byte[] raw(Info mail, long cap) throws MailFailure {
    lookSoon = true;
    return read(new IMAPInputStream(mail.m(), null, -1, true), mail.size(), cap, "The email");
  }

  /** The header of a mail, peeked at, at most {@code cap} bytes (the rest is left out). */
  byte[] header(Info mail, int cap) throws MailFailure {
    lookSoon = true;
    try (InputStream in = new IMAPInputStream(mail.m(), "HEADER", -1, true)) {
      return in.readNBytes(cap);
    } catch (IOException | RuntimeException e) {
      throw failure(e);
    }
  }

  /**
   * Reads a stream into an array of the size expected, without a second copy when the size is
   * right; a stream longer than {@code cap} is refused.
   */
  private byte[] read(InputStream in, long expected, long cap, String what) throws MailFailure {
    try (in) {
      byte[] buf = new byte[(int) Math.max(1, Math.min(expected, cap))];
      int n = 0;
      while (true) {
        if (n == buf.length) {
          int next = in.read();
          if (next < 0) {
            return buf; // the size the server gave: no copy
          }
          if (buf.length >= cap) {
            throw new MailFailure(
                MailFailure.Kind.REFUSED,
                what + " is larger than the server said (" + Support.size(expected) + ")",
                null);
          }
          buf = Arrays.copyOf(buf, (int) Math.min(cap, Math.max(16, (long) buf.length * 2)));
          buf[n++] = (byte) next;
        }
        int r = in.read(buf, n, buf.length - n);
        if (r < 0) {
          return Arrays.copyOf(buf, n);
        }
        n += r;
      }
    } catch (IOException | RuntimeException e) {
      throw failure(e);
    }
  }

  /** Marks these mails read (those still there). */
  void markRead(List<Long> uids) throws MailFailure {
    try {
      Message[] ms = present(uids);
      if (ms.length > 0) {
        folder.setFlags(ms, new Flags(Flags.Flag.SEEN), true);
      }
    } catch (MessagingException | RuntimeException e) {
      throw failure(e);
    }
  }

  /**
   * Moves these mails (those still there) to the folder given at open: with MOVE where the server
   * offers it; else copied, marked deleted and removed by UID (UIDPLUS), so no other mail marked
   * deleted is removed with them.
   *
   * @return false when the server offers neither: they were copied and marked deleted only
   */
  boolean move(List<Long> uids) throws MailFailure {
    try {
      Message[] ms = present(uids);
      if (ms.length == 0) {
        return true;
      }
      if (moveOffered) {
        folder.moveMessages(ms, moveTo);
        return true;
      }
      folder.copyMessages(ms, moveTo);
      folder.setFlags(ms, new Flags(Flags.Flag.DELETED), true);
      if (uidPlus) {
        folder.expunge(ms);
        return true;
      }
      return false;
    } catch (MessagingException | RuntimeException e) {
      throw failure(e);
    }
  }

  private Message[] present(List<Long> uids) throws MessagingException {
    Message[] found = folder.getMessagesByUID(uids.stream().mapToLong(Long::longValue).toArray());
    return Arrays.stream(found).filter(m -> m != null && !m.isExpunged()).toArray(Message[]::new);
  }

  /**
   * Waits for the server to say something changed in the folder (IDLE), at most {@link
   * #idleWindow} ({@link #firstIdleWindow} on a new connection or after mail was read). Ends at
   * once, with the connection kept, when the thread is interrupted. A server that does not end an
   * IDLE within {@link #idleEndGrace} of being asked has its connection closed.
   *
   * @return whether the server said something (else the window ended)
   * @throws InterruptedException if interrupted (a stop, or a trigger by hand)
   * @throws MailFailure if the connection failed
   */
  boolean idle() throws InterruptedException, MailFailure {
    CountDownLatch done = new CountDownLatch(1);
    CountDownLatch woke = new CountDownLatch(1);
    wake = woke;
    Duration window =
        lookSoon && firstIdleWindow.compareTo(idleWindow) < 0 ? firstIdleWindow : idleWindow;
    AtomicReference<Throwable> failed = new AtomicReference<>();
    Thread.ofVirtual()
        .name("email-idle")
        .start(
            () -> {
              try {
                folder.idle(true);
              } catch (Throwable t) { // handed to the waiting thread, which passes an Error on
                failed.set(t);
              } finally {
                done.countDown();
                woke.countDown();
              }
            });
    boolean said;
    try {
      said = woke.await(window.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      wake = null;
      if (!endIdle(done)) {
        Thread.interrupted();
        throw new MailFailure(
            MailFailure.Kind.OUTAGE,
            where + " did not end its IDLE when asked: the connection was closed",
            e);
      }
      throw e;
    }
    wake = null;
    if (done.getCount() > 0 && !endIdle(done)) {
      throw new MailFailure(
          MailFailure.Kind.OUTAGE,
          where
              + " did not answer within "
              + idleEndGrace.toSeconds()
              + " s when asked to end its IDLE: the connection was lost",
          null);
    }
    Throwable t = failed.get();
    if (t instanceof Error e) {
      throw e; // not a mail failure: passed on as it is, never put into words as one
    }
    if (t != null) {
      throw failure(t);
    }
    lookSoon = false; // an IDLE cut short by an interrupt does not count
    return said;
  }

  /**
   * Asks the server to end the IDLE (any command on the folder does), again until it has ended,
   * and closes the connection if it has not within the grace.
   *
   * @return whether it ended (false: the connection was closed)
   */
  private boolean endIdle(CountDownLatch done) {
    long until = System.nanoTime() + idleEndGrace.toNanos();
    Thread asker =
        Thread.ofVirtual()
            .name("email-idle-end")
            .start(
                () -> {
                  while (done.getCount() > 0 && System.nanoTime() < until) {
                    try {
                      folder.doCommand(p -> null); // waits for the IDLE to end, after DONE
                    } catch (MessagingException | RuntimeException e) {
                      return; // the connection failed: the IDLE ends with it
                    }
                    try {
                      done.await(50, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                      return;
                    }
                  }
                });
    boolean ended = false;
    boolean interrupted = false;
    while (true) {
      if (done.getCount() == 0) {
        ended = true;
        break;
      }
      long left = until - System.nanoTime();
      if (left <= 0) {
        break;
      }
      try {
        done.await(left, TimeUnit.NANOSECONDS);
      } catch (InterruptedException e) {
        interrupted = true; // ending the IDLE comes first
      }
    }
    if (!ended) {
      sockets.close(); // the server did not answer: the connection is dead
    }
    asker.interrupt();
    if (interrupted) {
      Thread.currentThread().interrupt();
    }
    return ended;
  }

  /** Whether the connection is still open, as far as the library knows. */
  boolean isOpen() {
    return folder.isOpen() && store.isConnected() && sockets.anyOpen();
  }

  private MailFailure failure(Throwable e) {
    return MailFailure.of(e, where, password);
  }

  /** Closes the connection at once, without waiting for the server. Safe from any thread. */
  @Override
  public void close() {
    sockets.close();
    quietly(store, null);
  }

  private static void quietly(IMAPStore store, Sockets sockets) {
    if (sockets != null) {
      sockets.close();
    }
    if (store != null) {
      try {
        store.close();
      } catch (MessagingException | RuntimeException ignored) {
        // the connection is gone already
      }
    }
  }
}
