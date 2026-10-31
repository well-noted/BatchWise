# Inventory and shopping review

Review of how BatchWise classifies, dates, categorises, shops for and pictures what is in the kitchen. Read-only: nothing here changed the household's data, and the only code change is this file.

**Evidence.** The repo has no seed household, so the fixture is the live household, read through the `batchwise` MCP (`get_inventory`, `list_stores`, `list_unmapped_foods`, `list_extra_items`, `search_products`) on 2026-10-30: 43 inventory items, 4 stores, 6 extra list items. Rules were read in `core/` (`ShelfLife.kt`, `InventoryMatching.kt`, `IngredientMatcher.kt`, `Purchases.kt`, `ShoppingList.kt`, `UsdaFoods.kt`) and the phone screen in `app-android/.../ui/KitchenScreen.kt`. Nothing was run or compiled.

**About the shelf-life numbers.** The code's own comment says its days are "cautious round figures from common food-safety guidance". The corrections below are of three kinds, marked in the tables: **FK** (in line with USDA FoodKeeper / FSIS guidance as I remember it, to be checked against the FoodKeeper data download before coding), **J** (judgment, because no single guidance applies), **Q** (a quality rather than a safety limit). I could not open the FoodKeeper source from this session, so no value here is quoted from it. Treat every figure as a starting point for the implementer to verify.

---

## 1. Top findings (ranked)

1. **The server's "today" is UTC, not the household's day.** `BatchWiseService.today()` is `LocalDate.now(Clock.systemUTC())` (`BatchWiseService.kt:352,364`). Live items are dated 2026-10-31 (salmon `added`, wings `storedOn`) and every `daysLeft` was computed against 10-31 while the household's date was 10-30. After about 8 pm local time, everything bought or moved gets tomorrow's date and every use-by reads a day short or long. `web/Api.kt:848` uses the JVM default zone instead, so the two disagree.
2. **Name words beat what the item is.** `ShelfLife.RULES` is first-match-wins on whole words, and ingredient or modifier words hit early rules: *Bread flour* → bread (5 days), *Tassos garlic and jalapeno olives* → "potatoes, onions and roots" (garlic), *Minced garlic in water* → roots, *Baby carrots* → generic vegetables (7 days), *Kimchi* → vegetables (7 days).
3. **USDA "Baked Products" is read as bread.** The `GROUPS` fallback maps that whole USDA group to BREAD, and it holds leavening agents. Live: *Active dry yeast* and *Baking powder* both read "bread and tortillas", pantry, **5 days**. Real figures are in months to years (FK for sealed yeast; J for baking powder).
4. **`canFreeze` is true for almost everything.** `itemStatus` sets it whenever the kind has any freezer days (`Inventory.kt:~105`), with no notion of freezing well. Live: eggs in shell, sour cream, flour, yeast, baking powder, raw mushrooms, oat milk, raw carrots all say `canFreeze: true`, so `expiring_soon` freeze suggestions will recommend freezing them.
5. **"Opened" without an opened date does nothing.** The opened cap is only applied from `item.opened` (`ShelfLife.useBy`). Six live items have `level: OPENED` with no `opened` date (bread flour, sushi rice, oat milk, minced garlic, olives, hot honey sauce) and `LOW` jars (marinara, orange juice) are treated as unopened. Marinara opened in the fridge shows its estimate from `expires`, and sushi rice shows 364 days.
6. **No kind for alcohol, fermented or pickled foods, plant milks, or mushrooms.** All five alcohols (wine box, gin, whisky ×2, lager) and the seltzer land in "drinks and juice", pantry, 270 days, so they all show the same date (2027-07-26). Spirits do not expire, a bag-in-box wine is good for weeks once opened, and an unopened lager is good for months (FK/Q). Kimchi shows 7 days (it keeps for months), and sauerkraut opened shows 4 days (the "canned" opened cap).
7. **Category (aisle) data is thin and wrong in places.** `Food.storeSection` comes from `UsdaFoods.sectionFor` (about a dozen free strings). Tofu is "Produce", wine and beer are "Beverages", there is no Frozen, Deli, Alcohol or Household, non-USDA foods (`off:*`, `food:*`) have no section and fall to "Other", and inventory has no category at all, so the kitchen screen cannot be filtered.
8. **Shopping routes are per food id, so USDA variants leak.** The Mekong route holds 40 foods including every variant of the same thing: five soy sauces, three sriracha brands, coconut milk raw/canned/frozen, "cooked" pasta and noodles, and five kinds of sprouted seeds. The one thing you actually buy is not distinguished from variants nobody buys.
9. **Cooked and raw variants reach the list.** `Chicken, … cooked, grilled` is on the unmapped list with 64 recipes; `Pasta, whole-wheat, cooked`, `Spaghetti, spinach, cooked`, `Rice noodles, cooked`, `Noodles, japanese, soba, cooked` are routed to a store as if they were products. The matcher gives raw a +0.4 nudge but never penalises "cooked" when the recipe text did not say it.
10. **No product images anywhere on the shopping side.** `search_products` results and `Product` carry no image field, and the picture chain for an item is photo → food photo → scanned barcode (Open Food Facts) → recipe photo by exact title → emoji. Live: `hasPhoto` is false for all 43 items, only scanned items can get a photo, and nothing fills the others.

Also worth knowing: `list_unmapped_foods` counts recipes across the whole imported library (424, 372, 276 …), not the household's plan, so it ranks by library popularity unless `from`/`to` are passed. And every live item has `restock: false`, so no staple is ever auto-listed.

---

## 2. Classification

### 2.1 How an item gets its attributes

| Attribute | Where it comes from | Code |
|---|---|---|
| **Food** (`foodId`) | Explicit on add (`Purchase.foodId`), else a remembered name match (`ingredientMatches` keyed by lower-cased name), else `link_inventory`: `InventoryMatching.link` calls `IngredientMatcher.match` and links only when the match is *AUTOMATIC* (covers every identifying token, clear margin ≥ 0.25, not plant-based) or remembered. Everything else goes to a review list. Scans use the OFF/UPC product as the food (`off:<barcode>`). | `InventoryMatching.kt`, `IngredientMatcher.kt`, `Purchases.kt` |
| **Kind** (`ShelfCategory`, the use-by food type) | `ShelfLife.categoryFor(item, food)`: leftover → PREPARED regexes on the item name (frozen/cooked) → counted in cans → (scanned OFF food group, if any) → first matching `RULES` regex on the **name** → USDA `GROUPS` regex on the food's category → the food's own name → `OTHER`. Computed at read time; never stored. | `ShelfLife.kt` |
| **Location / area** | `Purchase.location`, else `ShelfLife.defaultLocation` = the kind's `usual` location; `areaId` defaults to the location's default area. `location` is always the area's type. | `Purchases.kt`, `StorageAreas.kt` |
| **canFreeze** | Server only: `location != FREEZER && kind has freezer days && (not a leftover or recipe is freezable)`. No quality judgment. | `server/.../Inventory.kt` `itemStatus` |

