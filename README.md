# modcron-nodes-messaging

Messaging plugins for [Modcron](https://github.com/modcron). Each folder here is one plugin: its own Maven module, its own version, its own jar. The words these plugins use are in [GLOSSARY.md](GLOSSARY.md), and the decisions behind their less obvious rules are in [docs/adr/](docs/adr/).

| Plugin | Folder | Plugin id | Node types | Service types |
|---|---|---|---|---|
| Telegram | `telegram` | `modcron-nodes-telegram` | `telegram-in`, `telegram` | `telegram-bot` |
| Email | `email` | `modcron-nodes-email` | `email-in`, `email-send` | `email-account` |
| Slack | `slack` | `modcron-nodes-slack` | `slack-in`, `slack-send` | `slack-bot` |

**Status: beta.** The Telegram plugin has **not yet been tried against the real Telegram**. Its tests run against a stand-in for the Bot API, and `api.telegram.org` is never called by them. The Email plugin has **not yet been tried against a real mail provider**: its tests run against a local test mail server. The Slack plugin has **not yet been tried against a real Slack workspace**: its tests run against a stand-in for the Web API, and `slack.com` is never called by them. Try them with accounts of your own and tell us what you find.

## How these plugins are built

- **On the plugin kit.** Every plugin uses the kit's pollers (`PollingTrigger`) and test helpers; every plugin that calls a web service uses [modcron-plugin-kit](https://github.com/modcron/modcron-plugin-kit) (Apache-2.0) for its HTTP calls (`KitHttp`), its pollers (`PollingTrigger`) and its tests (`FakeService`, `PollerMatrix`, `SmallServer`). The kit is **shaded into each plugin's jar and relocated** under that plugin's package (`com.modcron.nodes.telegram.kit`), so two plugins built on different kit versions never share its classes. The Telegram plugin bundles no other library. The Email plugin contains Angus Mail and Jakarta Mail (EPL-2.0 or GPL-2.0 with Classpath Exception) and Jakarta Activation (BSD-3-Clause), each as its own unmodified jar in the plugin jar's `lib/`, not relocated (see its NOTICE). The Node API and Jackson come from the server.
- **One jar per plugin.** `mvn -pl telegram -am verify` builds and tests one plugin alone and writes `telegram/target/modcron-nodes-telegram-<version>.jar`. Its manifest carries the plugin descriptor (`Modcron-Plugin-Id`, `-Name`, `-Version`, `-Repository: modcron/modcron-nodes-messaging`). The Node API version it was built for is recorded by the Node API's annotation processor.
- **Needs Node API 0.5 or newer** (`host.httpClient(TlsTrust)`, `host.simulating()`, `MULTISELECT`): it loads on Modcron servers whose Node API is 0.5 or later, and a server with 0.4 (such as 0.3.0-rc1) refuses it. The jar records the Node API it was built for in `META-INF/modcron/node-api-version`, which every server since Node API 0.4 reads first, so the manifest carries no `Modcron-Node-API-Version`.

## Build

Needs Java 26 or newer and Maven. It compiles against the [Modcron Node API](https://github.com/modcron/modcron-node-api) (`com.modcron:modcron-node-api`; its [releases page](https://github.com/modcron/modcron-node-api/releases) has the jar and the `mvn install:install-file` command in its README). Its tests run on Modcron's engine and test harness, which are not public yet, so the full `mvn verify` cannot be run from outside yet. The plugin kit is public ([modcron-plugin-kit](https://github.com/modcron/modcron-plugin-kit)) but in no Maven repository: build it from source (`mvn install` in a checkout of it) after installing the Node API.

```
mvn verify                      # every plugin, with its tests
mvn -pl telegram -am verify     # one plugin
mvn -pl email -am verify        # the Email plugin (its tests start a local test mail server)
mvn -pl slack -am verify        # the Slack plugin (its tests run against a stand-in for Slack's Web API)
```

`release.sh <folder>` makes a GitHub release of one plugin, tagged `<plugin id>/v<version>` (such as `modcron-nodes-telegram/v0.1.0`), with its jar and its `.sha256` attached. Each plugin has its own version and its own releases; the parent pom is never released.

## Telegram

Two node types and a service, in the palette category **Telegram**.

### The service: Telegram bot (`telegram-bot`)

Make a bot with [@BotFather](https://t.me/BotFather) in Telegram and copy its token. Under Services, create a **Telegram bot** service, and pick it in each node's *Bot* field. Nodes hold no token.

| Field | Meaning |
|---|---|
| Bot token | the token @BotFather gave (`123456789:AAF…`). A secret field: kept in the secrets store, never shown again, never written to a log line, an error or a Modcron message. Telegram puts the token in the address of every call (`/bot<token>/sendMessage`), so the kit blanks it wherever it writes an address. |
| Bot API server | `https://api.telegram.org` unless you run a [Bot API server](https://github.com/tdlib/telegram-bot-api) of your own |

Each node checks the token with `getMe` when it starts, and writes the bot's `@username` to the node log. A node in the UI's preview does this too, because `getMe` changes nothing. A refused token raises the node's alarm.

### Telegram In (`telegram-in`)

What people send the bot, as one Modcron message per **update**. It uses **long polling** (`getUpdates`, which waits up to 50 s at Telegram for something new) in the kit's long-poll mode: while all is well, the next poll follows the last at once. The server needs no address the internet can reach. Webhook mode, for a server that can be reached from outside, comes later.

| Field | Meaning |
|---|---|
| Bot | the Telegram bot service |
| Updates | which updates to receive: `message`, `edited_message`, `channel_post`, `callback_query` (a press of a button the bot sent). Default: message and callback_query |
| Allowed chats | optional chat ids (`123456789`, `-1001234567890`) or usernames (`@channel`). Updates from other chats are dropped, and the node log counts them. **Anyone can find and message a bot**: name the chats here for any flow that acts on commands. |
| Download files | off: files are references only (`fileId`, size, name). On: each file up to *Largest file (MiB)* (default 8, at most 20, Telegram's limit for bots) is downloaded and put on the Modcron message as an attachment. A larger file stays a reference, and `notDownloaded` says why. |

The payload has the same shape for every kind of update:

```json
{ "updateId": 1000, "kind": "message", "messageId": 5,
  "chat": {"id": 111, "type": "private", "title": "Ada Lovelace", "username": "ada"},
  "from": {"id": 111, "username": "ada", "name": "Ada Lovelace", "isBot": false},
  "text": "hi", "date": "2026-12-07T21:06:37Z", "replyTo": 4,
  "files": [{"kind": "document", "fileId": "BQAC…", "fileUniqueId": "AgAD…", "size": 1000, "name": "report.pdf", "mimeType": "application/pdf"}],
  "callbackQueryId": "…", "data": "yes",
  "update": { "…": "Telegram's whole update, as it came" } }
```

`text` is the caption for a photo or document. For a button press, `messageId` and `chat` are those of the Telegram message the button was under, and `data` is the button's callback data.

- **Nothing lost; after a crash an update can arrive twice.** The saved place is the next update id. It is saved only after the update's Modcron message was sent. Telegram is told an update was taken only by the next `getUpdates`, which asks from after it. So a restart, a redeploy or an upgrade goes on exactly where it was; a crash between sending a Modcron message and saving the place delivers that update again.
- **One reader per bot.** Telegram lets one `getUpdates` run per bot. A second Telegram In with the same bot (on this or another server), another program with the token, or a webhook set on the bot makes Telegram answer 409. The node log says that in words. If the 409 stays, the trigger fails after 5 polls in a row.
- **Trouble.** An outage (unreachable, 429, 5xx) raises the alarm and keeps trying, in steps of 10 s that grow while it lasts. A refused token (401) raises it at once and fails the trigger after 5 polls in a row. Both come from the kit's `PollingTrigger`; the next poll that works goes back to long polling.
- **Triggered by hand** it looks once, without waiting at Telegram. While a long poll is open (most of the time) it answers "It is already being triggered": the open poll gets anything new at once anyway.

### Telegram (`telegram`)

One operation per Modcron message. The **Chat** defaults to `{{payload.chat.id}}`, so *Telegram In → Telegram* answers in the chat it was spoken to. Telegram's `result` goes to the **Result path** (default `payload.telegram`, which keeps the rest of the payload).

| Operation | Telegram method | Notes |
|---|---|---|
| send message | `sendMessage` | text up to 4096 characters; parse mode none, MarkdownV2 or HTML; *Reply to* a Telegram message id; buttons (inline keyboard) with callback data or a URL. *Split long text* (off by default, parse mode none only) sends a longer text as several Telegram messages. |
| send photo, send document | `sendPhoto`, `sendDocument` | from an attachment of the Modcron message (an upload: photo up to 10 MB, document up to 50 MB) or from a URL or file id; the text is the caption (up to 1024) |
| edit message | `editMessageText` | the Telegram message id defaults to `{{payload.messageId}}` |
| delete message | `deleteMessage` | |
| answer callback query | `answerCallbackQuery` | defaults to `{{payload.callbackQueryId}}`; the text (up to 200) is the notice Telegram shows; *Show as alert* |
| get file | `getFile`, then the file | downloads into an attachment, up to *Largest file (MiB)* (default 8, at most 20). A larger file is refused in words, before the download when Telegram gives its size. |
| get chat | `getChat` | |

- **Errors** go to the error output in Telegram's words: `Telegram answered 403: Forbidden: bot was blocked by the user`.
- **A send is never repeated** once it may have reached Telegram. Sends, edits, deletes and answers are POSTs, and Telegram has no way to tell a repeat from a new one. After a lost connection, a timeout or a 5xx, the error ends "the request may or may not have been carried out (not repeated, as it is not safe to repeat)", and the flow decides what to do. A **429** says Telegram did nothing, so it is waited out (Telegram's `retry_after`, at most 60 s) and tried again. A longer wait is said in the error. Reads (`getMe`, `getFile`, `getChat`) are also tried again after a lost connection or a 502, 503 or 504.
- **Simulated** (the UI's preview), nothing is sent. The result shows the method, the chat and the text or file that would be sent. *get file* and *get chat* read from Telegram once, and *get file* downloads nothing.
- **Limits in words.** Text over 4096 characters, a caption over 1024, callback data over 64 bytes, an upload over Telegram's cap, and a download over the node's limit are each refused in words before anything is sent. Answers are read under the server's working memory (the kit's answer caps).

### Tests

The tests run against the kit's `FakeService` standing in for the Bot API. They cover long-poll paging from the saved offset, a restart with no loss and no repeat, 409, 401, 429 with `retry_after`, no resend after a lost connection, allowed chats, file download limits, simulation, and that the bot token never appears in a log line, an error, an alarm or a payload. The kit's `PollerMatrix` runs against Telegram In. The **limit test** runs Telegram In with a burst of 1,000 updates and *get file* at its limit, at once, in a JVM with a 128 MB heap (`SmallHeap`, `SmallServer`). The result must be a result or a refusal in words, never an exit.

## Email

Two node types and a service, in the palette category **Email**. OAuth sign-in (Gmail, Outlook) is not here: those
accounts have plugins of their own; an app password works here.

Contains Angus Mail and Jakarta Mail (EPL-2.0 or GPL-2.0 with Classpath Exception). They travel as their own unmodified jars in the plugin's `lib/`, so
the plugin needs a Modcron server that loads the jars in a plugin's `lib/`. A server that has its own copy of Jakarta
Mail, Angus Mail or Jakarta Activation on its class path would use that copy in place of the plugin's: there the
Email nodes are refused at deploy, in words naming the copy.

### The service: Email account (`email-account`)

| Field | Meaning |
|---|---|
| IMAP server, IMAP security, IMAP port | where Mail In reads mail: `imap.example.com`; TLS (993, the default), STARTTLS (143) or none (143). Empty port: the usual one for the security. Leave the server empty for an account that only sends. |
| SMTP server, SMTP security, SMTP port | where Send Email sends: `smtp.example.com`; STARTTLS (587, the default), TLS (465) or none (25). Leave the server empty for an account that only reads. |
| User | who to sign in as, often the address itself. Empty: no sign-in (a relay that takes mail without one). |
| Password | the password, or an app password where the provider asks for one. A secret field: kept in the secrets store, never shown again, never written to a log line, an alarm, an error or a Modcron message. |
| From address, From name | what Send Email sends from unless a node says otherwise. Empty: the user, when it is an address. |
| Don't check the server's certificate | off by default. On: TLS takes any certificate (self-signed, expired, another name), for a server on a network you trust whose certificate cannot go in `modcron.tls.extra-certificates`. The draft check and each node's log say so. |

**STARTTLS is required when chosen**: a server that does not offer it is refused in words, and nothing (not the
password) is sent in the clear. Only plain sign-ins (PLAIN, LOGIN) are offered.

### Mail In (`email-in`)

The new mail in one folder, one Modcron message per email, oldest first.

| Field | Meaning |
|---|---|
| Account | the Email account service |
| Folder | as the server names it: `INBOX` (default), `INBOX.Orders`, `Orders` |
| After emitting | `mark read` (default), `move` (to *Move to folder*, which must exist) or `leave` (the folder is opened read-only) |
| On first start | `new mail only` (default): mail arriving from then on; `unread mail too`: also the unread mail already there, oldest first, at most the newest 5,000 |
| Attachments | on (default): each becomes an attachment of the Modcron message; off: listed only |
| Largest email (MiB) | 1 to 128, default 25: the largest mail read whole |
| Use IDLE, Check every (seconds) | IDLE where the server offers it (mail arrives in seconds); else, or when off, a look every 60 s (10 to 3600) |

```json
{ "uid": 42, "uidValidity": 1765000000, "folder": "INBOX",
  "messageId": "<abc@example.org>", "subject": "Invoice 4711",
  "from": {"address": "grace@example.org", "name": "Grace Hopper"},
  "to": [{"address": "ada@example.com", "name": "Ada"}], "cc": [], "replyTo": [],
  "date": "2026-12-08T09:30:00Z", "receivedAt": "2026-12-08T09:30:02Z", "size": 48213, "flags": [],
  "text": "Hello…", "html": "<p>Hello…</p>",
  "attachments": [{"name": "invoice.pdf", "contentType": "application/pdf", "size": 40112,
                   "inline": false, "attachment": "invoice.pdf"}],
  "inReplyTo": null, "references": null,
  "headers": {"x-mailer": ["…"], "…": ["…"]} }
```

Lines of `text` and `html` end in a line feed. `headers` holds every header field (lower-case names, each a list of
values, up to 64 KiB; `headersCut` says when more was left out).

- **Nothing lost, nothing marked that was not emitted.** The saved place is the folder's UIDVALIDITY and the highest
  UID read. Bodies are only peeked at, so reading never marks a mail read. A mail is marked read or moved only after
  it was emitted *and* the place saying so was saved (the next look, which follows at once). A restart, an upgrade or
  a dropped connection goes on where it was; a crash just after an emit can emit that mail again, unread.
- **Trouble.** A dropped connection, a server that cannot be reached or does not answer, or a certificate that fails
  the check raises the node's alarm and connects again, waiting longer each time (the kit's outage). An IDLE is renewed
  every 5 minutes; a server that does not answer within 30 s when asked to end it has its connection closed and made
  again. A refused sign-in raises the alarm at once and fails the trigger after 5 tries in a row. A missing folder
  fails it after 5, in words.
- **Large mail.** A mail over *Largest email*, or larger than this server's working memory can read (about one and
  three quarters of its size, counted as it is read), is emitted with its header fields only; `notFetched` says why,
  and it is left as it is for a person. A mail that fits but finds the memory taken just now waits, with the alarm,
  and is read at the next look.
- **A renumbered folder** (its UIDVALIDITY changed: made again, restored) is read again from the time the last mail
  emitted was received, skipping the Message-IDs already emitted at that instant. The node log says so.
- **Move** uses MOVE where the server has it, else a copy, the \Deleted flag and a UID EXPUNGE (UIDPLUS) that removes
  only the mail moved; a server with neither keeps the copy flagged deleted, and the log says so. Do not let two Mail
  In nodes read one folder with *move*: the first takes the mail away before the second sees it.
- **Triggered by hand** it looks at once; an IDLE it was in ends, and the connection stays.
- **Anyone can send mail to an address**: check the sender before a flow acts on what a mail says (Mail In is marked as
  taking outside input).

### Send Email (`email-send`)

One email per Modcron message. Every field but the account may use `{{path}}`.

| Field | Meaning |
|---|---|
| To, Cc, Bcc | addresses separated by commas or semicolons (`Ada <ada@example.com>, bob@example.com`), or a path to a list of them or to Mail In's `{address, name}` (`{{payload.from}}` answers a mail). At most 500 in all. Bcc is never written into the mail. |
| Subject, Text, HTML | the subject (line breaks become spaces); text and/or HTML (both: `multipart/alternative`) |
| Attachments, All attachments | names of the Modcron message's attachments, or all of them; streamed into the mail as it is written |
| From, Reply-To | optional; From defaults to the account's |
| Header fields | your own, such as `In-Reply-To: {{payload.messageId}}` and `References` to answer in a thread. Fields the node sets itself (From, To, Subject, Message-ID, Content-Type …) cannot be set, and a value with a line break is refused. |
| Largest email (MiB) | 1 to 128, default 25, the mail as written (attachments about a third larger than the files) |
| Result path | default `payload.email`: `{messageId, accepted, rejected: [{address, reason}], serverAnswer, size}` |

- **Never sent twice.** A connection that was never made is tried again (three tries). From the moment the sender is
  named to the server there is one try: a refusal goes to the error output in the server's words ("refused the email:
  554 5.7.1 …; it was not sent"); a lost answer goes there as "the email may or may not have been sent (not sent again,
  as it is not safe to repeat)". Recipients refused while others were taken is a result, under `rejected`.
- **The Message-ID** is our own, made before the mail is sent and written to the result.
- **Simulated** (the UI's preview), no connection is made and nothing is sent: the result shows the sender, the
  recipients, the subject, the size and the attachments.
- **Limits in words.** A mail over *Largest email*, more than 500 recipients, an address that is not one, an attachment
  the Modcron message does not have: each refused before anything is sent.

### Tests

They run against **GreenMail**, a test mail server the tests start on loopback (SMTP, IMAP, IMAP over TLS and SMTP
with STARTTLS, with its self-signed certificate), and against two small stand-ins the tests carry: a TCP relay that
breaks connections on purpose and a scripted SMTP server. No real provider is ever called. They cover: a drop
mid-fetch (the mail emitted once, nothing marked before), the server restarting, the UIDVALIDITY changing, a
connection that goes silent, two flows at once (two accounts read while Send Email sends to both), a refused sign-in
without the password in any word, after emitting (mark read, move, leave), first start, large mail, the saved place
of an earlier run, a lost SMTP answer never sent again, refused recipients and mails, STARTTLS not offered, TLS with
and without checking the certificate, and simulate sending nothing. The **limit test** runs two flows at once in a JVM
with a 128 MB heap: Send Email sending 200 small mails and two with a 6 MiB attachment, two Mail In nodes reading
them, and a 12 MiB mail such a server cannot read (header only, in words); the result must be results or refusals
in words, never an exit. `PluginJarIT` loads the built jar from a plugin folder into an engine with no other mail
library on the class path, sends and reads mail through it with the libraries from its `lib/`, and checks its old
class loader is collected after an upgrade; `OtherMailLibrariesIT` checks that a server with its own copy of the mail
libraries on its class path gets the Email nodes refused at deploy, in words naming that copy.

## Licence

Apache License 2.0, see [LICENSE](LICENSE) and each plugin's NOTICE. Copyright 2026 Luumo Factory Limited.

The Email plugin contains Angus Mail and Jakarta Mail (EPL-2.0 or GPL-2.0 with Classpath Exception). It carries Eclipse Angus Mail and Jakarta Mail
(EPL-2.0) and Jakarta Activation (BSD-3-Clause), each as its own unmodified jar under `lib/` in the plugin jar, which
you may replace with another version of the same library; their licences and notices are in
[email/LICENSES](email/LICENSES) and [email/NOTICE](email/NOTICE). Its own code is under the Apache License 2.0.

## Slack

Two node types and a service, in the palette category **Slack**. The plugin bundles no library besides the kit; it needs Node API 0.7 (the HTTP listener for flows).

### The service: Slack bot (`slack-bot`)

Create a Slack app at [api.slack.com/apps](https://api.slack.com/apps), give it the permissions you need under *OAuth & Permissions* (`chat:write` to post, `files:write` to upload, `chat:write.public` to post in public channels it has not joined), install it in your workspace, and copy its tokens into a **Slack bot** service under Services. Nodes hold no secret.

| Field | Meaning |
|---|---|
| Bot token | the *Bot User OAuth Token* (`xoxb-…`). A secret field: kept in the secrets store, never shown again, never written to a log line, an alarm, an error or a Modcron message. |
| Signing secret | the app's *Signing Secret* from *Basic Information*. Secret too. Only Slack In needs it; leave it empty for a service used only by Slack Send. |
| Web API server | `https://slack.com/api`, unless calls go through a gateway of your own |

Each node checks the bot token with `auth.test` when it starts and writes the bot's name and workspace to the node log. A refused token raises the node's alarm. A token changed on the running service is used from the next call on, with no reset.

### Slack In (`slack-in`)

What people say to the app, through Slack's **Events API**: Slack calls an address on the server's HTTP listener for flows with each event, and Slack In sends one Modcron message per event. **The server must be reachable from the internet** at that address (Slack's Socket Mode is not supported). Give Slack the address as the *Request URL* under *Event Subscriptions*: `https://<your server>/hooks/<namespace id><path>`, for example `…/hooks/ns-1/slack/events`. Slack checks it at once (`url_verification`), and Slack In answers.

| Field | Meaning |
|---|---|
| Bot | the Slack bot service (its signing secret is what requests are checked with) |
| Path | the path of the address, default `/slack/events`. Give each Slack app its own. |
| Listener | which HTTP listener for flows receives the requests; empty is the standard one |
| Events | `message` (something said in a channel, group or conversation the bot is in) and `app_mention` (the bot was mentioned), default both. Subscribe the app to matching events on Slack's side (`message.channels`, `message.im`, `app_mention` …). **A mention in a channel the bot is in arrives as both kinds**: pick one to get it once. |
| Allowed channels | optional channel IDs (`C0123ABCD`, `G…`, `D…`). Events from other channels are dropped and counted in the node log. **Anyone in a channel can talk to the bot**: name the channels here for any flow that acts on what it hears. |
| Include other bots | off by default: what other bots post is dropped, so two bots cannot answer each other for ever. The bot's own messages are never sent. |

```json
{ "eventId": "Ev0123", "eventTime": 1765000001, "team": "T0123", "kind": "message",
  "channel": "C0123ABCD", "channelType": "channel", "user": "U0456",
  "text": "hello <@U0BOT>", "ts": "1765000000.000100", "threadTs": "1765000000.000050",
  "files": [{"id": "F0123ABCD", "name": "a.pdf", "mimetype": "application/pdf", "filetype": "pdf", "size": 9}],
  "blocks": [ … ] }
```

`threadTs`, `subtype`, `botId`, `files` and `blocks` are there only when Slack sent them. Files are references: nothing is downloaded.

- **Only Slack is heard.** Every request must carry Slack's signature (`X-Slack-Signature`, HMAC-SHA256 of `v0:<timestamp>:<body>` with the signing secret) and a timestamp within five minutes of the server's clock; anything else is answered 401 and counted in the node log (at most one log line in ten seconds). The body is read as JSON only after the signature is checked. A service with no signing secret raises the alarm and every request is answered 503. A body over 2 MiB is refused with 413.
- **Slack is answered at once.** Slack wants an answer within three seconds, so Slack In answers 200 as soon as the flow has taken the event, without waiting for what the flow does with it. A flow that is backed up answers 503 with `Retry-After`, and Slack sends the event again.
- **A repeat is not sent twice.** Slack sends an event again when it got no answer in time. Slack In remembers the last 5,000 event ids and answers a repeat 200 without sending it. A restart forgets them, so a repeat that arrives after a restart is sent again.
- **What is not sent.** Edits, deletions, joins and other changes to a Slack message are answered 200 and dropped, as are events of a kind not picked in *Events*. Slack's `app_rate_limited` notice (the app got more than 30,000 events an hour, and Slack paused them for a minute) is written to the node log.
- Slash commands and button presses use other URLs and payloads; they are answered 400 in words.

### Slack Send (`slack-send`)

One operation per Modcron message. Slack's answer goes to the **Result path** (default `payload.slack`, which keeps the rest of the payload).

| Operation | Slack method | Notes |
|---|---|---|
| post message | `chat.postMessage` | to a channel or a person (a `U…` ID writes to them in the bot's own conversation). *Text* up to 40,000 characters, and/or *Blocks*: a JSON array written in the field (starting with `[`), or a path such as `payload.blocks` to an array or a JSON text in the Modcron message, up to 50 blocks. *Thread* (such as `{{payload.ts}}`) replies in a thread, and *Also show in the channel* shows the reply there too. |
| upload file | `files.getUploadURLExternal`, an upload, `files.completeUploadExternal` | from an attachment, up to 1 GB, **streamed** from the attachment as it is sent (a big file costs no more working memory than a small one); the text is the comment; *Thread* works too |

The **Channel** defaults to `{{payload.channel}}`, so *Slack In → Slack Send* answers where it was spoken to (use `{{payload.ts}}` as the Thread to answer in a thread).

- **Errors** go to the error output in plain words that keep Slack's code: `The bot is not in that channel (not_in_channel): invite it with /invite, or give the app the chat:write.public scope to post in public channels it has not joined`; `The app lacks a permission (missing_scope: it needs chat:write): add it under OAuth & Permissions and reinstall the app`.
- **A post is never repeated** once it may have reached Slack: Slack has no way to tell a repeat from a new post. After a lost connection, a timeout or a 5xx, the error ends "the request may or may not have been carried out", and the flow decides. An upload is three calls, each made once; the error says which step stopped and, when only the last failed, that the bytes had reached Slack.
- **Rate limits.** Slack's limits (about one post a second to a channel, and tiers for other methods) answer 429 with `Retry-After`. A 429 says Slack did nothing, so it is waited out for as long as Slack asks (at most 60 s) and tried again. A longer wait is an error that says how long Slack asked for.
- **The upload address.** The second step sends the file's bytes to the address Slack names; they go there only if it is a Slack address (`slack.com` or a subdomain, over https) or the Web API server itself, and **never with the bot token**.
- **Simulated**, nothing is posted or uploaded. The result shows the method, the channel and the text or file that would be sent; only `auth.test` goes to Slack, which changes nothing.

### Tests

The tests run against the kit's `FakeService` standing in for Slack's Web API, and `slack.com` is never called. They cover the signature (also Slack's documented example), a stale, future, missing or wrong one, the challenge, repeats, a backed-up flow, allowed channels, other bots and the bot's own messages, posts with blocks and threads, Slack's error codes in words, 429 with `Retry-After`, no resend after a lost connection, each step of an upload, simulation, and that the bot token and signing secret never appear in a log line, an error, an alarm or a payload. The **limit test** runs Slack In with a burst of 1,000 signed events and Slack Send uploading a 12 MiB file, at once, in a JVM with a 128 MB heap (`SmallHeap`, the harness at `smallestServer()`). The result must be a result or a refusal in words, never an exit.
