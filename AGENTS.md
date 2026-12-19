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
- MongoDB, or in-memory storage (`DATATYPE=memory`).
- Apache HttpClient 5 for script HTTP; Jsoup/Xsoup for HTML parsing.
- `ffmpeg` (installed in the Docker image) for audio conversion in scripts.
- Static web editor (plain ES modules, no build step) in `src/main/resources/static`.

## Layout (`src/main/java/ru/holyway/botplatform`)

| Package | What lives there |
|---|---|
| `telegram` | `TelegramBot` (polling; updates are partitioned by chat id into worker threads, **one blocking queue per worker**, so a chat is handled in order), `UpdateRouter`, `LeaderElection` (HA: only the leader polls and runs cron) |
| `command` | Chat commands (`/list`, `/js`, `/put`, `/help`...): `CommandRouter`, `ScriptCommands`, `ScriptListUi`, `ScriptDescriber` (human-readable trigger list) |
| `runtime` | `ScriptRuntime` (registry + executor of all scripts of all chats, schedules), `DefaultScriptServices` (real services), `IsolatedScriptServices` (tests, playground), `PermissionService`, `SentMessages` |
| `scripting` | Engine-independent parts: `ScriptServices` (what a running script may use), `ExamplesCatalog`, the v1 DSL (`entity`, `util`) |
| `scripting/engine/js` | **v2 engine**, see below |
| `scripting/engine/groovy` | v1 engine, `DslSecurity` (strict allow-list) |
| `scripting/http` | `ScriptHttpClient`: the only way scripts reach the network (timeouts, size limits, SSRF-safe DNS) |
| `scripting/media` | `MediaConverter`, `FfmpegMediaConverter` |
| `ai` | `AiAgentService` (generate → compile → test → fix loop), `ScriptTestHarness` (runs AI-written tests on a fake chat), LLM clients (OpenAI-compatible, Anthropic) |
| `web` | REST API of the web editor (`ApiController`, playground), auth (`AuthController`, `WebAuthService`, Telegram login) |
| `storage` | Store interfaces + `mongo` and `memory` implementations |
| `stats`, `config` | `/stats` charts; `BotProperties` (all config, env mapping in `application.yml`) |

Resources (`src/main/resources`):

- `scripting/v2-bootstrap.js`: the **JS API that scripts see** (`on`, `chat`, `http`, `store`, `files`, `media`...).
- `scripting/docs-v2.md`: the script author reference (`/js` help, web editor).
- `scripting/examples.json`: the examples catalog (web editor; every example is compiled and run in tests).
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
- Known pre-existing issue: `ScriptListUiTest.emptyList` and
  `ScriptListUiTest.queryFiltersAndSticksToTheListMessage` fail when the **whole** suite runs (shared
  state from another test adds a `bp:web:c` button) and pass on their own. They are not caused by
  your change; compare with `master` before chasing them.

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
  collects sent messages).
- **AI**: `AiSamplesTest` (replayed LLM answers), `ExamplesBehaviourTest` / `ExamplesCatalogTest`
  (every catalog example compiles and behaves). No LLM is called in tests.
- **Web**: `WebApiIntegrationTest` (Spring context with memory storage).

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
  an admin author (`checkOwnChatAdmin`). Acting in another chat needs the author to be a member
  (`checkChatAccess`). Chat secrets are hidden from scripts of ordinary members.
- `ffmpeg` only reads its temp copy (`-protocol_whitelist file`, `-format_whitelist` of plain media
  demuxers: no playlists or concat). Output is capped by size, by duration (2 min) and by time.
- Inline button `data` is at most 64 bytes, and platform-reserved prefixes are rejected
  (`ReservedCallbacks`).
- v1 Groovy uses a strict allow-list (`DslSecurity`). Never go back to a deny-list.
- Never log or echo secrets. `/get` shows masks only.

## Conventions

- 2-space indent, ~100 columns, Javadoc on non-obvious classes and methods explaining **why**.
- Records for value types. Keep host methods small and validated.
- User-facing messages are short, in Russian, and say what to do next.
- Keep `docs-v2.md`, `system-prompt.md` and `completions.js` in sync with the bootstrap. The AI
  only knows what the prompt says.
- CI (`.github/workflows/maven.yml`) runs `mvn -B -ntp verify` on pushes and PRs to `master`.