Only the first (food) is stored; kind and canFreeze are recomputed from the name and food, so a wrong kind cannot be corrected today except by renaming, changing the food, or giving an explicit date. `set_food_details` can set a food's `fridgeDays`/`freezerDays`, which `keepDays` honours, but that is per food and does not change the kind.

### 2.2 Systematic failure patterns, with live examples

| # | Pattern | Cause in code | Live examples (name → kind shown) |
|---|---|---|---|
| C1 | A modifier word matches an earlier rule | `bread` is in BREAD, which is before DRY_GOODS's `flour` | *Bread flour* → "bread and tortillas" (5 d pantry) |
| C2 | A flavour or ingredient word hijacks a product | `garlic`, `onions?`, `ginger` in ROOT_VEG; no `olives`, `pickles`, `kimchi`, `sauerkraut` rule | *Tassos garlic and jalapeno olives*, *Minced garlic in water* → roots |
| C3 | USDA group is coarser than the item | `GROUPS`: "Baked Products" → BREAD; "Vegetables and Vegetable Products" → VEGETABLES (holds kimchi, sauerkraut, olives, mushrooms, pickles) | *Active dry yeast*, *Baking powder* → bread; *Seoul Market kimchi* → vegetables |
| C4 | Missing kinds | No alcohol, ferment, plant milk, mushroom, cultured dairy, baking-agent, flour, soup kind | wine, gin, whisky, lager, seltzer → "drinks"; *Sour cream*, *Oat milk* → "milk and cream" |
| C5 | A term is not whole-word matchable | `\bberr(y|ies)\b` does not match *cranberries* | *Fresh cranberries* only works through the USDA group (fruit, 21 d) |
| C6 | Opposite results for the same family | *Cooked tofu* → COOKED (4 d) but *Fried tofu cubes* → TOFU (30 d) | Both cooked tofu; one has the short life, the other the packaged-tofu life |
| C7 | Frozen word forces a kind that conflicts with place | `PREPARED` → FROZEN (fridge 2 d). | *Frozen chicken wings* in an area of type FRIDGE ("Outside fridge") → "frozen food", 2 days. If the wings are really in a freezer, the area's type is wrong; if thawed, 2 days is reasonable. Needs a person's eye. |
| C8 | Food matches are mostly right; kind is the weak link | Matcher is conservative (needs full token cover) | Only *Hot honey pizza sauce* has no food. Foods linked are sensible (wings → raw wing; olives → stuffed Manzanilla). |
| C9 | Soup, stew, stock-based dishes fall to OTHER | no `soup`/`chili`/`curry` rule outside leftovers | not present live, but *cream of mushroom soup* → MILK via `cream` |
| C10 | Plant-based names hit animal rules or hint wrongly | `milk` rule | *Planet Oat oat milk* → MILK (fine for refrigerated; shelf-stable cartons get "Keep milk and cream in the fridge" hint) |
| C11 | `butter` word | BUTTER before DRY_GOODS | *butter beans*, *cocoa butter* misfile (not live) |
| C12 | `juice` rule is before `lemons?/limes?` | BEVERAGES (opened 7 d) is above FRUIT | *Lime juice* (on the extra list) would read as a drink |

Items listed in finding 2.2 that are mis-kinded in the live data: bread flour, yeast, baking powder, baby carrots (under-dated), kimchi, sauerkraut (jar opened, pantry location), minced garlic, olives, sour cream, oat milk, mozzarella (low-moisture, part-skim treated as fresh soft cheese, 10 d), all alcohol and seltzer, *Fried tofu cubes*.

### 2.3 Fix direction

- Make the rule list **ordered by specificity with item-form first**: preparation (frozen, cooked, fried) → form words (flour, powder, paste, jar, pickled, fermented, canned) → product nouns → ingredient words. Move `flour`, `yeast`, `baking powder/soda` ahead of `bread`. Put `olives`, `pickles?`, `kimchi`, `sauerkraut`, `pickled` ahead of ROOT_VEG.
- Treat the USDA group as a **weak hint** for coarse groups ("Baked Products", "Vegetables and Vegetable Products", "Beverages"), and combine it with the food's **name** (`Leavening agents, …` → baking agents; `Alcoholic beverage, …` → alcohol; `Cabbage, kimchi` → ferment).
- Store nothing new for kind unless the person overrides it (section 4).
- Add a per-kind `freezesWell: Boolean` and compute `canFreeze` from it (eggs in shell, sour cream, flour, raw mushrooms, plant milk, raw carrots, baking agents: false).
- Honour the opened state: when `level` is OPENED or LOW and `opened` is null, use `storedOn ?: added` as the opened date.
- Match tests: add a table-driven test of the live names above (all of section 2.2) to `ShelfLifeTest`.

---

## 3. Expiration

### 3.1 How use-by is estimated

`ShelfLife.useBy(item, food, recipe)`:

1. Active process batch: no date (`in progress` / `ongoing`).
2. `item.expires` (a person's or agent's date): wins; basis `given`, or `estimate` when `expiresEstimated`.
3. Otherwise days = the kind's days for the item's location (`KeepDays.at`), overridden by the food's `fridgeDays`/`freezerDays` or the leftover recipe's storage. Counted from `since = item.since` (the day it went into the location: `storedOn ?: added`).
4. If opened (and not in the freezer), `min(date, opened + kind.opened)`; basis `opened`.
5. If the location does not suit the kind (no days there) it is estimated as if it were kept where it belongs, and a `hint` is set.

Basis strings: `given`, `estimate`, `opened`, or the location. The server recomputes it on every read.

### 3.2 Odd results seen live

