# BatchWise in the browser: plan

Status: **approved 2026-11-01 with the decisions in section 11.** Phases 1 to 7
are built (see Progress below). What's left is the work section 12 moves to
separate sessions: the shared household shopping list, and favourites, which
need Android changes. Avatars are synced (section 12).

## Progress

**Phase 7: settings, devices, water and drinks, assistant, barcodes, done.**

- **Settings** (the rail's Settings, with a tab in the address: `/app/settings/people`):
  - **People:** household members, friends and guests. Each person's editor has:
    - name and kind, and "Child" (never offered alcohol)
    - daily calories and **Work out calories**
    - macro profile and plan type
    - allergies, diets and dislikes
    - calorie balancing (on or off, spread and lowest day)
    - water (shown on Day, goal, glass and bottle sizes)

    Add and remove people. It saves as the same `UpsertPerson` and
    `SetSchedule` changes the phone makes.
  - **Household:** approve assistants automatically or ask first, homemade beans,
    the time zone (with "use this browser's"), and household dislikes.
  - **Stores and categories:** add, rename and remove stores, and make one the
    default. Rename a category, change its emoji, reorder it, hide a built-in one,
    and add or remove your own. When foods are routed to a store id that isn't
    in the list (the real data had `hmart` and `mekong` routes with no store), it
    says so and offers to add it back under that id with a name.
  - **Products:** foods with no product at the store they're bought from, most
    planned first. **Find** searches Walmart or Kroger with price and unit price, and
    **Use this** maps it (`map_product`). **Always at home** marks it never bought.
  - **Devices:** every phone, browser and assistant token, with its person and
    date. Rename one, or sign it out. **Add a phone** shows a pairing QR (for the
    household, or for a member) that the new phone scans.
- **"Work out calories" is in core** (`CalorieWorkout`): the ranges, the sum and
  the wording of activity levels and goals. The phone's dialog now uses it too, with
  no change in behaviour. The browser shows feet and pounds for US English, and
  metric otherwise.
- **Day:** **Water and drinks** under the day. For each member: a bar toward
  their goal, **+ Glass**, **+ Bottle** and **Undo last**. For drinks: each card
  with − and + per person, Remove, the day's drink calories and standard drinks,
  and **Add a drink**. All of it goes through the tools (`log_water`,
  `set_drink_count`, `add_drink`, …), so their checks apply.
- **Assistant** (new in the rail): chat with Claude Code or Codex on the server,
  with a model picker. Turns run in the background and the page checks back, as the
  phone does. Each answer lists what the assistant did. Switching agents passes the
  chat so far. The chat lives in the page.
- **Barcodes by hand:** "Put away a shop" takes a barcode typed from the pack and
  adds the product as a line, carrying the barcode and any known food.
- **Server:**
  - `POST /api/changes` (household devices): `{summary, changes}` as one audited,
    undoable change set, the same `Change` objects a phone syncs. Settings uses it
    where no narrower route or tool fits.
  - `GET /api/devices` now says which tokens are browsers.
- **Not in this phase:**
  - Balancing's running-over notice in the Inbox (the phone shows it to its own
    person).
  - Per-date plan-type overrides.
  - Recording prices from a receipt.
  - The display settings beyond light and dark from the system.

**Phase 6: inbox, proposals and history, done.**

- **Inbox** (new place in the rail, with an unread badge): what the kitchen needs
  from someone, in the phone's order. Each notice has its own actions:
  - **Thaw tonight:** "Take it out" moves it, or the count it needs, to the fridge
    (`move_inventory`). One that's too late to thaw in time is marked.
  - **Batches** that need attention, and **prep** to start ahead of a meal (beans,
    when the household cooks its own).
  - **Quick checks:** "Still have it" or "It's gone".
  - **Proposals** waiting for approval, with **Review**.
  - **Name this:** things with no food yet.

  A notice goes away for everyone once someone deals with it. Read marks are kept in
  this browser (`localStorage`), as each phone keeps its own. The phone's "your
  calories may be set too low" notice isn't here: it's per person and comes with
  phase 7's profiles.
- **Proposals:** Waiting and Decided. Each card shows who asked, when, and every
  change it makes.
  - **Approve** or **Reject**. When someone edited the same records after it was
    proposed, approving says what changed and offers **Approve anyway**.
  - A decided one can be **reopened**: an approved one is undone first.
  - The proposal opened from the Inbox comes first and is outlined.
  - The rail's badge counts what's waiting.
- **History:** every change, newest first, with who made it, when, and its change
  lines.
  - Filter to the assistants' changes (direct ones and approved proposals), or by
    text.
  - **Undo** any change that can be. When later changes touched the same records,
    it names them and offers **Undo anyway**.
  - Undone changes are struck through. **Show older changes** loads 100 more.
- **Server:**
  - `GET /api/inbox` (household devices) builds the notices from the same rules the
    tools use: `thaw_plan`, `process_attention`, `upcoming_prep`, `inventory_check`,
    the waiting proposals, and unlinked items.
  - An undo made from a browser is now recorded as that browser's, like its other
    changes.
- **Live:** the Inbox and both badges follow the 5-second poll. Proposals and
  History reload when something changes while they're open.

**Phase 5: shopping, done.**

- **Shopping:** the list for a week (previous or next, or any dates), built by the
  server from the plan and what's at home. Each store is a column of sections, so a
  desk screen shows it all at once. Each line has:
  - what to buy, or the amount needed
  - what's at home that didn't cover it
  - a "check the pantry first" flag
  - "Buy at…" another store, "the usual store", or "have at home, don't buy"
    (`route_food`)
