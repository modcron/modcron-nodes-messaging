# 0009 A SendGrid email is never sent again once it may have reached SendGrid, and attachments are streamed into the request
**Status:** Accepted (9 Dec 2026)

**Context:** `POST /v3/mail/send` has no idempotency key. An email whose answer is lost (a time-out, a dropped
connection, a 5xx from SendGrid or a gateway) may or may not be queued, and a repeat would email every recipient twice.
SendGrid takes attachments only as base64 text inside the JSON request, up to 30 MB in all; encoding a file first would
hold it, and its base64 text, in working memory, twice over for two emails at once.

**Decision:** The send is a POST through the kit's `KitHttp`, which never sends a POST again once it may have reached
the service. The error says "the email may have been sent", to check SendGrid's Email Activity before sending it again,
and the flow decides. Only a 429 (SendGrid took nothing) is waited out as `Retry-After` says, and a connection that was
never made is tried again. The request body is written as it is sent: the JSON up to the attachments is held, and each
attachment is read from the Modcron message and encoded block by block into the request, with its exact length computed
beforehand (so a file that changes size while it is read is an error, never a short body). *Largest email* (default 25
MiB, at most 30) is checked against that length before anything is sent.
Rejected: retrying 5xx answers and time-outs (a duplicate email cannot be recalled); building the request in memory
(a 25 MiB email would need about three times that on a 128 MB server); sending one email per recipient to avoid a shared
`personalizations` entry (it multiplies the sends, and a failure half-way leaves some recipients served).

**Consequences:** A lost answer is an error, not a duplicate. A flow that must deliver retries on its own terms, from the
error output, after checking.
