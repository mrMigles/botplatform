# AGENTS.md

A guide for coding agents working on this repository: how the bot is built, where things live,
and how to add and test features. User-facing docs (in Russian) are in `README.md`.

## What this is

A Telegram group bot that is a **scripting platform**. Chat members add features from the chat
itself, with no deploy, as small scripts that react to messages, buttons, stickers, files and
schedules. There are three ways to add a script:

- `/ai <request>`: an LLM agent writes the scripts and tests, verifies them against a fake chat,
  fixes them and installs them.
- The web editor (`/web`): a mini IDE with completions, live checks, a test chat and examples.
- By hand: `/js <code>` (JavaScript, **v2**) or the legacy Groovy DSL `script().when(...).then(...)`
  (**v1**).

User-visible texts (bot messages, errors, docs for script authors) are in **Russian**. Code,
comments, commit messages and the AI system prompt are in English.

## Stack

- Java 21, Spring Boot 3.4, Maven (`./mvnw`; CI uses plain `mvn -B -ntp verify`).
- `telegrambots` 6.9 (long polling).
- GraalJS (`org.graalvm.polyglot`) for v2 scripts; Groovy 4 for v1.
- MongoDB, or in-memory storage (`DATATYPE=memory`). Chat secrets are AES-GCM encrypted when
  `SECRETS_KEY` is set.
- Apache HttpClient 5 for script HTTP; Jsoup/Xsoup for HTML parsing.
- `ffmpeg` (installed in the Docker image) for audio conversion in scripts.
- Static web editor (plain ES modules, no build step) in `src/main/resources/static`.

## Layout (`src/main/java/ru/holyway/botplatform`)

| Package | What lives there |
|---|---|
| `telegram` | `TelegramBot` (polling; updates are partitioned by chat id into worker threads, **one blocking queue per worker**, so a chat is handled in order), `UpdateRouter`, `LeaderElection` (HA: only the leader polls and runs cron) |
| `command` | Chat commands (`/list`, `/js`, `/put`, `/who`, `/help`...): `CommandRouter`, `ScriptCommands` (create/edit/remove, sharing, `/who`), `ScriptListUi` (list and card buttons), `ScriptViews` (card text and keyboard, `canManage`), `ScriptDescriber` (human-readable trigger list) |
| `runtime` | `ScriptRuntime` (registry + executor of all scripts of all chats, schedules), `DefaultScriptServices` (real services), `IsolatedScriptServices` (tests, playground), `PermissionService` (live Telegram admin/member checks), `SentMessages` (which script sent which bot message), `AdminActions` (legacy exemptions, see below) |
| `scripting` | Engine-independent parts: `ScriptServices` (what a running script may use), `ExamplesCatalog`, the v1 DSL (`entity`, `util`) |
| `scripting/engine/js` | **v2 engine**, see below |
| `scripting/engine/groovy` | v1 engine, `DslSecurity` (strict allow-list) |
| `scripting/http` | `ScriptHttpClient`: the only way scripts reach the network (timeouts, size limits, SSRF-safe DNS) |
| `scripting/media` | `MediaConverter`, `FfmpegMediaConverter` |
| `ai` | `AiAgentService` (generate → compile → test → fix loop), `ScriptTestHarness` (runs AI-written tests on a fake chat), LLM clients (OpenAI-compatible, Anthropic) |
| `web` | REST API of the web editor (`ApiController`, playground), auth (`AuthController`, `WebAuthService`, Telegram login), `WebAccess` (who sees what), `WebChangeNotifier` (announces web edits in the chat), `AdminStatsController` |
| `storage` | Store interfaces + `mongo` and `memory` implementations |
| `stats`, `config` | `/stats` charts; `BotProperties` (all config, env mapping in `application.yml`) |

Resources (`src/main/resources`):

- `scripting/v2-bootstrap.js`: the **JS API that scripts see** (`on`, `chat`, `http`, `store`, `files`, `media`...).
- `scripting/docs-v2.md`: the script author reference (`/js` help, web editor).
- `scripting/examples.json`: editor examples and one-time seed for the shared catalog.
- `static/catalog.js`: shared and personal templates. `ScriptCatalog` powers web and inline search.
- `ai/system-prompt.md`: the LLM system prompt, the AI's only knowledge of the API.
- `static/completions.js`: web editor autocomplete dictionary.

