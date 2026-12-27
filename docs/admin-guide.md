# BarterShops Administrator Guide

**Version**: 1.1.56
**For**: Server administrators and staff
**Last Updated**: 2026-12-27

This guide covers installation, configuration, permissions, the shop modes, and the staff tools of
BarterShops 1.1.56. Facts are read from the source at that version; the file or class is named where
it matters. The full command list is in [api/commands.md](api/commands.md).

---

## Table of Contents

1. [Installation](#installation)
2. [Configuration](#configuration)
3. [Permissions Reference](#permissions-reference)
4. [Commands for Staff](#commands-for-staff)
5. [Shop Modes: Stackable, Exact, Bin](#shop-modes-stackable-exact-bin)
6. [Database](#database)
7. [Administrative Tools](#administrative-tools)
8. [Troubleshooting](#troubleshooting)
9. [Integration](#integration)

---

## Installation

### Requirements

- **Server**: Paper or Spigot for Minecraft 26.1 (`api-version: '26.1'` in `plugin.yml`).
- **Java**: the jar is compiled to Java 21 bytecode.
- **Soft dependencies** (`plugin.yml`): RVNKCore, Vault, WorldGuard, GriefPrevention.
  - `database.mode: shared` (the shipped default) borrows RVNKCore's connection pool and fails
    without RVNKCore. `database.mode: standalone` uses `storage.mysql.*` and works without it.
  - SELL and BUY ("We Buy") shop types are switched off when no Vault economy is present
    (`TypeAvailabilityManager`). Barter shops need no economy.

### Installation Steps

1. Put the jar in `plugins/`. Never overwrite the jar of a running server; stop it first.
2. Start the server. The plugin writes `plugins/BarterShops/config.yml` when the file does not exist.
3. Edit `config.yml` (database, log level).
4. Apply the change with `/shop reload`, or restart for a storage-backend change.
5. Check the version from the console: `version BarterShops`.

### First-Time Setup Checklist

- [ ] Plugin loaded; `version BarterShops` shows the expected number
- [ ] Database configured and reachable (`/shop debug` shows the database type and fallback mode)
- [ ] `bartershops.use` and `bartershops.create` granted to the player group (both default to false)
- [ ] A test shop made with a `[barter]` sign
- [ ] The shop is still there after a restart
- [ ] `general.logLevel` is WARNING on production
- [ ] `debug.allow-test-data` is false everywhere except RVNK Dev

---

## Configuration

### Top-level sections of the shipped `config.yml`

| Section | Purpose |
|---------|---------|
| `database.mode` | `shared` (RVNKCore pool) or `standalone` (own pool) |
| `general.logLevel` | log level for every BarterShops logger |
| `storage` | `type` (`mysql` or `sqlite`), `mysql.*`, `sqlite.*`, `tablePrefix` (default `barter_`) |
| `retention` | trade-record archiving |
| `api` | REST API (`enabled: false` by default) |
| `economy` | `fees`, `taxes`, `mixed_trades` |
| `shop-groups` | groups and co-owners |
| `protection` | region protection provider and limits |
| `notifications` | notification defaults and types |
| `messages` | message text |
| `shop-types.enabled`, `sign-types.enabled` | which of BARTER, SELL, BUY the TYPE screen offers |
| `sign` | sign text templates |
| `debug.allow-test-data` | allows `/shop debug seed` and `/shop debug create` |

> **A new key in the shipped `config.yml` does not reach a server that already has the file.**
> The plugin writes `config.yml` only when it is missing. When a release adds a key, add it to the
> server's file by hand, or rely on the code default. Example: `debug.allow-test-data` reads false
> when the key is missing, which is the safe value.

### `general.logLevel`

The shipped comment lists `DEBUG, INFO, WARNING, SEVERE`. RVNKCore's `LogManager.parseLevel()` also
accepts `FINE`, `WARN`, `ERROR`, `OFF` and `ALL`; any other value runs at INFO.
`/shop debug loglevel <level>` changes the level at runtime **and saves it to `config.yml`**, so a
debugging session stays on across restarts until you set it back.

| Server | Recommended |
|--------|-------------|
| Production | WARNING |
| Staging (Event) | INFO or WARNING |
| Development | DEBUG while debugging, then back |

### `storage`

```yaml
storage:
  type: mysql          # mysql or sqlite
  mysql:
    host: localhost
    port: 3306
    username: <user>
    password: ''
    useSSL: false
    database: bartershops
    tablePrefix: "barter_"
  sqlite:
    database: data.db  # in plugins/BarterShops/
    tablePrefix: "barter_"
```

Never paste a real password into a doc, an issue or a chat. A change of `storage.type` needs a
restart; `/shop reload` says so and keeps the current backend.

### `retention`

Runs 5 minutes after start, then every 24 hours (`RetentionManager`).

| Key | Default in shipped file | Effect |
|-----|-------------------------|--------|
| `retention.enabled` | true | archiving on or off |
| `retention.active-days` | 30 | trade records older than this move from `barter_trade_records` to `barter_trade_records_archive` |
| `retention.action` | archive | only `archive` is implemented |
| `retention.archive-days` | 365 | archive rows older than this are deleted. 0 keeps them forever. The code default, when the key is missing, is 0. |

A change to `retention` needs a restart; `/shop reload` does not restart the scheduler.

### `debug.allow-test-data`

`/shop debug seed ...` (except `status`) and `/shop debug create ...` write and delete real rows in
the shop database. They refuse unless this key is `true`. Keep it false outside RVNK Dev.

---

## Permissions Reference

These are all the nodes in `plugin.yml` for 1.1.56. Nodes that older versions of this guide named
(`bartershops.list`, `bartershops.info`, `bartershops.remove`, `bartershops.nearby`,
`bartershops.admin.inspect`, `bartershops.admin.clear`, `bartershops.admin.reload`,
`bartershops.admin.remove`, `bartershops.admin.trade`, `bartershops.reload`) are not checked by any
code. Remove them from LuckPerms if they were granted.

| Node | Default | Grants |
|------|---------|--------|
| `bartershops.use` | false | trading at shops (customer sign clicks); `list`, `info`, `history`, `nearby`, `rate`, `reviews` |
| `bartershops.create` | false | making a `[barter]` sign and configuring it; `create`, `remove`, `template`, `notifications`, `region`, `stats`, `fee`, `tax` |
| `bartershops.economy.fee` | op | `/shop fee` |
| `bartershops.economy.tax` | op | `/shop tax` |
| `bartershops.group.*` | false | the six group nodes |
| `bartershops.group.list` / `.info` / `.rename` / `.manage` / `.transfer` | false | `/shop group`; `.info` also `/shop shared` |
| `bartershops.group.coowner` | false | `/shop share`, `/shop unshare` |
| `bartershops.admin` | op | every staff command, the bypass on every player command, breaking any shop sign, other players' stats |

Points to know:

- `bartershops.create` does **not** include `bartershops.use`; it has no `children:`. A player who
  owns shops and trades at others needs both.
- Ops do not get `default: false` nodes. An op without `bartershops.create` cannot make a shop sign
  ("You don't have permission to create shops."), even though `bartershops.admin` passes the
  `/shop` commands.
- Only a player in **Survival** mode is a customer (`BarterSign.isCustomer()`). Staff in Creative
  cannot test a trade at another player's shop.

### LuckPerms example

```bash
lp group default permission set bartershops.use true
lp group default permission set bartershops.create true
lp group default permission set bartershops.group.* true
lp group moderator permission set bartershops.admin true
```

---

## Commands for Staff

All need `bartershops.admin` and run from the console unless marked. Details, replies and the full
player list: [api/commands.md](api/commands.md).

| Command | Use |
|---------|-----|
| `/shop debug` | database type, fallback mode, RVNKCore, uptime, log level |
| `/shop debug info <id>` | the full database record of a shop, with every metadata key |
| `/shop debug validate [id]` | sign and chest check for one or all shops |
| `/shop debug stock <id> [amount]` | list the chest contents; with an amount, fill it |
| `/shop debug changeowner <id> <player>` | move a shop to another owner |
| `/shop debug rebind <id> <world> <x> <y> <z>` | point a shop at another chest |
| `/shop debug rename <id> <name>`, `activate <id>`, `deactivate <id>` | edit the record |
| `/shop debug remove <id>` | force-delete a shop and clear it from the cache |
| `/shop debug loglevel [level]` | read or set the log level (saved to `config.yml`) |
| `/shop debug seed <...>`, `/shop debug create <...>` | test data, RVNK Dev only |
| `/shop admin cleanup [confirm]` | list orphaned shops; `confirm` deactivates them |
| `/shop admin stats` | shop count, sessions, version, memory |
| `/shop clear <id>` | empty a shop's chest (cannot be undone) |
| `/shop trade <player> <id> [qty]` | give items from a shop with no payment |
| `/shop reload` | reload config and caches |
| `/shop admingui [shops\|trades\|stats]` | admin menus (players only) |

`/shop inspect` is **not** a staff command. It sets the player's own preferences for the sneak +
right-click info view.

---

## Shop Modes: Stackable, Exact, Bin

Since 1.1.51 (#2845) a shop has one of three inventory modes. Players see the same rules in the
[user guide](user-guide.md#inventory-types).

| Mode | Sells | Chest accepts | Board sign |
|------|-------|---------------|------------|
| **Stackable** | the configured item, in the configured amount | the offering type and the payment types | item and price |
| **Exact** | one exact copy of the configured item (same name, enchantments, damage, contents) | only exact copies (`ExactItemRule`) | item name and price; "Out of stock" when no copy is left |
| **Bin** | any item in the chest at one price; the customer picks it | any single-piece item (`UnstackableItemOnlyRule`) | "Any item" / "(pick one)" and price |

### Which items are single pieces (the hat rule)

`ShopItemRules.isShopUnique()` treats an item as a single piece when its max stack size is 1, **or**
it has custom model data, an item model, a custom name or lore. A hat (a carved pumpkin with a model,
a name and lore) therefore goes to an Exact or Bin shop and keeps all its data, although the plain
item type stacks. The item itself is not changed. Slot-space math still uses the real max stack
size.

### How the mode locks

1. **Stackable or not** is decided by the first item the shop sees: the owner's first `[Setup]`
   left-click with the offering (`BarterSign.configureStackableShop()`), or the first item put in
   the chest (`InventoryValidationListener.handleTypeDetection()`). The shop stores
   `shop_config_type_detected = true` and keeps the choice until the shop is deleted.
2. **Exact or Bin**: the first `[Setup]` click with a single-piece item sets **Exact**. A left-click
   with the same item again switches to **Bin**, and back. Chat confirms each switch. The value is
   saved as `shop_config_nonstack_mode` (`EXACT` or `BIN`).
3. **We Buy (BUY) shops are always Exact** for a single-piece item (#2823, 1.1.56). Buying "any
   item" has no meaning, so `BarterSign.isExactShop()` returns true for every non-stacking BUY shop.
   A second click with the same item does not switch to Bin; chat says
   `A We Buy shop buys exact copies of <item> only. Bin is for selling.` The We Buy chest also
   accepts the item the shop pays with.
4. The TYPE screen shows the locked mode on line 4: `(Inv: STACK)`, `(Inv: EXACT)` or `(Inv: BIN)`.
   Changing the shop type (BARTER, SELL, BUY) on the TYPE screen clears the payment configuration
   but not the inventory mode.

### Reading the mode with `/shop debug info`

`/shop debug info <id>` prints every metadata key. The keys that set the mode:

| Key | Meaning |
|-----|---------|
| `shop_config_is_stackable` | `true` = Stackable; `false` = Exact or Bin. A missing key reads as stackable. |
| `shop_config_nonstack_mode` | `EXACT` or `BIN`. Missing on shops that never chose. |
| `shop_config_type_detected` | `true` once the mode is locked |
| `shop_config_offering`, `shop_config_price_item`, `shop_config_price_amount`, `shop_config_accepted_payments` | the configured items, stored as JSON with a full Bukkit copy (`b64`) since 1.1.36, so potion data, stored enchantments, damage and PDC survive a restart |

### Shops made before 1.1.51

A non-stacking shop saved before the modes existed has no `shop_config_nonstack_mode`. It reads as
**Bin**: any single piece in the chest sells at the one price, picked by the customer. That was the
original non-stackable behaviour. To make such a shop Exact, the owner enters `[Setup]` and
left-clicks with the offering item. Exception: a pre-1.1.51 non-stacking **We Buy** shop is Exact in
game (rule 3 above).

### The Bin picker

A customer left-clicks a Bin shop's sign with the payment (`SignInteraction.processNonStackableTrade()`).
The plugin first checks that the customer has the full payment. It then opens `BinPickerGUI`, titled
"Pick an item": 45 items to a page, arrows in slots 45 and 53 for more pages, and the price on a gold
nugget in slot 49. The menu shows copies; every click is cancelled, so nothing can be taken from it.
Items that match the payment are left out, because payments land in the same chest. A click on an
item closes the menu and opens the normal confirm menu for that one item. When the stock changed in
between, the trade engine refuses it ("Out of stock"). Closing the picker without a click does
nothing.

### Clearing a shop from the cache: `/shop debug remove`

Since 1.1.56 (#2824), `/shop debug remove <id>` does the same clean-up as the owner's delete on the
sign: it removes the shop from the sign cache and the container guard, sets the sign block to air,
and deletes the record. Before 1.1.56 it deleted only the record, so a new shop on the same block
took over the old settings until a restart. The cache clean-up runs only when the sign's world is
loaded; when it is not, only the record is deleted.

---

## Database

Table names with the default prefix `barter_` (`src/main/resources/schema/mysql_schema.sql`):

| Table | Holds |
|-------|-------|
| `barter_shops` | one row per shop: owner, name, type (`BARTER`, `SELL`, `BUY`), sign and chest location, group, active flag, timestamps |
| `barter_shop_metadata` | key/value rows per shop (`shop_id`, `meta_key`, `meta_value`); the `shop_config_*` keys above live here |
| `barter_trade_items` | what a shop offers or accepts |
| `barter_trade_records` | completed transactions |
| `barter_trade_records_archive` | archived transactions (see `retention`) |
| `barter_shop_ratings` | ratings and reviews |
| `barter_shop_groups`, `barter_shop_group_members` | shop groups and co-owners |

`barter_trade_records.trade_source` records how a trade started, for example `ADMIN_OVERRIDE` for
`/shop trade`. Rows written before that column existed have `UNKNOWN`.

### Backups

- **SQLite**: stop the server, copy `plugins/BarterShops/data.db`, start the server.
- **MySQL**: `mysqldump` the database. Do not put the password on the command line in a shared
  shell history.

---

## Administrative Tools

### Looking at one shop

```
/shop debug info <id>
```

Prints name, owner UUID, type, active flag, sign and chest location, group, created time, and every
metadata key in name order. It reads the database, so it works for a shop whose chunk is not loaded.

### Clearing a shop's chest

```
/shop clear <id|x,y,z|world,x,y,z>
```

Empties the container. **This cannot be undone.** The sign chunk must be loaded.

### Removing a shop

| Command | Removes |
|---------|---------|
| `/shop remove <id> --confirm` | cache entry, container guard, sign block, DB record. Needs the sign registered and its chunk loaded. |
| `/shop debug remove <id>` | DB record; also the cache entry, guard and sign block when the world is loaded. Use it for a record with no registered sign. |
| `/shop admin cleanup confirm` | nothing is deleted; orphaned shops are **deactivated** |

The chest and its items stay in every case.

### Reloading

`/shop reload` reloads `config.yml`, the database pool (same backend only), the economy settings, the
enabled shop and sign types, the sign cache and the templates. When the database cannot be read it
keeps the shops in memory (#2119). It does not change: the storage backend, the retention scheduler,
permissions.

`/shop admin reload` is an older, smaller path: config plus `SignManager.loadSignsFromDatabase()`.
Prefer `/shop reload`.

### Force-executing a trade

```
/shop trade <player> <shopId> [qty]
```

Gives items from a shop to an online player. No payment is taken. The trade is recorded with
`trade_source = ADMIN_OVERRIDE`. `qty` must be a positive multiple of the shop's base offering
amount and defaults to it. Use it to reimburse a failed trade or to hand out event rewards.

---

## Troubleshooting

### A player cannot make a shop

- "You don't have permission to create shops.": grant `bartershops.create`.
- "Shops can only be made on a chest or barrel.": shulker boxes, droppers and other containers are
  refused.
- "That container already belongs to a shop.": one container, one shop.
- `/shop create` answers "/shop create does not create shops.": correct behaviour. Shops are made
  only with a `[barter]` sign.

### A player cannot trade

- They must be in Survival mode and hold `bartershops.use` (or `bartershops.create`).
- Trading is a **left-click** with the payment in the main hand. Right-click only shows the next
  payment option on a Barter shop with several options.
- Owners and co-owners cannot trade at their own shop.
- The sign flashes the reason: "Hold payment item", "Need: <n> <item>", "Out of stock",
  "Not configured", "Temporarily unavailable" (database fallback mode).

### A non-stacking shop sells the wrong item, or nothing

Read the mode with `/shop debug info <id>` (see [Shop Modes](#shop-modes-stackable-exact-bin)). A
shop with no `shop_config_nonstack_mode` is a Bin. An Exact shop sells only exact copies; a plain
sword does not fill a "Raven Blade" shop.

### Shops missing after a restart

- `/shop debug` shows the database type and whether fallback mode is active.
- `/shop admin cleanup` lists shops deferred because their world is not loaded.

---

## Integration

### RVNKCore

Soft dependency. With `database.mode: shared` BarterShops uses RVNKCore's connection pool and fails
without it. BarterShops registers its services, including `IShopService`, for other plugins.

### Vault

Needed for SELL and BUY shop types and for listing fees and trade taxes. Without a Vault economy the
TYPE screen offers only BARTER.

### WorldGuard and GriefPrevention

Soft dependencies for region protection (`protection.provider: auto`). `/shop region status` shows
the provider in use.

### PlaceholderAPI

Not implemented in 1.1.56.

---

**Player documentation**: [user-guide.md](user-guide.md) · **Commands**: [api/commands.md](api/commands.md) · **Developers**: [developer-guide.md](developer-guide.md)
