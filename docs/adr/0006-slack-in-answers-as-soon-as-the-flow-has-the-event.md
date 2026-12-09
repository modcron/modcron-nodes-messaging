# 0006 Slack In answers Slack as soon as the flow has taken the event
**Status:** Accepted (9 Dec 2026)

**Context:** Slack sends each event to the Request URL and wants a 200 within three seconds, else it sends the event
again (up to three times, with growing waits) and, if the address keeps failing, stops sending events at all. A flow
may take longer than three seconds, and Slack has no use for what the flow answers.

**Decision:** Slack In emits the event into the flow and answers 200 at once, without waiting for what the flow does
with it. A flow that is backed up (or a trigger that is disabled) answers 503, so Slack sends the event again. A repeat
is recognised by its event id, kept in memory for the last 5,000 events, and answered 200 without being sent. Rejected:
holding the request until the flow answers (a slow flow would make Slack send the event again and then stop sending);
keeping event ids in node context (a repeat after a restart is rare, because Slack repeats only what had no answer, and
the flow was already given the event; a cache that must survive upgrades would cost context space on every event).

**Consequences:** Slack In never carries a reply from the flow back to Slack: what the flow says goes out with Slack
Send. An event the flow took just before a crash is not lost, because Slack was already told 200 only after the emit
succeeded. A repeat that arrives after a restart is sent a second time, so a flow that must not act twice keeps the
`eventId` it was given.
