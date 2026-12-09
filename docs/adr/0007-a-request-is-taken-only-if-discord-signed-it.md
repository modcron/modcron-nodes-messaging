# 0007 A request is taken only if Discord signed it, and recently
**Status:** Accepted (9 Dec 2026)

**Context:** Discord In's address is public, and what reaches it is acted on by flows. Discord signs every request with
the application's key (Ed25519, over the timestamp header and the body as received) and requires an endpoint to answer
401 to a bad signature, which it tests when the address is saved.

**Decision:** Every request is checked before anything else, with the Java platform's own Ed25519 (no library): the two
signature headers must be there, the signature must verify against the application's public key, and the timestamp must be
within 5 minutes of now. Anything else is answered 401 in one word and counted in the node log (the first 10, then every
hundredth). The key is read from the service at each request, so a changed key is used at once. A wrong key in the
service is an alarm and a 503 saying so, never a pass. Rejected: a library for it (the platform has it); skipping the
timestamp (a captured request could be sent again at any time); a longer or no allowance for a clock that is wrong (the
log line says the server's clock may be wrong).

**Consequences:** Nothing unsigned reaches a flow. A server whose clock is more than 5 minutes out refuses every real
request, and the node log says why. The body is parsed only after the signature holds.