- **Check-offs** are kept per browser and per date range, as decided (section 11):
  `localStorage`, falling back to memory in a private window. The screen says so.
  Sharing them is the separate household-list work in section 12.
- **Put away N checked** puts the checked lines into the kitchen in one change and
  unchecks them. **Add an item** (extras) and ✕ to take one off. **As text** to copy.
- **Walmart cart:** links that add only what wasn't sent for these days already.
  **Kroger cart:** added through the server, with "Connect Kroger" when it isn't
  signed in. These use the same tools as the agents, so the server remembers what
  was sent.
- **Server:** list lines now carry `foodId`, so they can be routed.
- **Not checked by eye:** the screen wasn't drawn in this phase's real-data check,
  because the test browser wasn't on screen and got no animation frames. The list's
  data was checked against real data (three stores with their sections), and the model
  is covered by tests.
- **Not in this phase:** mapping a food to a store product with prices, and the stores and
  categories editors. They go with phase 7's settings.

**Phase 4: kitchen, done.**

- **Kitchen:** storage areas (the household's own, with counts) beside their items.
  Items are ordered soonest use-by first, with out-of-stock items last, and can be
  filtered by name. Each item row has:
  - **Count:** − and + by one of its own unit (a can, or a pound for an item kept by
    weight).
  - **Level:** in stock, opened, low or out.
  - **Use-by:** the estimate coloured as on the phone, plus a date field for one read off
    the pack.
  - **Move or freeze** to another area. Its type decides fridge, freezer or pantry.
  - **Photo:** the item's own (`POST /api/inventory/{id}/photo`).
  - **Remove**, after a confirm.
- **Use soon** (the next 5 days), **What can I cook** (the phone's "Ready now" and
  "Missing one or two things", with drinks last), and **Batches** (stage, day,
  ready or overdue, then on to the next stage, finish or discard).
- **Put away a shop:** lines of how many, unit, what and where, with a blank
  place meaning its usual place. They're saved as one change for the whole trip, as
  on the phone, with use-by dates estimated.
- **Add area:** name and type.
- **Day:** a **Cooked** button on recipe meals (`record_cooking`). It takes what the
  recipe used out of the kitchen and boxes later days' portions as leftovers.
- Every edit is the server's targeted change (`adjust`, `level`, `move`, `expiry`),
  so a phone and the browser changing the same item both count.
- **Not in this phase:** starting a new batch (ferments) and weighing a batch,
  which stay on the phone for now.

**Phase 3: recipes, done.**

- **Recipes:** the library on the left, searched as you type, filtered by
  Breakfast, Lunch/Dinner, Snack or Drinks, 50 at a time with "Show more". The open
  recipe is on the right at `/app/recipes/<id>`, so links and reloads work.
- **Recipe:**
  - Photo, intro, servings, prep style and category, the last two changeable in place.
  - Each person's portion for a chosen occasion, with its lines and any calorie
    balancing. A profile session starts with that person.
  - Ingredients flag lines not linked to a food, with "fix" and "Match automatically".
  - Steps.
- **Actions:** Plan it (day, occasion, people), Edit, and Make a copy (`fork_recipe`,
  keeping a link to the original). Add, change or remove the photo.
  - Edit covers title, servings, intro, each ingredient line (amount, unit, name, prep)
    and steps. It sends the whole recipe back, so food links, roles, storage, source
    and step timers the form doesn't show are kept.
- **Import from a link** reads the page's recipe (`import_recipe_url`), then links
  what it can of its ingredients. **Review matches** lists the names the matcher
  couldn't decide, most-used first, with candidates. One choice links every
  recipe line with that name.
- **Server:** `POST /api/recipes/{id}/photo` (raw image bytes) and `DELETE …/photo`.
  The browser can't hash a photo on plain-http LAN, because Web Crypto needs https, so the
  server hashes and stores it and then points the recipe at it. `get_recipe` now
  also returns the recipe's photo hash. Everything else uses existing tools through
  `/api/tools`.
- **Not in this phase:** favourites, which wait for per-profile data (section 12). The
  phone's recipe-file and app-export imports are on the phone only for now.

**Phase 2: meal plan, done.**

- **Week:** a grid of occasions by days. Click a day to open it beside the grid,
  drag a meal to another cell to move it, and use + in an empty cell to add. Arrow
  keys step through days.
- **Day:** each member's planned kcal against their target (with protein, carbs, fat and
  eaten), then each occasion's meals. Each person's portion opens to show its lines, and
  there are eaten checkboxes, "Had…" (half to double, or 1/2–1/4 of the whole recipe),
  Move and Remove.
- **Add** (recipe search, or eating out with an estimate), and **Create plan** (days,
  occasions, people, cook once for N days, preview, shuffle, save, then swap any chunk
  for one of its alternatives).
- **Server:** `GET /api/days?from&to` (`PlanDays.kt`) gives every meal with each
  person's portion as `get_recipe` works it out, plus day totals. **Change of plan from
  section 3:** writes go through `POST /api/tools/{name}`, which runs the same MCP
  tools the agents use (`set_meal`, `move_meal`, `remove_meal`, `set_portion`,
  `mark_eaten`, `create_plan`, `swap_plan_chunk`, `search_recipes`) for household
  devices only. Those tools hold logic the raw `Change` push would skip, such as
  a replaced meal moving to the next free slot, splitting a recipe, and validation
  with readable errors. So the browser and the agents share one implementation and
  no second set of REST routes was needed. A browser's changes are audited as that
  device (`deviceId` `web-<token id>`), not as an assistant's.
