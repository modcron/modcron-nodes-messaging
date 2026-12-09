# 0005 After the UIDVALIDITY changes, Mail In reads again by the time mail was received
**Status:** Accepted (8 Dec 2026)

**Context:** A server may number a folder's mail anew (the folder made again, a restore, a migration); it says so by a
new UIDVALIDITY, and the saved highest UID then means nothing. Starting from the folder's end would lose the mail that
arrived while the node was away; reading the whole folder again would repeat everything.

**Decision:** The saved place also keeps when the newest mail emitted was received (INTERNALDATE) and the Message-IDs
emitted at that instant. On a new UIDVALIDITY, Mail In searches the folder from the day before that time and reads, in
UID order, the mail received after it (or at it, with a Message-ID not yet emitted), at most the newest 5,000; then it
goes on with mail newer than the folder's end. The node log says so. Rejected: starting at the end (loses mail);
reading everything (repeats it); keeping every Message-ID ever emitted (grows without end).

**Consequences:** Nothing is lost; a mail can come again only if the server gives it another received time, or it
had no Message-ID and arrived at the same second as the last one emitted. Mail emitted just before the change and not
yet marked read or moved is left as it is.
