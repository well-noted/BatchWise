# Another app's recipe export — importer notes

Findings from inspecting a personal export from another meal-prep app, used to design
its importer (`AppExportImporter`).
**No data from that app belongs in this repository.** The importer reads the user's own
files at runtime.

## Layout

```
<export folder>/
  recipes.json      # array of recipe objects (the full file is large; stream it)
  images/           # recipe_{id}.jpg
  README.txt
```

## Recipe object

```jsonc
{
  "id": 1,
  "title": "...",
  "intro": "...",
  "prep_time_minutes": 25,
  "servings": 1,                    // always 1 in the export, see below
  "is_freezable": false,
  "is_meal_preppable": true,
  "image": "images\\recipe_1.jpg",  // Windows separator; .jpg (the README says .png)
  "nutrition_batch":       { "calories", "protein_g", "fat_g", "net_carbs_g",
                             "total_carbs_g", "fiber_g", "sodium_mg", "sugar_g" },
  "nutrition_per_serving": { same keys },
  "macro_variants": [ { "variant_id", "variant_name": "p43-c26-f31",
                        "target_ratio": { "protein_pct", "carbs_pct", "fat_pct" },
                        "nutrition": { same keys } } ],
  "ingredients": [ { "ingredient_id", "ingredient", "quantity", "unit", "prep" } ],
  "steps": [ "free text", ... ]
}
```

## Full-export findings

The full export has 4,596 recipes (66 MB).

- **Ingredients:** 348 distinct ingredient names, across 47,178 ingredient rows.
- **Same-title groups:** 1,111 groups, covering 4,131 recipes. They come in
  three kinds:
  - **size variants:** the same ingredients with different quantities
  - **diet variants:** one-to-one ingredient swaps
  - **different recipes:** unequal adds and removes

  `DietVariantGrouper` classifies each member and mines substitutions only from
  diet variants.
- **Energy check:** The export's kcal matches net-carb Atwater within ±5% for 84.6% of
  recipes, against 68.8% for total carbs. The importer flags outliers against
  net carbs.
- **Placeholder record:** id `1000000` has no ingredients and dummy nutrition.
  The importer skips records like it.
- **Yield:** The other app portions per person per day, not by containers. One serving
  is sized as the household members' combined kcal for a main meal, and the
  result is marked as inferred. It only affects the "as written" view, since
  planning re-portions per person.

## Observations (from 1,759 fully parsed records)

- **`servings` is always 1**, and `nutrition_batch` equals
  `nutrition_per_serving`. The true container count is lost. The batch numbers
  look like a full multi-serving prep (median about 935 kcal, max about
  5,400 kcal). The importer will infer a yield by dividing the batch kcal by a
  target meal size, and let the user correct it. The other app scales batches to the
  user's calories: Thomas was at 2,200 kcal/day when he exported. See SPEC open
  question #3.
- **`ingredient_id` is unique per row** (17,101 ids for 17,101 rows), so it is
  not a food id. There are only **about 327 distinct ingredient names**. Food
  matching should key on the normalised name, and mapping them all to USDA
  foods is a small, one-time job.
- **Units**: `g` (56%), none (16%, "to taste" or spray), `ml`, `tsp`, `item(s)`,
  `tbsp`, `clove(s)`, with one `cup` and one `leaves`. The data is mostly
  metric, which is good for computed nutrition.
- **No per-ingredient nutrition.** Only recipe totals are given. We will compute
  nutrition from Foods and keep the export's totals as a reference check.
- Calories roughly follow Atwater: P×4 + C×4 + F×9 lands between the
  total-carb and net-carb figures. Expect a ±5% reconciliation tolerance.
- **`macro_variants`**:
  - 1,187 of 1,759 recipes have none.
  - The rest have up to about 95.
  - Variants keep kcal fixed and shift P/C/F, which is component balancing (see
    SPEC §3.5).
  - Import the variant *names* as macro-profile presets. Don't store the
    per-recipe variant nutrition, because our engine recomputes it.
- **Duplicate titles are diet variants.** For example, "Banana & Nut Butter
  Toast" appears 11 times, with swaps like:
  - Greek yogurt → coconut yogurt (dairy-free)
  - whey → plant protein
  - rye → gluten-free bread

  This is the "recipes locked behind diets" problem. The importer should offer
  to **collapse same-title groups** into one canonical recipe plus
  substitution rules mined from the ingredient diffs. Those mined rules stay in
  the user's local database.
- **Steps are plain text** with embedded timings and equipment ("Cook in the
  microwave for 8-10 minutes", "bake for 40-50 minutes at 400°F"). They are good
  input for the step-annotation heuristics used by batch cook mode.

## Robustness requirements

- Stream-parse the file and tolerate truncation. The sample we inspected was
  cut off mid-record, and the importer must keep every complete record and
  report the remainder.
- Normalise both `\` and `/` in image paths. Accept any image extension. A
  missing image is not an error.
- The import is idempotent. Re-running it updates records keyed by the export's `id`
  and never duplicates them.