| Item | Shown | Problem |
|---|---|---|
| Sealed yeast, baking powder | 5 days | Wrong kind (bread). Sealed leaveners keep for months to years. |
| Bread flour | 5 days | Wrong kind; flour is months (FK: pantry about 6 to 8 months for white flour; quality). |
| Kimchi (32 oz, bought 10-26) | 7 days, "soon" | Fermented foods keep for months in the fridge; this warns every week. |
| Sauerkraut, opened 10-29, jar kept in the **pantry** | 4 days | "Canned and jarred" opened cap (4 d) is for canned food, not pickled/fermented. Also an opened jar belongs in the fridge; no hint is given because the kind has fridge days. |
| Baby carrots | 7 days | Carrots keep 2 to 4 weeks (FK). |
| Mozzarella (low-moisture) | 10 days | Fresh mozzarella in brine is about a week; low-moisture block/shredded is weeks. |
| Sour cream | 7 days | Cultured dairy is 1 to 3 weeks (FK, depends on pack date). |
| Oat milk | 7 days (opened, fridge) | Fine opened; wrong as unopened shelf-stable (months at room temperature, with a bad "keep in fridge" hint). |
| 5 alcohols + seltzer | identical, 268 days | No alcohol kind. |
| Marinara (jar "almost out"), orange juice | agent dated 6 days | Opened jars/cartons are generally about a week (FK/J); the dates are right but are agent *estimates* standing in for a missing opened date. |
| Thai red curry paste | 365 days fridge, not opened | Fine unopened; a paste that is in use gets 60 days only if `opened` is set. |
| Granulated sugar, honey | 729 days | Both keep indefinitely (FK); a 2-year date makes them nag. |
| 44 eggs | 28 days | Reasonable (FK: 3 to 5 weeks). Fine. |
| Ground turkey (1 lb, fridge) | 1 to 2 days | Correct (FK: 1 to 2 days). Fine. |
| Frozen wings | 2 days | Correct if thawed; see C7. |
| Salmon fillet in a freezer | 180 days | Fine (FK: lean/fatty fish a few to 6 months for quality). |

### 3.3 Proposed corrections to the kind table

Days are `pantry / fridge / freezer (opened)`. Source: **FK** = in line with FoodKeeper-style guidance, to verify; **J** = judgment; **Q** = quality limit, not safety.

**New kinds**

| New kind | Matches (name or food) | Days | Source / reasoning |
|---|---|---|---|
| FERMENTED_PICKLED | kimchi, sauerkraut, pickles, pickled, olives, brined | pantry 365 unopened if shelf-stable (J), fridge 90 (J), freezer none, opened 60 in fridge | FK lists sauerkraut and pickles in months once opened in the fridge; refrigerated kimchi is judged by flavour (J). Sealed vs refrigerated matters: use the pack location. Opened and still in the pantry → hint "keep in the fridge". |
| BAKING_AGENTS | yeast, baking powder, baking soda, cream of tartar, gelatin | pantry 540, fridge 540, freezer 540; opened 180 (yeast: fridge 120) | FK-like for sealed packets; baking powder loses lift over about 6 to 18 months (Q/J). Opened yeast is better in fridge or freezer (FK). |
| FLOUR_MEAL | flour, cornmeal, masa, breadcrumbs | pantry 240, fridge 365, freezer 365; opened 240 | FK: white flour 6 to 8 months pantry (Q), longer cold. Whole-grain flours go rancid sooner (J: 90 pantry). |
| PLANT_MILK | oat/almond/soy milk, "refrigerated" in food name = fridge variant | shelf-stable: pantry 180 (J) unopened, then fridge 7 opened. Refrigerated: fridge 14 unopened (by date), opened 7 | FK-like: opened plant milks about a week. Detect "refrigerated" from the USDA food name (`Oat milk, unsweetened, plain, refrigerated`). |
| CULTURED_DAIRY | sour cream, cream cheese, crème fraîche, cottage cheese | fridge 14, opened 10, freezer none (freezes poorly) | FK: 1 to 3 weeks (varies); freezing texture (Q). |
| SEMI_HARD_CHEESE | mozzarella block/shredded, provolone, Swiss, jack, cheddar shredded | fridge 30, opened 14, freezer 180 | Judgment from FK (semi-soft 3 to 4 weeks unopened; shredded 1 week once opened). Keep `SOFT_CHEESE` (10) for fresh mozzarella, ricotta, feta in brine. Decide by food name: `low moisture`, `shredded`, `block` → semi-hard. |
| MUSHROOMS | mushrooms, shiitake, oyster, enoki | fridge 7 (up to 10 whole whites), freezer: cooked only; `freezesWell` false raw | FK: about 1 week; freezing raw is poor (Q). |
| ROOT_FRIDGE | carrots, baby carrots, parsnips, beets, radishes | fridge 21, freezer none raw (blanched OK, J) | FK: carrots 3 to 4 weeks. |
| ALCOHOL_SPIRITS | whiskey, whisky, gin, vodka, rum, tequila, liqueur | indefinite (no date), opened indefinite (flavour fades, Q) | FK/Q. Needs `KeepDays` to mean "no limit" (see 3.4). |
| WINE | wine (incl. bag-in-box) | unopened ~2 years from bought (J, no printed vintage rule), opened 5 days (box: 30) | FK-like: opened wine about 3 to 5 days; box wine weeks (J). |
| BEER_CIDER | beer, cider, seltzer hard | pantry 180 unopened, fridge 180, opened 1 day | FK-like: beer about 6 to 8 months from packaging (Q). |
| SODA_WATER | seltzer, soda, bottled water | pantry 365 unopened, opened 3 (soda flat, Q) | J. |
| SOUP_PREPARED | soup, stew, curry, chili, prepared meals (non-leftover) | fridge 4, freezer 90, opened n/a | FK: cooked soups 3 to 4 days. Today these fall to OTHER or hit `cream`/`broth`. |
| FRIED/COOKED_PROTEIN | fried tofu, cooked chicken, rotisserie | fridge 4 | FK: cooked leftovers 3 to 4 days. Resolves C6 by letting PREPARED words win over TOFU. |

**Changes to existing kinds**

| Kind | Today | Change | Reason |
|---|---|---|---|
| VEGETABLES | fridge 7 | keep; move mushrooms and carrots out; `freezesWell` false for most (raw) | Raw veg freezes poorly. |
| CONDIMENTS | 365/365, opened 60 | split: shelf-stable (hot sauce, soy, vinegar-based) pantry 365, opened pantry 365; refrigerated/oil-based (mayo, pesto, salsa, jam, dressings) fridge 90, opened 30 to 60 | FK-like: mayo opened 2 months; jam opened 1 to 6 months. |
| CANNED | opened 4 | keep for canned *foods*; pickles etc. move to FERMENTED_PICKLED. | Opened cans: 3 to 4 days in the fridge (FK). |
| SWEETS | 730 | sugar, honey, syrup: **indefinite** (null date, shown as "keeps"); chocolate 365 (Q) | FK: sugar and honey indefinite. |
| BREAD | pantry 5, fridge 10, freezer 90 | keep, but flour out. Fridge 10 is long for sliced sandwich bread (J: 14 is common, but the 5-day pantry is more typical for fresh loaves). Tortillas (packaged): pantry 14 (J). | |
| MILK | pantry none, fridge 7 | cream/half-and-half stays; sour cream out; plant milks out | See above. |
| FROZEN | fridge 2, freezer 240 | keep; when `location` is FRIDGE and name says frozen, hint "thawed: use within 2 days" instead of a plain kind | Makes C7 explicit. |
| OTHER | 90 / 7 / 180 | prefer the food's USDA group over OTHER; any item that still lands here should show "unknown" rather than a guess, and be flagged in `list_uncategorized` | Avoid invented precision. |