- Browsers signed in before this change are recorded as assistants until they sign
  out and back in once (their tokens predate the `browser` flag).

**Added after phase 2, on request: calendar export.**

- Download a week or four as `.ics`, or make a revocable secret feed link that
  calendar apps keep refreshing, for everyone or one member. Each meal is an event
  at the usual time for its occasion. See
  [SERVER.md](SERVER.md#calendar-export) (`Calendar.kt`, `web/CalendarRoutes.kt`).

**Phase 1: serving and sign-in, done.**

- `core` compiles for JavaScript as well (`js(IR)`). 538 JVM and 537 JS core
  tests pass. Five spots needed changing: four JVM-only calls, plus a rosé match
  whose `\b` behaves differently on JS.
- The `:web` module (Kotlin/JS, Compose HTML) is built into the server jar by
  `:server:processResources`, with a gzip copy of each file. No Node in the
  build.
- `/app/` is served by `AppFiles` (`server/web/AppFiles.kt`) with content-hash
  ETags, gzip and the fallback to `index.html`. Ktor's `staticResources` was tried
  first and dropped: jar entries all carry Gradle's 1980 date, and Ktor answered a
  browser's `If-Modified-Since` with 304 on that date alone, so updates never
  reached open browsers.
- Browser sign-in: `pair --browser [--person]` codes, the QR sign-in
  (`/api/web/login…`, with `pair --approve` standing in for the phone's scan),
  "Sign in another browser", the `bw_session` cookie with the Host, Origin and CSRF
  checks, `GET /api/web/me`, sign-out that revokes, and `GET /api/sync/head` for
  live updates.
- Screens: sign-in (QR and code side by side), the rail in the phone's order
  with Material Symbols icons, and Home (today's meals, household, recipe count,
  proposals waiting, sign in another browser). The other rail items say which
  phase brings them.
- Still to do outside this branch: the Android "Sign in a browser" scan action
  that calls `POST /api/web/login/{id}/approve` (section 6).

The goal is a full web client for the household, served by the BatchWise server
itself at `/app/`, for use at a desk on the PC and laptop. It works the same way
with the server on the PC today and on the TrueNAS box later, with no extra
service to run. The web UI is reachable on the tailnet (and on the PC's LAN and
localhost), and is never published through Funnel.

Branch: `web-app`, started from `oauth-gemini` (7bf9657). That branch hadn't been
merged into `local/android-and-data`.

## 1. What the survey found

Points where the code differs from the brief, or that drive the design:

- **The phone is a full sync client, not a REST client.** It keeps the whole
  household in SQLite, works offline, builds `Change` objects with the core
  module (57 change kinds in `core/state/Changes.kt`) and pushes them in
  batches to `POST /api/sync/push`. It pulls other devices' edits from
  `GET /api/sync/changes`. Most of its writes have **no REST route**: water,
  drinks, people, dislikes, schedules, stores, store categories, storage-area
  edits, product mappings, recipe prep and pairings, and more. They exist only as
  `Change` kinds (and many as MCP tools).
- **The phone computes portions itself.** It ships `foods.sqlite` (the USDA
  database) in its assets and runs `PlanCalculator` locally. A browser has no
  copy of that database, so portions, day totals and shopping lists have to
  come from the server. The server already exposes some of these
  (`/api/recipes/{id}/portions`, `/api/shopping-list`, `/api/plan/generate`,
  `/api/cookable`), and `BatchWiseService` has the rest for the MCP tools
  (`setPortion`, `swapPlanChunk`, `drinks`, `mealRecord`, `searchDishes` with
  paging, …).
- **The data is big.** `library.json` is 32 MB on the PC and `audit.jsonl`
  22 MB. A browser that downloads the whole snapshot on every page load would be
  slow to start. Reads should be per screen.
- **Some phone state never syncs.** Shopping-list check-offs, favourites,
  avatars, cart-push progress, appearance and the review queue live only on each
  phone (`Store.kt`: `setChecked`, `setFavorite`, `setAvatar`, `meta`).
  The web app can't see a phone's check-offs. See the gaps below.
- **Device tokens are `admin` and `all=direct`.** `POST /api/pair` redeems a
  one-time code for one. A device token can approve proposals, undo, sync and
  revoke devices, including itself (`DELETE /api/devices/{id}`).
- **The DNS-rebinding check covers only `/mcp` and the OAuth paths.** `/api`
  takes bearer tokens from any `Host`. That's fine for bearer tokens, but not
  for cookies (section 6).
- **`BATCHWISE_ALLOWED_HOSTS` on the PC today** is `localhost, 127.0.0.1,
  [::1], surface-studio.tailfdd689.ts.net` (from the server log). The LAN
  address `192.168.86.31` isn't in it. The phones don't need it there, because
  bearer requests on `/api` aren't host-checked, but a browser on the LAN will.
- **Core is almost portable to JavaScript.** I compiled `core` with a
  `js(IR)` target in a throwaway spike. Only four lines use JVM-only library
  calls (`toSortedMap`, `toSortedSet`, `RegexOption.DOT_MATCHES_ALL`,
  `Math.round`). Each has an exact common-Kotlin equivalent, and the JVM
  behaviour stays the same. The spike is reverted; the fixes go in with phase 1.
- **Kotlin/JS needs no Node to build.** The spike compiled core plus a small
  Compose HTML page to ES modules with
  `:web:compileProductionExecutableKotlinJs` and downloaded no Node.js. The output was
  2.0 MB of JavaScript, 300 KB gzipped, with no minifier. Node is only needed to
  *run* the JavaScript tests, and the Kotlin Gradle plugin downloads it itself.
- The Dockerfile's `useradd --uid 10001` doesn't matter on TrueNAS, where the
  app runs as UID 568 by its own setting. Nothing here changes that.

## 2. Parity table

How each Android screen maps to the server. "Push" means the web app sends
the same `Change` objects the phone sends, as a batch to `POST /api/sync/push`
(section 3). **Gap** marks something the server can't do today and that phase
adds.

| Android screen / action | Web app uses | Gap to add |
| --- | --- | --- |
| **Day** (today's meals per person, portions, mark eaten, water, drinks, balancing note) | `GET /api/plan`, `POST /api/plan/{id}/eaten` | **`GET /api/day?date=&people=`**: entries with each person's portion lines and day totals (wraps `portions`/`portionViews` with `set_portion` overrides and balancing). Water and drinks: **`GET /api/water`**, **`GET /api/drinks`** (wrap `drinks`, water view) |
| Day: set portion ("had 4 eggs", half the pizza) | **`POST /api/plan/{id}/portion`** | Gap: wraps `setPortion` |
| Day/Week: move a meal, remove, swap a chunk | Push `UpsertPlanEntry`/`DeletePlanEntry`; **`POST /api/plan/swap`** | Gap: swap wraps `swapPlanChunk` |
| **Week** (7-day grid, add to week) | `GET /api/plan?from&to` plus `GET /api/day` per day | Day endpoint above |
| **Create plan** | `POST /api/plan/generate` | none |
| **Prep session**, cooking mode, prepped meals | `GET /api/thaw-plan`, `POST /api/cook`, upcoming prep (`UpcomingPrep`) | **`GET /api/prep?from&to`** (wraps the `prep_session` tool) |
| **Recipes home / all recipes / pick** (thousands of recipes, categories, search) | `GET /api/recipes?q` returns full recipes, 50 at most | **`GET /api/recipes/summaries?q&tag&category&offset&limit`** (wraps `searchDishes`) |
| **Recipe detail** (portions per person, steps, pairings, prep, photo, categorize, fork) | `GET /api/recipes/{id}`, `/portions`, `GET /api/images/{sha}`; push `UpsertRecipe`, `SetRecipePairings`, `SetRecipePrep`; `POST /api/recipes/{id}/pairings/suggest` | Photo upload: `PUT /api/images/{sha}` then push `SetRecipeImage` (exists). Categorize and fork: push |
| Recipe editing | Push `UpsertRecipe` | none |
| **Import** (URL, recipe file, app export) | `POST /api/import/url`, `/api/library/import`, `/api/import/app-export` | none |
| **Review / fix match** | `POST /api/match`, `/api/match/confirm`, `GET /api/foods/search` | **`GET /api/matches/pending`** (wraps `list_pending_matches`; the phone keeps its queue locally) |
| **Kitchen** (inventory by area, levels, use-by, freeze/thaw, photos, put away, discard) | `GET /api/inventory/view`, `/api/areas`, `POST /api/inventory/{id}/adjust|level|move|expiry`, `/api/inventory/purchases`, `/api/inventory/checked`; push `SetInventoryImage`, `UpsertInventoryItem`, `DeleteInventoryItem` | none |
| Storage areas | `GET/POST/PUT/DELETE /api/areas` | none |
| **What can I cook** | `GET /api/cookable` | none |
| **Inbox** (things needing attention) | `GET /api/decisions`, `/api/processes/attention`, `/api/inventory/expiring`, `/api/proposals?status=pending`, pending matches | **`GET /api/inbox`**: one list in the phone's order (`data/Inbox.kt` builds it on the phone) |
| **Batches** (in progress, batch detail, name this) | `GET/POST /api/processes…` | none |
| **Shopping** (by store and section, extras, mark bought, stores, categories) | `GET /api/shopping-list`, `/api/lists/extras`; push `UpsertStore`, `SetDefaultStore`, `RouteFood`, `SetItemCategory`, `UpsertStoreCategory`, … | **Check-offs**: phone-only today. Phase 5 keeps them per browser (`localStorage`) and says so on screen. Sharing them would mean a new synced record and an Android change, so it's out of scope here. |
| Walmart cart links / Kroger cart | `GET /api/carts/walmart`, `/api/kroger/*` | none |
| **Products** (map foods to store products, prices) | `GET /api/products/search`, `/api/foods/unmapped`; push `UpsertProduct`, `DeleteProduct` | none |
| **Proposals** (approve, reject, reopen) | `GET /api/proposals`, `/approve`, `/reject`, `/reopen` | none |
| **History** (undo) | `GET /api/audit`, `POST /api/audit/{id}/undo` | none |
| **Water** screen | Push `AddWater`, `RemoveWater`, `SetWater` | `GET /api/water` (above) |
| **Balancing** | **`GET/POST /api/balancing`** | Gap: wraps `set_balancing` |
| **Drinks** (planned drinks, counts) | `GET /api/drinks`; push `UpsertPlannedDrink`, `DeletePlannedDrink`, `SetDrinkCount` | `GET /api/drinks` (above) |
| **Household settings, Person, Preferences** (members, guests, schedules, targets, dislikes, time zone, auto-approve, homemade beans) | `GET /api/household`; push `UpsertPerson`, `DeletePerson`, `SetSchedule`, `SetDislikes`, `SetTimeZone`, `SetAutoApprove`, `SetHomemadeBeans` | "Work out calories" runs in the app's data layer; phase 7 moves the calculation into core so both clients share it |
| **Devices / pairing another phone** | `GET /api/devices`, `PATCH/DELETE /api/devices/{id}`, `POST /api/pairing` (its QR SVG shows in the browser for a phone to scan) | none |
| **Assistant chat** | `GET /api/assistant`, `POST /api/assistant/turns`, `GET /api/assistant/turns/{id}` | none |
| Barcode lookup | `GET /api/barcode/{code}`, typed by hand (no camera scanning) | none |
| **Sync screen** | Not needed: the web app is always online. A small status line shows "up to date" or the last error. | none |
| Display, appearance, accessibility, colour schemes | Per browser: light/dark from the system, text size, saved in `localStorage` | none |
| Favourites | Phone-only today. Phase 7 shows them per browser, or leaves them out (your call at review) | Sharing them needs a synced record and an Android change |
| Avatars | Synced on the person (section 12): shown everywhere, picked in a person's dialog | Done |
| Set-up wizard, connect to server | Not needed: the household already exists, and signing in replaces "connect" | none |
| Kitchen timers, voice, speak button | Not planned. Timers are possible later. | none |

**Live updates.** The phone pulls the change feed. The web app polls a new
**`GET /api/sync/head?after=<seq>`** every 5 seconds while its tab is visible.
It answers `{ lastSeq, keys }` (the record keys touched since `after`, from the
audit index, which already stores keys) without the change payloads, which can
be thousands of records for one back-fill. The screen refetches only what was
touched.

## 3. Client architecture

| | a) Thin client over REST | b) Full sync client | c) UI code shared with Android |
| --- | --- | --- | --- |
| How it works | Server computes; browser shows and sends actions | Browser loads the snapshot, applies the feed and pushes `Change` batches, like the phone | Compose Multiplatform (Wasm, canvas) reusing the app's composables, *or* a separate TypeScript front end |
| Portions, shopping list | From the server, which has the food database | Needs the USDA database in the browser (SQLite in Wasm) | Same problem as b) unless thin |
| Start-up | Per-screen reads, fast | 32 MB+ snapshot on every load, or an IndexedDB cache to maintain | Wasm build: 8–15 MB download |
| Server API growth | The gaps in section 2 (about 10 routes) | None, except the head poll | Same as a) or b) |
| Sharing with Android | Models and `Change` types if the client is Kotlin | Most of core | Composables in theory, but the Android UI calls Android-only things (`Store`/SQLDelight, Coil, `Context`, navigation) and is laid out for a phone |
| Build | Kotlin/JS: no Node. TypeScript: Node via a Gradle plugin | Kotlin/JS | Wasm: Kotlin only; TS: Node |

