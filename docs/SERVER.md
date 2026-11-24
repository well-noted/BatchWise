# BatchWise server

The server is **optional**. The app works fully on its own. Run the server
when you want AI agents (over MCP or REST) to plan meals, manage inventory,
write recipes and build carts, or, later, to sync between phones.

It's a single process that stores plain JSON files in one data directory.

## Run it

### Docker (NAS, Raspberry Pi, VPS)

```sh
git clone https://github.com/well-noted/BatchWise && cd BatchWise
# edit docker-compose.yml: set BATCHWISE_ALLOWED_HOSTS to the name you'll use (see Tailscale below)
docker compose up -d --build
```

The image runs as uid `10001`. If your NAS volume isn't writable by that
user, set `user:` in `docker-compose.yml` to your NAS user's `uid:gid`.

### Without Docker

You need JDK 17 or newer.

```sh
./gradlew :server:installDist
BATCHWISE_DATA_DIR=./data server/build/install/batchwise-server/bin/batchwise-server serve
```

On Windows, run it with the release launcher so a rebuild can't break the running server: see [SERVER_OPERATIONS.md](SERVER_OPERATIONS.md). For TrueNAS Scale see [TRUENAS.md](TRUENAS.md).

## Configuration (environment variables)

| Variable | Default | Meaning |
| --- | --- | --- |
| `BATCHWISE_DATA_DIR` | `./data` (`/data` in Docker) | Where the JSON files live. Back up this folder. |
| `BATCHWISE_PORT` | `8484` | HTTP port |
| `BATCHWISE_HOST` | `0.0.0.0` | Bind address |
| `BATCHWISE_ALLOWED_HOSTS` | *(none)* | Comma-separated host names clients use, e.g. `nas.tail1234.ts.net`. MCP rejects other `Host` headers to block DNS-rebinding attacks. `localhost` is always allowed. `*` disables the check. |
| `BATCHWISE_ADMIN_TOKEN` | *(none)* | Optional bootstrap admin token. Prefer `token create --admin`. |
| `BATCHWISE_ALLOW_PRIVATE_FETCH` | `false` | Let URL import fetch LAN/tailnet addresses. Leave it off. |
| `BATCHWISE_FOODS_DB` | `<data dir>/foods.sqlite` | The USDA food database (see below) |
| `BATCHWISE_PUBLIC_URL` | *(none)* | How phones reach the server, e.g. `https://nas.tail1234.ts.net`. Goes into pairing QR codes. |
| `BATCHWISE_OAUTH_BASE_URL` | *(the request's host, if it's in `BATCHWISE_ALLOWED_HOSTS`)* | The public HTTPS origin OAuth clients (Gemini, claude.ai) reach, with no path. OAuth URLs are built from it, never from `BATCHWISE_PUBLIC_URL`. See [Sign in with OAuth](#sign-in-with-oauth-gemini-app-claudeai). |
| `BATCHWISE_NAME` | `BatchWise` | Shown on the phone when pairing |
| `BATCHWISE_WALMART_CONSUMER_ID` | *(none)* | Walmart.io consumer id. Product search is on when this, the key version and the key are all set. |
| `BATCHWISE_WALMART_KEY_VERSION` | *(none)* | The key version Walmart.io shows for your uploaded public key |
| `BATCHWISE_WALMART_PRIVATE_KEY` | *(none)* | Path to the matching private key (PEM) |
| `BATCHWISE_WALMART_PUBLISHER_ID` | *(none)* | Optional Impact publisher id, only needed for referral fees |
| `KROGER_CLIENT_ID` | *(none)* | Client id of your Kroger developer app. Kroger search is on when this and the secret are set |
| `KROGER_CLIENT_SECRET` | *(none)* | Client secret of the same app. Never logged or sent to phones |
| `KROGER_REDIRECT_URI` | `BATCHWISE_PUBLIC_URL` + `/api/kroger/callback` | The redirect URI registered with the Kroger app. Needed only to connect an account for the cart |
| `KROGER_API_BASE` | `https://api.kroger.com` | Only for testing against a stub |
| `BATCHWISE_MAX_IMAGE_BYTES` | `8388608` (8 MiB) | Largest recipe photo the server stores (see [Recipe photos](#recipe-photos)) |
| `BATCHWISE_ASSISTANT_CLAUDE` | *(none)* | Path to the `claude` (Claude Code) executable, which turns on phone chat with Claude Code |
| `BATCHWISE_ASSISTANT_CODEX` | *(none)* | Path to the `codex` executable, which turns on phone chat with Codex |
| `BATCHWISE_ASSISTANT_TIMEOUT_SECONDS` | `240` | Longest a chat turn may run before it's stopped |
| `BATCHWISE_ASSISTANT_CLAUDE_ARGS`, `…_CODEX_ARGS` | *(none)* | Extra space-separated arguments, e.g. `--max-turns 20` |
| `BATCHWISE_ASSISTANT_CLAUDE_MODEL`, `…_CODEX_MODEL` | *(CLI default)* | Model a chat uses when the phone doesn't pick one, e.g. `sonnet` |
| `BATCHWISE_ASSISTANT_CLAUDE_MODELS` | `opus,sonnet,haiku` | Models offered in the phone's picker for Claude Code. Codex lists its own. |
| `BATCHWISE_BARCODE_LOOKUPS` | `true` | Look scanned barcodes up on Open Food Facts (only the barcode is sent). `false` turns it off. |
| `BATCHWISE_MCP_TOOLS` | *(all)* | Comma-separated tool names `/mcp` offers, e.g. `mobile,add_store`. `mobile` stands for the `/mcp/mobile` set. The phone chat uses `/mcp` too. |

## Food database

Recipes can only be portioned once their ingredients are linked to foods with
nutrition data. Build the USDA database once with `tools/usda-builder` (about
2 MB), then put `foods.sqlite` in the data directory and restart. The server
logs how many foods it loaded.

Without it, the server says so loudly: a warning at startup, a `warnings`
entry and `usdaFoods: 0` in `GET /api/health` (so the phone can show it), a
warning in the MCP instructions, and a warning on every `search_foods`,
`get_recipe`, `build_shopping_list` and `list_unmapped_foods` result.
Recipes that can't be portioned are still scaled by servings (the recipe
as written × servings ÷ its servings), so shopping lists stay complete.

**Which numbers portions use.** A recipe's linked ingredients are used when
they account for its stated per-serving calories (within 25%), because only
they can balance protein, carbs and fat. When they fall short because lines
aren't linked yet, the recipe's stated nutrition (e.g. from another app's export) sizes
the whole recipe to each person's calories, with macros in the recipe's own
ratio. If everything is linked and still disagrees, or the stated numbers
don't add up themselves, the more trustworthy side is used and the recipe is
flagged (`NutritionInDoubt`). Portions report this as `basis` (`ingredients`
or `declared`) with a `basisReason`.

With the database in place:

1. Run `POST /api/match`, or ask an agent to run `match_ingredients`. This
   links every confident match across all recipes.
2. Each remaining name comes back once, with candidates. Confirm it with
   `POST /api/match/confirm`, or the agent's `confirm_ingredient_match`.
3. Confirmed choices apply everywhere that name appears and are remembered for
   future imports.

Allergen traits on USDA foods are inferred from names and categories. They're
marked unconfirmed until a person reviews them.

## Walmart product search (optional)

With Walmart.io affiliate API access, agents can search Walmart's catalog and
see each product's price, package size, unit price and whether it's a store
brand. Mapping 250 foods then takes minutes instead of hours of browsing.
Without it, everything else still works: you map products by pasting
walmart.com links, and cart links need no key.

1. **Make a key pair** on the server machine:
   ```sh
   openssl genrsa -out walmart_private.pem 2048
   openssl rsa -in walmart_private.pem -pubout -out walmart_public.pem
   ```
   Both PKCS#8 (`BEGIN PRIVATE KEY`) and older PKCS#1 (`BEGIN RSA PRIVATE KEY`)
   files work. The key must not have a passphrase.
2. **Upload the public key.** In the walmart.io dashboard, create an
   application and upload `walmart_public.pem`. Walmart.io gives you a
   **consumer id** and a **key version**.
3. **Configure the server.** Keep the private key next to your data (for
   Docker, inside the mounted `./data`) and readable only by the server.
   ```yaml
   BATCHWISE_WALMART_CONSUMER_ID: "…"
   BATCHWISE_WALMART_KEY_VERSION: "1"
   BATCHWISE_WALMART_PRIVATE_KEY: "/data/walmart_private.pem"
   ```
   On start, the server logs `Walmart.io product search: on`. The key itself is
   never logged.

The request signing follows Walmart's published scheme. It has been tested
against a stub that verifies the signature, but not yet against Walmart
itself. If the first real search fails with a 401, check the consumer id and
key version first.

## Kroger search and cart (optional)

Kroger is a second store next to Walmart. Both can be on at once (Settings >
Stores in the app); each store's shopping-list group sends to its own cart.

1. **Register an app** at developer.kroger.com. Request the `product.compact`
   scope for search and `cart.basic:write` for the cart, and register the
   redirect URI `https://<your server>/api/kroger/callback` (it must match
   `KROGER_REDIRECT_URI` exactly and be reachable from the phone's browser).
2. **Set the environment** (the Compose file or TrueNAS app config):
   ```yaml
   KROGER_CLIENT_ID: "…"
   KROGER_CLIENT_SECRET: "…"
   KROGER_REDIRECT_URI: "https://nas.tail1234.ts.net/api/kroger/callback"
   ```
   On start the server logs `Kroger: on`; the secret is never logged.
3. **In the app**, Settings > Stores: turn Kroger on, find your store by ZIP
   code, and tap Connect Kroger. That opens Kroger's sign-in page; after you
   approve, Kroger returns to the server's callback and the account is
   connected. The sign-in (access and refresh tokens) is saved in
   `kroger.json` in the data directory and refreshed automatically. Disconnect
   removes the tokens.

Search uses client credentials, so it needs no sign-in, but prices and stock
only come back for the Kroger store picked in the app. The cart needs the
signed-in account. A list sent to Kroger before connecting shows a Connect
Kroger button instead of failing.

This was written from Kroger's public API documentation and has been tested
against a stub, not against Kroger itself. Unverified until the first real
call: whether `filter.productId` accepts a comma-separated list, whether
`PUT /v1/cart/add` wants a `modality` per item, how weight-priced items report
price, and whether Kroger accepts a plain-http redirect URI.

## Assistant bridge: chat from the phone (optional)

The phone app's assistant can talk to **Claude Code** or **Codex** running on
the server machine. It uses the subscription sign-in those tools already have,
so no API key is needed. The agent works only through the BatchWise MCP
tools: it can log a photo of lunch, plan meals, save recipes and map products.
The phone syncs the results afterwards.

1. **Install and sign in the CLI** on the machine that runs the server, as the
   same user the server runs as. Run `claude` or `codex` once interactively to
   sign in.
2. **Point the server at the executable** and restart:
   ```sh
   BATCHWISE_ASSISTANT_CLAUDE=/home/me/.local/bin/claude
   BATCHWISE_ASSISTANT_CODEX=/usr/local/bin/codex
   ```
   On Windows, any of these work: the `.exe`, npm's `claude.ps1` or
   `claude.cmd` wrapper, or just `claude` / `codex` if it's on PATH. The
   server reads npm's wrappers to find the real program (`claude.exe`, or
   node plus `codex.js`). The log shows what it will run:
   ```
   Assistant bridge: Claude Code, Codex
     Claude Code: C:\Users\me\AppData\Roaming\npm\node_modules\@anthropic-ai\claude-code\bin\claude.exe
     Codex: node C:\Users\me\AppData\Roaming\npm\node_modules\@openai\codex\bin\codex.js
   ```
3. **Docker caveat:** the CLIs need their sign-in inside the container, so the
   bridge is easiest when the server runs directly on your PC. Running it in
   Docker means installing and signing in the CLI inside the image.

Turns go through `POST /api/assistant/turn`, and `GET /api/assistant` lists
the available agents. Only device tokens can use either.

A turn can take minutes, and a phone's connection may drop meanwhile. So the
app uses `POST /api/assistant/turns` instead: it checks the request, starts the
turn in the background and answers at once with a `turnId`. The phone then asks
`GET /api/assistant/turns/{turnId}` every few seconds until `status` is `done`
(with the reply in `result`) or `failed` (with `error`). A turn is only visible
to the device that started it, and a finished one is kept for an hour.

**Drinks for a recipe, without a chat.** `POST /api/recipes/{id}/pairings/suggest`
with `{agent?, model?, people?, alcohol?, add?, ask?}` asks an agent once for
drinks with alcohol that go with the recipe (wine, beer, cider, spirits,
cocktails; not tea, coffee or soft drinks) and saves them on it, where they
stay until someone asks again (`add: true` keeps what's there and adds new
ones). Nothing is asked unless `alcohol` is true (the phone's switch) and
someone in `people` (by default everyone in the household) can have
alcohol; otherwise it answers 400.

The agent is given the recipe and the household's drink recipes with alcohol,
and answers with a short list; it doesn't use tools. Each drink comes with
`servingMl`, `abv` and `kcal` for one drink: drinks are counted by calories
and alcohol, not macros. A mixed drink is tied to a drink recipe: one the
household has when it's the same or close, otherwise one the agent writes,
which is saved in the drink category (made fresh) with its ingredients
matched to foods, so its own nutrition counts (a bloody mary with bacon has
protein) and it draws on the inventory. Anything without alcohol (by its
label, abv, name or drink recipe) is left out and counted in `withheld`, and
an answer with none saves nothing. The reply is
`{recipeId, pairings, result, withheld, newRecipes}`. The server saves before
it answers, so a dropped connection loses nothing: the drinks arrive with the
next sync. Device tokens only.

**Drinks on the day.** A drink on the plan is its own card next to the meals
(`PlannedDrink`, in `data.drinks`): a pairing added from the meal it goes with
(`entryId`), or any drink added to a day, a drink recipe or not, alcoholic or
not. A drink added to the day on its own, not with a meal, is at occasion
`drinks` (`PlannedDrink.ON_ITS_OWN`); `get_drinks` shows it with `onItsOwn`
and no occasion, and the meal record puts it in slot `drinks`, "On its own".
One drink is one serving of its recipe. It's for the meal's people, never anyone who avoids alcohol when it has
alcohol. Each person's count is its own record (`data.drinkCounts`, changed
with `set_drink_count`), so each phone shows and changes only its own person's
and two phones never clash. The counts sync to every device in the household
like the rest of its data; it's the phone that shows each person only theirs.

**Water.** Plain water is each person's own and has no calories: it's in
`data.water`, one record per person and day holding each add in ml
(`WaterDay`), and never in drinks, meals or targets. `log_water` adds a
person's glass or bottle (their sizes are in `Person.water`, with their
daily goal and whether their Day card shows) or an amount; each add is its
own `add_water` change, so phones adding at once both count and each one
undoes on its own (`remove_water`). `set_water` replaces or clears a day.
The meal record has each day's water apart from its nutrients.

**Models and switching.** `GET /api/assistant` returns each agent's
`defaultModel` and `models` (`{id, name, description, images}`). Claude Code
offers its aliases `opus`, `sonnet` and `haiku`, which always mean the latest
of each. Codex asks the signed-in CLI (`model/list`), so the list matches your
account. It's cached for an hour, and it's empty if Codex can't answer. Any
model name the CLI accepts works, listed or not.

In the app, each person picks a default model per agent in settings, and the
chat header switches agent or model at any point:

- **Another model, same agent:** send the same `sessionId` with the new
  `model`. The conversation continues.
- **Another agent:** send `sessionId: null`, the new `agent`, and `history`,
  the chat so far as `[{role: "user"|"assistant", text, agent?}]`. The new
  agent gets the most recent messages that fit (about 12,000 characters) as
  context. Photos aren't carried over.

Each reply includes `agent` and `model`, so the chat can label who answered.

**How it's locked down:**

| Concern | Safeguard |
| --- | --- |
| Tool access | Each turn runs the CLI in a fresh private temp directory with only the BatchWise MCP server. Claude Code runs with `--tools ""` (no shell, files or web), `--strict-mcp-config`, `--allowedTools mcp__batchwise` and `--permission-mode dontAsk`. Codex runs in a read-only sandbox with approvals off, and the bridge declines any approval request. Codex still reads your own `~/.codex/config.toml`, so the bridge switches off its plugins, shell, web search, notify hook and skills, and turns off every MCP server in it except BatchWise's, whatever they're called. You don't need to change your Codex config. |
| Missing tools | BatchWise's MCP server is marked required, so Codex waits up to 20 seconds for it before a turn starts. If it can't connect, the phone shows "Couldn't reach BatchWise's tools; try again." instead of letting the model go looking for other ways in. |
| Credentials | The agent gets its own token, held in memory and new on every server start. The phone's token is never passed on. For Claude Code the token sits in an owner-only file; for Codex it's an environment variable. Neither puts it on the command line. |
| What it can change | That token can change recipes, the plan, lists and the inventory **directly**, and every change is audited and undoable. It can only *read* the household. |
| Abuse limits | At most 4 images of up to 5 MB each, two turns at once, one turn per conversation at a time, and long turns are stopped with a note. |

Tested with Claude Code 2.1 (a real turn that logged a meal, resumed a
conversation and read an image) and with Codex 0.164 against a stand-in model
endpoint (a turn and a resumed turn through the bridge, with a config that has
plugins, other MCP servers and a notify hook).

Codex can't switch off everything. Some models (GPT-6 Luna, for one) only reach
tools through a JavaScript `exec` tool, which runs without files or network
and can only call BatchWise's tools; they also keep sub-agents, which get the
same tools, and `apply_patch`, which the read-only sandbox blocks. A global
`~/.codex/AGENTS.md` is still read, so keep anything there that would send the
model to other tools out of it, or use Claude Code.

## Pair a phone

```sh
# Docker: docker compose exec batchwise /opt/batchwise/bin/batchwise-server pair
batchwise-server pair --url https://nas.tail1234.ts.net
```

This prints a QR code. In the app, go to **Settings → Connect to server** and
scan it. The phone gets its own device token, and nobody types or copies a
secret.

- **One use, short-lived.** A code works once and expires after 10 minutes
  (`--minutes N`, at most 60). Only its hash is stored.
- **Display options.** `--invert` suits light-on-dark terminals. `--ascii`
  suits consoles that can't show Unicode blocks. `--svg qr.svg` also writes an
  image you can open and scan from the screen.
- **Set your address once.** Set `BATCHWISE_PUBLIC_URL` and you can drop
  `--url`.
- **Add a phone from a phone or a browser.** An already-paired phone, or a
  signed-in browser (Settings, Devices, **Add a phone**), can add another one:
  `POST /api/pairing` returns the same QR, including an SVG to display. The QR
  points at `BATCHWISE_PUBLIC_URL`, or else at the address the request came in on,
  so open the browser on an address the phone can reach too.
- **Invite a household member.** `POST /api/pairing?person=<person id>` (or
  `pair --person Ande` on the CLI) makes the QR an invite for that person. The
  new phone learns who "me" is and gets the whole household in the same
  request, so sharing the household and connecting to the server are one scan.
- **Manage devices.** List them with `GET /api/devices`. A phone renames itself
  with `PATCH /api/devices/me {"name": …}` (household devices can rename any
  device by id), and a lost phone is revoked with `DELETE /api/devices/{id}`.

The QR holds
`batchwise://pair?v=1&url=<server>&code=<secret>&name=<server name>`, plus
`&person=<person id>` for an invite. The phone sends
`POST /api/pair {"code": …, "deviceName": …, "includeSnapshot": true}`, which is
the only unauthenticated endpoint besides health, and gets back
`{token, deviceId, deviceName, serverName, personId?, personName?, snapshot?}`.
`snapshot` is the same `{seq, library, data}` as `GET /api/sync/snapshot`, so
the phone continues with `GET /api/sync/changes?after=<seq>` (see SYNC.md).

**Sharing from a phone, in the app:**

1. The sharing phone pushes its pending changes (`POST /api/sync/push`), so
   the invite reflects everything it has.
2. It calls `POST /api/pairing?person=<id>` and shows `qrSvg`.
3. The new phone scans it. It sends `deviceName` (default: the phone's own
   name from Android settings, editable before confirming) and
   `includeSnapshot: true`. It saves the server URL and token, sets "me" to
   `personId`, and loads the snapshot. It's now synced.

A phone with no server shares the household offline instead. That's the
app's own format and doesn't involve this endpoint.

## Tokens and permissions

Every request needs `Authorization: Bearer <token>`. The exceptions are
`GET /api/health`, the OAuth sign-in paths (see
[Sign in with OAuth](#sign-in-with-oauth-gemini-app-claudeai)), the web app's
files at `/app/`, and the browser sign-in requests (`POST /api/web/session`,
`POST /api/web/login`, `GET /api/web/login/{id}`). A signed-in browser sends its
device token in a cookie instead (see [The web app](#the-web-app-browser)). Tokens are stored hashed, and each one is shown once.

```sh
# Docker: prefix with  docker compose exec batchwise /opt/batchwise/bin/batchwise-server
batchwise-server token create --name phone --admin            # a device, if you can't pair by QR
batchwise-server token create --name claude                   # agent: all=propose (default)
batchwise-server token create --name claude --scope all=propose --scope inventory=direct
batchwise-server token list
batchwise-server token revoke <id>
```

**Domains**:

| Domain | Covers |
| --- | --- |
| `recipes` | Recipes, foods and substitution ratings |
| `plan` | The meal plan |
| `inventory` | Fridge, freezer and pantry |
| `household` | People, guests and schedules |
| `lists` | Product mappings and store routing |

**Access levels**:

| Level | What it allows |
| --- | --- |
| `none` | Nothing |
| `read` | Read only |
| `propose` | Writes become proposals that a person approves |
| `direct` | Writes apply immediately |

Every write, direct or approved, is recorded in `audit.jsonl` with its exact
inverse, so it can be **undone** (`POST /api/audit/{id}/undo`). When the log
passes 64 MB, the server moves older changes to a gzip file in
`audit-archive/` at start-up and keeps the newest 16 MB in `audit.jsonl`.
Archived changes can still be undone and synced, just a little more slowly.
Back up `audit-archive/` along with the rest of the data folder. An undo is
refused if a later change touched the same records, since it would silently
overwrite that later work. Undo the later change first, or pass `force=true`.
Undos are audited too, so they can be redone.

Only `--admin` (device) tokens can approve proposals, undo, sync, export the
library or read the audit log.

## Reach it over Tailscale

On the NAS:

```sh
tailscale serve --bg 8484
```

That publishes `https://<machine>.<tailnet>.ts.net` to your tailnet only.
Put that host name in `BATCHWISE_ALLOWED_HOSTS` and restart.

## The web app (browser)

The server also serves BatchWise for a desktop browser, at `/app/`. It's a
full client for the household that grows phase by phase (see
[WEB_APP_PLAN.md](WEB_APP_PLAN.md)). It's built into the server jar, so there's
nothing else to install or run. Opening the server's address (`/`) goes straight
to it.

**The web UI is for your tailnet and LAN only. Never publish it through
Funnel.** Funnel's port 443 serves only `/mcp` and the OAuth paths (see
[Publish the OAuth paths through Funnel](#publish-the-oauth-paths-through-funnel)),
and nothing for the web app is added there.

### Addresses

| Where | Address | Notes |
| --- | --- | --- |
| On the PC itself | `http://localhost:8484/app/` | Works as it is |
| PC, from the tailnet | `https://surface-studio.tailfdd689.ts.net:8443/app/` | Needs the tailnet-only serve on 8443, below |
| PC, from the LAN | `http://192.168.86.31:8484/app/` | Add `192.168.86.31` to `BATCHWISE_ALLOWED_HOSTS` first. Plain http, so the sign-in page suggests the tailnet address |
| NAS | `https://batchwise.tailfdd689.ts.net:8443/app/` | Its `serve.json` already proxies all of 8443 to the server, so nothing changes there |

On the PC, serve the whole server on 8443 to the tailnet only, mirroring the NAS
(checked against `tailscale serve --help` for CLI 1.104.4):

```powershell
tailscale serve --bg --https=8443 http://127.0.0.1:8484
tailscale serve status
tailscale funnel status
```

`serve status` should list `https://surface-studio.tailfdd689.ts.net:8443
(tailnet only)` alongside the 443 paths marked Funnel on. `funnel status`
should list only `/mcp` and the OAuth paths. From a device outside the tailnet,
`https://surface-studio.tailfdd689.ts.net/app/` must answer 404.

### Sign a browser in

Each browser becomes its own household device, like a paired phone. It shows in
`token list` and on the devices screen under a name such as "Edge on Windows",
and can be revoked on its own. A browser signed in with a profile ("Signed in as
Thomas") gets per-person features as they arrive. One signed in for the
household gets the household's view.

- **Scan the QR with a signed-in phone.** The sign-in page shows a QR code with
  a short code under it. Scanning it with the BatchWise app approves the browser
  as that phone's profile. *The scan action isn't in the Android app yet.* Until
  it is, approve from the server with the code shown under the QR:

  ```sh
  batchwise-server pair --approve K7QD-9XMP                 # for the household
  batchwise-server pair --approve K7QD-9XMP --person Thomas # as Thomas
  ```

- **Type a code.** Get one on the server and type it on the sign-in page:

  ```sh
  batchwise-server pair --browser                   # for the household
  batchwise-server pair --browser --person Thomas   # as Thomas
  ```

  It works once and lasts 10 minutes (`--minutes N`, up to 60). A signed-in
  browser can make one too: **Home > Sign in another browser**. A pasted
  `batchwise://pair?…` link from `batchwise-server pair` also works.

On Windows these are `batchwise-server.bat` in the current release's `bin`
folder (see [SERVER_OPERATIONS.md](SERVER_OPERATIONS.md)). In the container
they're `/opt/batchwise/bin/batchwise-server`. Either way they write to the data
folder the running server reads, so nothing needs a restart.

To sign out, use **Sign out** at the bottom of the rail. It revokes that browser's
token, not just its cookie. `token revoke <id>` or removing the device from a
phone does the same from elsewhere, and the browser drops to its sign-in page
at its next request.

### How the browser is kept safe

- The device token lives in an `HttpOnly`, `SameSite=Strict` cookie
  (`bw_session`), so page scripts never see it. It's marked `Secure` over https
  (the 8443 tailnet address, recognised from `BATCHWISE_PUBLIC_URL` or
  `BATCHWISE_OAUTH_BASE_URL`).
- Requests that sign in by that cookie must come to a host in
  `BATCHWISE_ALLOWED_HOSTS` (against DNS rebinding), from the same origin, and
  with an `X-BatchWise-Csrf: 1` header on every write (against cross-site
  forms). The cookie never works on `/mcp`.
- Requests with an `Authorization: Bearer` token (the phones, Claude Code, Claude
  Duet, Gemini CLI and the MCP connectors) are checked exactly as before.
- `/app/` has a strict Content-Security-Policy: only the server's own scripts
  and styles, no inline code, nothing from elsewhere.
- Sign-in codes are short, stored hashed, single use, and throttled like pairing
  codes. Only the browser that started a QR sign-in can collect it.

The app checks the server every 5 seconds while its tab is visible
(`GET /api/sync/head`), so changes made on a phone or by an assistant show up
without a reload.

### Calendar export

**Week** or **Day > Calendar** puts the meal plan into a calendar app, either for
everyone or for one member (their meals, with their portions in each event's
notes). Each planned meal becomes an event at the usual time for its occasion:
breakfast 08:00, lunch 12:30 and dinner 18:30, with snacks spaced between their
neighbours in the day template. Times are the household's local time.

- **Download** saves this week or the next four as an `.ics` file to import once
  (`GET /api/calendar.ics?from=&to=&person=`, signed-in devices only). It doesn't
  update afterwards.
- **Subscribe** makes a private feed link
  (`https://…:8443/calendar/bwf_….ics`) that Outlook or Apple Calendar keeps
  refreshing. It covers two weeks back to six weeks ahead. A calendar app can't
  sign in, so **the link itself is the credential**:
  - It's shown once, and only its hash is stored (`calendar-feeds.json` in the data
    folder).
  - Anyone with the link can read those meals. Revoke it in the same dialog if it
    leaks.
  - It works only where the web app does (tailnet, LAN, localhost). Funnel never
    publishes `/calendar`, so Google Calendar, which fetches from Google's servers,
    can't subscribe.
  - The link uses the address the browser was on when it was made. Make it from
    the tailnet address (port 8443) for devices away from home. After the NAS move,
    make new feeds there.

### What the browser uses

- `GET /api/days?from=&to=` (at most 31 days): the plan with each person's
  portion, worked out as `get_recipe` with people does, and each member's day totals
  against their target.
- `POST /api/tools/{name}` with the tool's arguments as a JSON object: runs one of
  the MCP tools for a **household device** and answers `{"result": …}` (plus
  `warning` when the food database is missing) or `400 {"error": …}` with the
  message an agent would see. Agent tokens get 403 and keep using `/mcp`. The
  browser plans meals and edits recipes this way, so it shares the agents' logic. Its
  changes are recorded as made on that browser, not by an assistant.
- `POST /api/recipes/{id}/photo` with a JPEG, PNG or WebP body (and its
  `Content-Type`), for household devices: the server checks and hashes the
  bytes, stores them like `PUT /api/images/{sha256}`, and points the recipe at
  them in one audited change. `DELETE /api/recipes/{id}/photo` removes the
  pointer. Phones keep using `/api/images` and sync.
- `POST`/`DELETE /api/inventory/{id}/photo` do the same for an inventory item's
  own photo (`item:<id>`).
- `GET /api/inbox` (household devices): the notices the browser's Inbox shows, in
  the phone's order. Kinds are `thaw`, `batch`, `prep`, `check`, `proposal` and
  `name`, each with a stable `id` that changes when the situation does. It uses the
  same rules as `thaw_plan`, `process_attention`, `upcoming_prep` and
  `inventory_check`. Read marks stay in the browser.
- `POST /api/changes` (household devices): `{"summary": …, "changes": [Change, …]}`,
  the same change objects a phone syncs, applied as one audited, undoable change
  set and recorded as that device's. The browser's Settings use it for people,
  stores, categories and household switches. Assistants get 403.
- `GET /api/devices` marks browsers with `"browser": true`.
- Proposals and History use the existing `/api/proposals…` and `/api/audit…`
  routes. A `409` from approve or undo means something changed since; the browser
  shows what changed and lets the person go ahead anyway with `?force=true`.

## Connect an agent

**Claude Code** (on any machine in your tailnet):

```sh
claude mcp add --transport http batchwise https://nas.tail1234.ts.net/mcp \
  --header "Authorization: Bearer bw_…"
```

**Other MCP clients**: the endpoint is Streamable HTTP (stateless) at `/mcp`,
with the bearer token in the `Authorization` header. Clients that only speak
stdio can use a bridge such as `mcp-remote` that forwards to the URL with that
header.

Assistants that send every tool's schema on every turn (Gemini, phone
assistants) can use `/mcp/mobile` instead: the same server with only inventory,
meal planning, recipe search and the shopping list (`BatchWiseMcp.MOBILE_TOOLS`).

Cloud-hosted connectors (the Gemini app, claude.ai and the mobile apps) connect
from the provider's servers, so they can't reach a tailnet-only server and can't
send a fixed bearer header. They sign in with OAuth over Tailscale Funnel; see
the next section.

## Sign in with OAuth (Gemini app, claude.ai)

The server is its own OAuth 2.1 authorization server for `/mcp`. A linked app
ends up with an ordinary BatchWise token named `oauth:<app name>` (for example
`oauth:Gemini`). It shows up in `token list`, its changes are audited under
that name, and `token revoke` cuts it off. Existing `bw_` tokens (Claude Code,
Claude Duet, Gemini CLI, the phones) work exactly as before.

What the server offers:

| Path | What it is |
| --- | --- |
| `/.well-known/oauth-protected-resource` (and `…/mcp`) | Says `/mcp` is protected and who signs clients in (RFC 9728) |
| `/.well-known/oauth-authorization-server` and `/.well-known/openid-configuration` | The same authorization server metadata at both, each answering 200, because Gemini uses whichever discovery URL answers first (RFC 8414) |
| `POST /register` | Dynamic client registration (RFC 7591), at most 10 an hour |
| `GET`/`POST /authorize` | The approval page |
| `POST /token` | Exchanges the code (PKCE S256 required) and refreshes |
| `POST /revoke` | Unlinks an app by its access or refresh token (RFC 7009). It never touches phone or CLI tokens. |

A `401` from `/mcp` now carries `WWW-Authenticate: Bearer realm="batchwise",
resource_metadata="<base>/.well-known/oauth-protected-resource"`, which is
where clients start.

The rules:

- **Redirect URIs.** `/register` accepts only
  `https://oauth-redirect.googleusercontent.com/r/…` and `/a/…` (the same under
  `oauth-redirect-sandbox.` and `oauth-redirect-test.googleusercontent.com`),
  `https://claude.ai/api/mcp/auth_callback`, and `http://127.0.0.1` or
  `http://localhost` on any port. Anything else is refused.
- **Approval.** Nobody can link an app without a code from the server's own
  command line. The page names the app and where it will send you back, and
  you type the code there:

  ```sh
  batchwise-server oauth code            # one-time, 10 minutes (--minutes N, up to 60)
  ```

  The code is stored hashed, works once, and wrong guesses are throttled like
  pairing codes (10 a minute).
- **Access.** `all=propose`, so writes wait for approval in the app. Two
  checkboxes on the page add `plan=direct` and `inventory=direct`.
- **Tokens.** Access tokens last 30 days and only work on `/mcp` and
  `/mcp/mobile`, never on `/api`. Refresh tokens last 180 days from their last
  use. Google asks for persistent linking, so a Google redirect keeps the same
  refresh token and only its expiry moves. claude.ai and loopback clients get
  a new refresh token on every refresh, and replaying an old one unlinks the app.
- **Resource.** Tokens are bound to `<base>/mcp`. A request with no `resource`
  gets that. A request for any other resource is refused.
- **State.** Clients, codes and refresh tokens are kept in `oauth.json` in the
  data folder, next to `tokens.json`, so they move with the data folder and
  survive restarts. Apps that registered but never linked are dropped after a day.

```sh
batchwise-server oauth clients           # registered apps, and whether each is linked
batchwise-server oauth revoke <id|name>  # remove an app and revoke its token
```

On Windows these run as `batchwise-server.bat` from the current release's
`bin` folder (see [SERVER_OPERATIONS.md](SERVER_OPERATIONS.md)). In the
container they are `/opt/batchwise/bin/batchwise-server`. Either way they write
to the data folder the running server reads, so nothing needs a restart.

### The base URL

OAuth needs one public address that matches what the client was given. Set
`BATCHWISE_OAUTH_BASE_URL` to the Funnel origin, with no path:

| Where | `BATCHWISE_OAUTH_BASE_URL` | `BATCHWISE_PUBLIC_URL` (unchanged) |
| --- | --- | --- |
| PC (`surface-studio`) | `https://surface-studio.tailfdd689.ts.net` | as it is now |
| NAS (`batchwise` sidecar) | `https://batchwise.tailfdd689.ts.net` | `https://batchwise.tailfdd689.ts.net:8443` |

Don't use `BATCHWISE_PUBLIC_URL` for this. On the NAS it is the tailnet-only
port 8443, which Gemini can't reach. If `BATCHWISE_OAUTH_BASE_URL` is unset,
the server uses the request's own `Host` only when that host is in
`BATCHWISE_ALLOWED_HOSTS`, and otherwise answers with an error. The OAuth paths
get the same allowed-hosts check as `/mcp`.

### Publish the OAuth paths through Funnel

Funnel has to publish the OAuth paths as well as `/mcp`: `/.well-known/`,
`/register`, `/authorize`, `/token` and `/revoke`. Nothing else becomes
public, and `/api` stays tailnet-only.

**On the PC**, next to the existing `/mcp` mount:

```sh
tailscale funnel --bg --set-path=/mcp http://127.0.0.1:8484/mcp          # already there
tailscale funnel --bg --set-path=/.well-known/ http://127.0.0.1:8484/.well-known/
tailscale funnel --bg --set-path=/register http://127.0.0.1:8484/register
tailscale funnel --bg --set-path=/authorize http://127.0.0.1:8484/authorize
tailscale funnel --bg --set-path=/token http://127.0.0.1:8484/token
tailscale funnel --bg --set-path=/revoke http://127.0.0.1:8484/revoke
tailscale funnel status
```

`tailscale funnel status` should list all six paths under
`https://surface-studio.tailfdd689.ts.net (Funnel on)`. From outside the
tailnet (a phone on mobile data, say), these should answer:

```sh
curl https://surface-studio.tailfdd689.ts.net/.well-known/oauth-authorization-server
curl -i -X POST https://surface-studio.tailfdd689.ts.net/mcp     # 401 with resource_metadata
```

**On the NAS**, the `batchwise` sidecar's `TS_SERVE_CONFIG` `serve.json`. Port
443 is public through Funnel with only these paths. Port 8443 serves the whole
server to the tailnet only, since it has no `AllowFunnel` entry:

```json
{
  "TCP": {
    "443": { "HTTPS": true },
    "8443": { "HTTPS": true }
  },
  "Web": {
    "${TS_CERT_DOMAIN}:443": {
      "Handlers": {
        "/mcp": { "Proxy": "http://127.0.0.1:8484/mcp" },
        "/.well-known/": { "Proxy": "http://127.0.0.1:8484/.well-known/" },
        "/register": { "Proxy": "http://127.0.0.1:8484/register" },
        "/authorize": { "Proxy": "http://127.0.0.1:8484/authorize" },
        "/token": { "Proxy": "http://127.0.0.1:8484/token" },
        "/revoke": { "Proxy": "http://127.0.0.1:8484/revoke" }
      }
    },
    "${TS_CERT_DOMAIN}:8443": {
      "Handlers": {
        "/": { "Proxy": "http://127.0.0.1:8484" }
      }
    }
  },
  "AllowFunnel": {
    "${TS_CERT_DOMAIN}:443": true
  }
}
```

Add `BATCHWISE_OAUTH_BASE_URL=https://batchwise.tailfdd689.ts.net` to the app's
environment, and keep `batchwise.tailfdd689.ts.net` in `BATCHWISE_ALLOWED_HOSTS`.
Approval codes come from `/opt/batchwise/bin/batchwise-server oauth code`, run
inside the container (the TrueNAS app shell, or
`docker exec -it <container> /opt/batchwise/bin/batchwise-server oauth code`).

### Connect the Gemini app

You need a personal Google account (not Workspace), in the US, with Keep
Activity turned on.

1. At [gemini.google.com](https://gemini.google.com), open **Settings >
   Connected Apps > Custom apps > Add a custom app**.
2. Enter `https://surface-studio.tailfdd689.ts.net/mcp` and continue.
3. Gemini opens the BatchWise approval page. On the server, run
   `batchwise-server.bat oauth code` and type the code it prints. Tick the
   boxes if Gemini may change the plan or inventory without your approval.
4. Click **Allow**. Gemini is now linked, and `token list` shows `oauth:<name>`.

To unlink, remove the app in Gemini (it calls `/revoke`), or run
`oauth revoke <id>` here.

claude.ai can use the same flow later: add a custom connector with the same
URL, and it lands on the same approval page.

### After the NAS move

Gemini keeps a snapshot of the server it registered with, including its
address and client id. After moving to `https://batchwise.tailfdd689.ts.net`,
**remove the Gemini custom app and any claude.ai connector, then add them again
with `https://batchwise.tailfdd689.ts.net/mcp`**. The old links stop working
once the PC's Funnel is gone. `oauth.json` moves with the data folder, so
run `oauth clients` and `oauth revoke` on the NAS to clear out the old entries.

### MCP tools

The server lists only the tools a token's scopes allow.

| Tool | Does |
| --- | --- |
| `get_household` | People, daily targets, diets, whether each is a `child` and `avoidsAlcohol` (a child, or a restriction like No alcohol or Halal), calorie balancing and today's balanced target, calories worked out from body details (`suggestedKcal`), day templates (occasion ids), stores, dislikes, and each person's `tripId` and `travelMode` with the `trips` that are away (id, name, travellers, guests) |
| `set_balancing` | A person's calorie balancing: on or off (off by default), a spread of 4 to 14 days (default 7) and a lowest day of 0 to 80% of their target (default 75%; days never go above 125%). With only `person_id` it shows today's balanced target, what's coming and whether they've been running over for two weeks. Only portion sizes change, never recipes or batches. |
| `set_dislikes` | Replace the household's dislikes (synced words like `mushroom` that keep recipes out of generated plans). Only at the user's request. |
| `add_guest` | Quick-add a guest or friend from sex/height/weight. No account needed. |
| `set_travel_mode` | Travel mode for one member: `person`, `on` (default true), and `travel_with` (another member who is already travelling) to share a party. It changes only that member's record; the household's plan, shopping list, thaw reminders and prep prompts leave them out. Turning it off brings them home, and when the last traveller returns the trip's generic guests go while saved friends stay. See [Travel mode](#travel-mode). |
| `add_trip_guest` | Bring a guest on a trip: `traveler` (a member with travel mode on), then either nothing else (generic `Guest A`, `Guest B`, each at the standard 2000 kcal; `count` adds several), or `name` with `sex`, `height_cm`, `weight_kg` (and optionally `age`, `activity`, `restrictions`, `child`) to size them from their body and keep their allergies, or `saved_person` for a friend saved on an earlier trip. |
| `remove_trip_guest` | Take a guest off their trip: a generic guest is removed, a saved friend stays in the household's friends. |
| `search_foods`, `match_ingredients`, `confirm_ingredient_match` | Link recipe ingredients to foods so they can be portioned |
| `list_pending_matches`, `confirm_ingredient_matches` | The decisions queue: names still needing a food, from recipes and the inventory together, with candidates' kcal, protein and category; confirm many at once. A confirmed name fills in every recipe line and inventory item with that name. |
| `swap_ingredient` | Replace one food with another across many recipes, as one change set (a series of recipe saves, so older phones need nothing new). `old_food` and `new_food` are food ids or exact names (an inexact name is refused with candidates). Scope is exactly one of `all`, `recipe_ids` or `search`. Lines using the old food, linked or not, are relinked to the new food with their amount and unit; with `rename_text` (default true) the line name, the title and step mentions take the new name (`new_name` overrides how it is written). `exclude_recipe_ids` and `exclude_text` leave recipes alone (a pattern in a title skips the recipe, in a line name skips that line). `dry_run` defaults to true and only reports: `recipes_changed`, `lines_changed`, `recipes` (lines and `text_edits`), and `skipped` with reasons (two old-food lines, a different thing like "spaghetti sauce", an amount the new food can't use, the new food already there). With `dry_run=false` it is applied or proposed like any write (`result.status`). |
| `search_recipes`, `get_recipe` | Find dishes: one result per dish, with its `category`, `prep` (`bulk` or `fresh`) and `versions` (`category` filter). `get_recipe` also gives `prep`, and `prepGuess` when the title suggests the other one (a suggestion only). `get_recipe` with `people` returns each person's scaled portion, or the recipe scaled by servings (`mode: servings`) when it has no nutrition yet. For someone with calorie balancing on, the portion is for their balanced target, with `normalTargetKcal` and a `balancing` note. |
| `save_recipe`, `fork_recipe` | Create recipes or versioned modifications. `save_recipe` takes `variant_of`, `variant_label` and `category` to add a version of a dish. Both take `prep` (`bulk` or `fresh`); a recipe saved without it keeps the one it had. |
| `set_recipe_prep` | Say how a recipe is made: `recipe_id` and `prep`, `bulk` (the default: cooked once and eaten over several days) or `fresh` (made each time it's eaten, never ahead). Applied or proposed as a `set_recipe_prep` change. Plans give a fresh recipe one day per cook, prep sessions leave it out, and cooking never boxes it for later days. Agents mark a recipe fresh when the user says it's made to order or not prepped ahead. |
| `list_uncategorized`, `categorize_recipes` | Dishes still filed by a title guess, and filing dishes (every version) as breakfast, main, snack or drink. Drinks (cocktails, mocktails, smoothies, coffee drinks) are never planned as meals. |
| `set_recipe_pairings` | Save the drinks with alcohol that go with a recipe: `recipe_id`, `pairings` `[{name, note?, serving_ml?, abv?, kcal?, recipe_id?}]`, and `add` (default false replaces the list; true adds to it, skipping names already there). A drink without alcohol is refused (it goes on the day with `add_drink`). Applied or proposed as a `set_recipe_pairings` change; `get_recipe` shows the pairings with their grams of alcohol. Agents suggest drinks only when asked and never alcohol for someone who avoids it. |
| `add_drink`, `set_drink_count`, `remove_drink`, `get_drinks` | Drinks on the day's plan: add one from a meal's pairing (`entry_id`, `pairing`) or any drink on a day (`date` and the drink, on its own unless `occasion` ties it to a meal slot); record how many one person had; take one off with its counts (undoable); and read a range of days with calories, protein and alcohol per drink and each person's totals per day (drinks, kcal, grams of alcohol, US standard drinks). |
| `log_water`, `get_water` | One person's plain water: add their glass or bottle (`container`, `count`) or an `amount` in ml, l, fl_oz or cup, or take the last add off (`remove_last`); and read a day's total against their goal, in ml and in words in litres and fl oz. Water has no calories and counts toward no target. `get_household` shows each member's water settings. |
| `import_recipe_url` | Import from any page with schema.org Recipe data |
| `backfill_recipe_photos` | One-time: give imported recipes the pictures their import data names, stored on the server. Dry run by default. See [Back-filling imported recipe pictures](#back-filling-imported-recipe-pictures). |
| `set_recipe_photo` | Set a recipe's photo from the URL of an image file (JPEG, PNG or WebP). Downloaded with the same address checks as URL import, stored by hash, and applied or proposed as a `set_recipe_image` change. See [Recipe photos](#recipe-photos). |
| `get_plan`, `set_meal`, `set_meals`, `remove_meal` | Read and change the plan, including "I'm having McDonald's for lunch"; a planned recipe meal `set_meal` replaces moves to the next free slot rather than leaving the plan; `set_meals` sets a whole week of chosen meals as one change and replaces without moving; `remove_meal` takes a meal off for good (a cooked one's containers stay) |
| `create_plan` | Plan several days at once, like the phone's Create plan: recipes for each occasion that suit everyone eating it (diets, allergies, dislikes), batch-cooked over `portions_per_cook` days (never a recipe made fresh), favouring what's at home and going off soon, and filling meals from leftovers nobody has planned. `apply=false` (the default) returns a preview; `apply=true` with the same seed saves it as one change. See [Create plan](#create-plan). |
| `swap_plan_chunk` | Put another recipe on all the days of one applied chunk, as one change |
| `prep_session` | Cook several planned recipes together: a merged gather list, prep grouped by food across recipes, one timeline that starts slow hands-free steps first, steps left for serving time, and each person's containers per batch. Recipes made fresh are left out, with a note ("Made fresh on the day: …"). |
| `get_inventory` | Fridge, freezer and pantry, leftovers included, soonest to use first: count and level, estimated use-by, days left, freshness and where the estimate comes from, and the store `category` with its `categorySource`. See [Inventory](#inventory). |
| `list_categories`, `add_category`, `rename_category`, `remove_category`, `set_item_category` | The household's store categories (built-in eighteen plus its own, reorderable and hideable), and moving items between them. See [Store categories](#store-categories-list_categories-add_category-rename_category-remove_category-set_item_category). |
| `update_inventory` | Add or edit whole items, and remove items. Fields an edit leaves out keep their values; new items are dated today and linked to a food when the name clearly means one. |
| `adjust_inventory`, `set_inventory_level`, `move_inventory`, `set_use_by`, `mark_inventory_checked` | Targeted edits: units used or added ("used 2 eggs"), opened / low / out / back in stock, freezing or thawing (all or some units), a printed or corrected use-by (or an agent's estimate), and "still have it". Each only touches what it says, so a proposal approved later never undoes someone else's edit. |
| `add_purchase`, `lookup_barcode` | Put a shopping trip away in one change: each purchase joins an item that keeps or becomes a new one dated today, in the usual place for its kind. Barcodes find or create their food from Open Food Facts. |
| `inventory_check`, `expiring_soon` | The few questions worth asking now (past its use-by, open a while, not seen in a while), and what to use within a few days with recipes that use it and what to freeze |
| `thaw_plan` | What to move from the freezer to the fridge, and by when, for the meals planned from `from` to `to`: raw ingredients and frozen leftovers, each with its meals, how much (all or some units), `moveBy` (the evening before, earlier for slow things) and too-late advice. Acting on it is `move_inventory`. See [Inventory](#inventory) (Thawing). |
| `process_templates`, `list_processes`, `process_attention` | Things being made (ferments, cures, sprouts, a sourdough starter): the built-in templates, every batch with its stage, day and next action, and what needs doing today (tasting, feeding, bottling, anything past its longest time). See [Inventory](#inventory) (Things being made). |
| `upcoming_prep`, `set_homemade_beans` | Prep to start ahead of planned meals (today: cooking dried beans in the Instant Pot straight from dry, no soak unless asked, with the `cook-dried-beans` process template): which meal it is for, `needed_by` (when the recipe starts cooking), `start_by` (counted back from that by the pressure cook, the natural release and a buffer), `status`, how many beans and a ready `start_process` call. Worked out fresh from the plan, the inventory and the template, never stored; empty unless the household prefers homemade beans (`set_homemade_beans`, off by default, a household setting every device and agent sees). With it on, the shopping list leaves out canned beans a home batch covers and lists them under `homeCooked`. |
| `start_process`, `log_process`, `advance_process`, `finish_process`, `discard_process` | Start a batch (a template, a recipe that makes one, or a kind with its stages), log checks and feedings with notes, pH and taste, move it to the next or a named stage, finish it into ordinary stock with a use-by, or throw it out. Each is one undoable change. |
| `what_can_i_cook` | Ready and almost-ready recipes (one or two things missing), one per dish: ready first, then what uses up items going off, recently cooked ones later, then the quickest. Staples never count as missing. |
| `record_cooking`, `weigh_batch`, `mark_eaten` | Cooking as an event: ingredients come out, planned meals are marked cooked, and portions for later days are boxed as per-person leftovers (frozen when they'd outlast the fridge). Eating a meal cooked ahead takes its container. |
| `link_inventory` | Link items without a food to the food their name clearly means; the rest go to `list_pending_matches` |
| `build_shopping_list` | Any date range (`trip` takes a trip id for that party's list: just its meals, nothing taken off for what's at home),  past days included, minus what's at home (counts, opened packs as "check you have", only food that keeps until the meal), plus items added by hand and regulars running low, grouped by store and aisle. Meals already cooked are left out. |
| `add_to_list`, `list_extra_items`, `remove_from_list` | Things to buy that no recipe needs (coffee, toilet paper). Optional quantity, food (merges with recipe needs), store, aisle, note, `keep` for regulars and `for_date`. Inventory never cancels them. `trip` puts them on that trip's own list (`list_extra_items` with `trip` shows it; without, the household's): the two never share items. |
| `walmart_cart_links` | Add-to-cart links for the Walmart part of the list, with `lines` (sku, quantity in packages, `quantity_uncertain` when the count is a guess) and optional `quantities` overrides. Long lists are split into several links, with a note giving totals. `trip` builds the trip's own list and records what was sent under the trip's own key |
| `kroger_cart` | Add the Kroger part of the list to the connected Kroger cart (`dry_run` first). `status` is `added`, `dry_run`, `nothing_new`, `not_connected` (with `authorize_url`) or `kroger_off`; `lines` as for `walmart_cart_links`; `trip` as there |
| `export_meals_csv` | Meals and ingredients for `from`..`to` as CSV text for a spreadsheet (read-only): `files` has `sheet`, `file_name`, `rows` and `csv` for each of `meals` (one row per meal and person: date, occasion, meal, recipe_id, person, kcal, protein_g, carbs_g, fat_g, servings, cooked_on, eaten, note), `ingredients` (one row per meal, person and ingredient: amount, unit, grams) and `totals` (each ingredient added up over the range). `sheet` picks one; `trip` exports a travelling party's own meals, else the household's (without anyone away); `units` is `us` (default, oz and fl oz) or `metric` (g and ml), and the `grams` column is always grams. Portions are the ones the Day and Week screens show, balancing included. Each file starts with a UTF-8 byte order mark so Excel reads accents; text that a spreadsheet would read as a formula gets a leading apostrophe. At most 366 days |
| `export_meals_xlsx` | The same export as one formatted workbook (xlsx), for a spreadsheet that opens clean in Excel, Google Sheets and Numbers with nothing to resize or colour. Sheets: `Meals` (a row per meal and person: day as a real date, meal time, meal, who, kcal and macros as numbers, cooked, eaten, note), `Ingredients` (each meal's ingredients added up for everyone at it, with who), `Per person` (the same, a row per person), `Totals` (each ingredient over the range in one unit: teaspoons, tablespoons and cups add into one amount; grams blank only when a part has no known weight; a sum row) and `Info` (whose meals, days, people, units, when). Frozen coloured header rows, filters, widths sized to the content, wrapped notes, each day's rows shaded, landscape and one page wide when printed. Same `from`, `to`, `trip`, `units` and 366-day cap. **Handing a file over:** a tool result is text, so the result is `file_name`, `content_type`, `size_bytes` and `base64` (a year of meals is well under a megabyte); an agent that can write files decodes it and saves it under `file_name`. `download` is the REST path for the same file (`GET /export/workbook.xlsx`), which needs the same bearer token, so it is for clients that can fetch with a header; there is no unauthenticated or signed link, so a person with the app uses Settings instead. |
| `search_products` | Search Walmart or Kroger (`store`; default the household's primary enabled store, normally Walmart; when configured) with size, price, unit price normalized per oz, lb, fl oz or count (`units`: us or metric), in-stock, store-brand flag, when the price was recorded and a `stale` flag (older than 14 days); `sort=unit_price`, `group_sizes` (every size of a product line together, best value marked) and `food_id` (adds prices the household recorded for that food) |
| `map_product`, `map_products` | Remember the product to buy for a food (a link, an item id, or store `home` for staples you never buy). `map_products` takes many mappings as one change, so one approval |
| `list_unmapped_foods` | Foods recipes use that have no product yet, most-used first |
| `get_foods`, `mark_not_food`, `set_food_details` | Check what food ids are before using them (`confirm_ingredient_matches` also takes `dry_run`); take non-foods like "garnish of choice" out of the match queue (foil, parchment and skewers are recognised already); fix any food's aisle, category, role or unit weights, USDA foods included |
| `record_prices` | Prices read from a receipt, price tag or shelf photo, for stores with no price API. Always a proposal for the household to confirm, even from a direct token. Products keep when and where each price was seen. |
| `add_food` | Add a household food the database lacks (a brand, a regional ingredient) with label nutrition if known, and in the same change link ingredient names to it and set its store. Agent-given allergens show as unconfirmed. |
| `list_stores`, `add_store` | The household's stores (synced), the default, and the foods bought at each; add or rename a store (ids like `h-mart`) |
| `route_food` | Always buy a food at a known store, or `home`; omit the store to go back to the default |
| `rate_substitution` | Feedback that ranks future substitutions |
| `list_my_proposals` | Status of this agent's pending changes |

## REST API

The API is under `/api`, uses JSON throughout, and reuses the shapes from
[FORMAT.md](FORMAT.md).

| Area | Endpoints |
| --- | --- |
| Health | `GET /health` |
| Household | `GET /household` |
| Recipes | `GET /recipes?q=&tag=` · `GET /recipes/{id}` · `GET /recipes/{id}/portions?people=a,b&date=&occasion=` · `POST /recipes` · `DELETE /recipes/{id}` |
| Import | `POST /import/url {"url": …}` · `POST /import/app-export?servingKcal=` (body: another app's export `recipes.json`. One serving defaults to the household members' combined dinner.) |
| Library | `GET /library/export` · `POST /library/import` (BatchWise JSON) |
| Products | `GET /products/search?q=&store=` · `GET /foods/unmapped?from=&to=` |
| Foods | `GET /foods/search?q=` · `GET /foods/{id}` · `POST /match?apply=&recipe=` · `POST /match/confirm {"name": …, "foodId": …}` |
| Plan | `GET /plan?from=&to=&trip=` · `GET /days?from=&to=&trip=` · `PUT /plan/{id}` · `DELETE /plan/{id}` · `POST /plan/generate` (see [Create plan](#create-plan)) |
| Inventory | `GET /inventory` (the items as stored) · `GET /inventory/view?location=&within=&includeOut=` (with use-by estimates, soonest first) · `PUT /inventory/{id}` · `DELETE /inventory/{id}` · `POST /inventory/{id}/adjust {"by": -1}` · `POST /inventory/{id}/level {"level": "opened"}` · `POST /inventory/{id}/move {"to": "freezer", "count": 2}` · `POST /inventory/{id}/expiry {"expires": "2026-11-02", "estimated": false}` · `POST /inventory/checked {"ids": […]}` · `POST /inventory/purchases {"items": […]}` · `POST /inventory/link?apply=` · `GET /inventory/check?limit=` · `GET /inventory/expiring?days=` · `GET /thaw-plan?from=&to=&now=` |
| Processes | `GET /processes?all=` · `GET /processes/attention?within=` · `GET /processes/templates` · `POST /processes` (the `start_process` body) · `POST /processes/{id}/log {"type": "check", "taste": "tart", "ph": 3.2, "next_in_days": 2}` · `POST /processes/{id}/advance {"stage": "Second ferment", "amount": 6}` · `POST /processes/{id}/finish {"location": "fridge"}` · `POST /processes/{id}/discard {"reason": "mould"}` |
| Cooking | `GET /cookable?people=a,b&servings=&limit=&all=` · `POST /cook` (the `record_cooking` body) · `POST /plan/{id}/eaten {"people": […], "eaten": true}` · `GET /barcode/{code}` |
| Decisions | `GET /decisions?limit=&offset=` · `POST /decisions {"answers": [{"name": …, "foodId": … or "none"}]}` |
| Shopping | `GET /shopping-list?from=&to=&subtractInventory=&trip=` · `GET /carts/walmart?from=&to=&onlyNew=&markPushed=&reset=&trip=` · `GET /kroger/status` · `GET /kroger/locations?zip=` · `POST /kroger/location` · `POST /kroger/authorize` (returns `{url}`) · `GET /kroger/callback` (public, one-use `state`) · `POST /kroger/cart` (`{lines:[{sku,quantity,name}]}`; 409 `not_connected`) · `POST /kroger/disconnect` |
| Proposals | `GET /proposals?status=pending` · `GET /proposals/{id}` · `POST /proposals/{id}/approve` · `POST /proposals/{id}/reject` |
| Audit & undo | `GET /audit?limit=` · `POST /audit/{id}/undo?force=` |
| Lists | `GET /lists/extras[?trip=]` · `POST /lists/extras[?trip=]` (array of items; `trip` puts them all on that trip's list) · `DELETE /lists/extras/{id}` |
| Export | `GET /export/meals.csv` · `/export/ingredients.csv` · `/export/totals.csv` with `?from=&to=&trip=&units=us\|metric` (CSV download with a `Content-Disposition` file name; needs plan and recipe read access) |
| Workbook | `GET /export/workbook.xlsx?from=&to=&trip=&units=us\|metric` (the formatted xlsx, a `Content-Disposition` download with its file name; same access and 366-day cap as the CSV routes) |
| Devices | `POST /pairing[?person=]` · `POST /pair` (public) · `GET /devices` · `PATCH /devices/{id\|me}` · `DELETE /devices/{id}` |
| Photos | `PUT /images/{sha256}` · `GET /images/{sha256}` · `HEAD /images/{sha256}` · `GET /images/missing?have=` · `POST /images/missing` (device tokens only, see [Recipe photos](#recipe-photos)) |
| Sync | `GET /sync/snapshot` · `GET /sync/photos` · `GET /sync/changes?after=` · `POST /sync/push` (see [SYNC.md](SYNC.md)) |

To import another app's recipe export from the machine that has it:

```sh
curl -H "Authorization: Bearer bw_…" --data-binary @recipes.json \
  "https://nas.tail1234.ts.net/api/import/app-export"
```

Add your household members first. The importer then sizes "one serving" as
their combined dinner. Placeholder records with no ingredients are skipped,
and recipes whose stated kcal disagrees with their own macros are counted in
`atwaterOutliers`.

### Walmart carts

Walmart adds to the cart that's already there, and quantities add up. So
BatchWise records what each date range has sent, and the next request for the
same range links only what's new. Pass `reset=true` after you've emptied the
cart, or `onlyNew=false` to send everything again. Walmart quietly skips
unavailable items, so check the cart against the list.

### Create plan

`create_plan` and `POST /api/plan/generate` take the same JSON body and
return the same preview, so a web or desktop client can reuse the phone's
generator:

```json
{
  "from": "2026-11-02", "to": "2026-11-07",
  "occasions": ["lunch", "dinner"],
  "people": {"thomas": ["lunch", "dinner"], "ande": ["dinner"]},
  "portions_per_cook": 3,
  "keep_existing": true,
  "favorites_first": true,
  "favorites": ["recipe-id"],
  "max_prep_minutes": 30,
  "seed": 0,
  "apply": false
}
```

- Give `days` (a list of dates) or `from` and `to`, up to 31 days.
- `people` maps each person to the occasions they eat. Each occasion is
  filled from its category: `breakfast` from breakfasts, `snack…` from
  snacks, anything else from lunch/dinner dishes.
- A recipe is left out when it breaks any eater's diet or allergies, can't
  be portioned, contains one of the household's dislikes (title or
  ingredient), or is slower than `max_prep_minutes`. Favourites score
  higher (they live on each phone, so pass them in `favorites`), as do fully
  linked recipes; last week's meals score lower.
- The same body and `seed` always give the same plan. Change the seed to
  shuffle.
- A recipe made fresh (`prep: fresh`) is never spread over days. It still
  fills the days a pick covers, so the week keeps its shape, but each day
  is a chunk of its own with `fresh: true`: one cook on that day.

The response has `chunks` (`occasion`, `days`, `people`, `recipeId`,
`title`, `alternatives` as `{id, title}`, `usesUp`: things at home it uses
before they go off, `fresh`: a one-day chunk of a recipe made fresh), `leftovers` (meals eaten from containers:
`occasionId`, `date`, `people`, `inventoryItemId`, `name`), `notes` (kept
meals, repeats, leftovers used, nothing fitting), `entries`, and `status`:
`preview`, or with `apply: true` `applied` / `proposed` plus `result`.
Applying writes every entry in one change set, so it's one proposal or one
undoable audit event.

What's at home counts too. `use_inventory` (default true) scores recipes
higher for using items on hand, much more for ones going off within a few
days, and each item counts once across the plan. `use_leftovers` (default
true here, off on the phone until it shows them) fills meals from leftover
containers nobody has planned yet before anything new is cooked: a
container sized for the one person eating (or anyone's), only on days it
still keeps, and at most `portions_per_cook` days from one frozen batch.
Without inventory access a token plans as if the kitchen were bare.

### Travel mode

A household member can switch travel mode on for themselves (`set_travel_mode`, or Settings > People > Travel in
the browser). It changes only that member's record (`tripId` on the person); nobody else in the household is
touched. Members who are travelling can say they travel together, which puts them in one party that shares a
`tripId`; `get_household` lists the parties under `trips`. A party plans, shops and cooks apart from the household:

- **Plan.** A meal is stamped with the trip its people are on when it is saved (`tripId` on the plan entry), so
  it stays on that trip's plan after everyone is home. `GET /plan`, `GET /days`, `get_plan` and `prep_session`
  show the household's meals (without anyone who is away) unless given `trip=<trip id>`. A meal can't put someone
  who is away at the table with people at home, or with another party; the write is refused with the reason.
- **Shopping list.** `GET /shopping-list?trip=` and `build_shopping_list` with `trip` give the party's list: just
  its meals, with nothing taken off for what's in the household's kitchen and none of the household's hand-added
  items or regulars. It does include the trip's own hand-added items (`add_to_list` with `trip`; `ExtraItem.tripId`,
  left out of the JSON while null, so older apps see the household's items as before; the household's list never
  shows them).
- **Store carts.** `walmart_cart_links` (`GET /carts/walmart?trip=`) and `kroger_cart` take `trip` and build from the
  trip's list. What was sent is recorded under a key that includes the trip (`2026-11-10..2026-11-16@trip-ande`, the
  household's stays `2026-11-10..2026-11-16`), so a trip's sends and the household's never subtract from each other,
  and `reset=true` with `trip` forgets only the trip's. The trip uses the household's stores, routing and product
  mappings; a store choice per trip is not offered. `POST /kroger/cart` sends the lines it is given and keeps no
  record; a phone keeps its own sent-record under the same trip-aware key. "Put away" (bought things into the
  household's kitchen) is not offered on a trip, and a trip never touches the household's inventory.
- **Household.** Thaw reminders, prep prompts (dried beans) and the default people for drink suggestions leave the
  travellers and the trip's meals out. Cooking a recipe (`record_cooking`) still marks every planned meal of it
  cooked, on whichever plan. Meals cooked on a trip take nothing out of the household's inventory; leftover
  containers it boxes are still stored in the one shared inventory (a party has no kitchen of its own yet).
- **Guests.** `add_trip_guest` brings people along: generic `Guest A`, `Guest B` at the standard 2000 kcal, or a
  named guest sized from sex, height and weight (calories from the body, as for any person) with their allergies
  and diets. Named guests are saved as friends, so a later trip can bring them with `saved_person`. A trip with
  no travellers left ends: its generic guests are removed and its friends are kept. Undo (History) brings them back.

Phones that don't know travel mode yet ignore `tripId` (on people, meals and hand-added items), so they show everyone and every item together as before.

## Inventory

Inventory is kept the way people talk about it, so it stays true without
anyone weighing or recounting the kitchen.

**Counts and levels.** An item is a count of whole units (`2 CAN`,
`1 ITEM`, `3` leftover containers) with a level: `IN_STOCK`, `OPENED` (one
unit is open and partly used), `LOW` (nearly gone) or `OUT` (none left; the
item stays so it can be restocked). People who weigh can still give a
measured amount (`500 G`). `unitSize` says what one unit holds (`15 OZ` per
can), which is how counts offset recipe needs measured in grams.

**Dates nobody types.** The app stamps `added` (bought or cooked),
`opened` and `storedOn` (frozen or thawed). The use-by is estimated from the
kind of food (leafy greens, raw poultry, canned, flour, wine, plant milk,
leftovers, about 45 kinds with cautious keeping days for the pantry, fridge
and freezer and once opened; where each figure comes from, and which are only
judgment, is in [SHELF_LIFE_SOURCES.md](SHELF_LIFE_SOURCES.md)), counted from when the item went where it is, so freezing
restarts the clock. A date printed on the pack or given by a person
(`expires`) wins, then the food's own fridge and freezer days, then a
leftover's recipe storage. An agent can store its own estimate with
`estimated=true`. Each view says how the date was reached: `basis` is
`given`, `estimate`, `opened`, where it's kept, or `keeps`, and `freshness` is
`past`, `soon` (within 3 days), `ok` or `unknown` (no date was ever
recorded). Things that don't spoil (sugar, honey, spirits) have no `useBy`,
`basis` `keeps` and `freshness` `ok`. A place that doesn't suit the food gets
a `hint` ("Keep raw poultry in the fridge"), and so does an opened jar,
carton or bottle left in the pantry that belongs in the fridge. `canFreeze` is
true only for food that freezes well (not eggs in the shell, flour, sour
cream, raw mushrooms, plant milk or raw vegetables) and isn't frozen yet.
The estimates are guidance: a date read off the pack goes in with `set_use_by`.

**Edits that merge.** Counts, levels, moves, use-by dates and checks are
their own changes (`adjust_inventory`, `set_inventory_level`,
`move_inventory`, `set_inventory_expiry`, `mark_inventory_checked`,
`set_cooked`). Each touches only what it says, so:

- two phones that each use a can both count (they never show as a sync
  conflict), and
- an agent's proposal approved an hour later takes one can from whatever is
  there then, instead of writing back the count it saw.

**Never assume.** Nothing is taken out unless someone says it was used,
or a recipe was recorded as cooked. Instead, `inventory_check` picks the
few questions worth asking (past its use-by, open two weeks, not confirmed
in a week for the fridge, a month for the pantry, two months for the
freezer), and "still have it" is `mark_inventory_checked`.

**Cooking.** `record_cooking` (or `POST /api/cook`) is one undoable change:

1. What the recipes used comes out: whole units off counts (an opened one
   first, then whatever goes off soonest), part of a unit opens the next
   one, measured items lose the measured amount, and an item whose amount
   can't be worked out is only marked opened. A shortfall is reported, not
   taken. Staples kept at home are skipped, and ingredients nobody tracks
   are listed.
2. The planned meals are marked cooked (`PlanEntry.cookedOn`). Shopping
   lists and prep sessions then leave them out.
3. Portions for later days go in as leftover containers, one item per
   person and sized to them (`personId`; `portionGrams` when
   `cooked_grams` gives the batch weight). Ones eaten after the recipe's
   fridge life go in the freezer when the recipe freezes, with a note to
   thaw them the night before. A recipe made fresh is never boxed: only its
   meals up to the cook date are cooked, and later ones are left for their
   own day, with a note.

**Shares of a cooked batch.** Optional, and only said when somebody gives a
weight. Every container a cook boxes carries `batch` (`ingredientGrams`: what
went into the whole batch, from the real ingredient weights of every portion
cooked together; `grams`: the cooked weight when `cooked_grams` or
`weigh_batch` gave one; `estimated`; `single`). A person's portion is their
solved portion's ingredient grams over `ingredientGrams` (the recipe as
written when that wasn't recorded), shown as "about 35% of the batch" and,
with a weight, "take about 310 g" (percent to the nearest 5%, 1% under 10%;
grams to the nearest 5 g, 10 g from a kilo; "(the batch weight is an
estimate)" when it was guessed). `get_recipe` with `people` gives it as
`portions[].ofBatch`; `get_inventory` as `plannedShares` on the item, with
`batchLeftPercent`/`batchLeftGrams`. `record_cooking` with `whole_dish`
(recipe ids) boxes a lasagna, pizza or cake as one container (`batch.single`)
whose quantity is the fraction of the batch left; `mark_eaten` takes the
person's share off it (the last portion, or one within 4% of empty, finishes
it), so the next share is cut from what remains. `weigh_batch` records the
whole batch's weight (`total_grams`) or what is in the container now
(`left_grams`).

`mark_eaten` (or `POST /api/plan/{id}/eaten`) takes each person's container
out when they eat a meal cooked ahead or a leftover. The last container
removes its item. A recipe meal nobody cooked through the app (made on the
spot, or logged afterwards) is marked cooked on its own day when it's
eaten, so its ingredients come off the shopping list and it stays out of
prep sessions and thawing. Unmarking it leaves the cook date. `set_meal`
with `eaten: true` does the same for a meal logged after it was had.

**What can I cook.** `what_can_i_cook` checks each recipe against what's at
home: `READY`, `ALMOST` (one or two things missing, listed with what's
there) or `NOT_READY`. Staples (foods routed or mapped to `home`),
optional lines and to-taste lines never block. Results are one per dish,
ready first, then those that use up something going off soonest, recently
cooked ones (10 days) after the rest, then the quickest. With `people`, only
recipes everyone can eat. `expiring_soon` lists what to use within a few
days, recipes that use it, and what to freeze.

**Shopping.** Lists offset recipe needs with what's at home: sealed units in
full, an opened pack as "check you have" when it could hold enough, low or
out as nothing (with a note). Food only counts toward meals it keeps until,
earliest meal first. Items added by hand are never offset. Regulars
(`restock`) that are low or out come back on the list. Each line's `atHome`
says what's there that didn't cover it.

**Thawing.** `thaw_plan` (or `GET /api/thaw-plan?from=&to=&now=`) reads
the plan and says what to take out of the freezer. `from` defaults to today
and `to` to two days later (at most 31 days); `now` is the household's local
time (`2026-10-26T18:30`), since the server's clock may be UTC. It covers:

- raw ingredients for meals still to be cooked, matched to freezer items the
  way the shopping list matches stock (the food, or the name for unlinked
  items), after whatever is already in the fridge. Meals of the same recipe
  on following days are one batch, cooked on the first.
- frozen leftover containers planned as meals (a leftover entry, or a meal
  cooked ahead whose container is frozen), fridge containers first.

Earlier meals from today on take their share first, so a pack two meals
could use is counted once. Each item gets one step (two when its meals are
too far apart to keep thawed): `itemId`, `meals`, `to` (the fridge, or the
pantry for bread), `count` (null moves all of it) with `amount` in words,
`moveBy`, `latest`, `neededBy` (the meal, less the recipe's prep time),
`thawHours` with `thawBasis`, and `status`: `planned`, `due` (move it now)
or `too_late`, with `quickThaw` (cold water when there's time, otherwise the
microwave; leftovers reheat from frozen). `moveBy` is the evening before
(20:00), or an earlier evening when thawing takes longer. Thaw times are the
food's own `thawHours` (0: use from frozen), or by kind: whole poultry and
roasts a day per 2 kg (at least a day; a whole turkey of unknown weight
three), raw cuts and mince 16 hours, fish, sausages, eggs, tofu and cooked
portions 12, dairy and stock 24, bread 3 on the counter. Vegetables, fruit
and frozen meals go in from frozen and are listed in `fromFrozen`. Moving
something is `move_inventory` (or `POST /api/inventory/{id}/move`) with the
step's id, `to` and `count`; there's no separate thaw change.

**Things being made.** Kombucha, sauerkraut, kimchi, hot sauce, yogurt,
sprouts, cures and a sourdough starter are inventory items with a `process`
(the design note is in [SPEC.md](SPEC.md) §3.9): its kind, stages (each with
`minDays`–`maxDays`, where it sits, how often to check or feed it, and what
moving on means), the current stage and when it began, `next` (`step`
check, feed, advance or finish, `action` in words, and `on`), a `log` of
checks, feedings, notes and stage moves with optional pH and taste, and an
optional vessel and notes. Built-in templates: `kombucha` (first ferment
7–14 days, tasted every 2 days from day 7; second ferment in bottles 2–4
days; then the fridge, 30 days), `sauerkraut` (2–4 weeks, pressed and
skimmed every 3 days; the fridge, 120 days) and `sourdough-starter`
(establishing 7–14 days fed daily, then kept going on the counter, fed
daily, or in the fridge, fed weekly). Anything else is a `kind` with its own
`stages`. A recipe's optional `process` (`{"template": "kombucha"}`, or a
kind and stages) makes it start a batch; started from a recipe, its
ingredients come out of the inventory as when cooking, in the same change.

- `start_process` (`POST /api/processes`): `template`, `recipe_id`, or
  `kind` with `stages`; `name`, `amount`/`unit`, `vessel`, `notes`,
  `started`, `location`, `keep_days`, and for recipes `use_ingredients`
  (default true) and `servings`. The batch sits where its first stage says
  (`OTHER` is the counter).
- `log_process`: `type` `check` (default), `feed` or `note`, with `notes`,
  `ph`, `taste`, and `next_in_days` to set the next check or feed instead of
  the stage's cadence.
- `advance_process`: to the next stage, or the one named in `stage` (a
  starter goes back and forth between counter and fridge); `amount` says
  what it is now ("6" bottles). It moves where that stage sits.
- `finish_process`: ordinary stock from then on, in `location` (default the
  template's, the fridge), dated today, with a use-by estimated from the
  keeping days unless `expires` gives one; `amount`, `name` and `food_id`
  for what it made. The process stays on the item as its history.
- `discard_process`: the item goes, with the `reason` in the change.

While a batch is being made it has no use-by (`basis` `in progress`,
`freshness` `in_progress`), isn't stock for shopping, cooking or planning,
and the inventory check leaves it to `process_attention`. A starter kept
going (a stage with no end) is usable stock (`basis` `ongoing`).
`process_attention` (`GET /api/processes/attention?within=`) lists batches
whose next action is due today (or within `within` days) or that are past
their longest time, most overdue first, each with `overdueDays`,
`readyToMoveOn` and `pastLongest`.

**Older apps.** The process changes (`start_process`, `log_process`,
`advance_process`, `finish_process`, `discard_process`) reach the sync feed
as whole-record `upsert_inventory_item` and `delete_inventory_item`, like the
other inventory changes, so app versions from before them keep syncing and
see the batch as an ordinary item. Those versions don't read the `process`
field, so a whole item they push back (a rename) arrives without it; the
server keeps the item's process in that case, and in `update_inventory` and
`PUT /api/inventory/{id}`. Processes only change through their own changes.

**Purchases and barcodes.** `add_purchase` (or `POST
/api/inventory/purchases`) puts a whole trip away in one change. A purchase
joins an item of the same food that keeps for two months or more where
it's going (more cans join the cans), and otherwise becomes a new item
dated today, so new milk doesn't inherit the old carton's date. It goes
where its kind usually goes unless told. A barcode finds the household food
made for it before, or looks the product up on Open Food Facts (free, no
key; only the barcode is sent; answers are cached) and makes a household
food with its name, pack size, categories, nutrition and allergens
(allergens unconfirmed until a person checks). `lookup_barcode` and
`GET /api/barcode/{code}` just look.

**Matching names to foods.** A shared food id is what lets the pantry,
recipes and the list find each other. New items get a food when their name
has a remembered or confident match, `link_inventory` links the rest it can,
and names nobody could settle go to one decisions queue with recipe names:
`list_pending_matches` for agents, `GET /api/decisions` for the phone, each
name with ranked candidates. An answer (`confirm_ingredient_matches` or
`POST /api/decisions`, `"none"` for "not food") is remembered and fills in
every recipe line and inventory item with that name. The matcher is
deterministic, so most names cost one tap and no model.

**Earlier data.** Items saved by earlier versions load unchanged. At start
the server dates each one from its first recorded change and marks counted
items at zero as out, as one undoable event that phones receive through
sync. Items with no history keep no date, and the inventory check asks
about them.

## Recipe photos

Photos used to live only on the phone that imported them. The server now keeps
them, so every phone in the household shows the same picture. A photo that exists only on one phone (picked there, or
imported from an export) is uploaded by that phone on its next sync ([SYNC.md](SYNC.md#photos-that-only-one-phone-has)). Two parts:

1. **The bytes**: content-addressed image storage, below.
2. **The pointer** from a recipe to its photo: a synced `set_recipe_image` change.

The snapshot and the sync feed carry only the pointer (a 64-character hash per
recipe). A phone fetches the bytes it doesn't have, by hash, as it needs them.

### Image storage

Photos are stored by the SHA-256 of their bytes, one file each, in
`<data dir>/images/<sha256>` (no extension; the type is read from the file). The
same photo uploaded twice is stored once, a stored photo never changes, and the
folder is safe to back up with the rest of the data directory.

All image endpoints need a **household device token** (`token create --admin`, or
a paired phone's token). Agent and read-only tokens get `403`, a missing or bad
token gets `401`. Agents set photos through the MCP tool instead (below).

| Request | Does |
| --- | --- |
| `PUT /api/images/{sha256}` | Upload the raw bytes as the request body. |
| `GET /api/images/{sha256}` | The bytes. |
| `HEAD /api/images/{sha256}` | `200` if the server has it, `404` if not. Cheap, so a phone can skip an upload the server already has. |
| `GET /api/images/missing?have=a,b,c` | Of these hashes, which the server lacks: `{"missing": [...]}`. Up to 200 hashes. |
| `POST /api/images/missing {"have": [...]}` | The same for a long list (up to 20,000), for back-filling a whole library in a few requests. |

`{sha256}` is exactly 64 **lowercase** hex characters. Anything else is `400`
(and `404` on a download).

**Upload (`PUT`).** Send `Content-Type: image/jpeg`, `image/png` or `image/webp`.
The server checks all of these before storing anything:

| Check | Refusal |
| --- | --- |
| The address is a lowercase SHA-256 | `400` |
| The body isn't empty | `400` |
| `Content-Type` is one of the three types | `415` |
| The body is no larger than the cap (8 MiB, `BATCHWISE_MAX_IMAGE_BYTES`). A `Content-Length` over the cap is refused before the body is read, and a body without one is cut off at the cap. | `413` |
| The first bytes really are a JPEG, PNG or WebP, and the same type the header claims | `415` |
| The SHA-256 of the bytes equals the address | `422`, with the hash the bytes actually have |

Nothing is stored unless all of them pass. A new photo answers `201`, one the
server already had answers `200`, both with
`{"sha256": "…", "size": 12345, "created": true|false}`. Uploading is
idempotent, so a phone can retry freely. The write is atomic (temp file, then
rename), so a dropped connection never leaves a partial photo.

**Download (`GET`, `HEAD`).** The response has `Content-Type` (from the file's
first bytes), `Content-Length`, `ETag: "<sha256>"`,
`Cache-Control: private, max-age=31536000, immutable`, and
`X-Content-Type-Options: nosniff`. `GET` with `If-None-Match` answers `304`.
`HEAD` has no body. An unknown hash is `404`. The cache headers are safe
because a hash always names the same bytes. They say `private` because the
request carries a token.

**What the server doesn't do.** It doesn't resize or re-encode (the phone sends
what its importer already downscaled, 1080 px on the long edge), it never deletes
a photo (replacing or clearing a recipe's photo, or deleting the recipe, leaves
the old bytes, so undo works and a phone that hasn't synced yet can still fetch
them), and it has no quota beyond the per-photo cap.

### The pointer: `set_recipe_image`

```json
{ "kind": "set_recipe_image", "recipeId": "recipe_501", "sha256": "9f86d081…0a08" }
```

`sha256` is the lowercase hex hash, or `null` to remove the photo. A malformed
hash is rejected when the change is decoded, so it never reaches the log.

It lives in `HouseholdData.recipeImages`, a map from recipe id to hash, in
`data` of `GET /api/sync/snapshot` (and `POST /api/pair` with
`includeSnapshot`). A snapshot from before photos existed has no such key, which
reads as no photos. The change is in the `RECIPES` domain, so agents need
`recipes=propose` or better, and everything works through the normal submit,
proposal, audit, undo and sync paths.

### Store categories: `list_categories`, `add_category`, `rename_category`, `remove_category`, `set_item_category`

Every inventory item has a store category (the kitchen filter, the shopping aisles and the fallback icon share it).
`get_inventory` items carry `category` (an id), `categoryLabel`, `categoryEmoji` and `categorySource`:
`override` (a person's correction), `name` (a rule on the item's or food's name for edge cases such as tofu,
wine, yeast, kimchi, jarred foods), `food` (the food's hand-set aisle, or its USDA food group or scanned-product
categories), `kind` (the shelf-life kind, mapped by id) or `default` (`OTHER`). The first that fires wins, in
that order apart from the `food` group, which comes after `kind`. The classifier is
`core/.../inventory/StoreCategories.kt`; every `ShelfCategory` id must map there (a test iterates all of them).

**The list is the household's.** The built-in eighteen are the defaults, in display order: PRODUCE, MEAT, SEAFOOD,
DAIRY_EGGS, DELI, BAKERY, FROZEN, PANTRY, CANNED, SPICES_BAKING, OILS_CONDIMENTS, BEVERAGES, ALCOHOL, SNACKS, ASIAN,
LATIN, HOUSEHOLD, OTHER. Their ids are stored and never renamed. A household can add its own (`cat-<slug>`), and rename,
re-emoji, reorder or hide any category, built-in ones included. A built-in category can't be removed; a hidden one is
left out of chips and pickers while it is empty. `HouseholdData.household.storeCategories` is empty until the first
change, which writes the whole list out (like storage areas); names are unique ignoring case; lookup takes an id or a name.

| Tool | Meaning |
|---|---|
| `list_categories` | `{categories:[{id, name, label, emoji, order, built_in, hidden, items}]}` in display order |
| `add_category(name, emoji?, position?)` | a category of the household's own; before Other unless `position` (1-based) is given |
| `rename_category(category, name?, emoji?, hidden?, position?)` | change any of them on any category; at least one is required |
| `remove_category(category, move_items_to?)` | removes one the household made; what was put in it goes to `move_items_to`, else back to its automatic category. Items are never deleted. Built-ins are refused |
| `set_item_category(item_id? item_ids? food_id? food_ids?, category? clear?)` | moves containers, or every container of a food, into a category (id or name), or clears the correction. Many at once is one change set (at most 500) |

All are normal propose/apply writes (`add_category`, `rename_category` and `remove_category` in the `HOUSEHOLD` domain,
`set_item_category` in `INVENTORY`) and not in `/mcp/mobile`. Unknown categories are refused with the valid ones listed.
A category that exists only as a pending proposal can't be named by other writes; the error says it is waiting for approval.

```json
{ "kind": "upsert_store_category", "category": { "id": "cat-baby", "name": "Baby", "emoji": "🍼", "hidden": false }, "position": 16 }
{ "kind": "delete_store_category", "id": "cat-baby" }
{ "kind": "set_store_categories", "categories": [] }
{ "kind": "set_item_category", "itemId": "inv-1", "category": "cat-baby" }
{ "kind": "set_item_category", "foodId": "usda:2", "category": null }
```

`set_store_categories` is the inverse of the other two (empty is the built-in eighteen). Overrides live in
`HouseholdData.itemCategories` (`item:<id>` / `food:<id>` to a category id); see [SYNC.md](SYNC.md#store-categories).
`UsdaFoods.sectionFor`, which writes `Food.storeSection` for new USDA foods, delegates to the classifier and always
uses the built-in label ("Deli and prepared", "Alcohol"); foods already saved keep the aisle they have, and a hand-set
aisle that maps to a category (`Produce`, `Dairy & eggs`, `International` as Asian) still counts after the name rules.

### Back-filling imported recipe pictures

`Recipe.imageRef` records where an import found a picture: `images/recipe_10.jpg` from another app's export, or an
http(s) address from a web page. It was never uploaded, so only the phone that ran the import showed those pictures. The
MCP tool `backfill_recipe_photos` turns them into server-hosted photos once:

| Argument | Meaning |
| --- | --- |
| `dry_run` | Default `true`: report only. `false` stores the photos and sets every pointer in **one** change set. |
| `source_dir` | Folder holding the export's images. Default `<data dir>/import-images` (put the export's `images` folder in it, or the whole export). |
| `limit` | Most recipes to look at per run (default 5000, at most 20000); at most 300 web addresses are fetched per run. |

A reference is looked for as `<source_dir>/<reference>`, then `<source_dir>/images/<file name>`, then `<source_dir>/<file name>`,
and never outside `source_dir`. Web addresses are fetched with the same address checks as every other fetch. Recipes that
already have a photo are skipped, so a run can be repeated until `remaining` is 0. Files over `BATCHWISE_MAX_IMAGE_BYTES`
(8 MiB) and files that aren't JPEG, PNG or WebP are reported, not stored. Nothing is deleted or replaced. All images stay under
the data directory's `images` folder.

The answer: `{dryRun, sourceDir, sourceDirExists, recipesWithImageReference, alreadyHavePhoto, counts:{would_store, would_fetch,
stored, fetched, missing_file, too_big, not_image, fetch_failed, failed}, remaining, problems:[{recipeId, title, reference, status, detail}] (first 100), result?, note}`.

### Inventory pictures: `set_inventory_image` and `set_inventory_photo`

```json
{ "kind": "set_inventory_image", "itemId": "rice1", "sha256": "9f86d081…0a08" }
{ "kind": "set_inventory_image", "foodId": "usda:2", "sha256": null }
```

Exactly one of `itemId` and `foodId` (a food's picture shows on every container of it; an item's own
wins). It lives in `HouseholdData.inventoryImages` (`item:<id>` / `food:<id>` to hash), uses the same
image store, `/api/images` routes and `GET /api/sync/photos` (`inventoryImages`), and is in the
`INVENTORY` domain. The MCP tool `set_inventory_photo` takes `item_id` or `food_id` plus `url` or
`image_base64` (same type and size limits as recipe photos), or `clear: true`. `get_inventory` items carry
`hasPhoto`, and with one `photoSha256`, `photoUrl` and `photoScope` (`item` or `food`). Not in `/mcp/mobile`.

**Why a change of its own, and not `Recipe.imageRef`.** `imageRef` already means
something else: where an import found the picture (`images/recipe_10.jpg` from
another app's export, or a web page's image URL). It is part of the recipe, so
two things go wrong if it also carried the synced photo:

- *Edits clobber it.* Every recipe edit is a whole-recipe upsert. A phone that
  edits a title while another phone sets a photo would either lose the photo or
  conflict.
- *Conflicts are too coarse.* Keyed per recipe, a photo change and a text edit
  of one recipe would be a conflict, and the older one would be dropped.

`set_recipe_image` is keyed `recipe-image:<recipeId>`, separate from
`recipe:<recipeId>`. A photo and an edit to the same recipe don't conflict. Two
photo changes for one recipe do, and the newer one wins, like any record.

It is exactly undoable: the inverse is `set_recipe_image` with the recipe's
previous hash (or `null`). Setting a pointer for a recipe the library doesn't
have is allowed and does nothing visible. Deleting a recipe leaves its pointer,
so undoing the delete brings the photo back. Phones ignore pointers to recipes
they don't have.

The server doesn't require the bytes to exist when it accepts a pointer. A
phone may push the pointer before the upload, and the pointer can arrive over
sync before the bytes arrive over HTTP. A phone that gets a `404` for a hash it
was told about should retry later. Agents can't leave that gap, since
`set_recipe_photo` stores the bytes first.

### Agents: `set_recipe_photo`

`set_recipe_photo {recipe_id, url}` downloads an image file, stores it, and
submits `set_recipe_image`. It follows the URL import safety rules: only
`http`/`https`, the address is resolved and refused if private, loopback,
link-local or CGNAT (Tailscale), on every redirect hop, and the download is cut
off at the photo cap. The body must be a JPEG, PNG or WebP by its first bytes.
The server doesn't resize it, so an agent should pick a reasonably sized image.

The pointer follows the token's `recipes` access like any write: `direct`
applies it, `propose` makes a proposal for a person to approve. The downloaded
bytes are kept either way, so a rejected proposal leaves an unused photo in
`images/`. That costs disk space and nothing else.

## Security notes

- Keep the server on your tailnet or LAN. Don't port-forward it to the
  internet.
- URL import refuses private, loopback, link-local and CGNAT (Tailscale)
  addresses on every redirect hop. That stops an agent from probing your
  network through it.
- Image endpoints are for household devices only. Uploads are checked against the
  claimed hash, a magic-byte signature and a size cap, and are served with
  `nosniff`, so a stored file can't be passed off as anything else.
- Tokens are long random secrets stored as SHA-256 hashes. Revoke any token
  you think has leaked.
- Through Funnel, only `/mcp` and the OAuth paths are on the internet. Linking
  an app needs a one-time code from the server's command line. OAuth tokens
  expire, only work on `/mcp`, and are revoked along with the app.

## Current limits

- Storage is JSON files, which is fine for one household.
- The app's pairing scanner, approval and undo screens, and its sync client
  are app-side work, still to come. The server endpoints are ready.
