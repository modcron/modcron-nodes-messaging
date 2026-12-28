# Glossary

The words the messaging plugins use in their code, help texts, errors and docs. Modcron's own words (node, trigger,
flow, service, alarm, simulated, working memory) mean what the Modcron Node API says they mean. The plugin kit's words
(saved place, outage, refused sign-in, stuck, no resend once sent, answer cap, try) mean what the [plugin kit's glossary](https://github.com/modcron/modcron-plugin-kit/blob/main/GLOSSARY.md) says.

## Shared

**Not set up yet** — A service that exists but has not been given what the node needs (a bot token, an App token, a signing secret, a mail server). It is waiting for a person, not failing: the node's status says what is missing and where it comes from ("Telegram is not set up yet: the bot service 'x' needs its bot token (from @BotFather)."), no alarm is raised, and a polling node waits and starts by itself once the service has it. _Avoid_: failed, broken, error (for a service), "has no token" as the whole message.

**Limit test** — A test that runs a plugin at the smallest server Modcron is made for (a 512 MB heap, working memory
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

**Attachment name (in an email)** — The name an attachment's part carries in a sent email: the Modcron attachment's
name with control characters (line breaks included) as `_`, cut to 255 bytes of UTF-8. The node log says which names it
changed. _Avoid_: sanitised name, escaped name.

**Original name** — The name an attachment had before a node renamed it, because another attachment of the same message
had that name. Shown in the result as `originalName` (Mail In's `payload.attachments`, Microsoft Mail's get-attachment);
only a renamed attachment has it. _Avoid_: old name, real name.

**Email** — One mail: in a folder (Mail In emits one Modcron message per email) or sent (Send Email sends one per
Modcron message). Help texts say "email" or "mail", never a bare "message". _Avoid_: message (alone), letter, post.

**Folder** — A folder of an account on its IMAP server, named as the server names it (INBOX, INBOX.Orders). IMAP's own
word is mailbox. _Avoid_: mailbox, label (Gmail's word), directory.

**Header only** — A mail Mail In emits without its body: larger than Largest email, or than this server's working
memory can read. `notFetched` says why in words; it is left as it is. _Avoid_: skipped, truncated.

**IDLE** — The IMAP command with which the server tells a waiting client of new mail at once. Mail In uses it where the
server offers it, renewing it every 5 minutes; else it looks every Check every seconds. _Avoid_: push, subscribe.

**Largest email** — The largest email a node reads whole (Mail In) or sends (Send Email), as written on the wire,
attachments included: 1 to 128 MB, 25 by default. Past it a mail is read header only, or not sent, in words.
_Avoid_: max size, limit (alone).

**Renumbered folder** — A folder whose UIDVALIDITY changed: the server numbered its mail anew, so the UIDs saved mean
other mail now. Mail In then reads again, by the time each was received, the mail newer than the last one it emitted.
_Avoid_: reset, reindexed.

**Saved place (Mail In)** — The folder's UIDVALIDITY and the highest UID read, with the UIDs emitted whose after
emitting step is not done yet, saved after each page. Mail with a higher UID is new. _Avoid_: cursor, offset,
checkpoint.

**Send (email)** — Handing one email to the SMTP server. It is made once: from the moment its sender was named to the
server it is never repeated; a lost answer is an error saying it "may have been sent: check before sending it again". Recipients the server
refuses are named (rejected) while the others get the mail (accepted). _Avoid_: deliver (that is the server's part),
retry.

**UID, UIDVALIDITY** — IMAP's number of a mail in its folder, rising with each new mail, and the number that says which
numbering the UIDs belong to. Mail In names mail by these alone. _Avoid_: id, message number (IMAP's sequence numbers
change; Mail In never uses them).

## Slack

**Allowed channels (Slack In)** — The channels a Slack In hears, by Slack ID. Events from any other channel are dropped and counted in the node log. Empty hears every channel the bot is in.

**Bot (Slack)** — A Slack app installed in a workspace, held by a Slack bot service (`slack-bot`): its bot token, its signing secret and its Web API server. Nodes name the service and hold no secret. _Avoid_: account, workspace (for the service).

**Bot token** — The secret (`xoxb-…`) Slack Send and the token check act with. Never in an error, a log line, an alarm or a payload. _Avoid_: API key, password.

**Channel** — Where something is said in Slack: a public or private channel, a group conversation or a conversation with one person, named by its Slack ID (`C…`, `G…`, `D…`). A person's ID (`U…`) as the channel of a post writes to them in the bot's own conversation. _Avoid_: room, chat.

**Event** — One thing Slack tells the app through the Events API, with an event id unique to it: a Slack message (`message`) or a mention of the bot (`app_mention`). Slack In sends one Modcron message per event. _Avoid_: update, notification.

**Operation (Slack Send)** — The one thing Slack Send does per Modcron message: post message or upload file. _Avoid_: action, command.

**Repeat** — An event Slack sends again because it had no answer in time. Slack In recognises it by its event id and answers 200 without sending it again.

**Request URL** — The address Slack calls with events: the HTTP listener for flows plus the node's path. It must be reachable from the internet.

**Signing secret** — The secret Slack signs every request with. Slack In reads a request only if its signature (and a timestamp within five minutes) is right. _Avoid_: verification token (Slack's older, unsigned way, not used).

**Slack message** — A message posted in a Slack channel, identified in its channel by its `ts`. Help texts say "Slack message" in full. _Avoid_: a bare "message", post (for the Slack message itself).

**Thread** — The replies under one Slack message, named by that message's `ts`. A Modcron message's `threadTs` is the thread an event was said in, `ts` the event's own Slack message.

**ts** — A Slack message's id in its channel: seconds, a dot and digits, such as `1765000000.000100`.

## Discord

**Allowed servers** — The servers a Discord In hears, by ID. Interactions from any other server (and from private
chats) are answered "This is not available here." and counted in the node log. Empty hears every server the
application is in. _Avoid_: guilds (Discord's own word, kept in `payload.guildId`), whitelist.

**Application** — A Discord application made in the Developer Portal, held by a Discord application service
(`discord-app`): its public key (a secret), optionally its ID, and the API server. Discord In and the Discord node's
*interaction* way use it. _Avoid_: app (in texts; the field is `app`), bot (a bot is the application's bot user).

**Bucket** — Discord's group of calls that share one rate limit. Each answer names it, says how many calls are left and
when it refills; the Discord node keeps that for each webhook, channel or application and waits before a call that would
be refused. _Avoid_: quota, rate.

**Discord message** — A message in a Discord channel, as opposed to a Modcron message. Help texts say so in full.
_Avoid_: a bare "message".

**Interaction** — What Discord sends to the application's endpoint when a person uses a slash command, presses a button,
chooses in a menu or fills in a form (and its PING and autocomplete requests). Each becomes one Modcron message from
Discord In. _Avoid_: event, command (alone: a command is one kind).

**Interaction token** — The credential in an interaction (`payload.token`) that answers it, valid for 15 minutes. It is
a secret of the kit's client, blanked wherever an address is written, and never in an error, a log line or the preview.
_Avoid_: webhook token (a different secret), bot token.

**Thinking** — Discord In's first answer to a command or a form, within Discord's 3 seconds: Discord shows *the
application is thinking* until the flow's follow-up replaces it. A button press or menu choice is acknowledged silently
instead. _Avoid_: defer, acknowledge (alone).

**Webhook** — A URL for one Discord channel, made in Channel settings, Integrations, held by a Discord webhook service
(`discord-webhook`). The whole URL is the secret. _Avoid_: hook, integration.

## SendGrid

**Account (SendGrid)** — A SendGrid account, held by a SendGrid account service (`sendgrid-account`): its API key, its region and its default sender. Nodes name the service and hold no secret. _Avoid_: client, subuser.

**Accepted** — SendGrid has taken the email (status 202) and gives it an `X-Message-Id`. It is not yet delivered: delivery is in SendGrid's Email Activity. _Avoid_: sent (for what SendGrid answered), delivered.

**API key** — The secret (`SG.…`) the SendGrid node signs in with. Never in an error, a log line, an alarm, a simulated result or a payload; a simulated result shows `SG.••••••••`. _Avoid_: token, password.

**Default sender** — The From of an email whose node gives none, held by the account. SendGrid sends only from a verified sender or domain. _Avoid_: from address (for the service's field).

**Dynamic template** — A template kept in SendGrid (its id is `d-` and 32 letters or digits) that gives an email its content, and its subject unless the node gives one, from the template data. _Avoid_: legacy template (not taken), layout.

**Message ID (SendGrid)** — The `X-Message-Id` SendGrid gives an accepted email, written to the result as `messageId`. It is SendGrid's own, not the email's `Message-ID` header. _Avoid_: id (alone).

**Region** — Where a SendGrid account's data lives: global or EU. A key works only in its account's region. _Avoid_: datacenter, endpoint.

**Send at** — The time SendGrid should send an email: not in the past, at most 72 hours ahead. Empty sends at once. _Avoid_: schedule, delay.

**May have been sent** — What a failed SendGrid call says once the email may have reached SendGrid and no clear answer came (a lost connection, a time-out, a 5xx): check before sending it again, as the node never does. A refusal (4xx) and an unreachable server say "nothing was sent". _Avoid_: failed (for this case), try again.

## Twilio

**Account (Twilio)** — A Twilio account, held by a Twilio account service (`twilio-account`): its Account SID, its Auth token or an API key with its secret, a default sender and optionally an API server. Nodes name the service and hold no secret. _Avoid_: client, subaccount (a subaccount is another account with its own Account SID and Auth token).

**API key** — A Twilio API key: its SID (`SK…`) and its secret. Twilio Send signs in with it when the account service has one, else with the Auth token. It cannot check webhooks. _Avoid_: token, password.

**Auth token** — The secret of a Twilio account. Twilio Send signs in with it (without an API key), and it is what Twilio signs webhooks with, so Twilio Check Signature needs it. Never in an error, a log line, an alarm, a simulated result or a payload. _Avoid_: API key, password.

**Channel** — How a Twilio message travels: SMS or WhatsApp. With WhatsApp, `whatsapp:` is put in front of To and From when it is not there. _Avoid_: type, medium.

**Check Signature** — Twilio Check Signature: it checks the `X-Twilio-Signature` of a request made to an HTTP In node, and sends it on as valid (`out`) or not (`refused`). It opens no listener of its own. _Avoid_: validate webhook, verify.

**Default sender (Twilio)** — The From of a Twilio message whose node gives neither From nor a Messaging service, held by the account. _Avoid_: from number (for the service's field).

**Messaging service** — A Twilio Messaging service (`MG…`): it picks the sender of a Twilio message from its pool. Given instead of From, never with it.

**May have been sent (Twilio)** — What a failed Twilio call says once the Twilio message may have reached Twilio and no clear answer came (a lost connection, a time-out, a 5xx, an answer that cannot be read): check Twilio's Messaging logs before sending it again, as the node never does. A refusal (4xx) and an unreachable server say "nothing was sent". _Avoid_: failed (for this case), try again.

**Queued** — Twilio has taken a Twilio message (status 201, with its SID) and will send it. It is not yet delivered: how it goes on is told by the Status callback URL, or is in the Messaging logs. _Avoid_: sent (for what Twilio answered), delivered.

**Refused (Check Signature)** — A request whose signature is missing, does not match, or whose body is not Twilio's form. It leaves by `refused` with the reason in words at the result path. The node log counts it. _Avoid_: rejected, invalid (for the output).

**Status callback URL** — An address Twilio calls each time a Twilio message's status changes. It is taken by an HTTP In node and checked by Twilio Check Signature, which calls such a request `kind: status`.

**Twilio message** — One SMS or WhatsApp text, with a SID (`SM…`, or `MM…` with media) unique in its account. Help texts say "Twilio message" in full. _Avoid_: a bare "message", text (alone), SMS (for both channels).

## Push

**Push** — One notification sent through Pushover, ntfy or Gotify by the Push node. _Avoid_: alert, message (for the push itself), notification service.

**Service (Push)** — Pushover, ntfy or Gotify, chosen in the Push node's *Service* field and held by its own service type (`pushover-account`, `ntfy-server`, `gotify-server`), which holds the tokens or the sign-in. Nodes hold no secret. _Avoid_: provider, backend.

**Priority** — The one scale of the Push node (*lowest, low, normal, high, urgent*), which each service gets in its own numbers. _Avoid_: importance, level.

**Topic** — The name an ntfy push is published to; whoever knows an open topic's name can read it. _Avoid_: channel.
