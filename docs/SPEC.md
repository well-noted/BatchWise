# BatchWise — Product & Architecture Spec

Status: draft v0.1 (pre-implementation). This is the working agreement for what
we're building and why. Decisions marked **[open]** still need an answer.

## 1. What BatchWise is

An Android meal-prep planner, built around three ideas that meal-prep apps
usually get wrong:

1. **Recipes are adaptable, not static.** Portions, macro balance and
   ingredients adapt per person, per diet, per day. The app doesn't keep
   separate copies of a recipe for each diet.
2. **The app works for you, not the other way round.** No forced sign-in. Any
   date range, including past days, can go on a shopping list. Days aren't
   locked into "3 meals + 1 snack".
3. **Agents are first-class collaborators.** Through an optional server, AI
   agents (via MCP or REST) can plan weeks, manage inventory, fork recipes, log
   swaps ("I'm having McDonald's for lunch") and fill carts. They act directly
   or as proposals, whichever the user chooses.

It starts as a private app for one household (Thomas and Ande). It's designed
from day one to become a public open-source tool, so **no third-party recipe
data ships with the app**. Users import their own.

## 2. Guiding principles

- **Standalone first.** The Android app is fully functional with no server and
  no account. The server is opt-in and only needed for multi-device sync and
  agent access.
- **Never block the user.** No sign-in walls, no "you can't do that for a past
  date", no paywalled diet filters. Every automated decision can be overridden.
- **One source of truth for the math.** Scaling, nutrition, unit conversion and
  list building live in one shared Kotlin module that both the app and the
  server use. An agent and the phone always get identical numbers.
- **Self-host friendly.** The server is a single multi-arch Docker image
  (amd64 + arm64). It stores data in SQLite by default (Postgres optional) and
  works on a NAS, a Raspberry Pi, a VPS, over Tailscale, behind a reverse
  proxy, or LAN-only.
- **Bring your own intelligence.** The app has no built-in AI. Intelligence
  comes from external agents (MCP/REST), a user-supplied LLM API key (Anthropic,
  OpenAI-compatible, including a local Ollama), or an on-device model where the
  phone supports one. Everything works with AI turned off; AI only makes it
  faster.

## 3. Feature spec

### 3.1 People, households, guests

- **Household members**: name, sex, age, height, weight, activity level, goal
  (cut, maintain, bulk, or a custom kcal value), macro profile, diets,
  allergens, eating-schedule template.
- **No accounts for people.** Accounts (if any) are for devices pairing to a
  server, not for people. Ande does not need a login to have a profile.
- **Quick-add guest**: sex, height and weight (age and activity optional with
  sensible defaults) give an estimated TDEE (Mifflin–St Jeor × activity) and a
  default macro profile. One tap adds them to a meal. Guests can optionally be
  saved as **friends** for reuse ("Ian", "Mom").
