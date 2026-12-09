# Glossary

The words the messaging plugins use in their code, help texts, errors and docs. Modcron's own words (node, trigger,
flow, service, alarm, simulated, working memory) mean what the Modcron Node API says they mean. The plugin kit's words
(saved place, outage, refused sign-in, stuck, no resend once sent, answer cap, try) mean what the [plugin kit's glossary](https://github.com/modcron/modcron-plugin-kit/blob/main/GLOSSARY.md) says.

## Shared

**Limit test** — A test that runs a plugin at the smallest server Modcron is made for (a 128 MB heap, working memory
as a server sizes it) with its largest load at once, and checks the outcome is a result or a refusal in words, never an
exit. _Avoid_: stress test, load test, small-heap test.

**Modcron message** — What travels along a connection in a flow. Help texts say "Modcron message" in full wherever a
service's own message could be meant. _Avoid_: a bare "message" in texts about a messaging service.

## Telegram

**Allowed chats** — The chats a Telegram In hears, by id or username. Updates from any other chat are dropped and
counted in the node log. They still move the saved place on. Empty hears every chat.

**Bot** — A Telegram bot, held by a Telegram bot service (`telegram-bot`): its bot token and its Bot API server. Nodes
name the service and hold no token. _Avoid_: account, client.

**Bot API server** — Where a bot's calls go: Telegram's own (`https://api.telegram.org`) unless the owner runs one of
their own. _Avoid_: base URL, endpoint.

**Bot token** — The secret @BotFather gives for a bot. Telegram puts it in the address of every call, so it is a
secret of the kit's client too, blanked wherever an address is written. It is never in an error, a log line, an alarm or
a payload. _Avoid_: API key, password.

**Button press** — A person pressing a button the bot sent under a Telegram message. It arrives as a `callback_query`
update and must be answered (answer callback query). _Avoid_: click, callback (alone).

**Chat** — A Telegram conversation: private (with one person), a group, a supergroup or a channel. Named by its id (a
whole number, negative for groups and channels) or a channel's `@username`.

**File reference** — What an update carries of a file: its `fileId`, size and name. Nothing is downloaded unless asked
(Download files, or the get file operation). _Avoid_: file (for the reference), media.

**Long polling** — How Telegram In reads updates: `getUpdates` waits at Telegram (50 s) until something is new, and
the next poll follows at once (the kit's long-poll mode). It needs no address the internet can reach. One reader per
bot: a second one makes Telegram answer 409. _Avoid_: webhook (that is the other way, not built yet), streaming.

**Operation** — The one thing a Telegram node does per Modcron message: send message, send photo, send document, edit
message, delete message, answer callback query, get file or get chat. _Avoid_: action, command, method (for ours;
Telegram's methods are named as Telegram names them, such as `sendMessage`).

**Saved place (Telegram In)** — The next update id. It is saved after the update's Modcron message was sent, and
Telegram is told the update was taken only by the next `getUpdates` asking from it. _Avoid_: offset (Telegram's word for
the query parameter only), cursor.

**Send** — An operation that changes something at Telegram (send, edit, delete, answer). It is made once and never
repeated once it may have reached Telegram. Only a 429 is waited out and tried again.

**Telegram message** — A message in a Telegram chat, with a message id unique in its chat. Help texts say "Telegram
message" in full. _Avoid_: post (except a channel post), a bare "message".

**Update** — One thing Telegram tells a bot, numbered in order (`update_id`): a Telegram message, an edited one, a
channel post or a button press. Telegram In sends one Modcron message per update. Its kind is Telegram's name for it
(`message`, `edited_message`, `channel_post`, `callback_query`). _Avoid_: event, notification.

## Email

**Account** — An Email account service (`email-account`): its IMAP server (for Mail In), its SMTP server (for Send
Email), each with its security (TLS, STARTTLS or none) and port, one user and password, and a From address. Nodes name
the account and hold no password. _Avoid_: mailbox (for the account), profile, login.

**After emitting** — What Mail In does with a mail once it was emitted: mark read, move (to another folder) or leave.
It is done only for mail that was emitted whole, and only after the saved place saying so was written; a mail emitted
with its header only is left as it is. _Avoid_: archive, acknowledge, consume.

**Email** — One mail: in a folder (Mail In emits one Modcron message per email) or sent (Send Email sends one per
Modcron message). Help texts say "email" or "mail", never a bare "message". _Avoid_: message (alone), letter, post.

**Folder** — A folder of an account on its IMAP server, named as the server names it (INBOX, INBOX.Orders). IMAP's own
word is mailbox. _Avoid_: mailbox, label (Gmail's word), directory.

**Header only** — A mail Mail In emits without its body: larger than Largest email, or than this server's working
memory can read. `notFetched` says why in words; it is left as it is. _Avoid_: skipped, truncated.

**IDLE** — The IMAP command with which the server tells a waiting client of new mail at once. Mail In uses it where the
server offers it, renewing it every 5 minutes; else it looks every Check every seconds. _Avoid_: push, subscribe.

**Largest email** — The largest email a node reads whole (Mail In) or sends (Send Email), as written on the wire,
attachments included: 1 to 128 MiB, 25 by default. Past it a mail is read header only, or not sent, in words.
_Avoid_: max size, limit (alone).

**Renumbered folder** — A folder whose UIDVALIDITY changed: the server numbered its mail anew, so the UIDs saved mean
other mail now. Mail In then reads again, by the time each was received, the mail newer than the last one it emitted.
_Avoid_: reset, reindexed.

**Saved place (Mail In)** — The folder's UIDVALIDITY and the highest UID read, with the UIDs emitted whose after
emitting step is not done yet, saved after each page. Mail with a higher UID is new. _Avoid_: cursor, offset,
checkpoint.

**Send (email)** — Handing one email to the SMTP server. It is made once: from the moment its sender was named to the
server it is never repeated; a lost answer is an error saying it "may or may not have been sent". Recipients the server
refuses are named (rejected) while the others get the mail (accepted). _Avoid_: deliver (that is the server's part),
retry.

**UID, UIDVALIDITY** — IMAP's number of a mail in its folder, rising with each new mail, and the number that says which
numbering the UIDs belong to. Mail In names mail by these alone. _Avoid_: id, message number (IMAP's sequence numbers
change; Mail In never uses them).
