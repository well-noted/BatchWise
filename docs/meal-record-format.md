# BatchWise meal record format (v1)

A record of what one person ate and drank over a range of days, made for
someone outside the household to read: a doctor, a dietitian, or their
software. It's one UTF-8 JSON object. The reference implementation is
`core/.../record/MealRecord.kt` (`MealRecords.build`, `toJson`, `fromJson`,
`toCsv`).

It's made by "Export my meals" on the phone (More), and by the
`export_meal_record` MCP tool on the server.

## What's in it, and what isn't

Only what the person **recorded as had**:

- **Meals marked eaten.** Each person marks their own meals; someone else
  eating the same meal doesn't count. Whether the meal was cooked doesn't
  matter: a meal cooked but not marked eaten is left out, and one marked
  eaten counts even if nobody recorded cooking it.
- **Outside meals logged with their nutrition** (eating out, or a meal
  logged from a photo) for a day on or before the day the record was made.
  The app counts these as eaten without a mark, so the record does too
  (`recordedAs: "logged_meal"`). An outside meal for a later day is left out.
- **Drinks with a count.** Drinks are planned on a day, and each person
  records how many they had. Only drinks with a count are in the record,
  at that count. Planned drinks with no count are left out.

Left out, and only counted in `leftOut`:

- meals that were planned but not marked eaten (`plannedMealsNotEaten`),
- meals planned as skipped (`skippedMeals`),
- planned drinks the person recorded none of (`plannedDrinksNotHad`),
- eaten marks whose meal was later taken off the plan, so there's nothing
  left to describe (`eatenMarksWithoutMeal`).

**A day with no items means nothing was recorded that day, not that nothing
was eaten.** Every day in the range is listed, in order.

## Compatibility rules

- `format` is always `"batchwise-meal-record"`. Readers should reject any
  other value.
- `version` is `1`. Readers should reject versions newer than they know.
- Readers **ignore unknown fields**. Adding an optional field doesn't bump
  `version`; removing, renaming or changing the meaning of one does.
- Fields with a value of `null` are left out of the file. Every field below
  marked *optional* may be missing; every other field is always there.
- Dates are ISO-8601 calendar dates, `yyyy-MM-dd`, in the household's own
  days (no time zone). `generatedAt` is an ISO-8601 date-time with an offset.
- **Every measured number comes with its unit**, as `{"value": 31.5, "unit": "g"}`.
  The only bare numbers are `version` and the counts in `leftOut`.
- Nutrient values are rounded to 0.1, amounts to 0.01.

## Top level

```jsonc
{
  "format": "batchwise-meal-record",
  "version": 1,
  "generatedAt": "2026-10-26T09:00:00Z",   // optional
  "person": { "id": "sam", "name": "Sam" },
  "from": "2026-10-20",                    // first day, inclusive
  "to": "2026-10-23",                      // last day, inclusive (at most 366 days)
  "notes": [ "Only meals and drinks Sam recorded as had are included: ...", ... ],
  "leftOut": {
    "plannedMealsNotEaten": 2,
    "skippedMeals": 1,
    "plannedDrinksNotHad": 1,
    "eatenMarksWithoutMeal": 0,
    "note": "Planned meals and drinks that Sam didn't record as had are not in this record. ..."
  },
  "days": [ Day, ... ],
  "totals": NutrientSet                    // every day added up
}
```

`notes` are sentences for people describing how the record was made. They
say the same things as this document; software can ignore them.

## Day

```jsonc
{
  "date": "2026-10-21",
  "items": [ Item, ... ],                  // meals and drinks, in the order of the day's meals
  "totals": NutrientSet,                   // the items' nutrients added up
  "target": {                              // optional: the person's own daily target
    "energy":       { "value": 2000.0, "unit": "kcal" },
    "protein":      { "value": 150.0,  "unit": "g" },
    "carbohydrate": { "value": 200.0,  "unit": "g" },
    "fat":          { "value": 66.7,   "unit": "g" }
  },
  "differenceFromTarget": { ... },         // optional: totals minus target, same shape; positive is over
  "water": { "value": 1750.0, "unit": "ml" } // optional: plain water the person logged that day
}
```

