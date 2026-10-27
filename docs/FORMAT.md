# BatchWise JSON format (v1)

The interchange format for backups, shared recipe sets and dataset imports.
It's one UTF-8 JSON object. The reference implementation is
`core/.../interchange/BatchWiseJson.kt`.

```jsonc
{
  "format": "batchwise",        // required
  "version": 1,                 // required; readers reject versions newer than they know
  "generator": "BatchWise 0.1", // optional
  "foods": [ ... ],
  "recipes": [ ... ],
  "substitutions": [ ... ],
  "substitutionFeedback": [ ... ],
  "macroProfiles": [ ... ],
  "dayTemplates": [ ... ]
}
```

Every section is optional, so a file holding a single recipe is valid.
To send recipes to another household, use a recipe file instead
(docs/recipe-file-format.md): it wraps these recipes with the foods and
photos they need.
**People, plans, logs and inventory are not part of this format.** They're
personal data and move through sync, not shared files.

## Compatibility rules

- Readers **ignore unknown fields**. Adding an optional field doesn't bump
  `version`.
- Removing a field, renaming one, or changing its meaning bumps `version`.
- Writers emit default values explicitly, so a file keeps its meaning even if
  a default changes in a later release.
- Units are the enum names below, and amounts are plain numbers. Nutrients on
  foods are **per 100 g**.

## Recipe

```jsonc
{
  "id": "web-3kd9a",             // stable; re-importing the same source updates it
  "title": "Lentil Soup",
  "servings": 6,                 // the yield the listed quantities make
  "servingsInferred": false,     // true when an importer guessed the yield
  "intro": "…",
  "version": 1,
  "parentId": null,              // set on forks
  "tags": ["soup", "vegan"],
  "prepMinutes": 55,
  "storage": { "freezable": true, "fridgeDays": 4, "freezerDays": 90, "reheat": "…" },
  "source": { "kind": "url", "url": "https://…", "externalId": null },
  "imageRef": "https://… or a relative path",
  "declaredNutritionPerServing": { "kcal": 310, "proteinG": 18, … },  // reference only, never used for scaling
  "process": null,               // optional: making it starts a batch that takes days, e.g. { "template": "sauerkraut" }
                                 // or { "kind": "hot sauce", "stages": [{ "name": "Ferment", "minDays": 7, "maxDays": 21 }] }
  "prep": "FRESH",               // optional, left out when BULK (the default): FRESH is made each time it's eaten, never ahead
  "pairings": [                  // optional, left out when empty: drinks with alcohol that go with it
    { "name": "Dry riesling", "note": "Cuts the richness", "alcoholic": true,
      "servingMl": 150, "abv": 12, "kcal": 120 },                       // one drink: counted by calories and alcohol
    { "name": "Bloody Mary", "alcoholic": true, "recipeId": "bloody-mary",  // a drink recipe: its own nutrition counts
      "servingMl": 250, "abv": 8 }
  ],
  "ingredients": [
    {
      "name": "red lentils",
      "foodId": "usda:172420",   // null until matched to a food
      "quantity": 2,             // null means unmeasured ("to taste")
      "unit": "CUP",
      "prep": "rinsed",
      "role": "CARB",            // PROTEIN | CARB | FAT | VEG | FLAVOR | FIXED
      "bounds": null,            // optional { "min": 0.5, "max": 2 }, relative to the dish's scale
      "optional": false,
      "sourceText": "2 cups red lentils, rinsed"
    }
  ],
  "steps": [
    {
      "text": "Simmer for 25 minutes.",
      "annotation": {            // optional; recomputed when missing
        "minMinutes": 25, "maxMinutes": 25, "passive": true,
        "equipment": ["STOVETOP"], "tempF": null, "phase": "COOK", "alternative": null
      }
    }
  ]
}
```

**Units**:

| Kind | Values |
| --- | --- |
| Mass | `G`, `KG`, `MG`, `OZ`, `LB` |
| Volume | `ML`, `L`, `TSP`, `TBSP`, `CUP`, `FL_OZ` |
| Count | `ITEM`, `PIECE`, `CLOVE`, `SLICE`, `LEAF`, `CAN`, `PINCH` |

**Step phases**: `PREP`, `COOK`, `PACK`, `SERVE`.

## Food

```jsonc
{
  "id": "usda:171077",
  "name": "Chicken breast, raw",
  "per100g": { "kcal": 120, "proteinG": 22.5, "fatG": 2.6, "carbsTotalG": 0, "fiberG": 0,
               "sugarG": 0, "sodiumMg": 45, "satFatG": 0.6,
               "missing": ["SUGAR"] },     // unknown values: stored as 0, but only a lower bound
  "densityGPerMl": null,               // needed for volume ↔ weight
  "unitWeightsG": { "item": 174 },     // grams per count unit
  "traits": ["POULTRY"],               // what diets and allergens are checked against
  "defaultRole": "PROTEIN",
  "storeSection": "Meat",
  "fridgeDays": 2, "freezerDays": 270, "thawHours": 24,
  "aliases": ["chicken breast"],
  "category": "Poultry Products",
  "source": { "kind": "usda", "usdaFdcId": 171077, "dataType": "sr_legacy" },
  "traitsVerified": false              // traits were inferred; show allergen flags as unconfirmed
}
```

**Traits**:

| Group | Values |
| --- | --- |
| Meat & fish | `RED_MEAT`, `PORK`, `POULTRY`, `FISH`, `SHELLFISH`, `OTHER_ANIMAL` |
| Other animal products | `DAIRY`, `EGG`, `HONEY` |
| Common allergens | `GLUTEN`, `WHEAT`, `TREE_NUT`, `PEANUT`, `SOY`, `SESAME` |
| Other | `ALCOHOL` |

## Macro profile

```jsonc
{ "id": "high_protein", "name": "High protein",
  "split": { "kind": "percent", "protein": 40, "carbs": 30, "fat": 30 } }
// "split" can also be:
//   { "kind": "grams", "proteinG": 180, "carbsG": 200, "fatG": 70 }
//   { "kind": "protein_per_kg", "proteinGPerKg": 2.0, "fatPercent": 30 }
```

## Day template

```jsonc
{ "id": "16_8", "name": "16:8", "kcalMultiplier": 1.0,
  "occasions": [ { "id": "lunch", "label": "First meal", "kcalShare": 45 }, … ] }
```

## Substitution and feedback

```jsonc
{ "id": "s1", "fromFoodId": "…", "toFoodId": "…", "ratio": 0.9,
  "context": "savory", "satisfies": ["dairy_free"], "notes": "…" }
{ "substitutionId": "s1", "rating": "WORKED", "recipeId": "…", "by": "ande", "note": "…" }
```

Ratings are `WORKED`, `MEH` and `FAILED`.
