// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Mail In's saved place in a folder, kept in node context through the kit (under {@code
 * kit.place}), the same in every version of the plugin:
 *
 * <ul>
 *   <li>{@code mailbox}: the account and folder it belongs to (user, server and folder; no
 *       secret). A place of another mailbox is not used: the node starts there as on a first run.
 *   <li>{@code uidValidity} and {@code last}: the folder's UIDVALIDITY and the highest UID read.
 *       Mail with a higher UID is new.
 *   <li>{@code toAct}: the UIDs emitted whose after-emitting step (mark read, move) is not done
 *       yet. It is done at the start of the next look, once this place has been saved, so only
 *       mail that was emitted is ever marked read or moved.
 *   <li>{@code queue}: UIDs at or below {@code last} still to be read first (the unread mail found
 *       on a first start, or the mail found again after the UIDVALIDITY changed), oldest first.
 *   <li>{@code lastReceived} and {@code lastIds}: when the newest mail emitted was received, and
 *       the Message-IDs emitted at that instant: how mail is found again after the UIDVALIDITY
 *       changed.
 * </ul>
 */
record Place(
    String mailbox,
    long uidValidity,
    long last,
    List<Long> toAct,
    List<Long> queue,
    Instant lastReceived,
    List<String> lastIds) {

  /** The form of the place; a later form reads this one. */
  static final int FORM = 1;

  /** The most Message-IDs kept for the newest instant. */
  static final int MOST_IDS = 50;

  Place {
    toAct = List.copyOf(toAct);
    queue = List.copyOf(queue);
    lastIds = List.copyOf(lastIds);
  }

  static Place start(String mailbox, long uidValidity, long last, List<Long> queue) {
    return new Place(mailbox, uidValidity, last, List.of(), queue, null, List.of());
  }

  Place withToAct(List<Long> uids) {
    return new Place(mailbox, uidValidity, last, uids, queue, lastReceived, lastIds);
  }

  /**
   * After a page: {@code read} are the UIDs read (each emitted, or passed over), {@code emitted}
   * those to act on, and the newest received time with its Message-IDs.
   */
  Place after(List<Long> read, List<Long> act, Instant received, List<String> ids) {
    long l = last;
    List<Long> q = new ArrayList<>(queue);
    for (long uid : read) {
      if (!q.remove(Long.valueOf(uid))) {
        l = Math.max(l, uid);
      }
    }
    List<Long> a = new ArrayList<>(toAct);
    a.addAll(act);
    Instant r = lastReceived;
    List<String> li = new ArrayList<>(lastIds);
    if (received != null) {
      if (r == null || received.isAfter(r)) {
        r = received;
        li = new ArrayList<>(ids);
      } else if (received.equals(r)) {
        li.addAll(ids);
      }
    }
    if (li.size() > MOST_IDS) {
      li = li.subList(li.size() - MOST_IDS, li.size());
    }
    return new Place(mailbox, uidValidity, l, a, q, r, li);
  }

  JsonNode json() {
    ObjectNode o = Support.F.objectNode();
    o.put("form", FORM);
    o.put("mailbox", mailbox);
    o.put("uidValidity", uidValidity);
    o.put("last", last);
    ArrayNode a = o.putArray("toAct");
    toAct.forEach(a::add);
    ArrayNode q = o.putArray("queue");
    queue.forEach(q::add);
    if (lastReceived != null) {
      o.put("lastReceived", lastReceived.toString());
    }
    ArrayNode ids = o.putArray("lastIds");
    lastIds.forEach(ids::add);
    return o;
  }

  /** The place saved, or null if there is none (or it is not one this plugin wrote). */
  static Place of(JsonNode j) {
    if (j == null || !j.isObject() || !j.has("mailbox") || !j.has("last")) {
      return null;
    }
    List<Long> act = new ArrayList<>();
    j.path("toAct").forEach(n -> act.add(n.asLong()));
    List<Long> queue = new ArrayList<>();
    j.path("queue").forEach(n -> queue.add(n.asLong()));
    List<String> ids = new ArrayList<>();
    j.path("lastIds").forEach(n -> ids.add(n.asString()));
    Instant r = null;
    if (j.hasNonNull("lastReceived")) {
      try {
        r = Instant.parse(j.path("lastReceived").asString());
      } catch (RuntimeException e) {
        r = null;
      }
    }
    return new Place(
        j.path("mailbox").asString(""),
        j.path("uidValidity").asLong(),
        j.path("last").asLong(),
        act,
        queue,
        r,
        ids);
  }

  /** In words, for the node log. */
  String words() {
    return "UID " + last + " of UIDVALIDITY " + uidValidity;
  }
}
