# modcron-nodes-messaging

Messaging plugins for [Modcron](https://github.com/modcron). Each folder here is one plugin: its own Maven module, its own version, its own jar. The words these plugins use are in [GLOSSARY.md](GLOSSARY.md), and the decisions behind their less obvious rules are in [docs/adr/](docs/adr/).

| Plugin | Folder | Plugin id | Node types | Service types |
|---|---|---|---|---|
| Telegram | `telegram` | `modcron-nodes-telegram` | `telegram-in`, `telegram` | `telegram-bot` |
| Email | `email` | `modcron-nodes-email` | `email-in`, `email-send` | `email-account` |
| Slack | `slack` | `modcron-nodes-slack` | `slack-in`, `slack-send` | `slack-bot` |
| Discord | `discord` | `modcron-nodes-discord` | `discord-in`, `discord` | `discord-webhook`, `discord-bot`, `discord-app` |
| SendGrid | `sendgrid` | `modcron-nodes-sendgrid` | `sendgrid-send` | `sendgrid-account` |
| Twilio | `twilio` | `modcron-nodes-twilio` | `twilio-send`, `twilio-check-signature` | `twilio-account` |
| Push | `push` | `modcron-nodes-push` | `push` | `pushover-account`, `ntfy-server`, `gotify-server` |

**Status: beta.** The Telegram plugin has **not yet been tried against the real Telegram**. Its tests run against a stand-in for the Bot API, and `api.telegram.org` is never called by them. The Email plugin has **not yet been tried against a real mail provider**: its tests run against a local test mail server. The Slack plugin has **not yet been tried against a real Slack workspace**: its tests run against a stand-in for the Web API, and `slack.com` is never called by them. The Discord plugin has **not yet been tried against the real Discord**: its tests run against a stand-in for Discord's API. The SendGrid plugin has **not yet been tried against the real SendGrid**: its tests run against a stand-in for its web API, and `api.sendgrid.com` is never called by them. The Twilio plugin has **not yet been tried against the real Twilio**: its tests run against a stand-in for its web API, and `api.twilio.com` is never called by them. The Push plugin has **not yet been tried against the real Pushover, ntfy or Gotify**: its tests run against stand-ins for their web APIs, and none of the real services is called by them. Try them with accounts of your own and tell us what you find.

## How these plugins are built

- **On the plugin kit.** Every plugin uses the kit's pollers (`PollingTrigger`) and test helpers; every plugin that calls a web service uses [modcron-plugin-kit](https://github.com/modcron/modcron-plugin-kit) (Apache-2.0) for its HTTP calls (`KitHttp`), its pollers (`PollingTrigger`) and its tests (`FakeService`, `PollerMatrix`, `SmallServer`). The kit is **shaded into each plugin's jar and relocated** under that plugin's package (`com.modcron.nodes.telegram.kit`), so two plugins built on different kit versions never share its classes. The Telegram plugin bundles no other library. The Email plugin contains Angus Mail and Jakarta Mail (EPL-2.0 or GPL-2.0 with Classpath Exception) and Jakarta Activation (BSD-3-Clause), each as its own unmodified jar in the plugin jar's `lib/`, not relocated (see its NOTICE). The Node API and Jackson come from the server.
- **One jar per plugin.** `mvn -pl telegram -am verify` builds and tests one plugin alone and writes `telegram/target/modcron-nodes-telegram-<version>.jar`. Its manifest carries the plugin descriptor (`Modcron-Plugin-Id`, `-Name`, `-Version`, `-Repository: modcron/modcron-nodes-messaging`). The Node API version it was built for is recorded by the Node API's annotation processor.
- **Needs Node API 0.10 or newer** (`host.statusText`, `host.httpClient(TlsTrust)`, `host.simulating()`, `MULTISELECT`): it loads on Modcron servers whose Node API is 0.10 or later, and an older server refuses it. The jar records the Node API it was built for in `META-INF/modcron/node-api-version`, which every server since Node API 0.4 reads first, so the manifest carries no `Modcron-Node-API-Version`.

## Build

Needs Java 26 or newer and Maven. It compiles against the [Modcron Node API](https://github.com/modcron/modcron-node-api) (`com.modcron:modcron-node-api`; its [releases page](https://github.com/modcron/modcron-node-api/releases) has the jar and the `mvn install:install-file` command in its README). Its tests run on Modcron's engine and test harness, which are not public yet, so the full `mvn verify` cannot be run from outside yet. The plugin kit is public ([modcron-plugin-kit](https://github.com/modcron/modcron-plugin-kit)) but in no Maven repository: build it from source (`mvn install` in a checkout of it) after installing the Node API.

```
mvn verify                      # every plugin, with its tests
mvn -pl telegram -am verify     # one plugin
mvn -pl email -am verify        # the Email plugin (its tests start a local test mail server)
mvn -pl slack -am verify        # the Slack plugin (its tests run against a stand-in for Slack's Web API)
mvn -pl sendgrid -am verify     # the SendGrid plugin (its tests run against a stand-in for SendGrid's web API)
mvn -pl twilio -am verify       # the Twilio plugin (its tests run against a stand-in for Twilio's web API)
mvn -pl push -am verify         # the Push plugin (its tests run against stand-ins for Pushover, ntfy and Gotify)
```

`release.sh <folder>` makes a GitHub release of one plugin, tagged `<plugin id>/v<version>` (such as `modcron-nodes-telegram/v0.1.0`), with its jar and its `.sha256` attached. Each plugin has its own version and its own releases; the parent pom is never released.

## Telegram

Two node types and a service, in the Messaging palette group.

### The service: Telegram bot (`telegram-bot`)

Make a bot with [@BotFather](https://t.me/BotFather) in Telegram and copy its token. Under Services, create a **Telegram bot** service, and pick it in each node's *Bot* field. Nodes hold no token.

| Field | Meaning |
|---|---|
| Bot token | the token @BotFather gave (`123456789:AAF…`). A secret field: kept in the server's encrypted secrets file, never shown again, never written to a log line, an error or a Modcron message. Telegram puts the token in the address of every call (`/bot<token>/sendMessage`), so the kit blanks it wherever it writes an address. |
| Bot API server | `https://api.telegram.org` unless you run a [Bot API server](https://github.com/tdlib/telegram-bot-api) of your own |

Each node checks the token with `getMe` when it starts, and writes the bot's `@username` to the node log. A node in the UI's preview does this too, because `getMe` changes nothing. A refused token raises the node's alarm.

### Telegram In (`telegram-in`)

What people send the bot, as one Modcron message per **update**. It uses **long polling** (`getUpdates`, which waits up to 50 s at Telegram for something new) in the kit's long-poll mode: while all is well, the next poll follows the last at once. The server needs no address the internet can reach. Webhook mode, for a server that can be reached from outside, comes later.

| Field | Meaning |
|---|---|
| Bot | the Telegram bot service |
| Updates | which updates to receive: `message`, `edited_message`, `channel_post`, `callback_query` (a press of a button the bot sent). Default: message and callback_query |
| Allowed chats | optional chat ids (`123456789`, `-1001234567890`) or usernames (`@channel`). Updates from other chats are dropped, and the node log counts them. **Anyone can find and message a bot**: name the chats here for any flow that acts on commands. |
| Download files | off: files are references only (`fileId`, size, name). On: each file up to *Largest file (MB)* (default 8, at most 20, Telegram's limit for bots) is downloaded and put on the Modcron message as an attachment. A larger file stays a reference, and `notDownloaded` says why. |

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
- **One reader per bot.** Telegram lets one `getUpdates` run per bot. A second Telegram In with the same bot (on this or another server), another program with the token, or a webhook set on the bot makes Telegram answer 409. The node log says that in words. While the 409 stays, the node's alarm stands and the trigger keeps trying.
- **Trouble.** When Telegram cannot be reached, answers that it cannot serve now (409, 429, 5xx), or a setting needs a change, the node's alarm stands and Telegram In keeps trying, waiting longer after each failure; the next poll that works ends the alarm and goes back to long polling. Only a refused token (401) can end the polling: Telegram In tries 5 times, spread over almost 9 minutes, then ends its polling and its alarm stays. Correct the bot token under **Settings › Services** and it goes on by itself, with no reset; if the token was right all along, reset the node.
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
| get file | `getFile`, then the file | downloads into an attachment, up to *Largest file (MB)* (default 8, at most 20). A larger file is refused in words, before the download when Telegram gives its size. |
| get chat | `getChat` | |

- **Errors** go to the error output in Telegram's words: `Telegram answered 403: Forbidden: bot was blocked by the user`.
- **A send is never repeated** once it may have reached Telegram. Sends, edits, deletes and answers are POSTs, and Telegram has no way to tell a repeat from a new one. After a lost connection, a timeout or a 5xx, the error ends "the request may or may not have been carried out (not repeated, as it is not safe to repeat)", and the flow decides what to do. A **429** says Telegram did nothing, so it is waited out (Telegram's `retry_after`, at most 60 s) and tried again. A longer wait is said in the error. Reads (`getMe`, `getFile`, `getChat`) are also tried again after a lost connection or a 502, 503 or 504.
- **A long text sent in parts** (*Split long text*). The node waits between two parts when Telegram answers 429 or the connection was not made. If the server is stopped, or a deploy or a plugin update changes the node, in that wait, the node sends nothing again when it starts again: the message goes to the error output, which says how many parts were sent and after how many characters the rest of the text begins (the characters are counted as in a JS Function: an emoji counts as two). If the stop falls in a request instead, the message goes to the error output too and nothing is sent again, but that error says only that the node was stopped: how much was sent is in the node log. A node that crashes there and is set to try again sends nothing again either. If the server ends without a stop there, a message that the node keeps on disk (*Keep waiting messages on disk*) is handled again when the server starts: from the beginning if nothing was saved yet, else it goes to the error output. After a server that ended without a stop, or a crash, more parts may have been sent than the error says, so look at the chat first. Without *Keep waiting messages on disk* the message is lost when the server ends without a stop. If the node's context is full, how much was sent cannot be kept: the node log says so, and a stop, a deploy or a plugin update there sends the text again from the beginning. ([ADR 0002](docs/adr/0002-telegram-sends-are-never-repeated.md))
- **Simulated** (the UI's preview), nothing is sent. The result shows the method, the chat and the text or file that would be sent. *get file* and *get chat* read from Telegram once, and *get file* downloads nothing.
- **Limits in words.** Text over 4096 characters, a caption over 1024, callback data over 64 bytes, an upload over Telegram's cap, and a download over the node's limit are each refused in words before anything is sent. Answers are read under the server's working memory (the kit's answer caps).

### Tests

The tests run against the kit's `FakeService` standing in for the Bot API. They cover long-poll paging from the saved offset, a restart with no loss and no repeat, 409, 401, 429 with `retry_after`, no resend after a lost connection, allowed chats, file download limits, simulation, and that the bot token never appears in a log line, an error, an alarm or a payload. The kit's `PollerMatrix` runs against Telegram In. The **limit test** runs Telegram In with a burst of 1,000 updates and *get file* at its limit, at once, in a JVM with a 512 MB heap (`SmallHeap`, `SmallServer`). The result must be a result or a refusal in words, never an exit.

## Discord

Two node types and three services, in the Messaging palette group. **Version 1 has no Gateway** (the websocket a bot stays connected to): the plugin hears no ordinary chat, reactions or presence. It hears *interactions* (slash commands, buttons and menus, forms), which Discord sends to an address of yours, and it sends messages by webhook, as a bot, or as the answer to an interaction.

**Not yet tried against the real Discord.** The tests run against a stand-in for Discord's HTTP API, and `discord.com` is never called by them. Try it with an application of your own and tell us what you find.

### The services

| Service | Fields | Used by |
|---|---|---|
| Discord webhook (`discord-webhook`) | *Webhook URL*: a secret. The whole URL Discord shows in Channel settings, Integrations, Webhooks (`https://discord.com/api/webhooks/<id>/<token>`). | Discord, sending by webhook |
| Discord bot (`discord-bot`) | *Bot token*: a secret, from the Developer Portal (Bot, Reset Token). *API server*: `https://discord.com/api/v10` unless you reach Discord another way. | Discord, sending as a bot |
| Discord application (`discord-app`) | *Public key*: a secret, 64 letters and digits from General Information in the Developer Portal. *Application ID*: optional. *API server*, as above. | Discord In (checks signatures); Discord, answering an interaction |

Nodes hold no token, URL or key. A token or key changed on a running service is used from the next send or request, with no reset. Nothing secret is ever in an error, a log line, an alarm, the preview or a Modcron message.

### Discord In (`discord-in`)

Receives what people do with your application, as one Modcron message per interaction. In the Developer Portal, under General Information, put the node's address in **Interactions Endpoint URL**: the address your server is reached at from the internet over https, ending in `/hooks/<namespace id><path>` for the standard listener. Discord checks it when you save, so deploy the flow first.

| Field | Meaning |
|---|---|
| Application | the Discord application service |
| Path, Listener | the endpoint's path (default `/discord`) and which HTTP listener for flows holds it |
| Hear | `command` (a slash command, or a command from a right-click menu), `button or menu`, `form`. Default: all three. Anything else is answered in words and not sent into the flow. |
| Allowed servers | optional server IDs. Interactions from other servers (and private chats) are answered "This is not available here." and counted in the node log. **Anyone who can use the application's commands reaches the flow**: name the servers here for any flow that acts on commands. |
| Answer only the person | the "thinking" of a command, and the answer that replaces it, is shown only to the person who used it. Discord decides this with the first answer. |

- **Every request is checked.** Discord signs each request with the application's key (Ed25519, over the timestamp header and the body exactly as received). A request without the signature headers, with a signature that is not Discord's, or whose timestamp is not within 5 minutes of now is refused **401** (Discord requires this) and counted in the node log. The check uses the Java platform's own Ed25519; no library.
- **Size and memory.** A request over 1 MB (an interaction is a few KB) is refused 413 in words before it is read. The one that is read is held under the server's working memory, and a server with none to give answers 503 in words and takes nothing into the flow.
- **Discord's PING** is answered with a PONG at once.
- **Answered within 3 seconds, by the node itself.** A command or a form is answered "thinking" (Discord shows *the application is thinking*), a button press or menu choice is acknowledged silently, and the interaction goes into the flow. The flow answers with the **Discord** node set to send by *interaction*, which uses `payload.token` and `payload.applicationId` and may answer for 15 minutes. If the flow is backed up the request is answered 503 in words and nothing is sent into the flow.
- **Autocomplete** requests are answered with no choices and not sent into the flow.

```json
{ "interactionId": "1001", "applicationId": "333", "token": "…", "kind": "command",
  "commandType": 1, "name": "weather", "subcommand": "forecast",
  "options": {"city": "Oslo", "days": 3},
  "guildId": "444", "channelId": "222",
  "user": {"id": "9", "username": "ada", "globalName": "Ada"}, "memberRoles": ["r1"],
  "locale": "en-US",
  "data": { "…": "Discord's own data of the interaction, as it came" } }
```

A button or menu has `customId`, `componentType`, `values` and the `messageId` it was on; a form has `customId` and `fields` (each field's `custom_id` and its text). `token` is the interaction's token: it is a credential for 15 minutes, so do not log it.

### Discord (`discord`)

One operation per Modcron message: **send message**, **edit message**, **delete message**, **by** a webhook, a bot, or an interaction.

| Send by | Needs | Where it goes |
|---|---|---|
| webhook | a Discord webhook service | the webhook's channel; *Thread*, *Name* and *Picture URL* optional |
| bot | a Discord bot service, and a *Channel* ID (default `{{payload.channelId}}`) | any channel the bot may write in; *Reply to* a Discord message ID |
| interaction | a Discord application service; `payload.token` of a Discord In message | follow-up to the "thinking" (the first follow-up takes its place); an empty *Discord message ID* when editing means that first answer; *Only visible to the person* |

- **A Discord message** has *Text* (up to 2000 characters), *Embeds* (rows with title, description, link, colour, author, footer, pictures and fields, and/or *Embeds as JSON* in Discord's own shape; up to 10 and 6000 characters in all, each part within Discord's limits), and one file (*Attachment*, up to *Largest file (MB)*, default 6, at most 100). Everything is checked against Discord's limits in words before anything is sent.
- **Nobody is pinged by default.** *Allowed mentions* is `none`, `users and roles` or `everyone too`. With `none` the text still shows a mention but nobody is notified, which is the safe choice for text that came from outside.
- **Result.** Discord's own message (with its `id`) goes to the **Result path** (default `payload.discord`, which keeps the rest of the payload); a delete writes `{deleted: true, id}`. Feed the id to a later edit or delete: *Discord message ID* defaults to `{{payload.discord.id}}`.
- **Errors** go to the error output in Discord's words: `Discord answered 404: Unknown Channel (10003). The channel does not exist, or the bot cannot see it`, and for a refused form, where it went wrong: `Discord answered 400: Invalid Form Body (50035): embeds[0].title: Must be 256 or fewer in length.`
- **A send is never repeated** once it may have reached Discord (sends, edits and answers are POSTs and PATCHes, and Discord has no way to tell a repeat). After a lost connection, a timeout or a 5xx, the error ends "the request may or may not have been carried out (not repeated, as it is not safe to repeat)". A **429** says Discord did nothing, so it is waited out as Discord asks and tried again.
- **Rate limits are kept.** Discord says in each answer which bucket a call is in, how many calls are left and when it refills. The node keeps that for each webhook, channel or application, and waits (up to 60 s, said in the node log) before a call that would be refused. A wait longer than that is refused in words, nothing sent.
- **Simulated** (the UI's preview), nothing is sent. The result shows what would be sent, never a token. The webhook or the bot token is still checked once when the node starts, which changes nothing.
- **When the node starts** it checks the webhook or the bot token and writes who it is to the node log; a refused one raises the alarm.

### Tests

The tests run against the kit's `FakeService` standing in for Discord's HTTP API, and play Discord for Discord In with their own key pair. They cover sending by each way, embeds and files and their limits, edit and delete, Discord's error answers in words, 429 and the bucket headers (waits, and a wait too long), no resend after a lost connection, simulation, that no token or key appears in a log line, an error, an alarm or the preview, signatures (valid, tampered body, tampered or stale timestamp, another key, missing or malformed headers), PING, autocomplete, *Hear* and *Allowed servers*, and a key changed on the running service. The **limit test** runs, in a JVM with a 512 MB heap (`SmallHeap`, `SmallServer`): a burst of 1,000 sends and a file upload at the default largest size at once, and a burst of 1,000 signed interactions at Discord In. The result must be a result or a refusal in words, never an exit.

## Email

Two node types and a service, in the Messaging palette group. OAuth sign-in (Gmail, Outlook) is not here: those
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
| Password | the password, or an app password where the provider asks for one. A secret field: kept in the server's encrypted secrets file, never shown again, never written to a log line, an alarm, an error or a Modcron message. |
| From address, From name | what Send Email sends from unless a node says otherwise. Empty: the user, when it is an address. |
| Don't check the server's certificate | off by default. On: TLS takes any certificate (self-signed, expired, another name), for a server on a network you trust whose certificate cannot go in `modcron.tls.extra-certificates`. The draft check and each node's log say so. |

**STARTTLS is required when chosen**: a server that does not offer it is refused in words, and nothing (not the
password) is sent in the clear. Only plain sign-ins (PLAIN, LOGIN) are offered.

**Service status.** The nodes tell the server how the account as a whole is doing: a sign-in the server refuses, a mail server that cannot be reached, or a certificate that fails the check, show as an error on the service, and the next good connection clears it. What one mail meets (a refused recipient, a full mailbox, a folder that is not there, a connection lost in the middle of a mail) is that message's error and says nothing about the service. The words never hold the password.

**Test.** The service has a "Test" action that checks each side the account has and answers in one line, such as "Sending: connected to smtp.example.com, signed in as anna. Receiving: signed in as anna, INBOX has 42 messages." The SMTP side connects, says EHLO, switches to STARTTLS and signs in as the account says, then QUIT. The IMAP side connects, switches to STARTTLS, signs in with LOGIN, opens INBOX read-only (EXAMINE) to count its messages, then LOGOUT. It sends no mail and changes nothing on either side. A side that fails is said in words (cannot be reached, certificate not trusted, sign-in refused, no answer in time, connection closed while answering) and the other side's result still shows. Each side gives up after 12 seconds, so the whole answer comes well within the 30 seconds an action is given. The password is never put in an answer or a log line. For an account set not to check the server's certificate, the test does not check it either.

### Mail In (`email-in`)

The new mail in one folder, one Modcron message per email, oldest first.

| Field | Meaning |
|---|---|
| Account | the Email account service |
| Folder | as the server names it: `INBOX` (default), `INBOX.Orders`, `Orders` |
| After emitting | `mark read` (default), `move` (to *Move to folder*, which must exist) or `leave` (the folder is opened read-only) |
| On first start | `new mail only` (default): mail arriving from then on; `unread mail too`: also the unread mail already there, oldest first, at most the newest 5,000 |
| Attachments | on (default): each becomes an attachment of the Modcron message; off: listed only. Where a name is taken already in the mail, the next one is named `2-<name>`, `3-<name>` and so on, its entry in `payload.attachments` has `originalName` (the name it had), and the node log says so once per mail |
| Largest email (MB) | 1 to 128, default 25: the largest mail read whole |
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
values, up to 64 KB; `headersCut` says when more was left out).

- **Nothing lost, nothing marked that was not emitted.** The saved place is the folder's UIDVALIDITY and the highest
  UID read. Bodies are only peeked at, so reading never marks a mail read. A mail is marked read or moved only after
  it was emitted *and* the place saying so was saved (the next look, which follows at once). A restart, an upgrade or
  a dropped connection goes on where it was; a crash just after an emit can emit that mail again, unread.
- **Trouble.** A dropped connection, a server that cannot be reached or does not answer, or a certificate that fails
  the check raises the node's alarm; the node connects again for ever, at most about a minute after the last try. A
  server that answers "not now" (`UNAVAILABLE`, `INUSE`, `LIMIT`, `SERVERBUG`), or fails in a way the node does not
  know, does the same with waits that grow to 15 minutes. An IDLE is renewed
  every minute, followed by a look for mail (the first on a connection, and the first after mail was read, already after
  5 seconds); a server that does not answer within 30 seconds when asked to end it has its connection closed and made
  again. A missing folder, or one the account may not open, raises the alarm in words and is tried again every 5
  minutes or so: the node goes on by itself once it is put right.
- **A refused sign-in** raises the alarm at once. The node tries the same account 5 times, over about 8 minutes, then
  makes no more calls and keeps its alarm, as an account can be locked after wrong sign-ins. An outage in between does
  not start the count again. It goes on by itself as soon as the account is changed (the password or any other of its
  settings), before or after it ended its polling; if the account was right all along, reset the node. The node still
  shows as Enabled then: Enabled with this alarm means it has ended its polling. A deploy that changes the node, an
  enable, a server restart or an update of the plugin starts it again too: while the sign-in is still refused, each
  costs 5 more tries. A deploy with nothing changed does nothing.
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
| Attachments, All attachments | names of the Modcron message's attachments, or all of them; streamed into the mail as it is written. In a mail, control characters and line breaks in an attachment's name become `_` and the name is cut to 255 bytes of UTF-8; the node log says which names changed. A content type is cleaned the same way, and one that cannot be read is sent as `application/octet-stream`, which the log says too |
| From, Reply-To | optional; From defaults to the account's |
| Header fields | your own, such as `In-Reply-To: {{payload.messageId}}` and `References` to answer in a thread. Fields the node sets itself (From, To, Subject, Message-ID, Content-Type …) cannot be set, and a value with a line break is refused. |
| Largest email (MB) | 1 to 128, default 25, the mail as written (attachments about a third larger than the files) |
| Result path | default `payload.email`: `{messageId, accepted, rejected: [{address, reason}], serverAnswer, size}` |

- **Never sent twice.** A connection that was never made is tried again (three tries). From the moment the sender is
  named to the server there is one try: a refusal goes to the error output in the server's words ("refused the email:
  554 5.7.1 …; it was not sent"); a lost or unreadable answer goes there as "the email may have been sent: check the recipients' mailboxes (or the
  server's log) before sending it again; it was not sent again, as that is not safe to repeat". Recipients refused while others were taken is a result, under `rejected`.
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
with a 512 MB heap: Send Email sending 200 small mails and two with a 6 MB attachment, two Mail In nodes reading
them, and a 12 MB mail (read whole on a 512 MB server; where there is no room for it, only its header, in words); the result must be results or refusals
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

Two node types and a service, in the Messaging palette group. The plugin bundles no library besides the kit; it needs Node API 0.7 (the HTTP listener for flows).

### The service: Slack bot (`slack-bot`)

Create a Slack app at [api.slack.com/apps](https://api.slack.com/apps), give it the permissions you need under *OAuth & Permissions* (`chat:write` to post, `files:write` to upload, `chat:write.public` to post in public channels it has not joined), install it in your workspace, and copy its tokens into a **Slack bot** service under Services. Nodes hold no secret.

| Field | Meaning |
|---|---|
| Bot token | the *Bot User OAuth Token* (`xoxb-…`). A secret field: kept in the server's encrypted secrets file, never shown again, never written to a log line, an alarm, an error or a Modcron message. |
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
| Events | `message` (something said in a channel, group or conversation the bot is in) and `app_mention` (the bot was mentioned), default both. Subscribe the app to matching events on Slack's side (`message.channels`, `message.im`, `app_mention` …). A mention in a channel the bot is in arrives from Slack as both kinds; with both picked it is **sent once**, with `mentioned: true` (`kind` is whichever came first). |
| Allowed channels | optional channel IDs (`C0123ABCD`, `G…`, `D…`). Events from other channels are dropped and counted in the node log. **Anyone in a channel can talk to the bot**: name the channels here for any flow that acts on what it hears. |
| Include other bots | off by default: what other bots post is dropped, so two bots cannot answer each other for ever. The bot's own messages are never sent. |

```json
{ "eventId": "Ev0123", "eventTime": 1765000001, "team": "T0123", "kind": "message",
  "channel": "C0123ABCD", "channelType": "channel", "mentioned": true, "user": "U0456",
  "text": "hello <@U0BOT>", "ts": "1765000000.000100", "threadTs": "1765000000.000050",
  "files": [{"id": "F0123ABCD", "name": "a.pdf", "mimetype": "application/pdf", "filetype": "pdf", "size": 9}],
  "blocks": [ … ] }
```

`threadTs`, `subtype`, `botId`, `files` and `blocks` are there only when Slack sent them. Files are references: nothing is downloaded.

- **Only Slack is heard.** Every request must carry Slack's signature (`X-Slack-Signature`, HMAC-SHA256 of `v0:<timestamp>:<body>` with the signing secret) and a timestamp within five minutes of the server's clock; anything else is answered 401 and counted in the node log (at most one log line in ten seconds). The body is read as JSON only after the signature is checked. A service with no signing secret is *not set up yet*: the node's status says so (no alarm) and every request is answered 503. A body over 2 MB is refused with 413.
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

The tests run against the kit's `FakeService` standing in for Slack's Web API, and `slack.com` is never called. They cover the signature (also Slack's documented example), a stale, future, missing or wrong one, the challenge, repeats, a backed-up flow, allowed channels, other bots and the bot's own messages, posts with blocks and threads, Slack's error codes in words, 429 with `Retry-After`, no resend after a lost connection, each step of an upload, simulation, and that the bot token and signing secret never appear in a log line, an error, an alarm or a payload. The **limit test** runs Slack In with a burst of 1,000 signed events and Slack Send uploading a 12 MB file, at once, in a JVM with a 512 MB heap (`SmallHeap`, the harness at `smallestServer()`). The result must be a result or a refusal in words, never an exit.

## SendGrid

One node type and a service, in the Messaging palette group. The plugin bundles no library besides the kit. It sends an email through [SendGrid](https://sendgrid.com)'s web API (`POST /v3/mail/send`) and is made to feel like Send Email: **the same field names**, so a flow can swap one for the other.

**Not yet tried against the real SendGrid.** The tests run against a stand-in for SendGrid's web API, and `api.sendgrid.com` is never called by them. Try it with an account of your own and tell us what you find.

### The service: SendGrid account (`sendgrid-account`)

In SendGrid, create an API key (Settings, API Keys) with at least the *Mail Send* permission, and verify the address or domain you send from (Settings, Sender Authentication). Under Services, create a **SendGrid account** service. Nodes hold no secret.

| Field | Meaning |
|---|---|
| API key | a secret: the key SendGrid shows once, starting with `SG.`. Never in an error, a log line, an alarm, a simulated result or a Modcron message. A new key is used from the next email on, with no reset. |
| Region | *global* (`https://api.sendgrid.com`) or *EU* (`https://api.eu.sendgrid.com`). A key only works in the region of its account. |
| Default sender, Default sender name | the From of emails whose node gives none |
| API server | leave empty; it replaces the region's address only when calls go through a proxy or a gateway of your own |

### SendGrid Send (`sendgrid-send`)

One email per Modcron message. Every field but the account may use `{{path}}`.

| Field | Meaning |
|---|---|
| To, Cc, Bcc | as in Send Email: addresses separated by commas or semicolons, or a path to a list of them or to Mail In's `{address, name}`. At most 1000 in all, each address once (SendGrid refuses a repeat). |
| Subject, Text, HTML | the subject (line breaks become spaces), text and/or HTML (text is sent first, as SendGrid wants) |
| Attachments, All attachments | names of the Modcron message's attachments, or all of them |
| From, Reply-To | optional; From defaults to the account's default sender |
| Header fields | your own, as in Send Email. The fields the node or SendGrid sets itself cannot be set. |
| Template ID, Template data | optional: a dynamic template (`d-` and 32 letters or digits) and its data, a JSON object written in the field or a path to one in the Modcron message. The template then gives the content, and the subject unless one is given. |
| Categories | up to 10, one per line, which SendGrid's statistics group emails by |
| Send at | optional: a date and time with its offset, or Unix seconds; not in the past, at most 72 hours ahead |
| Largest email (MB) | 1 to 30, default 25 (Send Email's): the request as it is sent, attachments as base64 (about a third larger than the files) |
| Result path | default `payload.email` (Send Email's): `{messageId, size}` |

- **Result.** `messageId` is SendGrid's `X-Message-Id`. SendGrid answers 202: it has *taken* the email, which is not yet *delivered*; delivery is in SendGrid's Email Activity.
- **Attachments are streamed.** The request is JSON with each attachment as base64 text. The node writes it as it is sent: each attachment is read from the Modcron message and encoded block by block into the request, never held whole and never twice, and the request's length is known before the first byte. An email over *Largest email* is refused in words before anything is sent.
- **Never sent twice.** SendGrid has no way to tell a repeat from a new email. A 429 (SendGrid took nothing) is waited out as `Retry-After` says (at most 60 s a wait) and tried again, and a connection that was never made is tried again; from the moment anything may have reached SendGrid there is one try. A lost connection, a time-out, a 5xx or an answer that cannot be read (too large, broken off) goes to the error output as "the email may have been sent: check SendGrid's Email Activity (or the recipients' mailboxes) before sending it again; it was not sent again". A refusal (4xx) says "nothing was sent".
- **Refusals in words.** A 400 names every field SendGrid refused, by the node's own label and SendGrid's field in brackets (`To (personalizations.0.to.0.email): Does not contain a valid address.`). A 401 is a refused key (and raises the node's alarm, cleared by the next email SendGrid takes); a 403 is told apart as a sender that is not verified (verify it in Sender Authentication) or an account or key without the right to send.
- **Simulated** (the UI's preview), the request is built and checked as in a real run, and nothing is sent, not even a call: the result shows the address, the headers (the API key hidden), the body as it would be sent (each attachment by its name, type and size) and its size.

### Tests

The tests run against the kit's `FakeService` standing in for SendGrid's web API, and `sendgrid.com` is never called. They cover the request's fields, the attachments' bytes through base64 (sizes around a block), a dynamic template with its data, a time to send at, every refusal before sending, 400 field by field, 401 and the two kinds of 403 with the alarm, 429 with `Retry-After`, a dropped connection, a 502, a 500 and an answer that never comes (each sent once, said to be maybe sent), a server that cannot be reached, simulation sending nothing, and that the API key never appears in a log line, an error, an alarm or a payload. The **limit test** runs two nodes at once, each sending an email with a 16 MB attachment, in a JVM with a 512 MB heap (`SmallHeap`, the harness at `smallestServer()`), and an email over *Largest email*. The result must be a result or a refusal in words, never an exit.

## Twilio

Two node types and a service, in the Messaging palette group. The plugin bundles no library besides the kit; it needs Node API 0.7 for the example below (HTTP In's `payload.url`). **Twilio Send** sends an SMS or WhatsApp text through [Twilio](https://www.twilio.com)'s web API. **Twilio Check Signature** checks that a request made to an HTTP In node came from Twilio. **The plugin opens no listener of its own**: the standard HTTP In node holds the address.

**Not yet tried against the real Twilio.** The tests run against a stand-in for Twilio's web API, and `api.twilio.com` is never called by them. Try it with an account of your own and tell us what you find.

### The service: Twilio account (`twilio-account`)

Under Services, create a **Twilio account** service with what the Twilio Console shows. Nodes hold no secret.

| Field | Meaning |
|---|---|
| Account SID | `AC` and 32 letters or digits. Not a secret. |
| Auth token | a secret. Twilio Send signs in with it unless an API key is given, and **Twilio Check Signature needs it**: Twilio signs webhooks with the Auth token. A new token is used from the next call on, with no reset. |
| API key SID, API key secret | optional (`SK…` and its secret, a secret field): Twilio Send signs in with the key instead of the token. A key can be revoked alone, and sending works with a key and no token. Both or neither. A key's secret cannot check webhooks. |
| Default sender | the From of Twilio messages whose node gives neither From nor a Messaging service |
| API server | leave empty (`https://api.twilio.com`); a Twilio region's address (such as `https://api.dublin.ie1.twilio.com`) or a proxy or gateway of your own replaces it |

Nothing secret is ever in an error, a log line, an alarm, a simulated result or a Modcron message.

### Twilio Send (`twilio-send`)

One Twilio message per Modcron message. Every field but the account and the channel may use `{{path}}`.

| Field | Meaning |
|---|---|
| Channel | *SMS* (default) or *WhatsApp*: with WhatsApp, `whatsapp:` is put in front of To and From when it is not there, so write plain numbers |
| To | the recipient's number in international form (`+14155550100`; spaces, dashes and brackets are dropped). `{{payload.twilio.from}}` answers a Twilio Check Signature message. One recipient per Twilio message. |
| From, Messaging service | give one of them: a number of the account, a short code or (SMS, some countries) a sender name of up to 11 letters and digits; or a Messaging service SID (`MG…`). With neither, the account's Default sender. |
| Body | up to 1600 characters; over 160 (70 with non-Latin letters) Twilio splits it into segments and charges for each |
| Media URLs | one per line, public http or https addresses Twilio fetches (this node uploads nothing): up to 10, on WhatsApp one. A Body may be left out when there is media. |
| Status callback URL | an http or https address Twilio calls as the Twilio message's status changes |
| Result path | default `payload.twilio`: `{sid, status, to, from, messagingServiceSid, numSegments}` |

- **Result.** `sid` is Twilio's (`SM…`) and `status` is normally `queued`: Twilio has *taken* the Twilio message, which is not yet *delivered*. Delivery comes by the Status callback URL, or is in the Twilio Console's Messaging logs.
- **Never sent twice.** Twilio has no way the plugin relies on to tell a repeat from a new Twilio message. A 429 (Twilio took nothing) is waited out as Twilio asks (at most 60 s a wait) and tried again, and a connection that was never made is tried again; from the moment anything may have reached Twilio there is one try. A lost connection, a time-out, a 5xx, or an answer that cannot be read or has no SID goes to the error output as "the Twilio message may have been sent: check the Messaging logs in the Twilio Console (or the recipient's phone) before sending it again; it was not sent again". A refusal (4xx) says "nothing was sent".
- **Twilio's error codes in words.** The code and what it means, and what to check, such as `Twilio refused the request (400, error 21211): invalid To phone number: it must be in E.164 form…`, `error 21608): a trial account can only send to verified numbers…`, 21610 (the recipient replied STOP), 21408 (the country is not enabled), 21614, 21606, 63016 (WhatsApp's 24-hour window) and others; a code the plugin does not know is given with Twilio's own text and link. A refused sign-in (401, 20003) or an unknown Account SID (20404) raises the node's alarm, cleared by the next Twilio message Twilio takes.
- **Checked before sending.** Numbers, the Body's length, media and callback URLs, From together with a Messaging service, and the channel are refused in words before anything is sent.
- **Simulated** (the UI's preview), the request is built and checked as in a real run, and nothing is sent, not even a call: the result shows the address, the headers (the credentials hidden) and the form fields as they would be sent.

### Twilio Check Signature (`twilio-check-signature`)

Put it right after an **HTTP In** node (the standard one; it holds the address and its listener). In the Twilio Console, give Twilio that address: for incoming Twilio messages, the number's or the Messaging service's webhook (*A message comes in*); for delivery news, a Twilio message's Status callback URL. The address is `https://<your server>/hooks/<namespace id><path>` for the standard listener, and the server must be reachable from the internet.

| Field | Meaning |
|---|---|
| Account | a Twilio account service **with an Auth token** |
| URL | the address Twilio called, exactly as set in the Twilio Console (scheme, host, port, path, query). Default `{{payload.url}}`. Behind a reverse proxy HTTP In sees the proxy's address for the server, not Twilio's: write the public address here. |
| Signature | default `{{payload.headers.x-twilio-signature}}` |
| Body path | default `payload.body`: the form text HTTP In puts there. Missing or empty is a request with no form (a GET: its fields are in the URL). |
| Result path | default `payload.twilio` |

The signature is Twilio's documented one: HMAC-SHA1, with the Auth token, of the URL followed by each form field's name and value (fields sorted by name, values of a repeated name sorted too), compared as base64 in constant time. The signed text uses the *decoded* field values (`Body=Hello World!`, not `Body=Hello+World%21`). The URL is also tried with the standard port written out or left out, as a proxy may add or drop it.

- **`out`** gets the Modcron message with `payload.twilio` written: `{valid: true, kind: "message" | "status", channel: "sms" | "whatsapp", messageSid, accountSid, messagingServiceSid, from, to, body, numMedia, media: [{url, contentType}], profileName, waId, status, errorCode, params}` (what is not in the request is left out), and `params` holds every field Twilio sent, as sent (a repeated one as a list). The rest of the Modcron message, HTTP In's request included, is kept.
- **`refused`** gets the Modcron message with `payload.twilio` = `{valid: false, refused: "<why, in words>"}`: no `X-Twilio-Signature` header; a signature that does not match (the words say what to check: the exact URL, the Auth token of the account Twilio sends for, a proxy changing the body); a body that is not form fields, over 1 MB, or with more than 1000 fields; or a JSON body (Twilio's JSON webhooks are signed another way, which this node does not check). The first five refusals, and then every 100th, are written to the node log with a count.
- **A mistake in the flow is an error, not a refusal**: an account without an Auth token (an API key's secret cannot check webhooks), or no URL.
- **Repeats.** Twilio's signature has no time in it, so a request someone recorded can be played again. Use `messageSid` to drop one the flow has seen.
- **Simulated**, it works as in a real run: checking changes nothing outside Modcron.

#### An example flow: answering a text

```
HTTP In ──▶ Twilio Check Signature ──out──▶ (your logic) ──▶ HTTP Reply
  POST /twilio/sms        │                  Twilio Send? or none     status 200
  wait for the flow       └─refused──▶ HTTP Reply, status 403
```

1. **HTTP In**: method POST, path `/twilio/sms`, *Reply* set to wait for the flow, so a node later in the flow answers Twilio.
2. **Twilio Check Signature**: the account, and the URL if a proxy is in front.
3. From `out`: anything, such as a Switch on `{{payload.twilio.body}}` or a **Twilio Send** with *To* `{{payload.twilio.from}}` for a reply (set the same *Channel* as the one that came in: `payload.twilio.channel`). Drop a request whose `payload.twilio.messageSid` the flow has seen.
4. **HTTP Reply** at the end of that branch: status `200`, header `Content-Type: text/xml`, body `<Response></Response>` (an empty TwiML document: Twilio sends nothing back). To answer in the same breath instead of with Twilio Send, put TwiML in the body: `<Response><Message>Thanks!</Message></Response>`.
5. From `refused`: a second **HTTP Reply**, status `403`, body empty (or `Forbidden`), so a stranger learns nothing. The reason is in `payload.twilio.refused` for a log or an alarm.

Twilio waits about 15 seconds for the answer, so keep the branch between HTTP In and HTTP Reply short; Twilio Send there is one call.

### Tests

The tests run against the kit's `FakeService` standing in for Twilio's web API, and `twilio.com` is never called; no credential in them is real. They cover the request's form fields and sign-in (token, and API key), the SMS and WhatsApp channels, media and the status callback, every refusal before sending, Twilio's error codes in words with and without the alarm, 429 with `Retry-After`, a dropped connection, a 502, a 500, a 503, an answer that cannot be read or has no SID, and an answer that never comes (each sent once, said to be maybe sent), a server that cannot be reached, simulation sending nothing, and that the token, the key secret and the sign-in header never appear in a log line, an error, an alarm or a payload. Signatures are worked out in the tests, with plain `javax.crypto`, from the steps in Twilio's documentation (also Twilio's documented example): shapes with repeated, unsorted and empty fields, a wrong token, URL, field or signature, the standard port written out or left out, a GET, a JSON body, a form over the limits, a changed token. The **limit test** runs, in a JVM with a 512 MB heap (`SmallHeap`, the harness at `smallestServer()`), two Twilio Send nodes sending the largest Twilio message (1600 characters of four-byte letters, ten 2000-character media URLs), two Twilio Check Signature nodes checking the largest form (1 MB), and two Sends whose answer is larger than a node reads, at once. The result must be a result or a refusal in words, never an exit.

## Push

One node type and three services, in the Messaging palette group. The plugin bundles no library besides the kit. **Push** sends a push notification through [Pushover](https://pushover.net), [ntfy](https://ntfy.sh) or [Gotify](https://gotify.net), chosen in the node's *Service* field; each service has its own service type holding its tokens, so a Pushover token never shows in an ntfy form.

**Not yet tried against the real Pushover, ntfy or Gotify.** The tests run against stand-ins for their web APIs, and none of the real services is called by them. Try it with accounts of your own and tell us what you find.

### The services

| Service type | Fields |
|---|---|
| Pushover (`pushover-account`) | *App token* (secret; the API token of an application made at pushover.net), *User key* (secret; the user or delivery group that receives pushes), *Device* (optional: one device's name), *API server* (leave empty) |
| ntfy (`ntfy-server`) | *Server* (`https://ntfy.sh` or your own, a path prefix is allowed), *Topic* (letters, digits, `_`, `-`), *Access token* (secret, optional) or *User* and *Password* (secret, optional): one of the two, never both |
| Gotify (`gotify-server`) | *Server* (your own, a path prefix is allowed), *App token* (secret; the token of an application, not of a client) |

Every secret is kept in the server's encrypted secrets file and never appears in an error, a log line, an alarm, a simulated result or a Modcron message. A changed secret is used from the next push on, with no reset.

### Push (`push`)

One notification per Modcron message. Title, Text, Link, Link title and Attachment may use `{{path}}`.

| Field | Meaning |
|---|---|
| Service, and the Pushover, ntfy or Gotify service it uses | which service sends it |
| Title | optional; Pushover takes 250 characters |
| Text | required; Pushover takes 1024 characters (longer is refused in words) |
| Priority | **one scale**: *lowest, low, normal, high, urgent*. Pushover gets -2 to 2 (*lowest* makes no notification, only an entry in the app), ntfy 1 to 5, Gotify 0, 2, 5, 8, 10 |
| Retry every, Expire after | Pushover's *urgent* only: how often it repeats until acknowledged (30 to 10800 s, default 60) and when it stops (at most 10800 s, default 3600); then Pushover's `receipt` is in the result. Other services ignore them |
| Link | optional address to open: Pushover's `url`, ntfy's `Click`, Gotify's click action |
| Link title | Pushover only (100 characters); ntfy and Gotify refuse one in words |
| Attachment | the name of one of the Modcron message's attachments. **Pushover:** an image up to 5 MB. **ntfy:** any file, sent as the request's body. **Gotify:** none, so a push that has one is refused in words (nothing is dropped silently) |
| Largest attachment (MB) | 1 to 50, default 15 (ntfy's own default limit; its server may say otherwise); a larger file is refused in words before anything is sent |
| Result path | default `payload.push`: `{service, id}` (the id the service gave; Pushover's `receipt` for an urgent push) |

- **Streamed.** An attachment is read from the Modcron message into the request as it is sent, never held whole: a large one costs no more working memory than a small one.
- **Never sent twice.** None of the three services can tell a repeat from a new push. A 429 (nothing was taken) is waited out as `Retry-After` says and tried again, and a connection that was never made is tried again; from the moment anything may have reached the service there is one try. A lost connection, a time-out, a 5xx or an answer that cannot be read goes to the error output as "the push may have been sent: check the receiving device or the service before sending it again; it was not sent again". A refusal (4xx) says "nothing was sent".
- **Each service's own errors in words.** Pushover's list of errors (a bad App token or User key is told apart, and raises the node's alarm, cleared by the next push that is taken), ntfy's 401 (sign-in), 403 (no right to publish), 404 (check the server), 413 (file too large) and 507 (no storage), Gotify's 401 (the token must be an application's), 403 and 404.
- **ntfy and non-ASCII text.** A title, text or file name with accents or emoji goes in a header field as RFC 2047 encoded words, which ntfy reads.
- **Simulated** (the UI's preview), the request is built and checked as in a real run, and nothing is sent, not even a call: the result shows the address, the headers (every token hidden), the body as it would be sent and its size.

### Tests

The tests run against the kit's `FakeService`, with one stand-in for each service; none of the real services is called. They cover each service's request (the form with its tokens, the body and header fields, the JSON), the priority scale in each service's numbers, attachments (an image and a refused type or size, any file for ntfy, none for Gotify), what each service answers to a bad token, user, sign-in, topic or size, 429 with `Retry-After`, a dropped connection, a 502, a 500, an answer too large to read and an answer that never comes (each sent once, said to be maybe sent), a server that cannot be reached, simulation sending nothing, and that no token appears in a log line, an error, an alarm or a payload. The **limit test** runs two nodes at once, one pushing a 14 MB file through ntfy and one a 4 MB image through Pushover, in a JVM with a 512 MB heap (`SmallHeap`, the harness at `smallestServer()`), and a file over *Largest attachment*. The result must be a result or a refusal in words, never an exit.