## How a v2 (JS) script runs

1. `JsScriptEngine.compile` runs the script once in **register** phase: top-level code may only
   call `on.*`, `every`, `cron` and `setup`. This yields `JsHost.Registration`s and schedules
   (`JsCompiledScript`).
2. For each update, `JsCompiledScript.mayHandle` does a cheap Java-side check of the registered
   kinds (`text`, `command`, `message`, `sticker`, `dice`, `join`, `leave`, `file`, `callback`).
   That way most messages never create a sandbox.
3. `run` creates a **fresh GraalJS context** from a shared engine, evaluates the bootstrap with a
   `JsHost`, then evaluates the script, then calls `dispatch(eventJson)`. The first matching handler
   runs in **handle** phase. Filters run in **filter** phase, where no side effects are allowed.
4. Limits: wall-clock timeout (`SCRIPTS_JS_TIMEOUT`, default 60 s, includes HTTP, downloads and
   conversions), statement limit, max string length, a heap guard, 50 actions per execution, an
   8 MB cap on typed arrays, and files (20 MB each, 10 files and 50 MB per execution).

Key classes:

- `JsHost`: **the single bridge** between JS and Java. Only `@HostAccess.Export` methods are
  callable, and only from the bootstrap closure (user code never sees the host). Every side effect
  goes through `action(...)` (phase check, action counter, cross-chat permission check). Files are
  kept in the host as `Blob`s; scripts only get frozen objects mapped to handles through a `WeakMap`
  in the bootstrap, so handles cannot be forged.
- `ChatGateway`: everything Telegram (send, media, files, download, convert, edit, delete...).
  `TelegramChatGateway` is production. `RecordingChatGateway` is the fake that records actions
  (used by tests, the AI harness and the web playground); its downloads and conversions return
  marker bytes.
- `JsHost.HttpExecutor`: `ScriptHttpClient.Call -> HttpResult`. Production uses `ScriptHttpClient`;
  tests and the AI harness pass mocks.

Sandbox rules are deliberate: no host class lookup, IO, threads, processes, env or polyglot
access. Do not loosen them. Any new capability is a new `@Export` method on `JsHost` with a phase
check and limits, plus a wrapper in the bootstrap.

## Adding a capability to the script API (checklist)