### 3.4 Rules to change

1. **Indefinite shelf life.** Allow a `KeepDays` entry to say "no limit" (`Int.MAX_VALUE` is wrong; use a sentinel and a `UseBy(date = null, basis = "keeps")`). Spirits, sugar, honey, salt, vinegar, dry-pack baking soda read as OK with no date.
2. **Opened rule fix.** `opened == null && level in {OPENED, LOW}` → treat as opened on `storedOn ?: added`. Keep the actual date when known (`set_inventory_level` sets it).
3. **Pantry → fridge after opening.** Add a field on the kind: `openedKeepIn: StorageLocation?` (mayonnaise, jam, sauerkraut, plant milk, tomato sauce). When the item is opened and in a pantry area, show the hint "keep in the fridge once opened" and estimate with the fridge days.
4. **`canFreeze` quality.** `freezesWell` per kind (false: leafy greens raw, mushrooms raw, eggs in shell, cultured dairy, plant milk, flour, baking agents, fermented, condiments, alcohol, cucumbers, whole raw fruit with high water).
5. **Dates and time zone.** Give the household a time zone (`Household.timeZone`, default from the first device that syncs; fallback server `TZ`), and use it in `today()`, `nowMinute()`, `nowSecond()`; do not use UTC. Fix `Api.kt:848` to use the same value. Add a test for "evening local = same date".
6. **Agent estimates stay labelled.** Items dated by an agent (`expiresEstimated = true`, e.g. marinara, orange juice) keep their date; once the kind rules are fixed, prefer the rule over the agent's guess when no one has read a date (tool description for `set_use_by` already says to use it only when a person read a date or the agent *knows* the food keeps differently).
7. **Leftovers and process batches** are fine as built (recipe storage wins); no change.

---

## 4. Categories: one shared taxonomy

Used by three things: the kitchen screen filter chips (inventory), the shopping list aisles (grouping and ordering within a store), and image fallbacks (a per-category icon).

### 4.1 The taxonomy (`StoreCategory`)

Order is the display order of the filter chips and the default aisle order in a store.

| # | Id | Label | Typical contents |
|---|---|---|---|
| 1 | `PRODUCE` | Produce | Fresh vegetables, fruit, herbs, salad, mushrooms, fresh aromatics |
| 2 | `MEAT` | Meat | Raw beef, pork, poultry, lamb, ground meat; also frozen-bought raw cuts (see 4.3) |
| 3 | `SEAFOOD` | Seafood | Fish and shellfish, raw |
| 4 | `DAIRY_EGGS` | Dairy and eggs | Milk, plant milks, yogurt, cheese, butter, cream, eggs |
| 5 | `DELI` | Deli and prepared | Cured meats, bacon, sausages, tofu and tempeh, hummus, prepared sides, rotisserie, cooked leftovers |
| 6 | `BAKERY` | Bakery and bread | Bread, tortillas, bagels, buns, pita |
| 7 | `FROZEN` | Frozen | Items sold frozen (frozen vegetables, fries, ice cream, frozen meals) |
| 8 | `PANTRY` | Pantry and dry goods | Rice, pasta, noodles, flour, oats, cereal, dried beans and lentils, nuts, sugar, honey |
| 9 | `CANNED` | Canned and jarred | Canned beans, tomatoes, coconut milk, jarred sauces and pickles, olives, nut butters |
| 10 | `SPICES_BAKING` | Spices and baking | Spices, dried herbs, salt, yeast, baking powder and soda, extracts, cocoa |
| 11 | `OILS_CONDIMENTS` | Oils and condiments | Oils, vinegars, ketchup, mustard, mayo, dressings, hot sauce, salsa |
| 12 | `BEVERAGES` | Beverages | Water, seltzer, juice, soda, coffee, tea |
| 13 | `ALCOHOL` | Alcohol | Wine, beer, spirits, cooking wine |
| 14 | `SNACKS` | Snacks and sweets | Chips, crackers, cookies, chocolate, candy |
| 15 | `ASIAN` | Asian | Soy sauce, miso, kimchi, gochujang, rice noodles, curry paste, fish sauce, sesame oil |
| 16 | `LATIN` | Mexican and Latin | Masa, dried chiles, salsas, tortillas (corn), adobo, plantains |
| 17 | `HOUSEHOLD` | Household and non-food | Foil, parchment, bags, paper goods, cleaning |
| 18 | `OTHER` | Other | Anything unknown |

Cuisine categories (15, 16) are overrides of the generic ones for ethnic-aisle items, so the same soy sauce is "Asian" in the kitchen filter and in an Asian grocery's list, but "Oils and condiments" when someone corrects it.

### 4.2 Mapping: where it comes from, in order

A pure function in core, `StoreCategories.of(item: InventoryItem?, food: Food?, kind: ShelfCategory?, foodName: String?, routedStore: String?): StoreCategory`, with these rules in order (first that fires wins):