- Explicit kcal override for anyone who knows their number.
- **Travel mode**: a switch on each member's own profile. On, they plan, shop and
  cook apart from the household (the household carries on without them, and
  nobody else's settings change). Members who are travelling can travel
  together as one party, and each party has its own plan, shopping list, hand-added
  items and store-cart record, which ignore what is in the home kitchen (and never
  put anything into it). Guests join a party generically ("Guest A",
  standard 2000 kcal) or by name (calories from sex, height and weight, plus
  allergies and diets), and named guests are kept as friends for the next trip.

### 3.2 Macro profiles

- Presets: balanced, high-protein, lower-carb, keto, endurance and similar,
  expressed as P/C/F energy percentages (one app's export uses names like
  `p40-c30-f30`, and we can import those names as presets).
- Custom profiles in **percent or grams**, with optional constraints:
  protein floor (g/kg bodyweight), fiber minimum, sodium cap, net vs total
  carbs.
- Per-person, with optional per-day-type override (training day vs rest day).

### 3.3 Flexible eating days (replaces the fixed 3+1 model)

- A day is an ordered list of **eating occasions**, each with a label and a
  share of the day's calories. There are no fixed slots.
- **Day templates**: "Standard (3 meals + 1 snack)", "3 + 2 snacks",
  "16:8 (2 meals)", "OMAD", "Fast day (0 kcal or a 25% day)", "Feast day (×1.3)",
  plus user-defined ones. Templates can be assigned to weekdays or to individual
  dates, and occasions can be dragged in or out of any single day.
- **Per-person attendance.** Each occasion lists who's eating. Ande can skip
  breakfast while Thomas has two snacks.
- **Calorie carry-over (compensation).** If a day runs over or under (planned or
  logged), later days adjust. This is on by default. Advanced settings cover:
  - off / rolling / weekly budget
  - spread over the next N days, or until the end of the week
  - per-day cap (e.g. never adjust a day more than ±15%)
  - what counts: planned only, or logged intake when tracking is on

### 3.4 Recipes

- Stored as **structured data**:
  - Ingredients reference canonical **Foods** (§4), with quantity, unit, prep
    note, **role** and scaling bounds.
  - Steps carry optional annotations: which ingredients they use, active vs
    passive time, equipment (oven, stovetop, microwave, blender), temperature,
    and whether a step can be done ahead.
- **Roles** drive macro balancing: `protein`, `carb`, `fat`, `veg`
  (free-ish volume), `flavor` (spices, sauces; scales with the whole dish),
  and `fixed` (e.g. "1 tortilla"; scales only in whole units).
- **Versioned forks.** Any change by the user or an agent can be saved as a
  fork ("Chili — Ande's lower-carb") that keeps a `parent` link. Forks can be
  diffed against their parent and merged back.
- **Storage metadata**: freezable, fridge life (days), freezer life, reheat
  instructions, thaw time. These feed leftovers and notifications.
- **Nutrition is computed** from Foods × quantities, never typed in by hand. An
  imported recipe can keep its declared nutrition as a reference, and the app
  flags it when computed and declared values disagree by more than a threshold.

### 3.5 Portioning & macro balancing (the core engine)

For each person at each occasion, we know a **target**: kcal plus P/C/F grams.

1. **Whole-recipe scaling** (always available): multiply the person's portion
   so kcal hits the target. The macro split stays the recipe's own.
2. **Component balancing** (when ingredients have roles): solve for per-role
   multipliers that minimise weighted error against the person's P/C/F target,
   subject to each role's bounds (e.g. protein 0.6×–2.0× of base, flavor locked
   to the overall scale). This is a tiny bounded least-squares problem
   (≤6 variables, 3–4 targets), solved deterministically in `core`.
3. **Smart rounding**: round each ingredient by type (whole eggs, ½ tortillas,
   5 g for meats, ¼ tsp spices, "to taste" untouched), then recompute and show
   the residual error. **Precise mode** shows raw grams with no rounding.
4. **Batch roll-up**: per-person portions sum to batch quantities, and the
   container plan lists each person's portions ("Ande: 3 × 412 g").

Component balancing breaks down when one batch serves people with very
different splits, since there's a single pot of chili. We handle it in tiers:

- **Separable components** (e.g. rice cooked separately) are portioned per
  person.
- **Inseparable dishes** are balanced to a compromise, and each person's
  container gets a different ratio of components where possible.
- When neither is possible, we show each person's residual error honestly.

Another app's export confirms this approach is right. Its `macro_variants` keep
calories constant while shifting P/C/F, which is component-level balancing.

### 3.6 Diets, allergens & substitutions

- Diets (vegetarian, vegan, pescatarian, dairy-free, gluten-free, low-FODMAP,
  halal, kosher, custom) and allergens (top-9 plus custom) are tags on Foods
  and preferences on People.
- **Diets transform recipes instead of hiding them.** When an attendee is
  dairy-free, the app applies substitution rules (Greek yogurt → coconut yogurt)
  and **re-runs macro balancing**, because the substitute's macros differ.
  There's no separate pre-baked variant of each recipe per diet.
- Flags show dynamically on the recipe card, on plan entries (per attendee), and
  on shopping-list items.
- **Mixed-restriction batches.** The defaults are below, and each one is a
  setting the user can change (`MixedBatchSettings` in `:core`):
  - Allergies change the whole shared batch.
  - Preference diets ask each time: change the whole batch or split it.
- **Substitutions** are first-class records: from-food → to-food, ratio,
  context (baking vs savory), which diets they satisfy, and notes.