Use the files/audio work (PR #41) as a template:

1. **Java**: add the `@HostAccess.Export` method to `JsHost`. Call `action("<Russian name>", chat,
   admin)` for side effects, `requireHandle`/`requireRead` for reads, and enforce limits with
   `ScriptLimitException`. If Telegram is involved, extend `ChatGateway` and implement it in
   **both** `TelegramChatGateway` and `RecordingChatGateway`.
2. **JS**: expose it in `v2-bootstrap.js` as frozen objects and validate arguments with Russian
   `TypeError` messages. New top-level names go into the `api` object. A new trigger kind must
   also be added to `MESSAGE_KINDS`/`mayHandle` in `JsCompiledScript` and to `ScriptDescriber`.
3. **AI**: document it in `ai/system-prompt.md` (API section, test event format, expected action
   types). If the AI tests need new event fields, teach `ScriptTestHarness.message(...)` to build
   them.
4. **Docs and editor**: `scripting/docs-v2.md`, `static/completions.js`, and optionally an entry in
   `scripting/examples.json`.
5. **Tests**: see below. Add an AI sample (`src/test/resources/ai/samples/*.json`): a complete LLM
   answer for a realistic request. `AiSamplesTest` replays it through the real verification loop.
6. Deployment changes (system packages, env vars) go into `Dockerfile`, `README.md` (env table,
   security section) and `BotProperties`/`application.yml`.

## Testing

```bash
./mvnw -B -ntp verify                       # full build + all tests (~2-3 min)
./mvnw -B -ntp test -Dtest='JsFilesTest'    # one class; -Dtest='A,B*' for several
```

- Tests need no Telegram, no MongoDB and no network. Use memory stores and fakes.
- `ffmpeg` tests (`FfmpegMediaConverterTest`, the end-to-end case in `JsFilesTest`) are skipped
  when `ffmpeg` is not installed. Install it locally to run them.
- The full suite is green (559 tests). Order-dependent failures in `ScriptListUiTest` (an
  unexpected `bp:web:c` editor button) come from global static state: `WebConfiguration` calls
  `ScriptViews.setWebEnabled(true)` when a Spring context starts, and the flag outlives
  `WebApiIntegrationTest`. Reset it (`ScriptViews.setWebEnabled(false)`) in tests that assert on
  card or list keyboards instead of ignoring the failure.

Useful test helpers and patterns:

- **JS engine tests** (`scripting/engine/js/JsScriptEngineTest`, `JsFilesTest`): create a
  `JsScriptEngine` with `JsScriptEngineTest.properties(timeout, statements)`, compile with
  `engine.compile(JsScriptEngineTest.record(source), true)`, and build a `Message` with
  `JsScriptEngineTest.message(text)`. Then call `script.run(event, new
  IsolatedScriptServices(null, 10), record, new RecordingChatGateway(), call -> mockHttpResult)` and
  assert on `gateway.actions()` (`type`, `text`, `options().replyTo()`). Close engines you create
  in `@AfterAll`.
- **HTTP client tests**: spin up `com.sun.net.httpserver.HttpServer` on `127.0.0.1:0` and call it
  through `localhost` with `denyPrivateNetworks=false`, or allow `localhost` explicitly (see
  `PublicOnlyDnsResolverAllowTest`, `ScriptHttpClientFilesTest`).
- **Runtime/command tests**: `RuntimeTestSupport`, `CommandHarness` (simulates chat commands and
  collects sent messages). In the harness `ADMIN` (99) is the only chat admin, `OWNER` (42) and
  `STRANGER` (43) are plain members; `say`, `reply` and `press` route a message, a reply or a
  button press.
- **v1 security**: `GroovyDslEngineTest` compiles every line of
  `src/test/resources/v1-attack-scripts.txt` and expects a `ScriptCompileException`. Add a line for
  every new bypass you close.
- **AI**: `AiSamplesTest` (replayed LLM answers), `ExamplesBehaviourTest` / `ExamplesCatalogTest`
  (every catalog example compiles and behaves). No LLM is called in tests.
- **Web**: `WebApiIntegrationTest` (Spring context with memory storage; `PermissionService` is a
  mock, so stub `memberStatus`/`isChatAdmin`/`isBotAdmin` per test).

### AI test format (what the agent writes, what `ScriptTestHarness` runs)

```json
{"name": "...",
 "event": {"type": "message", "text": "...", "from": {...}, "document": {"file_name": "a.wav", "mime_type": "audio/x-wav"}},
 "store": {"key": "value"},
 "http": [{"url_contains": "api", "status": 200, "body": "...", "content_type": "audio/mpeg"}],
 "expect": {"handled": true, "actions": [{"type": "send_voice", "text_contains": "a.ogg"}]}}
```

Action types come from `RecordingChatGateway` (`send`, `send_<kind>`, `sticker`, `edit`, `delete`,
`forward`, `pin`, `answer_callback`...). Expected actions are matched as an ordered subsequence.

## Running locally

```bash
DATATYPE=memory TELEGRAM_BOT_NAME=my_test_bot TELEGRAM_BOT_TOKEN=... \
BOT_WEB_URL=http://localhost:8080 BOT_WEB_DEV_LOGIN=true ./mvnw spring-boot:run
```

- Use a test bot token from @BotFather. Without a token the Telegram part is not started.
- `BOT_WEB_DEV_LOGIN=true` (memory storage only) enables `GET /dev-login` for the web editor.
- The AI needs `AI_PROVIDER`, `AI_BASE_URL`, `AI_API_KEY` and `AI_MODEL` (see README).
- Health check: `GET /status`. Docker: `docker build .` (the image includes ffmpeg and fonts).

## Security invariants (do not break)

- Scripts only reach the network via `ScriptHttpClient`: http(s) only, private and internal
  addresses refused unless the exact host is in `SCRIPTS_HTTP_INTERNAL_HOSTS`, timeouts, size limits.
- Admin-only actions in the script's own chat (edit or delete others' messages, pin, rename) need
  an admin author (`checkOwnChatAdmin`), in **both** engines (`JsHost.ownChatAdmin`,
  `ScriptContext.checkOwnChatAdmin`). Messages the bot's scripts sent (`SentMessages.sentByScript`)
  stay manageable by any script. Acting in another chat needs the author to be a member
  (`checkChatAccess`). Chat secrets are hidden from scripts of ordinary members.