1. **Person's override** for the item (`item:<id>`) or its food (`food:<id>`), from household data (4.4).
2. **Household food's `storeSection`** when it maps to a category. The existing free strings map once through a table: `Produce→PRODUCE`, `Meat→MEAT`, `Seafood→SEAFOOD`, `Dairy & eggs→DAIRY_EGGS`, `Bakery→BAKERY`, `Grains, pasta & cereal→PANTRY`, `Spices→SPICES_BAKING`, `Oils & condiments→OILS_CONDIMENTS`, `Nuts & seeds→PANTRY`, `Canned & dry goods→CANNED`, `Beverages→BEVERAGES`, `Snacks & sweets→SNACKS`, `International→ASIAN` (best effort; `Household` as typed on extra items → `HOUSEHOLD`). Unknown strings stay as the person typed them and map to OTHER for filters, but shopping keeps the string.
3. **Name overrides** for known edge cases (before groups): `tofu|tempeh|seitan → DELI`, `kimchi|miso|gochujang|soy sauce|fish sauce|sriracha|rice noodle|curry paste|sesame oil|rice vinegar|mirin → ASIAN`, `masa|tortilla (corn)|adobo|chipotle|tamale → LATIN`, `yeast|baking powder|baking soda|extract|cocoa → SPICES_BAKING`, `wine|beer|whisk(e)y|gin|vodka|rum|tequila|liqueur|cider → ALCOHOL`, `frozen` word or OFF category "frozen" → FROZEN, `foil|parchment|bag|wrap|paper towel → HOUSEHOLD` (already `IngredientMatcher.isNonFood`).
4. **Kind (`ShelfCategory`) → category** for items without a food or name hit: `LEAFY_GREENS, FRESH_HERBS, BERRIES, ROOT_VEG, VEGETABLES, FRUIT, MUSHROOMS, ROOT_FRIDGE → PRODUCE`; `RAW_POULTRY, GROUND_MEAT, RAW_MEAT → MEAT`; `RAW_FISH → SEAFOOD`; `MILK, PLANT_MILK, YOGURT, CULTURED_DAIRY, *_CHEESE, BUTTER, EGGS → DAIRY_EGGS`; `CURED_MEAT, TOFU, COOKED, SOUP_PREPARED, LEFTOVERS → DELI`; `BREAD → BAKERY`; `FROZEN → FROZEN`; `DRY_GOODS, FLOUR_MEAL, NUTS, SWEETS → PANTRY`; `CANNED, FERMENTED_PICKLED → CANNED`; `SPICES, BAKING_AGENTS → SPICES_BAKING`; `OILS, CONDIMENTS → OILS_CONDIMENTS`; `BEVERAGES, SODA_WATER → BEVERAGES`; `WINE, BEER_CIDER, ALCOHOL_SPIRITS → ALCOHOL`; `SNACKS → SNACKS`; `OTHER → OTHER`.
5. **USDA group** of the food for what the kind couldn't tell (data-driven, 25 groups in `foods.sqlite`): `Vegetables and Vegetable Products, Fruits and Fruit Juices → PRODUCE`; `Beef, Pork, Poultry, Lamb/Veal/Game → MEAT`; `Sausages and Luncheon Meats → DELI`; `Finfish and Shellfish → SEAFOOD`; `Dairy and Egg Products → DAIRY_EGGS`; `Baked Products → BAKERY` (but the name overrides in 3 catch leavening agents first); `Cereal Grains and Pasta, Legumes, Breakfast Cereals, Nut and Seed Products → PANTRY`; `Spices and Herbs → SPICES_BAKING`; `Fats and Oils, Soups/Sauces/Gravies → OILS_CONDIMENTS`; `Beverages → BEVERAGES` (alcohol split by name in 3); `Sweets, Snacks → SNACKS`; `Fast Foods, Restaurant Foods, Meals → DELI`; `Baby Foods, American Indian/Alaska Native → OTHER`.
6. **Store routing hint** (soft): an item whose food is routed to an Asian grocery and that is not produce/meat/seafood defaults to ASIAN. Never applied over a rule that already fired.
7. `OTHER`.

The same function replaces `UsdaFoods.sectionFor` as the single source for shopping aisles. `Food.storeSection` keeps working (older apps and the store builder read it).

### 4.3 Frozen and "where it is stored"

Category is *what the thing is for shopping*, not *where it lives*. The kitchen screen already sections by location (fridge, freezer, pantry), so the chip filter is orthogonal. Rule: `FROZEN` is for products **sold** frozen (name or OFF category says frozen); a fresh salmon fillet that was frozen at home is still `SEAFOOD` and sits in the Freezer section. Live examples: the frozen wings are sold frozen, so `FROZEN` (name rule), while the salmon fillet is `SEAFOOD` in the freezer section. For shopping aisles a store may prefer frozen foods together: provide a user setting later; default is the food's category.

### 4.4 Override and storage

- **Stored** in household data like `inventoryImages`: `HouseholdData.itemCategories: Map<String, String>` keyed `item:<id>` / `food:<id>` → `StoreCategory` id. Omitted from the snapshot while empty; defaults to empty when absent.
- **Change** `Change.SetItemCategory(itemId: String?, foodId: String?, category: String?)`, same shape as `SetInventoryImage` (exactly one target, `null` clears, `keys` = `item-category:<key>`, `inverse` restores). An older app skips the unknown change kind with "from a newer version" and simply shows the computed category. Item overrides win over food overrides.
- **Kind override** (optional, same record or a twin map `itemKinds`): lets a person fix the shelf-life kind when rules are wrong; `ShelfLife.categoryFor` checks it first. Same compatibility story.
- **Tools:** `set_item_category` (item_id or food_id, category or clear), exposed in MCP and the phone assistant; `get_inventory` adds `category`, `categorySource` (`override|food|name|kind|group|store|default`).
- **App:** the item sheet gets a "Category" row with the 18 chips; changing it on an item that has a food asks "this item only / every item of this food".
- **Sync/backcompat:** no migration. Nothing is written until someone overrides. Shopping still reads `Food.storeSection` for foods the household already set by hand (rule 2).

### 4.5 How the live inventory maps (rules above, plus corrected kinds from 3.3)

| Item | Kind today | Kind proposed | Category | By which rule |
|---|---|---|---|---|
| Jennie-O 93% lean ground turkey | ground meat | same | MEAT | kind |
| Frozen chicken wings | frozen food | frozen food (or raw poultry, thawed hint) | FROZEN (name) | 3 |
| Seoul Market sliced cabbage kimchi | vegetables | fermented/pickled | ASIAN | 3 |
| Steinfeld's sauerkraut | canned and jarred | fermented/pickled | CANNED | kind |
| Cooked tofu / Fried tofu cubes | cooked / tofu | cooked protein | DELI | 3 |
| Jalapenos, Bell peppers, Baby carrots | vegetables | veg / veg / root (fridge) | PRODUCE | kind |
| Brown beech, oyster, shiitake mushrooms | vegetables | mushrooms | PRODUCE | kind |
| Active dry yeast, Baking powder | bread and tortillas | baking agents | SPICES_BAKING | 3 |
| Bread flour, Chickpea flour | bread / dry goods | flour | PANTRY | kind |
| Hot honey pizza sauce, Marinara, Frank's RedHot | sauces and condiments | same (marinara: jarred) | OILS_CONDIMENTS (marinara CANNED by name `sauce` in jar, J) | kind |
| Soy sauce, Thai red curry paste | sauces and condiments | same | ASIAN | 3 |
| Orange juice, Planet Oat oat milk | drinks / milk | drinks / plant milk | BEVERAGES / DAIRY_EGGS | kind |
| Sour cream, Plain Greek yogurt, Mozzarella, Unsalted butter, Eggs | milk / yogurt / soft cheese / butter / eggs | cultured dairy / same / semi-hard cheese / same | DAIRY_EGGS | kind |
| Fresh cranberries | fruit | berries (extend regex) | PRODUCE | kind |
| Minced garlic in water, Tassos olives | roots | fermented/pickled (jar) | CANNED | 3 (`olives`, `in water`/jar) |
| Wellington water crackers | snacks | same | SNACKS | kind |
| Salmon fillet (freezer) | raw fish | same | SEAFOOD | kind |
| Black Box Pinot Noir | drinks | wine | ALCOHOL | 3 |
| Bombay Sapphire gin, Redbreast, Glenlivet | drinks | spirits | ALCOHOL | 3 |
| Sam Adams Lager | drinks | beer | ALCOHOL | 3 |
| Refreshe lime seltzer | drinks | soda/water | BEVERAGES | kind |
| Sushi rice | dry goods | same | PANTRY | kind |
| Kidney beans (Great Value, can) | canned | same | CANNED | kind |
| Granulated sugar, Honey | sugar, honey | same | PANTRY | kind |

