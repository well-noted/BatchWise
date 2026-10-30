# Storage areas

A household names where it keeps food ("Garage freezer", "Kitchen fridge"). Each **area** has an `id`, a
`name` and a **type**, the existing `StorageLocation` (fridge, freezer, pantry, other). The type drives
use-by estimates, freezing and thawing, thaw planning and leftover order exactly as before. The area only
says which one.

## Data

- `Household.storageAreas: List<StorageArea>`. Empty means nobody has made any: the four defaults apply
  (`StorageAreas.list`), with ids derived from the type (`area-fridge`, `area-freezer`, `area-pantry`,
  `area-other`) and names Fridge, Freezer, Pantry, Other. Every phone and the server compute the same four, so
  nothing duplicates. The first add/rename/remove writes the defaults out together with the change.
- `InventoryItem.areaId: String?`. Null means the default area of the item's `location`. An `areaId` that is
  gone, or that names an area of another type than the item's `location`, also falls back to that default
  (`StorageAreas.areaOf`). `location` always stays the area's type, so old phones and old data keep working.
- Names are unique per household (ignoring case). Ids never change on rename. Lookup accepts an id or a name.

## Changes (`core/.../state/Changes.kt`)

| Change (`kind`) | Meaning |
|---|---|
| `upsert_storage_area` | add an area, or rename one (its type never changes) |
| `delete_storage_area` | remove an area; items still naming it read as the default area of their type |
| `set_storage_areas` | put the list back exactly (the inverse of the two above) |
| `move_inventory` + `area` | optional field: move into that area (its type is `to`). Between two areas of one type the keeping clock (`storedOn`) is kept; a change of type restarts it, which is the freeze/thaw rule |

`upsert_inventory_item` from a phone that doesn't know areas (no `areaId`) keeps the existing item's area
while its type is the same.

## MCP / REST

New tools: `list_areas`, `add_area(name, type)`, `rename_area(area, name)`, `remove_area(area, move_items_to?)`.
Changed: `get_inventory(area?)` (items carry `area: {id, name}`), `update_inventory` (`area` on an item),
`move_inventory(id, area?, to?, count?)`, `add_purchase` (`area` per item), `record_cooking(leftover_area?)`.
A location with several areas and no `area` is refused with the choices listed (ask which one). Unknown or
ambiguous names are refused with the valid areas. `remove_area` refuses while the area holds items (count and
the other areas in the message) and accepts `move_items_to`; the last area of a type can only go once nothing
of that type is in it. Writes return `applied` or `proposed`. REST: `GET/POST /api/areas`, `PUT/DELETE
/api/areas/{id}` (`?moveItemsTo=`), `GET /api/inventory/view?area=`, and `area` in the move body.

An area that exists only as a pending proposal can't be named by other writes: the error says it is waiting
for approval. A proposed removal carries its moves, so it is applied as one write.

## Upgrading

- The server must be rebuilt and restarted (new tools and change kinds). Nothing to migrate on disk: old
  snapshots decode (`storageAreas` empty, `areaId` null) and existing items read as the default areas.
- Phones need a rebuild to see and set areas. Old phones skip the new change kinds (they count them as
  "from a newer version") and still get every item move as an item upsert, so they stay correct by type.
  Items an old phone writes without an area read as the default area of their location.
- No resync is needed; a phone that is rebuilt keeps its local data and gets areas from new events. A
  household that wants a phone to pick up areas created before its rebuild should reset its sync cursor (or
  reinstall), because the change feed does not replay old events.
