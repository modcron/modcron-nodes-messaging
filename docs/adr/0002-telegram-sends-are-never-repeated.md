# 0002 A Telegram send is never repeated once it may have reached Telegram
**Status:** Accepted (7 Dec 2026)

**Context:** Telegram has no idempotency key. A send whose answer is lost (a timeout, a dropped connection, a 5xx from
a proxy) may or may not have been carried out, and a repeat would post the Telegram message twice in the chat.

**Decision:** Sends, edits, deletes and answers to button presses are POSTs through the kit's `KitHttp`, which never
sends a POST again once it may have reached the service. The error says it "may or may not have been carried out", and
the flow decides. Only a 429 (Telegram did nothing) is waited out and tried again, and so is a call whose connection
was never made. Reads (getMe, getUpdates, getFile, getChat) are GETs and are tried again. Rejected: retrying sends (a
duplicate in a person's chat cannot be taken back quietly); deduplicating with a key of our own (Telegram offers none).

**Consequences:** A lost answer is an error, not a duplicate. A flow that must deliver retries on its own terms (from
the error output). A long text split into parts says how many parts were sent when a later one fails.

**Note 30 Dec 2026:** between two parts of a long text the node keeps in its node context, by message id, how many parts were
sent and where the next one begins: a server stop, a deploy or a plugin update that falls in a wait there (a 429, a
connection that was not made) puts the message back into the inbox, and the node, handling it again, refuses it in words
instead of sending the first parts a second time. Rejected: going on with the rest, as the result would need every earlier
answer kept in the context. This does not hold for a server that ends without a stop before it saved the context, or for a context that
is full: the parts may then be sent again. After a server that ended without a stop, or a crash, the count kept can be too low, as it holds what was
done before the request under way and context is saved only from time to time: the error says to look at the chat first.