- **Substitution feedback**: after cooking, a one-tap rating ("worked / meh /
  didn't work" plus a note) from users and agents. Ratings rank future
  suggestions and are visible to agents through MCP.

### 3.7 Planner

- Week, day and list views. Drag recipes into occasions. Assign attendees.
- A plan entry's source can be: cook fresh, leftover from batch X, freezer
  portion, eat out / external food, or skip.
- **Swaps**: replace an entry with an external meal ("McDonald's: McDouble +
  medium fries"). Nutrition comes from the food database, a quick estimate, or
  the agent. If compensation is on, later days rebalance.
- Planning considers inventory and expiry. "Use it up" suggestions favour
  recipes that consume soon-to-expire items. Substitutions can slot an on-hand
  item into a recipe when appropriate (spinach → kale), and the change is
  labelled as such.

### 3.8 Batch cook mode

1. Select several recipes and a session date.
2. **Merged ingredient view** shows a per-recipe tab and a combined tab (all
   onions summed), scaled to the whole household's portions.
3. **Merged instructions**: steps are re-ordered with a simple resource-aware
   scheduler:
   - Grouped mise en place (chop all onions at once, labelled by recipe).
   - Longest passive steps (oven, slow cooker, soaking) start first.
   - Active stovetop work fills the gaps.
   - Equipment conflicts are respected (one oven at a given temperature, N
     burners).
   - Portioning and packing come last.
4. Running timers, step checkoff, and the screen kept awake.
5. Completing the session moves ingredients out of inventory (with undo) and
   puts the containers into inventory as leftovers or freezer portions, with
   use-by dates.

Steps imported from another app or the web are plain text. Annotations come from a
heuristic parser (durations, in digits or words like "an hour" or "two to
three minutes", "oven", "microwave", temperatures). Where that
misses, an agent or LLM can annotate them. Annotated steps are saved on the
recipe so the work is done once.

### 3.9 Inventory, leftovers, freezer

- Items: Food, a count of whole units ("2 cans", "1 box") or a measured
  amount, a level for partly used things (in stock, opened, low, out), the
  size of one unit, location (fridge / freezer / pantry / other), the dates
  the app stamps (added, opened, moved), an optional given expiry, and for
  leftovers the recipe, whose portions they are and their weight.
- No weighing and no typing dates. Use-by dates are estimates from the kind
  of food and where it's kept; a printed or corrected date wins. Items going
  off are flagged.
- Input paths: manual, barcode (Open Food Facts lookup), receipt photo (OCR +
  LLM when available), agent ("I just bought…"), and auto-import of delivered
  store orders where a provider allows it.
- Cooking is an event: it deducts what the recipes used, marks the planned
  meals cooked and boxes portions for later days as leftovers (freezer when
  they'd outlast the fridge). Everything can be undone. Nothing else is ever
  assumed used; a short periodic check asks instead.
- Leftovers and freezer portions are inventory items linked to the recipe and
  portion size, so the planner can schedule them.
- "What can I cook" is worked out live: ready, almost (one or two things
  missing) or not, with staples never blocking.
- These lessons come from Ian's meal-planner spec: simple counts with
  opened/low/out states, estimated shelf life, cooking as an event, staples,
  and ready/almost cookability. Server details are in docs/SERVER.md
  (Inventory).

#### Things in progress (design note)

Kombucha, sauerkraut and kimchi, hot sauce, yogurt, sprouts, cures and a
sourdough starter are all the same shape: something the household is making
that sits somewhere for days or weeks, moves through stages, wants looking at
on a schedule, and either ends up as food or is kept going.

- **It's an inventory item with a `process`**, not a parallel system. The
  batch is in the inventory from the day it's started (where it sits, how
  much, what jar), and finishing it is a change of state on the same item:
  it becomes ordinary stock in the fridge, dated that day, with a use-by
  estimated from the process's keeping days. Shelf life, shopping, cooking
  and the inventory check then treat it like anything else. While it's
  being made it has no use-by and isn't stock, so nothing cooks with an
  unfinished sauerkraut or asks whether it's gone off. A stage with no end
  (a starter kept on the counter or in the fridge) is "ongoing": usable,
  and still fed on its schedule.
- **`Process`** carries the kind, start date, the stages (each a name, a
  `minDays`–`maxDays` range, where it sits, an optional check cadence, an
  optional feeding cadence, and what moving on means), the current stage and
  when it began, the next action and its date, a log of checks, feedings,
  notes and stage moves (with optional pH and taste), and an optional vessel
  and notes. The next action is worked out from the stage whenever a process
  change runs (feed on cadence; check from the check day, then every few
  days; move on at the shortest time, or at the longest when tasting decides),
  and a check can set it ("taste again in two days").
- **Changes**, each undoable and keyed `inventory:<id>`: `start_process`,
  `log_process` (check, feed or note), `advance_process` (to a given stage,
  so going back and forth, like a starter between counter and fridge, is the
  same change and a repeat is harmless), `finish_process` and
  `discard_process`. Logs, stage moves and finishing are mergeable, like
  inventory counts. The sync feed carries them as whole items, so app
  versions that predate them see an ordinary item.
- **Recipes stay light**: an optional `process` (a template id, or a kind
  and stages) says that making the recipe starts a batch. Starting from a
  recipe takes its ingredients out of the inventory, like cooking.
- **Few presets**: kombucha (first and second ferment), sauerkraut and a
  sourdough starter are built in. Anything else is a kind and its stages,
  given once on the recipe or when starting. Durations are whole days;
  sub-day steps (yogurt's incubation, rinsing sprouts twice a day) are a
  one-day stage with instructions.
- **Attention** is a query, not stored state: batches whose next action is
  due (a ferment to taste, a starter to feed, a batch ready to bottle) or
  that are past their longest time.

### 3.10 Shopping lists

- Built from **any date range**, including past days, from any selection of
  plan entries, or by hand. Hand-added items are always allowed.
- Subtracts inventory, with a toggle to ignore inventory for this list.
- **Package rounding**: each Food maps to a preferred product per store
  (size, price, SKU). The list shows "need 1.6 lb → buy 2 lb pack".
- **Multiple stores.** Routing rules assign Foods to stores (gochujang → H Mart,
  everything else → Walmart). The list groups by store, then by aisle/section.
  Long-press moves an item to another store, with an option to remember the
  move as a rule.
- Live checkoff, synced between phones when a server is configured.
- **Exports**: plain text and Markdown via the share sheet, CSV, JSON, PDF.
  Later: Todoist (API), Google Keep (share intent), AnyList (no public API,
  best-effort).
- **Carts** (pluggable `CartProvider` interface):

  | Provider | How it works |
  | --- | --- |
  | **Walmart (first, in M1)** | An add-to-cart **deep link** (`…/addToCart?items=ID\|QTY,…`). You finish checkout in the Walmart app. No consumer cart API exists. Products are mapped by pasting a Walmart product link, or an agent finds them. Walmart.io affiliate search and prices come later, if approved. |
  | Kroger family (incl. Fry's) | Real OAuth cart API. |
  | Instacart | Shoppable-list link via their developer platform (needs approval). |
  | Others | Contributed providers. |

- **Deals** (pluggable `DealsProvider`): store-API promotions where available
  (Kroger exposes promo pricing). Agents can also research local deals and
  attach them to list items through MCP. Deals can bias the planner when the
  user opts in.

### 3.11 Tracking (optional, "disappears when off")

- Off by default. When off, no logging UI appears anywhere.
- When on: one-tap "ate as planned", partial or skipped, and external foods.
  Logged intake feeds compensation.
- Agents can log on the user's behalf through MCP even when the user never
  opens the logging UI. The swap example in §3.7 works either way.

### 3.12 Notifications (local, no server needed)

- Prep-day reminder (day before and morning of, with the shopping list status).
- Thaw reminder: a freezer portion or frozen ingredient planned for tomorrow
  means "move X to the fridge tonight", timed by the food's thaw time
  (`ThawPlan.forRange` in core: each step's `moveBy` is when to remind).
- Expiring items, with use-it-up suggestions.
- Optional: shopping-list-not-done-before-prep-day.

## 4. Data model (core entities)

```
Food            id, name, aliases[], nutrition_per_100g{kcal,p,c_total,c_net,fiber,fat,sugar,sodium,...},
                density_g_per_ml?, unit_weights{item: g, clove: g, ...}, diets[], allergens[],
                default_role, store_section, fridge_days?, freezer_days?, thaw_hours?,
                source{usda_fdc_id | off_barcode | user}
Recipe          id, version, parent_id?, title, intro, source{type,url,importer}, base_yield,
                tags[], storage{freezable,fridge_days,freezer_days,reheat}, image_ref?,
                process?{template? | kind, stages[]}
RecipeIngredient recipe_id, food_id, qty?, unit?, prep?, role, bounds{min,max}, optional, group
Step            recipe_id, order, text, uses[ingredient refs], active_min?, passive_min?,
                equipment[], temp?, make_ahead
Substitution    id, from_food, to_food, ratio, context, satisfies_diets[], notes
SubFeedback     substitution_id, recipe_id?, by{person|agent}, rating, note, at
Person          id, kind{member|friend|guest}, body{sex,age,height,weight,activity}, goal,
                kcal_override?, macro_profile_id, diets[], allergens[], schedule_template_id
MacroProfile    id, name, mode{pct|grams}, p, c, f, constraints{...}
DayTemplate     id, name, kcal_multiplier, occasions[{label, kcal_share}]
PlanEntry       id, date, occasion, source{recipe_version|leftover|freezer|external|skip},
                attendees[{person_id, portion_solution}], cook_session_id?
CookSession     id, date, recipes[], schedule, status
InventoryItem   id, food_id | leftover{recipe_version, portion}, qty, unit, location,
                dates{purchased,opened,expires}, origin, process?
Process         kind, started, stages[{name, min_days, max_days?, location?, check_every?,
                feed_every?, action?}], stage, stage_started, next{step, action, on},
                log[{on, check|feed|stage|note, notes?, ph?, taste?}], vessel?, notes?,
                template?, recipe?, keep_days?, finished?
Store           id, name, provider?, sections[]
ProductMap      food_id, store_id, sku?, name, package_qty, package_unit, price?
RoutingRule     food_id | tag → store_id
ShoppingList    id, range?, entries[], items[{food_id|text, qty, unit, store_id, section, checked}]
LogEntry        id, person_id, date, occasion?, plan_entry_id? | external{name, nutrition}, portion
Agent           id, name, token_hash, scopes{plan,recipes,inventory,lists,log,carts: none|propose|direct}
Proposal        id, agent_id, change_set, status, created_at
AuditEvent      id, actor{device|agent}, entity, before, after, at
```

Units: everything is stored in grams or millilitres internally. Display units
are US or metric (user setting), with a per-ingredient override. Conversions
between volume and weight use each Food's density or unit weights.

## 5. Architecture

```
┌─────────────── Android app (Kotlin, Jetpack Compose) ───────────────┐
│ UI ─ ViewModels ─ Repositories ─ SQLDelight (SQLite, local-first)   │
│                     │                                               │
│                  :core (shared)  ◄── scaling, nutrition, units,     │
│                     │                planning, list builder,        │
│                     │                importers, scheduler           │
│  WorkManager (notifications)   LLM provider (optional: API key /    │
│                                on-device)                           │
└──────────────┬──────────────────────────────────────────────────────┘
               │ optional: sync over HTTPS (LAN / Tailscale / reverse proxy)
┌──────────────▼──────────── BatchWise Server (Ktor, Docker) ──────────┐
│ Sync API ─ REST API ─ MCP (Streamable HTTP) ─ Proposals/Audit        │
│                  :core (same module)                                 │
│ SQLite (default) / Postgres     Cart & deals providers (server-side) │
└──────────────▲───────────────────────────────────────────────────────┘
               │ MCP / REST
        Agents (Claude Desktop/Code/mobile, n8n, Home Assistant, ...)
```

- **Language**: Kotlin everywhere. `:core` is a Kotlin Multiplatform module
  (JVM + Android targets), with pure functions and no I/O in the engines.
- **Persistence**: SQLDelight on both sides, so the schema is shared.
- **Sync**: local-first. Every row carries a hybrid logical clock (HLC)
  timestamp and an origin device. A change log syncs incrementally, with
  last-writer-wins per field. Shopping-list checkoffs and inventory quantities
  use operation-based merges (deltas, not overwrites) so two phones never lose
  updates.
- **Pairing**: the server shows a QR code, the app scans it, and the device gets
  a long-lived token. **No repeated sign-in, ever.** Tokens can be revoked from
  either side.
- **Agent access**:
  - Agents get their own tokens, created in the app or the server UI, with
    per-domain scopes: `none`, `propose`, `direct`.
  - `propose` writes create a Proposal that the user approves or rejects in the
    app, with a diff view.
  - Every write, human or agent, emits an AuditEvent and can be undone.
  - OAuth 2.1 for remote MCP clients that require it comes later. Bearer
    tokens are enough on a tailnet.
- **MCP server**: the official Kotlin MCP SDK over Streamable HTTP, mounted on
  the same Ktor app. Tools are thin wrappers over the REST services, so the two
  stay in lock-step.
- **Agents without a server**: not supported in v1. An on-phone MCP endpoint
  isn't reliable while Android suspends apps. Users who want agents run the
  server. The in-app LLM provider covers "smart" features without one.

### 5.1 Initial MCP tool surface

| Area | Tools |
| --- | --- |
| Household | `get_household`, `get_targets(person, date)`, `add_guest` |
| Recipes | `search_recipes`, `get_recipe(id, scaled_for?)`, `create_recipe`, `fork_recipe`, `annotate_steps`, `import_recipe_url` |
| Planning | `get_plan(range)`, `set_plan_entry`, `swap_meal`, `suggest_week(constraints)` (returns a proposal) |
| Inventory | `get_inventory`, `adjust_inventory`, `set_inventory_level`, `move_inventory`, `add_purchase`, `expiring_soon`, `inventory_check`, `what_can_i_cook`, `record_cooking` |
| Substitutions | `suggest_substitution`, `record_substitution_feedback` |
| Lists & carts | `build_shopping_list(range)`, `get_list`, `move_item_store`, `export_list(format)`, `push_to_cart(provider)` |
| Tracking | `log_food`, `get_log(range)` |
| Meta | `list_proposals`, `get_audit(range)` |

Resources: the household profile, macro targets, and the food database lookup.

### 5.2 Deployment targets

- `docker run` or `docker compose` with a single volume. Multi-arch image
  (Synology, QNAP, Unraid, TrueNAS, Raspberry Pi).
- Configured by environment variables: bind address, base URL, DB URL, provider
  API keys.
- Docs for Tailscale (including `tailscale serve` for HTTPS), Caddy/Traefik
  reverse proxy, and LAN-only setups.
- Backups: copy the SQLite file, or use the built-in export (BatchWise JSON).

## 6. Import

- **BatchWise JSON**: our documented, versioned interchange format, used for
  export and backup.
- **schema.org/Recipe (JSON-LD/microdata)**: URL import from most recipe sites.
  When a page has no structured data, we fall back to an LLM parse if a provider
  is configured, otherwise to manual cleanup.
- **Another app's export**: a streaming, fault-tolerant importer (see
  `docs/APP_EXPORT_NOTES.md`). It runs on the user's device or server against
  their own files. Nothing from that app is ever committed to this repo.
- Later: Paprika, Mealie, Tandoor, Cooklang, CSV.
- The **ingredient matcher** maps free-text ingredients to Foods (USDA FDC plus
  Open Food Facts plus user foods). It asks the user only when unsure and
  remembers each choice.
- Import review screen: unmatched ingredients, nutrition mismatches, and
  suggested roles, all fixable in bulk.

## 7. Nutrition data

- **USDA FoodData Central** (public domain), Foundation and SR Legacy subsets,
  bundled as a compact SQLite asset.
- **Open Food Facts** (ODbL) for barcodes and branded products. Fetched on
  demand, not bundled.
- User-defined foods and per-food overrides.

## 8. Licensing & content

- Code: **AGPL-3.0** for the whole repo (keeps hosted forks open). Revisit
  before the public release if app-store distribution needs something more
  permissive.
- No third-party recipe text, photos or datasets in the repo, fixtures,
  screenshots or releases. Test fixtures are recipes we write ourselves.
- Substitution rules mined from a user's own imported data stay in that user's
  database. The shipped substitution set is hand-curated.

## 9. Roadmap

| Milestone | Scope |
| --- | --- |
| **M0 — Foundations** | Repo, Gradle multi-module, CI. `:core` models, unit conversion, USDA asset builder, scaling and balancing engine with thorough tests. |
| **M1 — Standalone app MVP** | People, friends and guests. Macro profiles. Day templates and compensation. Recipe library and forks. Importers (another app's export, URL, BatchWise JSON). Planner. Scaled recipe view. Shopping lists (any range, multi-store, exports). **Walmart cart link and product mapping.** |
| **M2 — Kitchen** | Batch cook mode and scheduler. Inventory, leftovers and freezer. Substitutions and feedback. Notifications. |
| **M3 — Server & agents** | Docker server, REST, MCP, scopes, proposals, audit, undo and the sync protocol (**server side done**; see docs/SYNC.md). QR pairing is done too. Still to come: the app's sync client. |
| **M4 — Commerce** | Walmart.io product search and prices. Kroger cart, Instacart, deals, package rounding from live products. Receipt import. |
| **M5 — Public release** | Onboarding, docs, F-Droid / Play builds, contributor guide. |

## 10. Open questions

1. **Store orders into inventory.** Inventory is settled (§3.9); importing
   delivered orders from a provider is still open.
2. **Walmart link format.** It's documented only by community reports. Verify
   it on Thomas's phone: whether quantities are respected, whether the existing
   cart is kept, and the item limit per link.
3. **Yield inference for another app's export.** That app scales each batch to the user's calories
   (Thomas: 2,200 kcal/day), and the export reports servings as 1. The
   importer currently guesses servings as batch kcal ÷ (2,200 × 0.30) and flags
   the recipe for confirmation. Check this against a few recipes whose
   container counts are known.
4. **Display units.** US-first with a metric toggle (assumed).
