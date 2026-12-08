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