The target is the one the planner portions meals to: the person's daily
calories and macro split, adjusted for that day (a lighter day, a fast
day). It's set by the household, not by a clinician. `target` is missing
when the day's target is zero.

`water` is the plain water the person logged with the water card or an
assistant, added up for the day. It's missing on days they logged none,
which doesn't mean they drank none. Water has no nutrients and isn't in
`totals`; other drinks are items.

`totals` adds up each item's rounded `nutrients`, so it matches the items
exactly. Items with no known nutrition (`nutrients` missing) add nothing.

## Item

```jsonc
{
  "kind": "meal",                          // "meal" or "drink"
  "date": "2026-10-20",
  "slot": { "id": "lunch", "label": "Lunch" },
  "name": "Chicken Rice Bowl",
  "source": "recipe",                      // see below
  "recordedAs": "marked_eaten",            // see below
  "quantity": { "value": 1.5, "unit": "servings" },
  "recipeId": "bowl",                      // optional
  "cookedOn": "2026-10-18",                // optional: cooked ahead, on this day
  "amountsChangedByPerson": true,
  "ingredients": [ Ingredient, ... ],      // empty for meals eaten out and most drinks
  "volumePerDrink": { "value": 330.0, "unit": "ml" },  // optional, drinks
  "alcoholByVolume": { "value": 5.0, "unit": "%" },    // optional, drinks
  "nutrients": NutrientSet,                // optional: missing when nothing is known
  "nutritionBasis": "ingredients",         // see below
  "estimate": false,
  "estimateReasons": []                    // sentences; empty when estimate is false
}
```

`slot.id` is the meal's id in the person's day template (`breakfast`,
`lunch`, `dinner`, `snack1`, …, or an extra one someone added);
`slot.label` is its name as the app shows it. A drink that isn't with a meal
is in slot `{ "id": "drinks", "label": "On its own" }`, after the meals.

`source`:

| value       | meaning |
|-------------|---------|
| `recipe`    | Made from a recipe in the household's library. `cookedOn` is set when it was cooked on an earlier day and eaten from a container. |
| `leftover`  | Eaten from a container of leftovers planned as its own meal. Nutrition is the person's portion of the recipe the container came from. |
| `eaten_out` | Not cooked from a recipe: a restaurant, takeaway, or a meal logged from a photo. |
| `drink`     | A drink on the day's plan. |

`recordedAs`: `marked_eaten` (the person marked it eaten), `logged_meal`
(an outside meal logged with its nutrition, see above) or `drink_count`
(the person recorded how many they had).

`quantity`: for meals, how many of the person's own portions they had, in
`servings` (`1.5` is half as much again of everything). For drinks, how
many, in `drinks`.

### Amounts are the person's own

A recipe's portion is sized to the person's targets, times their servings.
When the person recorded what they actually had of single ingredients
("4 eggs, not 3"), those amounts replace the portion's for those lines and
aren't multiplied by servings. `amountsChangedByPerson` is true when any
line was changed that way, and each such ingredient has
`changedByPerson: true`. Ingredient amounts are what the app showed: rounded
to amounts a person measures (whole eggs, 5 g of chicken).

### Ingredient

```jsonc
{
  "name": "Chicken breast",
  "amount": { "value": 200.0, "unit": "g" },   // optional: missing for "pepper, to taste"
  "weight": { "value": 200.0, "unit": "g" },   // optional: in grams, when it can be worked out
  "foodId": "usda:171477",                     // optional
  "foodName": "Chicken, broiler, breast, raw", // optional
  "changedByPerson": true,
  "nutritionCounted": true,
  "nutrients": NutrientSet                     // optional: this line's own nutrients
}
```

`amount.unit` is one of: `g`, `kg`, `mg`, `oz`, `lb`, `ml`, `l`, `tsp`,
`tbsp`, `cup`, `fl oz`, `item`, `piece`, `clove`, `slice`, `leaf`, `can`,
`pinch`.

