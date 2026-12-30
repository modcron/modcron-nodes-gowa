# modcron-nodes-gowa

A Modcron plugin with WhatsApp nodes. They work through a self-hosted [GOWA](https://github.com/aldinokemal/go-whatsapp-web-multidevice) server (go-whatsapp-web-multidevice), which logs in to WhatsApp the way WhatsApp Web does. Flows can send WhatsApp messages and act on them, read and manage chats, groups and users, and receive WhatsApp events through GOWA's signed webhook. The plugin uses the JDK HTTP client and Jackson only, with no SDK, and nothing is shaded in: the jar holds just this plugin's classes, and the Node API and Jackson come from the server.

Package `com.modcron.nodes.gowa`, artifact `com.modcron:modcron-nodes-gowa`, version `0.3.0`. Written against GOWA's OpenAPI spec v9.7.0 (`docs/openapi.yaml`) and its `docs/webhook-payload.md`.

## Words used here

- **WhatsApp message**: a message in WhatsApp. These texts always say "WhatsApp message" in full.
- **Modcron message**: what travels along a connection in a flow (just "message" in the Modcron glossary). It carries the WhatsApp message in its payload: WhatsApp In puts GOWA's event there, so the WhatsApp message is at `payload.payload`.
- **Chat**: a WhatsApp conversation, with one person (`628…@s.whatsapp.net`) or a group (`…@g.us`). GOWA's API calls the field `phone`, and it takes a phone number or a JID.
- **Device**: GOWA's meaning only. A device is one logged-in WhatsApp account on the GOWA server, chosen per call with the `X-Device-Id` header.

## Node types

All node types, WhatsApp In included, are in the palette group WhatsApp (category `whatsapp`). Each resource is one node type with an operation select, and each operation shows only its own fields.

| Node type | Id | Operations, and the GOWA endpoint each one calls |
|---|---|---|
| WhatsApp Send | `whatsapp-send` | text `POST /send/message`; image, file, video, audio, sticker `POST /send/<op>` (multipart, from an attachment or `<op>_url`); contact `/send/contact`; location `/send/location`; link `/send/link`; poll `/send/poll`; typing `/send/chat-presence` |
| WhatsApp Message | `whatsapp-message` | react `POST /message/{id}/reaction`; revoke, delete, read, star, unstar `POST /message/{id}/<op>`; edit `/message/{id}/update`; forward `/message/{id}/forward`; download `GET /message/{id}/download`, then the file it names |
| WhatsApp Chats | `whatsapp-chats` | list-chats `GET /chats`; chat-messages `GET /chat/{jid}/messages`; pin and unpin `POST /chat/{jid}/pin`; archive and unarchive `/chat/{jid}/archive`; disappearing `/chat/{jid}/disappearing` |
| WhatsApp Groups | `whatsapp-groups` | info `GET /group/info`; create `POST /group`; participants `GET /group/participants`; add, remove, promote, demote `POST /group/participants[/<op>]`; requests `GET /group/participant-requests`; approve-requests and reject-requests `POST /group/participant-requests/approve` and `/reject`; join `/group/join-with-link`; info-from-link `GET /group/info-from-link`; invite-link and reset-invite-link `GET /group/invite-link?reset=`; set-name, set-photo (multipart), set-locked, set-announce, set-topic `POST /group/<name>`; leave `/group/leave` |
| WhatsApp Users | `whatsapp-users` | info, check, avatar, business-profile `GET /user/<op>?phone=`; my-contacts, my-groups, my-privacy `GET /user/my/<…>` |
| WhatsApp In | `whatsapp-in` | trigger: one Modcron message for each event GOWA posts to its webhook |
| GOWA Request | `gowa-request` | any method and path, with the service's auth and device, and a JSON or multipart body: the escape hatch |

Left out: newsletters, Chatwoot, GOWA's scheduled sends, device login and QR codes, and call handling. GOWA Request reaches all of them.

### How the nodes behave

- **Chaining.** Text fields may use `{{path}}`. After WhatsApp In the WhatsApp message is at `payload.payload` (GOWA's event is the payload, and the event has its own `payload`). The chat defaults to `{{payload.payload.chat_id}}`, the WhatsApp message id to `{{payload.payload.id}}` and the user to `{{payload.payload.from}}`, so a node can follow WhatsApp In directly. The Device id field may be a template too, for example `{{payload.session_id}}` to answer from the device the event came from.
- **Media** for image, file, video, audio, sticker and the group photo comes from a named attachment of the Modcron message, sent as a multipart upload, or from a URL that GOWA downloads itself. Give exactly one. Download does the reverse: GOWA saves the media on its server, and the node then fetches the file from the GOWA server and adds it to the Modcron message as an attachment (up to 50 MB).
- **Results.** GOWA answers `{code, message, results}`, and the node writes `results` to the result path (the payload by default), for example `{message_id, status}` for a send or `{data, pagination}` for a list. When `results` is missing or null, the node writes `{ok: true, message}`. GOWA Request writes `{status, body}` with the whole answer, or keeps a non-JSON answer as an attachment.
- **Errors** go to the error output as `GOWA answered <status> <code>: <message>`, for example `GOWA answered 403 AVATAR_HIDDEN: the user has hidden their profile picture from you`. When GOWA gives no `code` the text is `GOWA answered <status>: <message>`. A throttled call (`429`) is tried again after `Retry-After` or 1, 2, 4 … seconds, at most 60 s a wait and five tries in all. A `502`, `503` or `504` is tried again only for GET, HEAD, PUT and DELETE; a POST or PATCH (every send, edit and group change) is not, because GOWA may have done it before a proxy gave up, and it has no idempotency key: the flow gets the error and decides. Answers are capped at 10 MB, and media downloads at 50 MB. A field an operation needs, an attachment that is missing and a bad `{{path}}` also go to the error output, before anything is sent.
- **Paths stay on the server.** Every call goes to a path under the service's base URL: a path must start with a single `/` and hold no scheme, no `#` and no `..` segment before the query, encoded forms such as `%2e%2e` included (a proxy in front of GOWA could resolve them outside the base path). Encoded slashes and backslashes (`%2f`, `%5c`, any case) and a literal `\` before the query are refused too, because a proxy such as nginx decodes them and `%2e%2e%2f` would become `../`. This holds for GOWA Request and for the file download fetches; anything else goes to the error output and nothing is sent. Last, the whole address is checked once more (`GowaClient.checkAddress`): no user info, and exactly the base URL's scheme, host and port; this runs for every call, so the Basic auth only goes to the GOWA server. The one whole address taken from an answer, a download's `file_url`, is used for its path only.
- **Values in addresses are encoded.** JIDs, chat and message ids go into an address as one encoded piece. GOWA Request's *Path* is rendered with `Path.renderUrlPath` (the Modcron path rules): `{{payload.x}}` is encoded too, a path taken from the Modcron message needs `{{{payload.path}}}` (inserted as it is), and the result must start with a single `/`. A field that is only a placeholder is inserted as it is and must still give `/…`. A value holding `/` becomes `%2F`, which the rule above refuses: such a value cannot go into one path segment.
- **Secrets.** The password lives in the service and is never written to an error record, a log line or a payload. Anything GOWA says back is scrubbed of it, and of the Basic auth value. The webhook secret is read only to check signatures.
- None of these node types is safe to simulate: a preview really sends.

## Build

Needs Java 26 or newer and Maven. It compiles against the [Modcron Node API](https://github.com/modcron/modcron-node-api) (`com.modcron:modcron-node-api`; its [releases page](https://github.com/modcron/modcron-node-api/releases) has the jar and the `mvn install:install-file` command in its README). Its tests run on Modcron's engine and test harness, which are not public yet, so the full `mvn verify` cannot be run from outside yet. Until then, install the released plugin jar into a Modcron server (Plugins tab, "Install from GitHub", or copy it into `<dataDir>/plugins`).

On a machine that has the Node API and Modcron's engine and test harness, `mvn package` builds `target/modcron-nodes-gowa-<version>.jar` (about 85 KB). Its manifest carries the plugin descriptor (`Modcron-Plugin-Repository: modcron/modcron-nodes-gowa`). `release.sh` makes a GitHub release of it.

## The service

Create a **GOWA server** service (type `gowa`) under Services, on the server or a namespace, and pick it in each node's *Service* field. It holds every credential. Nodes hold none.

| Field | Meaning |
|---|---|
| Base URL | for example `http://gowa.internal:3000`, including GOWA's `APP_BASE_PATH` if it has one (`https://example.com/gowa`); no user or password in it |
| User, Password | the Basic auth GOWA is started with (`APP_BASIC_AUTH=user:password`); the password is a secret field. Basic auth is optional in GOWA: an empty user sends no `Authorization` header |
| Default device id | the device to use when a node gives none, sent as `X-Device-Id`. Empty sends no header, which GOWA accepts when it has a single device |
| Skip TLS certificate checks | off by default. When on, any certificate is accepted, including a self-signed one or one for another host name. Use it only on a network you trust |

Each processing node has an optional *Device id* field that overrides the default for its calls.

## Setting up the webhook in GOWA (for WhatsApp In)

WhatsApp In listens for `POST` on its *Path*, on the HTTP listener named in its *Listener* field (empty means the standard listener):

```
http(s)://<modcron-server>:<listener port>/hooks/<namespace id><path>
```

For example, the path `/whatsapp/gowa` in the namespace with the ID `default` gives `https://modcron.example.com:8081/hooks/default/whatsapp/gowa`. On an extra listener, the whole path is used on that listener's own port. The address uses the namespace's ID (the readable "ID" in its dialog), never its name: **renaming the namespace changes nothing**, and an address it had before (its old name, or a former ID) keeps answering as a **webhook alias** until the alias is removed, so GOWA's webhook URL (`WHATSAPP_WEBHOOK`, or the device's `webhook_url`) need not change. While the trigger is disabled, being reset, restarted after a crash or redeployed, and while it is hard failed (until a reset), the engine answers `503` with `Retry-After: 5`, never `404`, so GOWA tries again.

1. **The URL.** Give it to GOWA either for every device, with `WHATSAPP_WEBHOOK=<url>` (or `--webhook=<url>`), or for one device, with `PATCH /devices/{device_id}/webhook {"webhook_url": "<url>", ...}`. GOWA Request can make that call.
2. **The secret.** Choose a long random value. Give it to GOWA as `WHATSAPP_WEBHOOK_SECRET` (or `--webhook-secret`, or the device's `webhook_secret`). Put the same value in a Modcron secret, and name that secret in the node's *Webhook secret* field. GOWA signs every post with `X-Hub-Signature-256: sha256=<hex HMAC-SHA256 of the raw body>`. The node compares the signature in constant time and answers `401` to a call without a valid signature, with a warning in the node log at most once a minute (with a count of the others). There is no unsigned mode: without the secret set, GOWA uses a random key that changes at every restart, so nothing would verify anyway.
   **Replays.** The signature covers only the body, so someone who captured one signed post could send it again. WhatsApp In therefore remembers the last 1,000 events in its node context (so the memory survives a restart) and answers a repeat with `200` without sending it on: a WhatsApp `message` is known by its event, device and message id, any other event (receipts and reactions repeat a message id) by a hash of its whole body. Events are not refused for their age by default, so the backlog GOWA delivers after an outage all comes through. With *Refuse events older than (hours)* above 0, an event older than that is answered `200` and dropped, raising the node's alarm naming it (until the next event that is sent on) and with a warning in the node log. Its age is taken from a `timestamp` at the top of the event when GOWA sends one, else from `payload.timestamp` (the WhatsApp message's own time, not GOWA's delivery time), as a time string or epoch seconds or milliseconds; an event with neither is never refused for its age. A legitimate event that GOWA itself resends within the last 1,000 is dropped as a replay. **A full context** (the share set by `modcron.context.memory`) never blocks WhatsApp traffic: if an event cannot be remembered, it is sent on all the same, the node's alarm says "Replay memory not stored: context is full" (and the node log, one line per 10 s at most, with a count of the events since), and a replay of it is still answered `200` and dropped from memory while the node runs; only a replay after a restart, still with the context full, could be sent on twice. The alarm ends when an event is remembered again. A trigger that answered `503` (disabled, or its flow backed up) does not count the event as seen, so GOWA's retry gets through. While the flow is backed up the `503` carries `Retry-After: 5` and `{"error":{"code":"flow-busy",…}}`, and the node log names the node that is backed up (one line per 10 s at most).
3. **The events.** The node's *Events* list (default `message`; `*` passes everything) decides what goes into the flow. Other events are answered `200` and dropped. To save traffic, let GOWA send only what you need: `WHATSAPP_WEBHOOK_EVENTS=message,message.reaction` (or the device's `webhook_events`). Empty in GOWA means all events.

The node answers `200` at once, before the flow runs, so GOWA neither waits nor sends again. With *Ignore my own WhatsApp messages* on (the default), events whose `payload.is_from_me` is true are dropped, so replies your flow sends do not come back in. *Device* keeps only the events of one device: it is compared with the event's `device_id` (the account's JID) and `session_id` (the device id it was registered with). The Modcron message's payload is GOWA's event exactly as it arrived, `{event, device_id, session_id, payload}`, and its tag is the event name.

## A first flow: an echo bot

1. Create a GOWA server service `gowa` with your base URL, user, password and device id. Create a secret `gowa-webhook` holding the webhook secret you gave GOWA.
2. Add **WhatsApp In**: path `/whatsapp/gowa`, webhook secret `gowa-webhook`, events `message`. Set its URL as GOWA's webhook (above).
3. Connect it to a **Debug** node and deploy. Send the WhatsApp account a WhatsApp message from another phone. Debug shows the Modcron message's payload, which is GOWA's event unchanged, with the tag `message`:

   ```json
   {"event": "message", "device_id": "628111@s.whatsapp.net", "session_id": "dev-1",
    "payload": {"id": "3EB0C127D7BACC83D6A1", "chat_id": "628222@s.whatsapp.net",
                "from": "628222@s.whatsapp.net", "is_from_me": false, "body": "Hello"}}
   ```

   **Mind the double payload.** The Modcron message's payload *is* GOWA's event, and GOWA's event has its own `payload` holding the WhatsApp message. So the event name is `payload.event`, the WhatsApp message id is `payload.payload.id`, the chat is `payload.payload.chat_id`, and the text is `payload.payload.body`.
4. To answer, connect WhatsApp In to **WhatsApp Send**: service `gowa`, operation `text`, chat left at its default `{{payload.payload.chat_id}}`, text `You said: {{payload.payload.body}}`, and *Reply to* `{{payload.payload.id}}` to quote it. The answer arrives in the same chat. It does not come back as a new event, because *Ignore my own WhatsApp messages* is on.
5. To mark the WhatsApp message as read first, put a **WhatsApp Message** node (operation `read`, everything else at its defaults) between them.

## Not yet verified against a live GOWA server

Nothing in this plugin has called a real GOWA server or WhatsApp. Every test runs against `FakeGowa`, a small server on a local port that answers the way GOWA's spec says it does. Everything below is taken from the spec (v9.7.0) and has not been tried:

- **Every request shape**: paths, JSON field names, multipart field names (`image`/`image_url`, `file`/`file_url`, `video`, `audio`, `sticker`, `photo`), query names, and booleans sent as `"true"` in forms. The same goes for which fields GOWA accepts per operation: reply-to only on text and media, view-once only on image and video, mentions as one form field per entry.
- **`X-Device-Id` on every call**, including how GOWA answers when it is missing and several devices exist, or when it names an unknown device (`404 DEVICE_NOT_FOUND`, per the spec).
- **The envelope.** That every success answer has `results`, and that errors have `code` and `message`. The spec types `code` as a string, but its examples show both words (`AVATAR_HIDDEN`) and numbers (`400`); both are handled. Whether GOWA ever answers `200` with an error `code` is not known, and the node treats any 2xx as success.
- **Retries.** The spec documents no `429` and no `Retry-After`. The retry rule is our convention, not GOWA's.
- **Download.** That `file_url` points under GOWA's `/statics` and is served there with the same Basic auth. The node takes only the path of `file_url` and fetches it from the service's origin, because GOWA may not know its own outside address, so a GOWA behind a proxy that rewrites paths may need the `file_path` route instead. Whether `/statics` is behind Basic auth at all is not stated.
- **React with an empty emoji** is taken to remove the reaction (the webhook doc says removals arrive as an empty `reaction`; the REST spec does not say).
- **Edit** of an image or document caption (`media_type`) is not offered. Edit sends text only.
- **Typing** uses `/send/chat-presence` with `start`/`stop`. A "recording audio" indicator is not in the spec.
- **Poll**: `max_answer` is capped at the number of options by the node. GOWA's own limits on option counts are not stated.
- **The webhook.** The `X-Hub-Signature-256` format, the envelope `{event, device_id, session_id, payload}`, the event names and `payload.is_from_me` all come from `webhook-payload.md`. Also from there: what GOWA does with a `401`, `400` or `503` answer (retries? gives up?) is not stated, and GOWA "may send the same event more than once". WhatsApp In drops a repeat among the last 1,000 events it remembers: a `message` event with the same device and message id, or any other event with exactly the same body.
- **The listener URL** (`/hooks/<namespace id><path>`) is Modcron's and is checked by the engine's tests. That a real GOWA's webhook reaches it has not been seen.
- **TLS skip** was tested against a local HTTPS server with a self-signed certificate for another host name, not against a real GOWA behind TLS.

## Tests

The tests run against `FakeGowa` on a local port. The nodes run in a real engine through `NodeHarness` (from Modcron's test harness, which is not public yet), with the GOWA service given as on a server. A hand-made `TestHost` is used only where the harness cannot go: Modcron messages with attachments (the harness sends payloads only), runtime guards for configs the draft check refuses, and a few checks of WhatsApp In (raw log lines for the leak check, a disabled trigger, the listener name). The tests cover:
- the request shape of every operation, including the multipart uploads from attachments;
- the client: Basic auth, the device header, the base path, the envelope, error texts, retries with a stubbed sleeper, and answer caps;
- WhatsApp In: HMAC good, bad, missing, and header name and hex case; the event filter; `is_from_me`; the device filter;
- the password and the webhook secret never appearing in errors, logs, replies or payloads;
- TLS with and without the skip switch;
- a catalogue test that loads every node type and the service type through the engine and checks help on every field, `showWhen` rules, the error output and "not safe to simulate" in each description, and that no text says a bare "message" for a WhatsApp message.

No real GOWA server or WhatsApp account is ever called, and no real credential is in the code or the tests.

## Licence

Apache License 2.0, see [LICENSE](LICENSE) and [NOTICE](NOTICE). Copyright 2026 Luumo Factory Limited.