- A script runs with its **author's** rights, so whoever rewrites a script becomes its author
  (`ScriptRuntime.replace(id, source, editorId)`). Never let a member change code that keeps
  someone else's (admin's) rights.
- `ffmpeg` only reads its temp copy (`-protocol_whitelist file`, `-format_whitelist` of plain media
  demuxers: no playlists or concat). Output is capped by size, by duration (2 min) and by time.
- Inline button `data` is at most 64 bytes, and platform-reserved prefixes are rejected
  (`ReservedCallbacks`).
- v1 Groovy uses a strict allow-list (`DslSecurity`). Never go back to a deny-list.
- Never log or echo secrets. `/get` shows masks only. Do not print env values of the deployed bot
  either.
- Privacy of stats: `/stats` and the admin stats page show aggregates only. Never show AI request
  texts, script code or people there, not even to bot admins.

## Access model (who may do what)

Rights are checked **live** against Telegram on every request (`PermissionService`, results cached
for 30 s and dropped on join/leave updates). Do not add longer caches or stored role lists.

| Who | Chat (Telegram) | Web editor |
|---|---|---|
| Telegram admin of the group | manages every script of the chat | sees and manages every script of the chat |
| Plain member | creates scripts; manages only own ones | sees and manages only own scripts; may create |
| Owner of a private chat with the bot | everything in that chat | everything in that chat |
| Not a member (left, kicked, restricted-and-left) | nothing | the chat is not listed; 403 |
| Bot admin (`BOT_ADMINS`) | **no extra rights in chats** | `/stats` and the admin stats page, manages the shared catalog |

- `PermissionService.isChatAdmin` = Telegram admin, or the private chat's own user. There is
  deliberately no bot-admin bypass; the repository owner asked for this explicitly.
- Scripts without an owner (`ownerId == 0`, legacy) belong to chat admins (`ScriptViews.canManage`).
- Everything that changes scripts outside the chat (web editor, AI undo) must be announced in the
  chat with the author's mention: call `WebChangeNotifier.notify(user, script, Change.X)` from new
  web endpoints. Nothing changes silently.
- New web endpoints take the chat id through `ApiController.requireView` / `WebAccess.canView`,
  which also reject non-canonical ids (`-0100`, `+42`, `42 `): see `WebAccess.canonicalChatId`.
- Web login: one-time token from `/web`, login_url or signed Mini App initData via POST /mini-login.
  All three use the same 30-day `HttpOnly` session cookie.
  Mutating API calls need the `X-BP-CSRF` header and a same-origin `Origin` (`WebSecurityFilter`).
- AI limits: 10 requests per user per hour, 150 per chat per day (`AI_*` env).

## v1 (Groovy DSL) specifics

v1 is legacy but ~300 production scripts use it, so **every change must keep all of them
compiling**.

- The script source is executed once **at compile time** (`GroovyDslEngine.compileScript` runs
  `shell.parse(text).run()` to build the `Script` object). Any JDK call on a literal therefore runs
  inside the bot during compilation. This is why `DslSecurity` is an allow-list.
- `DslSecurity.ALLOWED_METHODS` = public methods of `DSL_CLASSES` + `SAFE_JDK_METHODS`. Adding a
  public method to a DSL class makes it callable from scripts: keep such methods side-effect free
  or permission checked, and add internal helpers to `DENIED_NAMES`.
- Expensive methods (`COSTLY`: `multiply`, `replaceAll`, `format`, `matches`...) are only allowed
  on script values (`message.text`, `text(...)`, `number(...)`), never on plain literals
  (`"a".multiply(1e9)` would run at compile time). A DSL method that returns a plain `String`
  breaks that chain on purpose.
