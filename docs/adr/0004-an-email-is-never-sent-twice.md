# 0004 An email is never sent twice once it may have reached the SMTP server
**Status:** Accepted (8 Dec 2026)

**Context:** SMTP has no way to tell a repeat from a new mail. If the connection is lost after the end of the mail was
sent and before the server answered, the server may have taken it; a retry would put a second copy in every inbox.

**Decision:** Send Email tries a connection again (three tries) only when it was never made, before anything was said
to the server. From the moment it names the sender (MAIL FROM) there is one try: an answer that refuses (4xx, 5xx) is an
error saying it was not sent; no answer is an error saying the email "may have been sent: check … before sending it again" (never sent again by the node).
Recipients refused while others were taken is a result, with the refused ones under `rejected`. Each email has a
Message-ID of our own, set before it is sent and written to the result. Rejected: retrying lost answers (duplicates in
people's inboxes cannot be taken back); a queue of our own (the SMTP server is the queue).

**Consequences:** A flow that must deliver decides itself, from the error output, whether to send again; the Message-ID
lets a receiving side see a repeat.
