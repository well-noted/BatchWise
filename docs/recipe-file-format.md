# Recipe file format (batchwise-recipes v1)

A recipe file moves recipes from one household to another: shared from the
phone (a recipe's Share button, or Recipes → ⋮ → Select recipes to share /
Share all recipes), or by an agent with the `export_recipes` and
`import_recipes` MCP tools. Files are named `<recipe-title>.batchwise.json`,
or `<n>-recipes.batchwise.json` for several, and sent as `application/json`.

The reference implementation is `core/.../interchange/RecipeFile.kt`
(`RecipeFiles` reads and writes it, `RecipeImport` brings it into a
household).

```jsonc
{
  "format": "batchwise-recipes",   // required
  "version": 1,                    // required; readers refuse versions newer than they know
  "generator": "BatchWise for Android",
  "exportedAt": "2026-10-27T09:00:00Z",
  "recipes": [ ... ],              // recipes in the BatchWise JSON format (docs/FORMAT.md), as save_recipe takes them
  "foods": [ ... ],                // the household's own foods those recipes use (docs/FORMAT.md, Food)
  "photos": [                      // optional, left out when there are none
    { "recipeId": "lentil-soup", "mediaType": "image/jpeg", "data": "<base64>" }
  ]
}
```

## What goes in

- **Recipes**: everything a recipe has: servings, ingredients with amounts,
  units, roles and the food each is linked to (`foodId`), steps, prep style
  (`prep`), tags (meal categories are tags such as `meal:main`), pairings,
  storage, intro, source and process.
- **Paired drinks**: a drink recipe a recipe is paired with comes along, so
  the pairing still points at it.
- **Foods**: only the household's own foods (ones a person added, scanned or
  imported), in full: name, nutrition per 100 g, density, unit weights,
  traits, aisle. Foods from the built-in USDA database are left out: every
  BatchWise has them, so their ids (`usda:…`) match as they are.
- **Photos**: embedded as base64. The phone shrinks them to 800 px on the
  long edge (JPEG, quality 80) and includes them by default for up to 20
  recipes; for more, it asks. `export_recipes` includes the server's stored
  photos only with `include_photos: true`.

People, plans, inventory and match memory are never in a recipe file.

## Importing

1. The file is read and summarised before anything changes ("3 recipes:
   Lentil soup, Chili and Overnight oats").
2. A recipe the household already has, by **id** or by **title** (case and
   spacing ignored), is either:
   - **Keep both** (default): added beside it. If the id is taken it gets a
     new one (`lentil-soup-2`).
   - **Replace**: saved over the household's copy, keeping the household's
     id, so meals planned with it stay planned.
3. Each ingredient's food: kept if the household has it (built-in foods
   included); otherwise taken from the file's `foods`, matched by name to one
   of the household's own foods, else created. A food that is neither here
   nor in the file is unlinked, and the line goes through ingredient
   matching; names that can't be decided land in the match review.
4. Pairings and forks (`parentId`) that point at recipes in the file follow
   their new ids. A pairing whose drink recipe is nowhere keeps its name and
   numbers without the link.
5. Everything is saved as **one change**, so one Undo takes it all back.
   On the phone, photos written for the import stay on disk after an undo,
   like any recipe photo.

A recipe exported and imported into an empty household comes out the same
(`RecipeFileTest.roundTripsIntoAnEmptyHousehold`).

Readers also accept a BatchWise library document (`"format": "batchwise"`,
its recipes and foods), a single recipe object, or a list of recipe objects.

## Compatibility

As for docs/FORMAT.md: readers ignore unknown fields, adding an optional
field doesn't bump `version`, and removing, renaming or changing the meaning
of a field does.

## MCP tools

- `export_recipes` `{recipe_ids: [...]}` or `{all: true}`, optional
  `include_photos`: returns the file as JSON.
- `import_recipes` `{file: <the file as an object or text>}`, optional
  `on_conflict` (`keep_both` or `replace`) and `dry_run`: reports conflicts,
  the ids each recipe is saved under, foods created and lines left to match,
  then submits one change (applied, or proposed for a person to approve).
  Run `match_ingredients` afterwards when it says lines need matching.