Result: 43 live items → PRODUCE 7, MEAT 1, SEAFOOD 1, DAIRY_EGGS 6, DELI 2, FROZEN 1, PANTRY 5, CANNED 4, SPICES_BAKING 2, OILS_CONDIMENTS 3, BEVERAGES 2, ALCOHOL 5, SNACKS 1, ASIAN 3, OTHER 0 (tallied by hand; treat as a rough check).

---

## 5. Shopping mapping

### 5.1 How it works now

- `ShoppingListBuilder.build` groups demands by food id (or normalised name), picks the store: user move → extra item's `storeId` → `RoutingRules.byFood[foodId]` → the food has a product at store `home` → default store (`walmart`). Section = `food.storeSection` or the extra item's `section` or "Other".
- A product is `Product(foodId, storeId, name, packageQuantity, sku, price…)` found by `(foodId, storeId)`; `PackageCount.of` rounds the need up to packages. Foods with no product show the need in recipe units only.
- `home` staples never appear on the list; `route_food`/`map_product(store_id=home)` set them.
- Agents pick products with `search_products` (live Walmart prices, unit price, `storeBrand`, `inStock`, `stale`, `group_sizes`, `sort=unit_price`), then `map_product(s)`.

### 5.2 Failures seen

| Problem | Evidence | Why |
|---|---|---|
| Unmapped foods | 49 foods, mostly the household's own: soy sauce (shoyu, low sodium) 424 recipes, water convolvulus 372, bananas 276, sesame oil 238, sriracha 165, iceberg 133, peas 131, cream cheese 108 … | Nobody has run the map pass for the household's routed foods; the counts are library-wide, so they do not say which matter *this week*. |
| Variants routed instead of products | Mekong: 5 soy sauces, 3 sriracha brands, coconut milk (raw, canned, frozen), sprouted radish/mung/alfalfa/lentil/soy, "cooked" pastas | Routing is by exact food id. Searching "soy sauce" finds several USDA ids and each was routed. There is no "same family" idea. |
| Cooked foods on the list | `Chicken, broiler or fryers, breast … cooked, grilled` 64 recipes; `Pasta, whole-wheat, cooked`; `Rice noodles, cooked`; `Potato wedges, frozen` | `IngredientMatcher.score` rewards "raw" (+0.4) but does not demote "cooked" when the recipe line did not say cooked; once matched, a cooked food can't convert to the raw thing a store sells. |
| Brand-locked foods | `off:…` Seoul Market kimchi, Sam Adams, Glenlivet, Bombay Sapphire each appear in 1 recipe with a store of "walmart" | A scanned product became the food a recipe line is linked to; buying "this brand" from Walmart is not what a recipe wants. (Cause is inferred; verify which recipes.) |
| Seasonal/produce wrongly "unmapped" | bananas, iceberg, watermelon, pomegranate, plantain | Perishables have no stable SKU; the household wants "any, cheapest per lb". |
| Nothing is at `home` | `home` holds oregano and two waters only; sugar (10 lb), honey, soy sauce, flour sit in inventory; `restock` is false on all 43 | Staples reappear on the list whenever stock is low or unlinked. |
| Extra items bypass mapping | 6 items from the assistant: decaf coffee, lime juice, rye bread, ranch, rice vinegar, Shaoxing cooking wine; only the first four are at Walmart and have no product | Extra items have a food but no product, so no package count, price or cart link. |
| Mushrooms in two stores | white mushrooms → Walmart, the other mushrooms → Mekong | Valid, but it shows routing is manual per food; good candidate for auto-suggestion. |

### 5.3 Fixes (ranked)

1. **Food families.** Add a pure function `FoodFamily.keyOf(food)` (normalised head of the USDA name: "soy sauce", "sriracha", "coconut milk", "rice noodles"; with raw/cooked/frozen/canned as a *form*), and let a route or product mapping on one member suggest the same for its siblings. Keep storage per food id; add `route_family` (applies to current members, as one change) and a "family" note in `list_unmapped_foods`.
2. **Raw vs cooked in the matcher.** Penalise `cooked|grilled|roasted|fried|baked` in the food name unless the recipe line contains the same word; in `ShoppingListBuilder`, a cooked-form food with a raw sibling in its family converts to the raw sibling for buying (with yield factor if known; otherwise the same grams, flagged "buy raw").
3. **Auto-suggest products.** For an unmapped routed food, build the suggestion server-side from `search_products`: query = household's preferred name (alias), filter `inStock`, not `stale`, same unit kind as the need; prefer `storeBrand`; then lowest `unitPrice`; then limit size so the household uses it before it spoils (use `ShelfLife` keep days against the estimated use rate, and `group_sizes` so the same line is compared across sizes). Show 1 to 3 candidates; `map_products` with the accepted ones. A confirmed choice sets a **preferred size** and **brand** hint on the food (`ProductPreference`), so the next map reuses them ("rules to prefer the household's chosen sizes").
4. **Rank unmapped foods by the plan** (default `from=today`, `to=+14d`), not the library, and fold the family into one line.
5. **Home staples pass.** Suggest `home` for foods where inventory shows a large unit (sugar 10 lb, 64 oz soy sauce) or the item has `restock` unset but is always in stock; pair with `restock=true` for real regulars so they list when low, not when absent from a recipe. Keep the "never buy" semantics only for water/salt-type items.
6. **Brand-locked foods.** In `link`/recipe matching, an `off:*` food linked to a recipe line gets a note, and the shopping builder substitutes the family's generic food when no product is mapped for the brand. Offer "make generic" in `list_pending_matches`.
7. **Extra items get products.** `add_to_list` with a food and a store should look up the mapped product, or queue it for suggestion (3).
8. **Match on category.** Use the shared category (section 4) as a tie-breaker in product search ("Produce" avoids canned versions; "Asian" prefers the Asian store when it has the item) and as the aisle order. Walmart/Kroger/H Mart each get an `aisleOrder` for the 18 categories (default order from the table in 4.1).
9. **Store-brand preference** is a household setting (`prefersStoreBrand`), applied in (3) only; never silently overrides a chosen product.

---

## 6. Images

### 6.1 What exists

