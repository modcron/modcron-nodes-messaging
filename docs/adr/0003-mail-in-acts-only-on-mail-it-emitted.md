# 0003 Mail In marks read or moves only mail it emitted, after the place saying so is saved
**Status:** Accepted (8 Dec 2026)

**Context:** IMAP clients usually fetch a body with `BODY[]`, which marks the mail read as a side effect, and mark or
move mail in the same breath as they read it. A Mail In that did so would lose a mail whenever the flow refused it,
the node stopped part-way, or the server went away between the fetch and the emit: it would be read, but never emitted.

**Decision:** Bodies are only ever peeked at (`BODY.PEEK[]`); with *leave* the folder is opened read-only. The UIDs
emitted go into the saved place (`toAct`) with the page, and the after-emitting step (mark read, move) is done at the
start of the next look, once that place was saved; the next look follows at once. A mail emitted with its header only
is never acted on. Rejected: marking as the body is fetched (loses mail on a refusal or a crash); marking right after
the emit (the kit sends a page's items and then saves its place, with no word to the node in between: the next
look is the first moment the node knows the emit happened).

**Consequences:** A crash between an emit and the saved place emits that mail again, unread; never a mail marked read
that no flow saw. Moving needs MOVE, or UIDPLUS to remove only the mail moved; a server with neither gets copies and
the \Deleted flag, said in the node log.