`nutritionCounted` is true when the line is linked to a food in the catalog
and its weight is known, so its nutrients are in the item's. An ingredient's
`nutrients` are rounded on their own, so they can add up to a little more or
less than the item's.

`foodId` starting with `usda:` is a USDA FoodData Central id
(`usda:<fdcId>`). Other ids are foods the household added.

## NutrientSet

```jsonc
{
  "energy":       { "value": 612.4, "unit": "kcal", "lowerBound": false },
  "protein":      { "value": 48.1,  "unit": "g",    "lowerBound": false },
  "fat":          { "value": 18.0,  "unit": "g",    "lowerBound": false },
  "saturatedFat": { "value": 2.9,   "unit": "g",    "lowerBound": false },
  "carbohydrate": { "value": 63.0,  "unit": "g",    "lowerBound": false },  // total, fiber included
  "fiber":        { "value": 6.1,   "unit": "g",    "lowerBound": false },
  "sugar":        { "value": 2.0,   "unit": "g",    "lowerBound": true  },
  "sodium":       { "value": 590.0, "unit": "mg",   "lowerBound": false },
  "alcohol":      { "value": 13.0,  "unit": "g",    "lowerBound": false }   // optional: only where there was some
}
```

Units are fixed: energy in `kcal`, sodium in `mg`, everything else in `g`.

`lowerBound: true` means some of what went into the number had no figure
for that nutrient (USDA has no sugar value for some foods, a drink's label
gives only its calories), so the real amount is **at least** `value`. Sums
are lower bounds when any part is.

`alcohol` is grams of ethanol, worked out from a drink's volume and
strength (ml × ABV% / 100 × 0.789 g/ml). One US standard drink is 14 g.
Its energy is already in `energy` when the drink's calories include it, as
labels do.

## Estimates

`nutritionBasis` says where an item's numbers come from:

| value             | meaning | always an estimate? |
|-------------------|---------|---------------------|
| `ingredients`     | Worked out from the ingredients' weights and the food catalog. | no |
| `recipe_label`    | The recipe's own stated nutrition per serving, scaled to the portion, because too few ingredients are linked to foods. | yes |
| `logged_estimate` | An estimate logged with an outside meal (from a menu, a photo, or someone's guess). | yes |
| `drink_label`     | A drink's stated calories only. | yes |
| `unknown`         | Nothing is known; `nutrients` is missing. | yes |

`estimate` is true, and `estimateReasons` says why in sentences, when any of
these hold:

- the basis is anything but `ingredients`;
- a measured ingredient isn't linked to a food (or its weight can't be
  worked out), so it adds no nutrition: the item is then an undercount;
- the recipe's stated nutrition and its ingredients disagree;
- it's a leftover, worked out from the recipe rather than the container;
- it's a drink (alcohol and calories come from labels or a drink recipe).

Lines like "pepper, to taste" with no amount don't make an item an estimate.

Even `ingredients`-based numbers rest on standard food figures (mostly
USDA), not lab analysis of the meal.

## CSV

`MealRecords.toCsv` (and `export_meal_record` with `format: "csv"`) writes
the same items, one row per meal or drink, without ingredients, days or
targets. A day's water is one more row after that day's items, with `kind`
`water`, `quantity_unit` `ml`, empty nutrient columns and `nutrition_basis`
`none`. RFC 4180: comma-separated, a header row, fields with commas or
quotes quoted, CRLF line ends. Columns:

```
date, slot, kind, name, source, recorded_as, quantity, quantity_unit,
energy_kcal, protein_g, fat_g, saturated_fat_g, carbohydrate_g, fiber_g, sugar_g, sodium_mg, alcohol_g,
lower_bound_nutrients, nutrition_basis, estimate, estimate_reasons
```

Units are in the column names. Nutrient columns are empty when nothing is
known. `lower_bound_nutrients` lists the lower-bound nutrients, separated by
`;` (`sugar;fiber`). `estimate` is `true` or `false`.

## Not covered yet

- Drinks on the phone: the phone exports meals only until it keeps planned
  drinks and counts. The server's export includes drinks.
- Supplements and medication aren't recorded by BatchWise.