- Chain on the phone (`Kitchen.load`): inventory photo pointer (`item:` over `food:`) → recipe photo for leftovers (`recipeId`) → scanned barcode photo (`ProductPhotos`, Open Food Facts/UPC database) → a recipe photo with the same title → category emoji (`ShelfCategory.emoji`, `ItemPicture`).
- The server stores bytes by SHA-256 (`ImageStore`, `/api/images`), `set_inventory_image` takes a URL (fetched with the same address checks as URL import) or base64, JPEG/PNG/WebP, 8 MiB cap, proposes a `set_inventory_image` change; `hasPhoto`, `photoScope`, `photoSha256`, `photoUrl` appear in `get_inventory`. Phones fetch photos in the sync (`PhotoSync`).
- Live: no item has a photo.

### 6.2 Sources and constraints

| Source | Practical | Licence / terms (check before bulk use) |
|---|---|---|
| Household's own photo (camera) | Best, one tap | Theirs |
| Recipe photo | Only helps leftovers and exact-title matches | The household's imported recipes; usable inside the household's data |
| Open Food Facts product image (scanned barcode) | Already built; only for scanned items | OFF images are CC BY-SA; attribution needed if shown publicly. Fine for a private household app; add an attribution line in settings/about. |
| UPCitemdb image | Already read in `UpcItemDb.kt` | Terms restrict use; treat as optional and cache-only. |
| Walmart / Kroger product image on a mapped product | Search results do not carry an image today; the retailers' APIs return image URLs per item | Developer terms generally allow showing images inside an app that sells or links their products and discourage bulk redistribution. **Read the Walmart.io and Kroger terms before storing**: fetch once server-side into `ImageStore` only if the terms allow caching; otherwise hotlink in-app only. I have not verified either. |
| USDA FoodData Central | **No photos** (nutrient data only; public domain) | n/a |
| Wikimedia Commons etc. for generic foods | Good coverage, mixed licences (CC BY, CC BY-SA, CC0) | Needs per-image attribution; not worth the complexity here. |
| Generated category icon | Always available; no licence issue | Ours. |

### 6.3 Recommended order of fallbacks

1. The item's own photo.
2. The food's photo (`food:` pointer).
3. Scanned barcode photo (OFF), as now.
4. Image of the **mapped store product** (new): add `imageUrl` to `search_products` results and `Product`; on `map_product`, fetch server-side and set a `food:` pointer *only if no photo exists* (never overwrite 1 to 2), subject to the terms above.
5. Recipe photo for a leftover container, or an exact-name recipe.
6. **Category icon** (new): one vector or emoji per `StoreCategory` (18), replacing the per-kind emoji, so an item with nothing else still looks right (and filter chips use the same icons).

Consider a background "photos for items without one" job on the server that applies steps 3 to 4 in order and proposes the changes in one batch (they are `Access.PROPOSE`, so the household approves).

---

## 7. Kitchen screen UX

### 7.1 Now (`KitchenScreen.kt`)

- `ScreenScaffold(title = "Kitchen")` with top-bar actions: layout toggle (cards ⇄ list), "What can I cook?", `SyncButton`, then a `MoreVert` overflow whose menu has *In progress: ferments and starters* and *Settings*, then the notifications bell. A floating *Add* button.
- Content is one `LazyColumn` of sections (`soon`, `prepped`, one per location, `proc`, `out`), each a row of picture cards (or list rows) with "View all". `ScreenScaffold` has no header slot; content starts immediately under the app bar.
- Settings is reachable only through the overflow, so it is hidden; there is no filtering, search or sort.

### 7.2 Proposal: a top panel under the title

Put a `KitchenPanel` as the first child of `ScreenScaffold`'s content (a `Column`: panel, then the existing list, with the padding from `pad` applied once to the column). It is a `Surface` in the bar's shade (`surfaceContainer`), two rows:

- **Row 1, controls** (`Row`, space-between): `SingleChoiceSegmentedButtonRow` for Cards | List (replacing the toggle icon in the bar), then icon buttons: *What can I cook?*, *In progress* (with a small count badge, from `v.inProgress.size`), *Settings* (gear). The bar keeps only title, sync and the bell; the overflow menu goes away.
- **Row 2, category chips** (`LazyRow` of `FilterChip`s): "All" first, then one chip per category present in the household's items with a count ("Produce 7"), in the taxonomy order; multi-select is not needed, single-select with tap-again-to-clear. The selected chip stays in view.
- **Behaviour:** the panel collapses with the list (`nestedScroll` with `enterAlwaysCollapsed` or `exitUntilCollapsed`), reappears on scroll up. The selected category lives in `rememberSaveable`. While a category is selected, a small "Filtered: Produce · Clear" line replaces the chips' space in "View all" listing mode, so the back handler and the section title still work.
- **Filtering:** a pure `Kitchen.View.filtered(category, categoryOf)` that returns a new `View` with every section's rows filtered (sections that become empty drop out, `useSoon` is recomputed from the filtered rows). It takes the category function as a parameter so the unit test needs no store. It is applied right after `view` is loaded, before `sections` is built, so notices (`FocusBus`) that name an item hidden by the filter clear the filter first.
- **Empty state under a filter:** "No Produce in the kitchen" with a *Clear filter* button; the `isEmpty` state stays for a truly empty kitchen.
- **Access:** the item sheet shows the category and lets the person change it (4.4); the AddItem sheet suggests a category from the name.
- **Accessibility:** the chips need content descriptions with the count; keep tap targets at 48 dp; do not rely on the emoji alone.

---

## 8. Ranked task list

Each task is sized for one worker session. "Conflicts" lists the files another task would also edit.

### T1. Time zone and opened-date fixes (small, high value, do first)
- **What:** household time zone for `today()`/`nowMinute()` (finding 1); treat OPENED/LOW without `opened` as opened on `storedOn ?: added` (finding 5).
- **Files:** `server/.../BatchWiseService.kt`, `server/.../web/Api.kt`, `core/.../household/Household.kt` (add `timeZone`), `core/.../inventory/ShelfLife.kt` (opened only).
- **Tests:** server test with a fixed `Clock` at 23:00 local (UTC next day); `ShelfLifeTest` for opened-without-date.
- **Risks:** a new `Household` field needs to sync both ways with a default; devices on different zones. Keep the opened rule change out of the same commit as T3's table edits to avoid merge pain.
- **Conflicts:** `ShelfLife.kt` with T3 (small, line-level); `Household.kt` with T2 only if T2 also adds a field there.