- Regexes from scripts go through `scripting/util/SafeRegex` (1 s budget). Use it for any new
  regex entry point. Java 21 memoizes simple patterns such as `(a+)+b`; use `(.*a){30}` when you
  need a ReDoS test case.
- `runtime/AdminActions` freezes 16 production scripts (by chat id + SHA-256 of the source) that
  used admin actions before the admin check existed. They keep working until their source is
  edited. Do not add new entries; an admin re-saving the script is the supported way.

## Chat UI conventions

- Every bot button's callback data is `bp:<prefix>:<args>`. The prefix is the handler key
  (`CallbackHandler.prefixes()`) and must be unique across handlers: currently `l v s t d D c e f F
  G x S` (`ScriptListUi`), `clr in take src trash restore` (`ScriptCommands`), `h`, `ai`, `st`, `web`. Callback data is at
  most 64 bytes: keep payloads server-side in a short-lived Caffeine cache behind a random token
  (see `ScriptCommands.PendingInstall`).
- Scripts can never create `bp:`/`script:` buttons (`ReservedCallbacks`), and `UpdateRouter`
  ignores `bp:` presses on messages that scripts sent.
- A script card starts with `📜 #<id>` (`ScriptViews.cardId`). Replying to a card with code edits the
  script, replying `-` removes it. A card forwarded from the bot offers a one-tap install; the
  "📤 Поделиться" button opens a Telegram share draft with /js and the source or the original
  Groovy DSL. Keep the header stable. Only use a revision token for groups, disabled scripts
  or oversized drafts. /share also accepts replies to old AI reports in the source chat.
- For explicit user deletions call ScriptViews.archive to retain the title and a 30-day snapshot.
  ScriptRuntime.delete is for rollback and internal replacements. Restores use a fresh id and
  strict compilation. Another person's code is restored disabled.
- Messages that scripts send are recorded in `SentMessages` (30-day TTL) for `/who` and the
  permission checks above. A new send path in `JsHost`/`ScriptContext` must record its message id.

## Shipping a change

1. Work on a feature branch and open a PR to `master`. Stale branches get deleted; only `master` is
   kept.
2. CI must be green: `build` (`maven.yml`: `mvn -B -ntp verify`) and `pr-docker-build`
   (`portainer-deploy.yml`). A `pr-docker-build` failure with `429 Too Many Requests` from Maven
   Central is a flake: re-run the failed job.
3. Merging to `master` builds the image (`ghcr.io/mrmigles/pakhombot`) and redeploys the Portainer
   stack automatically.
4. After the deploy, the bot's log must show `Loaded N scripts in M chats (0 need review, 0 broken)`,
   `became the leader` and `Polling Telegram as @...`. Any `broken` script after your change is a
   regression.

## Pitfalls seen in this repo

- `BotProperties` and its nested records are bound by Spring through their canonical constructors.
  An extra constructor overload breaks binding (all `WebApiIntegrationTest` cases fail). Change
  the canonical constructor and update the callers (`JsScriptEngineTest.properties`,
  `RuntimeTestSupport.properties`).
- MockMvc decodes responses as ISO-8859-1: use `getResponse().getContentAsString(UTF_8)` when
  asserting Russian text.
- `-DargLine=...` is ignored because `pom.xml` sets `argLine`. Pass system properties to tests as
  plain `-Dname=value`.
- Static state: `SentMessages.install(store)` and `ScriptViews.setWebEnabled(...)` are global.
  Reset them in `finally`/`@AfterEach` in tests (see the `ScriptListUiTest` note above).
- Callback/handler tests must use the same chat id for the message and the press
  (`CommandHarness.press` uses `CHAT`).

## Conventions

- 2-space indent, ~100 columns, Javadoc on non-obvious classes and methods explaining **why**.
- Records for value types. Keep host methods small and validated.
- User-facing messages are short, in Russian, and say what to do next.
- Keep `docs-v2.md`, `system-prompt.md` and `completions.js` in sync with the bootstrap. The AI
  only knows what the prompt says.
- CI (`.github/workflows/maven.yml`) runs `mvn -B -ntp verify` on pushes and PRs to `master`.
