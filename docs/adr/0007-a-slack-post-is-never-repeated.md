# 0007 A Slack post is never repeated once it may have reached Slack, and an upload is three calls made once each
**Status:** Accepted (9 Dec 2026)

**Context:** Slack's `chat.postMessage` has no idempotency key. A post whose answer is lost (a timeout, a dropped
connection, a 5xx from a proxy) may or may not be in the channel, and a repeat would post it twice for everyone to see.
Uploading a file takes three calls (a place for it, its bytes, and sharing it), and the bytes go to another address.

**Decision:** Posts and the upload calls are POSTs through the kit's `KitHttp`, which never sends a POST again once it
may have reached the service; the error says it "may or may not have been carried out", and the flow decides. Only a
429 (Slack did nothing) is waited out for as long as Slack's `Retry-After` says, and tried again. Each upload step is
made once, and the error says which step stopped. Slack answers most refusals with status 200 and `ok:false`; those
are put in words. The bytes go only to a Slack address or to the Web API server itself, and never with the bot token.
Rejected: retrying posts (a duplicate in a channel cannot be taken back quietly); sending the file's bytes wherever the
answer says (a bad answer could send a file, or the token, elsewhere).

**Consequences:** A lost answer is an error, not a duplicate. A flow that must deliver retries on its own terms, from
the error output. A file whose bytes arrived but whose sharing failed is in Slack, unshared, and the error says so.
