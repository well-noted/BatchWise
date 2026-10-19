# Handoff: local agent (Windows workstation)

You're picking up tasks for **BatchWise**, an open-source Android meal-prep
planner. Read `docs/SPEC.md` and `docs/APP_EXPORT_NOTES.md` first.

A cloud session is building the shared Kotlin engine in `core/`. It can't
reach the Android SDK host, USDA, Open Food Facts, or this machine's files.
Those parts are yours.

## Ground rules (non-negotiable)

1. **Authorship.** Every commit is authored as
   `Thomas E Tuoti <185725658+well-noted@users.noreply.github.com>`. Set it in
   the repo:
   ```
   git config user.name "Thomas E Tuoti"
   git config user.email "185725658+well-noted@users.noreply.github.com"
   ```
   **No `Co-Authored-By` lines and no mention of Claude or AI** in commits, PRs,
   code comments or docs.
2. **No data from that app in git, ever.** That covers:
   - recipe text, titles, ingredient lists and images from
     `C:\Users\tetuo\recipe-export`
   - anything *derived* from them, like name lists, mappings or mined
     substitutions

   Write such outputs to `data/private/`, which is gitignored. Only scripts and
   aggregate counts may be committed. Check `git status` before every commit.
3. **Stay in your lane.** Don't edit `core/`. The cloud session owns it and
   you'll get merge conflicts. If you need a change there, write it in your
   report (see the end).
4. **Branching.**
   - Work on a new branch `local/android-and-data`, created from
     `claude/wizardly-hopper-oisn0a`.
   - Push with `git push -u origin local/android-and-data`.
   - Before you start each task, run `git fetch` and merge
     `origin/claude/wizardly-hopper-oisn0a` into your branch to pick up engine
     changes. Merge; don't rebase.
   - Don't open PRs and don't push to the cloud branch.

## Prerequisites

- JDK 17+ (Android Studio's bundled JBR is fine)
- Android Studio with the latest stable SDK
- Python 3.11+
- Git
- A phone or emulator for test installs

## Task A: Full app export analysis (private output)

The cloud session only saw a truncated 25 MB sample, so its numbers cover
1,759 of 4,596 recipes.

1. Write `tools/export-analyze/analyze.py`. Commit the script.
   - It **streams** `recipes.json`. Use `ijson`, or a brace-matching scanner
     that tolerates truncation.
   - It takes the export path as an argument and never hardcodes it.
2. Run it against the full export. Write everything to `data/private/app-export/`:
   - `ingredient_names.csv`: name, occurrences, units seen, quantity
     min/median/max per unit.
   - `diet_variant_groups.json`: same-title groups and their ingredient diffs,
     e.g. `Greek yogurt, 0% fat` → `Coconut yogurt, plain, dairy-free`.
   - `nutrition_stats.csv`: per recipe, the batch kcal, Atwater check
     `(P*4 + C*4 + F*9) / kcal`, variant count and image-present flag.
3. **Servings check.** The other app portions scale to the user's calories (Thomas is at
   2,200 kcal/day). For the 10 recipes below, ask Thomas how many containers
   and kcal per container the other app showed. Record batch kcal ÷ the answer, so we can
   confirm or replace the importer's yield inference:
   - 5 that he cooks often
   - 5 breakfasts/snacks
4. Put **aggregates only** in your report: counts, distributions, how many
   distinct names, how many variant groups, the Atwater ratio range, the
   servings findings, and any surprises in field shapes. No recipe text.

## Task B: USDA nutrition database builder

1. Write `tools/usda-builder/` in Python. Commit the script and its README.
   - It downloads the FoodData Central **Foundation** and **SR Legacy** CSV
     zips from https://fdc.nal.usda.gov/download-datasets.
   - It writes `build/usda/foods.sqlite`. Don't commit the .sqlite file; it
     will become a release asset.