**Recommendation: a thin client written in Kotlin/JS with Compose HTML, using
the core module compiled to JavaScript for its types.**

- **Reads come from the server**, per screen, plus the new summary endpoints in
  section 2. This is option a). The server has the food database and already does
  portions, lists and planning for the MCP tools.
- **Writes use the phone's protocol where the phone has no REST route.** The
  browser builds the same `Change` objects from core (type-checked, the same
  serializers) and sends them as one batch to `POST /api/sync/push` with its
  own `deviceId` and `baseSeq`. That reuses the server's conflict handling and
  audit labelling: changes show as made by "Thomas's laptop", not as an
  assistant's. It also means about 40 phone actions need no new REST route. Actions
  that need server computation (cooking, purchases, eaten, portions, plan
  generation, matching, imports) use their REST routes.
- **Why Kotlin/JS, not TypeScript.** The JSON shapes of `Recipe`,
  `PlanEntry`, `Household`, `InventoryItem` and the 57 `Change` kinds come
  straight from core, so they can't drift from what the phone and server use.
  Formatting matches the phone too (`AmountFormat`, `UnitPricing`,
  `StoreCategories`, `Water.format`-style helpers). The build needs no Node.
  A TypeScript client would hand-copy those types and pull Node and npm into the
  Docker build.
