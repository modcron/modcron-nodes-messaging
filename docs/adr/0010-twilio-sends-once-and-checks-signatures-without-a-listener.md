# 0010 A Twilio message is never sent again once it may have reached Twilio, and Twilio's signature is checked on the standard HTTP In
**Status:** Accepted (9 Dec 2026)

**Context:** `POST …/Messages.json` has no idempotency key the plugin can rely on. A Twilio message whose answer is lost (a
time-out, a dropped connection, a 5xx from Twilio or a gateway) may or may not be queued, and a repeat would text the
recipient twice (and cost twice). Incoming Twilio messages and status callbacks are HTTP requests Twilio makes to the
server; Twilio signs each with HMAC-SHA1 of the called URL and the form fields, using the account's Auth token, with no
time in it.

**Decision:** The send is a POST through the kit's `KitHttp`, which never sends a POST again once it may have reached the
service. The error says "the Twilio message may have been sent", to check the Messaging logs before sending it again, and
the flow decides. Only a 429 (Twilio took nothing) is waited out, and a connection that was never made is tried again. A
201 whose answer cannot be read, or has no SID, says the same. Incoming requests are not heard by a listener of this
plugin: the standard HTTP In node holds the address, and the separate Twilio Check Signature node checks the signature
with the account's Auth token, sending a request on as valid (`out`) or not (`refused`, with words). The URL checked is
the one Twilio called, so it can be written in the node when a proxy changes it, and the standard port is tried written
out and left out.
Rejected: retrying 5xx answers and time-outs (a duplicate text cannot be recalled); a Twilio In trigger with its own
listener (a second way to open a port, and a second place for request limits); checking the signature with an API key's
secret (Twilio does not sign with it); a replay window (the signature has no time, so repeats are for the flow to drop by
the Twilio message's SID, which the help says).

**Consequences:** A lost answer is an error, not a duplicate text. A flow that must deliver retries on its own terms, from
the error output, after checking. Twilio's JSON webhooks (signed over a hash of the raw body) are refused in words, not
checked, because the HTTP In node gives the body already parsed.