### T2. Core taxonomy and classification (the biggest)
- **What:** `StoreCategory` enum, `StoreCategories.of`, mapping tables (4.2), `itemCategories` in household data with `Change.SetItemCategory`, `set_item_category` tool, `category`/`categorySource` in `get_inventory`, kind override map, legacy `storeSection` mapping. Include the table-driven classification test from 2.3.
- **Files:** new `core/.../inventory/StoreCategories.kt`; `core/.../state/State.kt`, `Changes.kt`, `InventoryImages.kt` (reference pattern); `core/.../food/UsdaFoods.kt` (delegate `sectionFor`); `server/.../Inventory.kt`, `mcp/BatchWiseMcp.kt`; snapshot docs in `docs/SYNC.md`, `docs/SERVER.md`; app `Store.kt` for sync only (no UI here).
- **Tests:** `StoreCategoriesTest` (every USDA group, every kind, the live names in 4.5), `SetItemCategoryTest` (apply/inverse/older-app skip/round trip like `InventoryImagesTest`), server tool test.
- **Risks:** enum order is the display order; ids are stored, so never rename them. `ShelfCategory` extra kinds (T3) touch the same mapping (rule 4), so T2 should map them by id and treat unknown kinds as OTHER until T3 lands.
- **Conflicts:** `Changes.kt`/`State.kt` with T4 (images use the same pattern; if T4 adds a field to `HouseholdData`, sequence them); `BatchWiseMcp.kt` with T3/T4 (separate tool blocks; merge-friendly); `Inventory.kt` with T3.

### T3. Expiry rules and kind table
- **What:** new kinds and changed days (3.3), `freezesWell`, indefinite keep, `openedKeepIn` hint, rule reordering, USDA-group demotion.
- **Files:** `core/.../inventory/ShelfLife.kt`, `server/.../Inventory.kt` (canFreeze), `core/.../inventory/Purchases.kt` (merge threshold uses keep days), `app-android/.../ui/KitchenScreen.kt` (`ShelfCategory.emoji` must handle new kinds; the `when` is exhaustive), `app-android/.../data/Kitchen.kt` (`COUNTED`), `Cooking.kt`, `ThawPlan.kt`, `Cookability.kt` (check uses of `ShelfCategory`).
- **Tests:** extend `ShelfLifeTest` with the live items in 3.2 and the new kinds; `canFreeze` tests in `InventoryToolsTest`; a golden test that `OTHER` is rare for a list of 60 common pantry names.
- **Risks:** adding enum values breaks every exhaustive `when` (compile errors are the checklist); verify each figure against FoodKeeper before coding (I did not); `Purchases.MERGE_KEEP_DAYS = 60` interacts with the new numbers.
- **Conflicts:** `ShelfLife.kt` with T1 (small) and T2 (mapping by kind id); `KitchenScreen.kt` with T5 (emoji `when` is far from the panel code, but both edit the file).

### T4. Images
- **What:** `imageUrl` on search results and `Product`; fetch-on-map into `ImageStore`; per-category icons; the fallback order in 6.3; optional batch job proposing photos for items with none.
- **Files:** `server/.../prices/WalmartIoProvider.kt` (image field), `core/.../cart/*` and `core/.../shopping/ShoppingList.kt` (`Product.imageUrl`, optional, defaults null), `server/.../mcp/BatchWiseMcp.kt` (`map_product`, `search_products`), `app-android/.../data/Kitchen.kt` (chain), `app-android/.../ui/KitchenScreen.kt` (`ItemPicture`), icon resources.
- **Tests:** server test for map-product image fetch (fake fetcher), `Kitchen.load` chain test (`InventoryPhotoSyncTest`, `KitchenTest`), a `Product` serialization back-compat test.
- **Risks:** retailer terms (6.2) must be read first; do not hotlink unreviewed; image size (8 MiB cap) and storage growth.
- **Conflicts:** `ShoppingList.kt` and `BatchWiseMcp.kt` with T6; `KitchenScreen.kt` and `Kitchen.kt` with T3/T5; `HouseholdData` with T2 only if a new pointer map is added (prefer reusing `inventoryImages`).

### T5. Kitchen screen panel
- **What:** `KitchenPanel` with controls and category chips, `Kitchen.View.filtered`, remove the overflow menu, item sheet category row, filter-empty state (7.2). Depends on T2's `StoreCategories.of` (start with a stub `categoryOf` that calls it).
- **Files:** `app-android/.../ui/KitchenScreen.kt`, `app-android/.../data/Kitchen.kt`, tests `KitchenTest.kt` (filter), a Compose/instrumented check if the repo has any.
- **Tests:** unit-test `filtered` (sections empty out, `useSoon` recomputed, `others` groups), and a screen test if the module has a UI test harness.
- **Risks:** the screen's single `LazyColumn` with a `FocusBus` scroll/flash path must clear the filter when a notice's item is hidden; collapsing header and `nestedScroll`.
- **Conflicts:** `KitchenScreen.kt` with T3 and T4; `Kitchen.kt` with T4. Do T5 after T2; coordinate with T3/T4 by landing T3's emoji change first.

### T6. Shopping mapping
- **What:** food families, raw/cooked demotion, auto-suggest products, plan-ranked unmapped list, brand-locked substitution, home-staple suggestions, preferences (5.3).
- **Files:** `core/.../matching/IngredientMatcher.kt`, new `core/.../shopping/FoodFamily.kt`, `core/.../shopping/ShoppingList.kt`, `core/.../cart/UnitPricing.kt`, `server/.../mcp/BatchWiseMcp.kt` (`list_unmapped_foods`, a `suggest_products` tool), `server/.../web/ShoppingListView.kt`.
- **Tests:** `IngredientMatcherTest` (cooked/raw demotion, family keys for the live Mekong list), `ShoppingListTest` (brand-locked and family fallback), server tests with a fake provider.
- **Risks:** matcher changes shift existing automatic matches (run the whole matcher test set and compare against the household's confirmed matches before shipping); preference data must default to none so old clients ignore it.
- **Conflicts:** `ShoppingList.kt` and `BatchWiseMcp.kt` with T4; `IngredientMatcher.kt` with nothing else listed.

### Order and parallelism
- **T1 first** (small). Then **T2 and T3 can run in parallel** only if T2 keeps the kind mapping by id and T3 owns `ShelfLife.kt`; otherwise do T3 then T2.
- **T5 after T2** (needs `StoreCategories.of`), and **after T3** if both touch `KitchenScreen.kt`.
- **T4 and T6** both touch `ShoppingList.kt` and `BatchWiseMcp.kt`; run them one after the other, or split T4's server half from T6.
- **Conflict summary:** `ShelfLife.kt` (T1, T3, T2-read), `KitchenScreen.kt` (T3, T4, T5), `Kitchen.kt` (T4, T5), `ShoppingList.kt` (T4, T6), `BatchWiseMcp.kt` (T2, T3, T4, T6: separate tool blocks, textual merges only), `Changes.kt`/`State.kt` (T2, and T4 if it adds a map).

### Not in scope here (follow-ups)
- Verifying every figure in 3.3 against the FoodKeeper data file.
- Reading the Walmart.io and Kroger developer terms on image use.
- Checking the household's area types (the `Outside fridge` area holds frozen wings and is typed FRIDGE).
