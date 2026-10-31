# Sync protocol (v1)

Sync is how several phones, and agents working through the server, share one
household. It's **optional**. With no server configured, the app is the
single source of truth on that device.

## Model

The server's audit log *is* the sync feed. Every applied write is one
numbered event:

```jsonc
{ "seq": 42, "id": "…", "at": "2026-10-20T10:00:00Z", "actorName": "phone", "deviceId": "ande-phone",
  "summary": "Plan dinner", "changes": [ { "kind": "upsert_plan_entry", "entry": { … } } ] }
```

- `seq` increases by exactly one per event and never repeats.
- `changes` are the same `Change` objects used for proposals and undo
  (`core/.../state/Changes.kt`, shared by the app and the server), in their
  whole-record form (`Change.wholeRecords`): upserts and deletes of a
  recipe, a plan entry, an inventory item, a person and so on. A targeted
  change a device pushed ("use one can") comes back as the item it made. So
  applying an event on a device is just applying its changes in order, and
  applying one twice does no harm. Older app versions only ever see change
  kinds they know: the batch changes (`start_process`, `log_process`,
  `advance_process`, `finish_process`, `discard_process`) arrive as item
  upserts and deletes. Versions that don't know an item's `process` field
  push items back without it, and the server keeps the process.
  `set_recipe_pairings` and `set_recipe_prep` arrive as the recipe's upsert
  the same way. Drinks on the plan are new kinds every app needs to know:
  `upsert_planned_drink`, `delete_planned_drink` and `set_drink_count`.
- Undo is a normal event, the inverse changes. Devices don't need to know
  about undo.

## Device algorithm

**First sync.** `GET /api/sync/snapshot` returns `{ seq, library, data }`.
Replace local state with it and store `seq` as `lastSeq`.

**Pull.** Repeat `GET /api/sync/changes?after=<lastSeq>&limit=200` until
`events` is empty. Apply each event's changes, then set
`lastSeq = event.seq`. Apply in one local transaction per event.

**Local edits.** Apply them locally right away (the app works offline). Also
append them to an outbox as batches:

```jsonc
{ "summary": "Plan dinner", "at": "<device clock, ISO-8601 UTC>", "changes": [ … ] }
```

**Push.** `POST /api/sync/push`:

```jsonc
{ "deviceId": "ande-phone", "baseSeq": <lastSeq at the time of the edits>, "batches": [ … ] }
```

The response is `{ applied: [seq…], conflicts: [ … ], lastSeq }`. Clear the
pushed batches from the outbox, then **pull**. The device's own events come
back in the feed and re-apply idempotently, because changes are whole-record
upserts.

Order on each sync: push the outbox, then pull. Do it on app start, after
local edits (debounced), and on a periodic WorkManager job.

## Recipe photos

The snapshot's `data.recipeImages` maps a recipe id to the SHA-256 of its photo,
and `set_recipe_image` changes in the feed move it. Only the hash syncs. The
photo bytes are fetched and uploaded over `/api/images` (see
[SERVER.md](SERVER.md#recipe-photos)).

A phone whose `lastSeq` is already past a `set_recipe_image` event (for example
one that ran a build that ignored it) never sees that event again. It checks
with `GET /api/sync/photos`, which returns `{ seq, recipeImages }`, the same map
as the snapshot's without the household, and downloads what differs.

## Inventory photos

`data.inventoryImages` maps `item:<inventory id>` or `food:<food id>` to a photo's
SHA-256 (an item's own picture wins over its food's), and `set_inventory_image`
changes in the feed move it. The bytes use the same `/api/images` store and the same
`GET /api/sync/photos` check, which also returns `inventoryImages`. The field is left
out of the snapshot while empty and defaults to empty when absent, so older apps and
older servers keep working: an older app skips the unknown change kind (it reports "from a
newer version") and shows no picture.

## Store categories

Two things sync. `data.itemCategories` maps `item:<inventory id>` or `food:<food id>` to a store category id (a
built-in name such as `ASIAN`, or a household-made `cat-<slug>`; an item's own setting wins over its food's), moved by
`set_item_category` changes (`{"kind":"set_item_category","itemId":"i1","category":"ASIAN"}`, `category: null` clears).
`data.household.storeCategories` is the household's category list in display order (id, name, emoji, hidden), changed by
`upsert_store_category` (add, rename, re-emoji, hide, or reorder with `position`), `delete_store_category` (household-made
ones only) and `set_store_categories` (puts the list back; the inverse of the other two). Empty means the built-in eighteen;
the first change writes them all out with the new one, so two phones doing the same thing arrive at the same list.
A built-in missing from a saved list is appended on read. Everything else is worked out on the spot from the name, the
food and the shelf-life kind by `StoreCategories.of`, on the phone and the server alike.

Both fields are left out of the snapshot while empty and default to empty when absent, so older apps and older
servers keep working: an older app skips the unknown change kinds (it reports "from a newer version") and shows the
category it works out itself, and it treats an override naming a household-made category as no override. On the phone
the override map lives in the `meta` table under `item-category:` and the category list inside the household row.

## Conflicts

A batch conflicts when an event **after `baseSeq`, from another device or
the server**, touched any of the same record keys. Mergeable changes
(`Change.mergeable`: inventory counts, levels, moves, use-by dates, checks,
cooked marks, and logging, advancing or finishing a batch being made) don't count: they edit part of a record and apply on top of
whatever else happened, so two phones that each use a can both count. Keys look like
`recipe:<id>`, `recipe-image:<id>`, `plan:<id>`, `inventory:<id>`, `person:<id>` and `match:<name>`.
Resolution is **last writer wins per record**, by `at`:

| Case | Outcome | `winner` |
| --- | --- | --- |
| The batch is newer than every conflicting event | It applies | `"device"` |
| The batch is older | It's skipped, and the device's local copy is overwritten by the pull that follows | `"server"` |

Both cases are reported, so the app can say "Ande changed Tuesday's dinner;
your edit from 9:00 was replaced".

A device's own earlier pushes never conflict with it.

## Why this is enough for now, and what's next

- Whole-record last-writer-wins is right for recipes, plan entries and people,
  which are edited rarely and by one person at a time.
- **Known gaps**, deliberately deferred:
  - **Clock skew.** `at` comes from the device clock. Moving to hybrid logical
    clocks (HLC) only changes how `at` is produced, not the protocol.
  - **Merging counters** is done for inventory (`adjust_inventory` and the
    other mergeable changes). A whole-item edit (`upsert_inventory_item`)
    still conflicts with anything else that touched the item. Shopping-list
    checkoffs live on the device for now and will sync as their own small
    records.
  - **Log growth.** The feed is the full history. A device that's been offline
    for a very long time should just take a fresh snapshot. A future
    `GET /api/sync/changes` can answer "snapshot required" once old events are
    compacted.
- Sync needs a **device token** (`token create --admin`). Agent tokens can't
  sync; they use the normal tools and proposals.
