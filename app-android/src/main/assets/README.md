# Bundled assets

## foods.sqlite

The nutrition database the app matches ingredients against: 8,262 foods from
USDA FoodData Central (Foundation Foods 2026-04-30 and SR Legacy 2018-04),
with nutrients per 100 g and household portions. USDA FoodData Central is
public domain.

It's built by [`tools/usda-builder`](../../../../tools/usda-builder/README.md).
To regenerate it from the repository root:

```bash
python tools/usda-builder/build_usda.py
cp build/usda/foods.sqlite app-android/src/main/assets/foods.sqlite
```

The app copies it into its database directory on first run, and again when
an update ships a file of a different size. It uses FTS5, so the app opens
it with the bundled SQLite driver rather than Android's system SQLite.