- **Why Compose HTML, not Compose for Web (Wasm).** Compose HTML renders real
  DOM: text selection, find-in-page, browser zoom, keyboard focus, screen
  readers and native form controls all work, and the download is a few hundred
  KB. It keeps the Compose state model the Android code uses (`remember`,
  `mutableStateOf`). The Wasm/canvas route draws pixels, is several MB, and the
  phone composables would still need rewriting for desk layouts.
- **Risk.** JetBrains maintains Compose HTML (`org.jetbrains.compose.html:html-core`,
  1.12.2 current and building with Kotlin 2.4.0 here), but it isn't their main
  focus. To limit the exposure, the UI keeps to plain elements and one
  stylesheet. If it were ever dropped, the screens could move to
  `kotlinx.html`/DOM without touching the API layer.

Layout: desktop first. A left navigation rail (Day, Week, Recipes, Shopping,
Kitchen, plus Inbox, Proposals, History and Settings), and two or three panes
where it helps: Week plus Day detail, the recipe list plus the open recipe, Kitchen areas
plus items. Keyboard: `/` to search, arrow keys in lists, Enter to open, Esc to
close. Names match the phone (Day, Week, Recipes, Shopping, Kitchen, Batches,
Inbox, Proposals).

## 4. The build

New Gradle module `:web` (Kotlin Multiplatform, `js(IR)` with an ES-module
executable), and a `js(IR)` target on `:core`.

- `:server:processResources` takes the compiled modules from
  `:web:compileProductionExecutableKotlinJs`, plus `index.html` and `app.css`,
  into `web/` in the server jar, along with a gzip copy of each file. So
  `./gradlew :server:installDist`, the Dockerfile and `batchwise-server.ps1 build`
  build the web app with no other step.
