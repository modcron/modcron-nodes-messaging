# 0006 Discord In answers "thinking" itself, within Discord's 3 seconds
**Status:** Accepted (9 Dec 2026)

**Context:** Discord waits 3 seconds for an interaction's first answer, and a flow may take longer (a lookup, a human, a
queue). Holding the request open for the flow, as HTTP In's wait mode does, would time out whenever the flow is slow, and
the person sees "the application did not respond".

**Decision:** Discord In answers at once itself: PING with a PONG, a command or a form with "thinking" (a deferred answer),
a button press or menu choice with a silent acknowledgement, and an autocomplete request with no choices. The flow answers
later, through the Discord node's *interaction* way, using the interaction's token (valid for 15 minutes). The answer is
sent only after the interaction was handed to the flow, so a flow that is backed up is told to Discord as a 503 and the
interaction is not half taken. Rejected: holding the request for a flow's answer (a 3 second limit the flow cannot keep);
answering before handing over (an interaction would be "taken" and lost when the flow is backed up).

**Consequences:** The flow needs no HTTP Response node. A command always shows "thinking" first, so a flow that never
answers leaves it until Discord's own 15 minutes end. A reply that must be private is chosen in Discord In (Discord fixes
it with the first answer). Autocomplete is not served in version 1.