2. Use exactly this schema. The engine's `Food` model mirrors it:
   ```sql
   CREATE TABLE food (
     fdc_id INTEGER PRIMARY KEY,
     name TEXT NOT NULL,
     data_type TEXT NOT NULL,          -- 'foundation' | 'sr_legacy'
     category TEXT,
     kcal REAL, protein_g REAL, fat_g REAL, carbs_total_g REAL,
     fiber_g REAL, sugar_g REAL, sodium_mg REAL, sat_fat_g REAL
   );                                  -- all nutrients per 100 g edible portion
   CREATE TABLE portion (
     fdc_id INTEGER NOT NULL REFERENCES food(fdc_id),
     unit TEXT NOT NULL,               -- normalized: 'cup','tbsp','tsp','item','slice','clove',...
     amount REAL NOT NULL,             -- e.g. 1.0
     gram_weight REAL NOT NULL,
     modifier TEXT                     -- e.g. 'large', 'chopped'
   );
   CREATE VIRTUAL TABLE food_fts USING fts5(name, content='food', content_rowid='fdc_id');
   ```
3. Nutrient ids:

   | Column | Nutrient id |
   | --- | --- |
   | kcal | 1008 (if missing, fall back to 2047, then 2048) |
   | protein_g | 1003 |
   | fat_g | 1004 |
   | carbs_total_g | 1005 |
   | fiber_g | 1079 |
   | sugar_g | 2000 (or 1063) |
   | sodium_mg | 1093 |
   | sat_fat_g | 1258 |

   If kcal is still missing, compute it with Atwater and log a count of those
   foods.
4. Report: food count, the share with complete macros, the share with at least
   one portion, and the file size.
5. **Private:** produce `data/private/app-export/ingredient_fdc_candidates.csv` with
   the top 3 FTS matches for each imported ingredient name from Task A. Thomas or an
   agent will confirm them later.

## Task C: Android app skeleton

1. Add the `app-android/` module.
   - Kotlin, Jetpack Compose, Material 3, single activity, Navigation Compose.
   - `minSdk 26`, latest stable `targetSdk`/`compileSdk`.
   - `applicationId` and namespace: `io.github.wellnoted.batchwise`.
2. Add `include(":app-android")` to `settings.gradle.kts`. That's your only
   permitted edit outside your own directories. Add the AGP and Compose entries
   to `gradle/libs.versions.toml`. Keep the existing entries.
3. Depend on `project(":core")`, but don't call engine APIs yet; they're still
   moving.
4. Bottom navigation with five placeholder screens: **Plan, Recipes, Lists,
   Kitchen** (inventory/batch cook), **People**.
5. Theme: clean and bright like the other app (generous whitespace, rounded cards, a fresh
   green primary). **Don't copy the other app's logo, colors exactly, or assets.**
   Light and dark themes. Dynamic color off by default, with a toggle later.
6. It must build with `./gradlew :app-android:assembleDebug` and launch on a
   device. Add the run steps to `README.md`.
7. Add `.github/workflows/android.yml`: on push, set up JDK 17 and run
   `./gradlew :core:jvmTest :app-android:assembleDebug`.

## Task D: Walmart cart deep link verification (with Thomas)

Walmart has no consumer cart API, so v1 builds an add-to-cart link. The engine
assumes this format:

```
https://affil.walmart.com/cart/addToCart?items=ITEMID|QTY,ITEMID|QTY
```

It's documented only by community reports, so we need ground truth.

1. Thomas picks 3 real items. The item ID is the trailing number in
   `walmart.com/ip/<slug>/<ITEMID>`.
2. Test on **his Android phone**, signed in to the Walmart app:
   - the format above with quantities 1 and 3
   - `|` URL-encoded as `%7C`
   - one item vs three items
   - the same path on `www.walmart.com/cart/addToCart?items=…`
3. For each variant, record: does it open the Walmart app or the browser? Are
   the items added? Are the quantities respected? Is the existing cart kept or
   replaced? Is there a max item count? (Try 25+ items if feasible.)
4. Check what the Walmart.io Affiliate API needs for product search and prices
   (signup, approval, key signing). Report the requirements; don't sign up on
   Thomas's behalf.

## Task E: Ian's inventory handoff

When Thomas provides it, save it as `docs/handoffs/ian-inventory.md`.

- **Strip secrets** first: API keys, tokens, client secrets, addresses, account
  ids.
- Then summarize what it means for our inventory model (`docs/SPEC.md` §3.9,
  §4 `InventoryItem`) in your report.

## Report back

Write `docs/handoffs/LOCAL_REPORT.md` on your branch, aggregates only. Include:

- the results from each task
- blockers
- the exact Walmart link format that worked
- any requests for changes to `core/`

Push it. Thomas will relay it to the cloud session.