- **No Node in the build.** The Kotlin/JS IR compiler runs in Gradle's JVM.
  No webpack and no npm: the browser loads the ES modules natively. The
  modules aren't minified, and gzip brings 2 MB down to about 300 KB, which is
  fine on a LAN or tailnet.
- **Tests:** `:web:jsNodeTest` and `:core:jsNodeTest` need Node, which the
  Kotlin Gradle plugin downloads into Gradle's cache the first time (about 30 MB, on the PC
  only). `installDist` doesn't run tests, so Docker never fetches Node. I'll
  avoid `browser()` test tasks (they need Chrome) and keep `./gradlew build`
  from running webpack.
- **Docker on the NAS:** the build stage also compiles core and the web module
  for JavaScript and downloads their Maven artifacts (Kotlin JS stdlib, Compose
  runtime, html-core: about 15 MB). On this PC the spike took about 90 seconds
  from cold. Expect roughly 2–4 extra minutes on the NAS's CPU for a cold build, and
  little once Gradle's cache layer is warm. No network access beyond Maven
  Central.
- `core`'s JVM output doesn't change, so the server and the Android app build as
  before. The four core fixes keep identical JVM behaviour, and the core tests
  also run on JS so they keep it that way.

## 5. Serving

- **Path: `/app/`.** It can't collide with `/mcp`, `/api`, `/health`, the
  OAuth paths or `/.well-known/`. `/app` redirects to `/app/`. `/` stays as it is
  (no page).
- Files are served from the jar with Ktor's `staticResources`, the gzip copy when the
  browser accepts it. Any `/app/...` path that isn't a file (`/app/recipes/abc`)
  gets `index.html`, so links and reloads work. The browser uses real paths with
  the History API.
- **Caching:** `index.html` is `no-cache`. The JS and CSS get `no-cache`
  with an ETag, so a rebuilt server is picked up at the next load, and an
  unchanged one answers `304`. Kotlin/JS file names have no content hash, so
  long caching would serve stale code after an update.
- **Headers on `/app/`:** a strict Content-Security-Policy
  (`default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' blob: data:;
  connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'`),
  `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`.
- The `/app/` files need no token; there is no data in them. Everything else
  stays behind the same check as today, and nothing new on `/api` becomes public
  except the browser sign-in route below.

## 6. Signing a browser in

The browser needs a **device token** (admin, `all=direct`), like a paired phone,
so it can approve proposals and undo. Each browser is its own device: it shows in
`token list` and on the devices screen as, say, "Firefox on surface-studio", and
can be revoked alone.

**a) Pair like a phone (recommended).** You get a code and type it into the web
app's sign-in screen, which redeems it.

- Codes come from `batchwise-server pair --browser` (new flag), or from
  **Settings > Devices > Sign in a browser** in an already signed-in browser.
  Unlike the phone's 43-character QR secret, a browser code is short and
  typeable (`K7QD-9XMP`, like the OAuth approval code). It's stored hashed in
  `pairing.json`, works once, expires in 10 minutes, and shares the pairing
  throttle (10 wrong tries a minute).
- A pasted `batchwise://pair?…` link from `batchwise-server pair` works too,
  so a phone's "add another phone" offer can be used without any app change.
- No new public paths. Nothing goes through Funnel.

**Or scan the browser's QR code with a signed-in phone** (chosen at review),
like WhatsApp Web:

1. The sign-in screen calls `POST /api/web/login`. The server keeps a pending
   login (id, a hashed short code, 5 minutes) and sets a short-lived HttpOnly
   `bw_login` cookie holding the login's secret, so only *this* browser can
   collect the result.
2. The browser shows a QR code for
   `batchwise://browser?v=1&url=<server>&id=<login id>&code=<short code>`,
   with the short code printed underneath.
3. The phone scans it and calls `POST /api/web/login/{id}/approve` with its
   own device token, the code, and optionally a profile (default: the phone's own
   `personId`).
4. The browser polls `GET /api/web/login/{id}` every 2 seconds. Once the
   login is approved, the server checks the `bw_login` secret, creates the
   browser's device token, sets `bw_session` and drops the login.

The server and browser side are built in phase 1. The phone side (a "Sign in a
browser" scan action) is an Android change in its own session. Until then, the
same approval works from the CLI with
`batchwise-server pair --approve <code>`.

**b) The OAuth flow with the server's own origin as a PKCE client.** It works,
but the OAuth endpoints are on the public Funnel. Letting them hand out
admin device tokens widens what the internet-facing part can grant. The browser
also lives on three origins (localhost, LAN IP, tailnet:8443), each needing its
own registered redirect. It adds risk and moving parts and gains nothing over a
typed code. **Not recommended.**

(Trusting Tailscale's `Tailscale-User-Login` header was also considered and
dropped: any local process can send that header to `127.0.0.1:8484`.)

### Where the token lives: an HttpOnly cookie

- `POST /api/web/session` (public, throttled) takes the code and a device name,
  creates the device token and sets it as a cookie: `bw_session`, `HttpOnly`,
  `SameSite=Strict`, `Path=/`, `Secure` when the request came over https.
  Page scripts never see the token, so a script injection can't steal it.
- **Why not `localStorage`:** recipe and inventory photos load with
  `<img src="/api/images/…">`, and an `<img>` can't send an `Authorization`
  header. With `localStorage`, every photo in a grid would need a script fetch and a blob
  URL, and an XSS bug could read the token. The cookie avoids both.
