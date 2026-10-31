# Shelf-life sources

Where each keeping time in `core/.../inventory/ShelfLife.kt` comes from. Days are `pantry / fridge / freezer`, then the cap once opened.

## What was and was not verified

The task was to check the figures against the USDA FoodKeeper data. **That could not be done.** On 2026-10-31 the FoodKeeper JSON (`fsis.usda.gov/shared/data/EN/foodkeeper.json`), the foodsafety.gov FoodKeeper page and the FSIS shelf-stable food page all refused the automated fetch (HTTP 403), and a bot-check workaround was not attempted. A web search returned only two relevant statements, read from search-result summaries and not from the pages themselves:

- The FSIS shelf-stable chart lists high-acid canned goods, sauerkraut included, at 12 to 18 months in the pantry and 5 to 7 days in the fridge once opened. (Low-acid canned food is shorter. The code's opened limit of 4 days for jarred and canned food is the cautious side of both.)
- A USDA Agricultural Research Service text says properly acidified, refrigerated pickled products keep acceptable quality for "several months".

So **no number below is a quoted FoodKeeper value**. Every figure is one of:

- **Existing**: unchanged from before this change, whose own comment said "cautious round figures from common food-safety guidance". Not verified here either.
- **J**: judgment, chosen on the cautious (shorter) side where the real range is wide. Not a source.
- **Q**: a quality limit (taste, texture, lift), not a safety limit.
- **FSIS (summary)**: one of the two statements above.

A later pass with the FoodKeeper download (the file is CC0 on data.gov) should replace each J with a quoted value and its row name. Items to check first are marked **check**.

## Kinds added

| Kind id | Pantry / fridge / freezer, opened | Basis |
|---|---|---|
| `FERMENTED_PICKLED` (kimchi, sauerkraut, pickles, olives, capers, jarred garlic) | 365 / 90 / none, opened 60 (kept in the fridge) | Sealed 365: J, under the FSIS 12 to 18 months (summary). Fridge 90 and opened 60: J, under "several months" (ARS summary). Kimchi is judged by taste. **check** |
| `BAKING_AGENTS` (yeast, baking powder and soda, cream of tartar, gelatin) | 365 / 365 / 365, opened 180 | J and Q. Packs print their own date, which is the better guide. **check** |
| `FLOUR_MEAL` (flour, cornmeal, masa, breadcrumbs) | 180 / 365 / 365, opened 180 | J and Q, the shorter end of the 6 to 8 months remembered for white flour. Whole-grain flours go rancid sooner and are not separated out. **check** |
| `PLANT_MILK` | 180 / 14 / none, opened 7 | J. Shelf-stable and refrigerated cartons are not told apart (the name rarely says). A shelf-stable carton kept in the fridge gets 14 days, the cautious side. |
| `CULTURED_DAIRY` (sour cream, cream cheese, cottage cheese, crème fraîche) | none / 14 / none, opened 10 | J. **check** |
| `MUSHROOMS` | none / 7 / 180 | J. Freezing raw is poor, so `freezesWell` is false. **check** |
| `ROOT_FRIDGE` (carrots, baby carrots, parsnips, beets, radishes, turnips) | none / 14 / 240 | J, cautious. Carrots are often cited at 3 to 4 weeks. **check** |
| `ALCOHOL_SPIRITS` | no date | J: distilled spirits are widely said not to spoil (flavour fades, Q). Not verified. |
| `WINE` | 730 / 730 / none, opened 5 | Unopened: J. Opened 5: J, in the usual 3 to 5 days. **check** |
| `WINE_BOX` (bag-in-box) | 365 / 365 / none, opened 28 | J. Makers claim several weeks to a month once opened. |
| `BEER_CIDER` (hard seltzer too) | 180 / 180 / none, opened 1 | J and Q. |
| `SODA_WATER` | 270 / 270 / none, opened 3 | Unopened 270: same as the old drinks figure (existing). Opened 3: J and Q (goes flat). |
| `SUGAR_HONEY` | no date | J: widely said to keep indefinitely. Not verified. |

## Kinds left as they were

All the other kinds are unchanged and unverified (existing). Two worth a look: `SWEETS` is 730 days, long for chocolate (Q), and `DRY_GOODS` is 365 for dry rice and pasta, which keep much longer. They were left because no better figure could be quoted. Salt stays in `SPICES` (730) although it keeps indefinitely. `CANNED` opened stays at 4 days (see the FSIS note above).

## Other behaviour, not figures

- **No date.** A kind with `keeps` gives `UseBy(date = null, basis = "keeps")`, and the server reports `freshness: "ok"`. A date a person gave still wins, and so does a food's own `fridgeDays`/`freezerDays`.
- **Opened in the pantry.** Where a kind has `openedKeepIn = FRIDGE` (jarred and canned food, pickled food, plant milk, wine, boxed wine) and the item is opened and sitting in a pantry area, the hint says to keep it in the fridge once opened. The date is not changed.
- **`freezesWell`.** False for eggs, raw vegetables and fruit (except berries), potatoes and onions, dry goods, unknown food, and every kind in the table above. `canFreeze` is `freezesWell` and freezer days exist and it is not frozen already and (for a leftover) its recipe is freezable. Kinds can still have freezer days for an item someone freezes anyway.
- **Rule order.** The name rules now go from product form to ingredient: pickled and jarred foods, flour, yeast, alcohol, canned sauces, cultured dairy and plant milk come before the ingredient words they contain (garlic, bread, milk, oat, cream, sugar). The USDA groups "Baked Products", "Vegetables and Vegetable Products", "Soups, Sauces, and Gravies" and "Beverages" are the last resort, after the item's name and the food's own name.

## Kind ids

Ids are the enum names. Never rename one; add new ones. Current ids, in declaration order: `LEAFY_GREENS`, `FRESH_HERBS`, `BERRIES`, `ROOT_VEG`, `VEGETABLES`, `FRUIT`, `MILK`, `YOGURT`, `SOFT_CHEESE`, `HARD_CHEESE`, `BUTTER`, `EGGS`, `RAW_POULTRY`, `GROUND_MEAT`, `RAW_MEAT`, `RAW_FISH`, `CURED_MEAT`, `TOFU`, `COOKED`, `BREAD`, `CANNED`, `DRY_GOODS`, `CONDIMENTS`, `OILS`, `SPICES`, `NUTS`, `SNACKS`, `SWEETS`, `BEVERAGES`, `FROZEN`, `LEFTOVERS`, `OTHER`, then the new `FERMENTED_PICKLED`, `BAKING_AGENTS`, `FLOUR_MEAL`, `PLANT_MILK`, `CULTURED_DAIRY`, `MUSHROOMS`, `ROOT_FRIDGE`, `ALCOHOL_SPIRITS`, `WINE`, `WINE_BOX`, `BEER_CIDER`, `SODA_WATER`, `SUGAR_HONEY`. The `kind` text in `get_inventory` is the label, not the id.

## Not done

- Whole-grain flour is not separated from white flour.
- `SEMI_HARD_CHEESE`, soups and cooked-protein kinds from the review are not added (their figures were unverifiable and nobody listed them as wrong live items).
- Refrigerated and shelf-stable plant milk are not told apart.
- Leafy greens stay freezable (J): spinach, kale and chard freeze fine for cooking, but lettuce and salad mixes do not, and the kind cannot tell them apart.
