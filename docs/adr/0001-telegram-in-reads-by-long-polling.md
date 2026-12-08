# 0001 Telegram In reads by long polling, not a webhook (for now)
**Status:** Accepted for now (7 Dec 2026). Webhook mode comes later.

**Context:** Telegram gives a bot its updates either by `getUpdates` (the bot asks) or by a webhook (Telegram posts
to a public HTTPS address). Most Modcron servers have no address the internet can reach.

**Decision:** Telegram In asks with `getUpdates`, waiting up to 50 s at Telegram, on the kit's `PollingTrigger` in
long-poll mode (the next poll at once while all is well; the kit's waits, alarms and failing in trouble). The
saved place is the next update id, and Telegram is told an update was taken only by the next `getUpdates` that asks from
after it, so an update is confirmed only after its Modcron message was sent (a crash in between delivers it again). Rejected: a webhook first (needs a public
address and TLS on the server); confirming at once (an update lost if the flow refuses it).

**Consequences:** No public address is needed. Only one reader per bot: a second Telegram In, another program with the
token, or a webhook on the bot makes Telegram answer 409, which the node says in words. A poll holds one connection for up
to 50 s per Telegram In.