- **What the cookie requires**, on `/api` requests that authenticate *by cookie*:
  - **Host check:** the `Host` must be in `BATCHWISE_ALLOWED_HOSTS`, the same
    rule `/mcp` uses, against DNS rebinding.
  - **Origin check:** if `Origin` is present it must equal the request's own
    scheme and host. Any other origin gets `403`.
  - **CSRF:** every request that isn't GET or HEAD must carry `X-BatchWise-Csrf: 1`. A
    cross-site form can't add a custom header, and a cross-site script can't
    either without a CORS preflight, which the server never grants.
    `SameSite=Strict` is the third layer.
- **Bearer tokens are untouched.** A request with an `Authorization` header is
  checked exactly as today, with no Host, Origin or CSRF check, so the phones,
  Claude Code, Claude Duet, Gemini CLI and the MCP connectors see no change.
- **Sign-out** calls `DELETE /api/web/session`. It deletes that device's token
  and clears the cookie. Revoking the browser from `token revoke`, the devices
  screen or a phone signs it out at its next request.
- **XSS hardening anyway:** the CSP above (no inline scripts, no third-party
  scripts or styles, no `eval`), and Compose HTML writes text as DOM text
  nodes, never `innerHTML`. Imported recipe text is never treated as HTML.

## 7. Secure contexts

The app needs no secure-context features: no Web Crypto (the server makes the
codes), no service worker (it's online-only at a desk), and no clipboard
*reads*. Copying a Walmart link uses `navigator.clipboard.writeText` where
available and otherwise selects the text for Ctrl+C. So it works the same on
`http://192.168.86.31:8484/app/`, `http://localhost:8484/app/` and
`https://…:8443/app/`. On plain http the cookie is sent without `Secure`, which
is no worse than the phones' bearer tokens on the same LAN. The sign-in screen
says when the connection is plain http and suggests the tailnet address.

## 8. Where it's reachable

**PC now**

| Address | How |
| --- | --- |
| `http://localhost:8484/app/` | Directly |
| `http://192.168.86.31:8484/app/` | LAN. Add `192.168.86.31` to `BATCHWISE_ALLOWED_HOSTS` (the cookie Host check) |
| `https://surface-studio.tailfdd689.ts.net:8443/app/` | Tailnet only, new serve on 8443 (below) |

The 8443 serve mirrors the NAS layout (checked against `tailscale serve --help`
for CLI 1.104.4):

```powershell
tailscale serve --bg --https=8443 http://127.0.0.1:8484
tailscale serve status
tailscale funnel status
```

`serve status` should show `https://surface-studio.tailfdd689.ts.net:8443
(tailnet only)` next to the existing `:443 (Funnel on)` paths. `funnel status`
should list only the 443 paths. Plain `serve`, without `funnel`, is never
public. The 443 handlers stay exactly as they are; **nothing for the web app is
added to 443.** From outside the tailnet,
`https://surface-studio.tailfdd689.ts.net/app/` must answer 404.

**NAS after the move**

- `https://batchwise.tailfdd689.ts.net:8443/app/`. The 8443 handler already
  proxies `/` to `http://127.0.0.1:8484`, so **`serve.json` needs no change**,
  and nothing in this plan needs a 443 handler.
- `BATCHWISE_ALLOWED_HOSTS=batchwise.tailfdd689.ts.net` already covers it (the
  Host check ignores the port).
- With `BATCHWISE_HOST=127.0.0.1`, the NAS server isn't on the LAN, so the web
  app is tailnet-only there. It needs nothing from the PC.
- To check in phase 1: whether Tailscale serve sends `X-Forwarded-Proto: https`
  to the server, which decides the cookie's `Secure` flag. If it doesn't, the
  server treats a Host listed in `BATCHWISE_PUBLIC_URL` or
  `BATCHWISE_OAUTH_BASE_URL` with https as secure.

## 9. Phases

Each phase ends with a commit, `./gradlew :server:test :web:jsNodeTest
:core:allTests` results, doc updates, and the build-and-restart commands. Then I stop
for you to try it.

1. **Serving and sign-in.** Core JS target (with the four fixes and the core
   tests on JS), the `:web` module wired into `:server:installDist`, static
   serving at `/app/` with the SPA fallback and headers, cookie sessions with the Host,
   Origin and CSRF checks, `pair --browser` and "Sign in a browser", the sign-in
   screen, a household overview (members, recipe count, today's meals, pending
   proposals) and sign-out that revokes the token. `/api/sync/head` for live
   updates. *Try:* sign in on localhost and tailnet:8443, see the browser in
   `token list`, sign out and see it gone, confirm 443 still serves only
   `/mcp` and OAuth.
2. **Meal plan.** Week grid and Day detail side by side, portions per person
   (`/api/day`), add from recipes, move by drag or keyboard, remove, mark eaten,
   set portion, swap a chunk, create plan. *Try:* plan a week at the desk and
   see it on the phone after it syncs.
3. **Recipes.** Browse and search with paging (`/api/recipes/summaries`),
   detail with per-person portions and photos, edit, categorize, fork, import
   from a URL or file, review and fix matches. *Try:* import a recipe URL, fix
   its matches, plan it.
4. **Kitchen.** Areas, items, levels, use-by, freeze/thaw, photos (upload
   too), purchases, what can I cook, batches in progress. *Try:* put away a
   shop and see counts change on the phone.
5. **Shopping.** List by store and section, extras, check-offs (per browser),
   stores and categories, products and prices, Walmart links, Kroger cart.
6. **Proposals and history.** Approve, reject, reopen, undo, with the change
   details. An Inbox view with a badge in the rail. *Try:* let an agent propose
   something and approve it at the desk.
7. **The rest.** Water, drinks, balancing, household members and
   preferences (with "work out calories" moved to core), devices and pairing a
   phone from the browser's QR, assistant chat, barcode by hand.

## 10. Tests

- **Server (Ktor test host):** `/app/` files served without a token, with CSP
  and gzip; the SPA fallback; `/api` still `401` without a token; sign-in with a
  browser code (single use, throttled, expired); the cookie works on `/api` and
  for `<img>` photo loads; a foreign `Origin`, a foreign `Host` and a missing
  CSRF header are each refused for cookie requests; old `bw_` bearer tokens
  still work on `/api` and `/mcp` with any Host; sign-out revokes; each new
  endpoint.
- **Web (`:web:jsNodeTest`):** the API layer against a fake transport (paths,
  bodies, CSRF header, error mapping), the change-batch builder, and the state
  logic of each phase's main flows (screens are thin over that state).
- **Core (`:core:jsNodeTest`):** the existing common tests, now also on JS.

## 11. Decisions (reviewed 2026-11-01)

1. **Kotlin/JS with Compose HTML**, as recommended. The aim is a
   Jellyfin-style experience: the server is always running at its own address, and
   any device opens it straight away. So `/` on the server redirects to `/app/`,
   and `https://surface-studio.tailfdd689.ts.net:8443` (later
   `https://batchwise.tailfdd689.ts.net:8443`) is the address to bookmark. Port 443
   doesn't forward `/`, so the redirect is never public.
2. **Two ways to sign a browser in** (section 6): a typed code from
   `batchwise-server pair --browser`, or **a QR code the browser shows that an
   already signed-in phone scans**. Signing in through a phone links the browser to
   the household *and* to that phone's profile (its `personId`) by default.
3. **Favourites and avatars follow the profile.** They're on when the browser
   is signed in as a household member with a profile, and off when it's only
   authorised for the household. That makes them per-person synced data, not
   per-device data (section 12). Avatars later became household-wide, shown in
   every session (section 12).
4. **Shopping:** one shared household list, plus optional private lists for
   individual profiles (section 12). The Android side of that is its own piece
   of work, in separate sessions.
5. Phase order as written.
6. **Visual consistency with the phone** (section 13).

## 12. Profiles, and data that moves from the phone to the server

Today a device token can carry a `personId` (a phone paired from a household
invite knows who "me" is). That's the seed of profiles. This plan prepares for
**members with a profile** and **members without one**, without building
accounts yet:

- **Session identity.** Every browser session is either *household* (no
  `personId`) or *profile* (a `personId`). `GET /api/web/me` reports which. The
  UI shows "Signed in as Thomas" or "Household", and only shows per-person
  features (favourites, avatar, my list) for a profile session. A code from
  `pair --browser --person Thomas` makes a profile session. One from
  `pair --browser` alone makes a household session.
- **Per-person data on the server.** Favourites become fields synced per
  person (a new `Change` kind such as `set_favorite`, keyed `person:<id>`), so
  the phone and the browser of the same person agree. The phone keeps its local
  copies as a cache and migrates them up once.
- **Avatars are synced (done).** They turned out to be household-wide rather
  than per-profile: anyone editing a person can pick their emoji, as with the
  rest of the person. The pick is `Person.avatar` (left out of the JSON while
  null, so older apps see no change), saved with `Change.UpsertPerson`, and
  everyone without one shows `Avatars.default`. The phone reads the pick, falls
  back to its old local `avatar` table and then the default, and once moves its
  local picks onto their people (after a sync, so each person is saved from the
  household as it is). The browser shows `Avatars.of` everywhere and offers the
  picker in the person dialog, for household and profile sessions alike.
- **Shopping lists.** The household list is the one that's shared: check-offs
  become synced records (`set_list_check` keyed by list and item) instead of
  `Store.setChecked`'s phone-only rows. A **private list** is the same shape
  with an `ownerPersonId`: extras and check-offs with an owner only show for
  that person's sessions. Server routes take an optional `list=household|mine`.
- **Order of work.** The Android changes (pushing check-offs and favourites,
  and showing private lists) go in separate sessions with their own
  branches. The web app shows each feature once its server side exists. Until
  then, check-offs are kept per browser and say so on screen. Accounts with
  their own sign-in, and members without profiles, are prepared for (the
  `personId` on sessions, profile-scoped routes) but not built here.

## 13. Visual consistency with the phone

The web app uses the phone's theme as its source:

- **Colours** from `ui/theme/Color.kt` and `Theme.kt` (`BrandLight`,
  `BrandDark`: herb green primary `#1F8A4C`/`#8ED8A6`, sage secondary, citrus
  tertiary, surfaces `#F7FBF6`/`#101511`) as CSS custom properties with Material
  3 role names (`--primary`, `--on-primary`, `--primary-container`,
  `--surface`, …). Light or dark follows the system, as on the phone.
- **Shapes and type:** corner radii 12/16/24/28 px (small to extra-large),
  semi-bold headline and title styles, Material 3 type scale in the system
  font (Roboto where installed).
- **Components** drawn to match Material 3: cards, filled and tonal buttons,
  chips and the navigation rail. Names and order match the bottom bar: Day,
  Week, Recipes, Shopping, Kitchen.
- **Icons:** the Material Symbols *outlined* set the phone uses, shipped as
  SVG files in the jar (Apache 2.0). No web font and nothing from a CDN.
