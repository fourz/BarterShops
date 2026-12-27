# BarterShops Command Reference

**Version**: 1.1.56 (from `pom.xml` and the command classes at that version)
**Last Updated**: 2026-12-27
**Source**: `src/main/java/org/fourz/BarterShops/command/` and `src/main/resources/plugin.yml`

This page lists every `/shop` subcommand that the 1.1.56 code registers. Each fact comes from the
command class named in the table. Help strings in the jar that disagree with the code are listed in
[Help text that disagrees with the code](#help-text-that-disagrees-with-the-code).

---

## Overview

- **Base command**: `/shop`. **Aliases**: `/barter`, `/shops` (`plugin.yml`).
- **Dispatcher**: `ShopCommand`. It checks the permission first, then `requiresPlayer()`. Replies:
  - no permission: `You don't have permission to use this command.`
  - player-only verb from the console: `This command can only be used by players.`
  - unknown verb: `Unknown subcommand: <verb>` and `Use /shop help to see available commands.`
- **Help**: `/shop`, `/shop help` or `/shop ?` lists only the verbs the sender has permission for,
  sorted by name. A `*` marks a verb with worked examples. `/shop help <verb>` prints the
  description, the usage, "Players only" when it applies, the permission node and the examples. The
  examples ship in the jar (`SubCommand.getExamples()`), so `/shop help <verb>` on the server is the
  current source for example lines.
- **Tab completion** offers only the verbs the sender has permission for.

### Who sees what

`bartershops.use` and `bartershops.create` have `default: false` in `plugin.yml`, so the server must
grant them (LuckPerms). Ops do **not** get them automatically: Bukkit gives ops only nodes with
`default: op` or `default: true`. Nearly every verb also accepts `bartershops.admin`
(`default: op`), so an op runs them through that node.

| Sender holds | Verbs in `/shop help` |
|--------------|-----------------------|
| nothing | `inspect` only (its `hasPermission()` always returns true) |
| `bartershops.use` | `history`, `info`, `inspect`, `list`, `nearby`, `rate`, `reviews` |
| `bartershops.create` | `create`, `fee`, `inspect`, `notifications`, `region`, `remove`, `stats`, `tax`, `template` |
| a `bartershops.group.*` node | `group`; `shared` with `group.info`; `share` and `unshare` with `group.coowner` |
| `bartershops.admin` (ops) | every registered verb |

> `plugin.yml` describes `bartershops.create` as "creating and configuring barter shops, and all
> player commands", but the node has no `children:`. It does not include `bartershops.use`. A player
> who owns shops and also trades at other shops needs both nodes.

### Conditional registration

`ShopCommand.registerSubCommands()` skips some verbs when a service is missing. A skipped verb answers
`Unknown subcommand`.

| Verbs | Registered only when |
|-------|----------------------|
| `rate`, `reviews` | `plugin.getRatingService()` is not null (needs the database) |
| `stats` | `plugin.getStatsService()` is not null |
| `fee`, `tax` | `plugin.getEconomyManager()` is not null. `onEnable` always creates it, so these are always registered. Fees and taxes apply only with Vault. |
| `group`, `share`, `unshare`, `shared` | `plugin.getShopGroupService()` is not null |

All other verbs are always registered.

---

## Quick reference

One row per registered subcommand (25), plus `help`. "Console: Yes" means `requiresPlayer()` is
false. "Partial" means the class accepts the console, but some actions inside it need a player.

### Player and owner commands

| Command | Permission (any one of) | Console | Writes | Class |
|---------|-------------------------|---------|--------|-------|
| `/shop help [verb]` | none | Yes | No | `ShopCommand` |
| `/shop create <name>` | `bartershops.create`, `bartershops.admin` | Yes | No. It only explains how to make a shop. | `ShopCreateSubCommand` |
| `/shop list [player] [page]` | `bartershops.use`, `bartershops.admin` | Yes | No | `ShopListSubCommand` |
| `/shop info <id\|username>` | `bartershops.use`, `bartershops.admin` | Yes | No | `ShopInfoSubCommand` |
| `/shop history <shopId> [page]` | `bartershops.use`, `bartershops.admin` | Yes | No | `ShopHistorySubCommand` |
| `/shop nearby [radius]` | `bartershops.use`, `bartershops.admin` | **No** | No | `ShopNearbySubCommand` |
| `/shop remove <id> [--confirm]` | `bartershops.create`, `bartershops.admin` (players: owner only, unless admin) | Yes | Yes, with `--confirm` | `ShopRemoveSubCommand` |
| `/shop rate <shopId> <1-5> [review]` | `bartershops.use`, `bartershops.admin` | Yes, with a player name | Yes | `ShopRateSubCommand` |
| `/shop reviews <shopId>` | `bartershops.use`, `bartershops.admin` | Yes | No | `ShopReviewsSubCommand` |
| `/shop stats [player\|server]` | `bartershops.create`, `bartershops.admin` | Yes, with an argument | No | `ShopStatsSubCommand` |
| `/shop template <save\|load\|list\|delete\|info> [args]` | `bartershops.create`, `bartershops.admin` | Partial | Yes (`save`, `delete`) | `ShopTemplateSubCommand` |
| `/shop notifications [on\|off\|toggle <type>\|list]` | `bartershops.create`, `bartershops.admin` | Yes, with a player name | Yes | `ShopNotificationsSubCommand` |
| `/shop inspect [toggle\|format\|own]` | none | **No** | Yes (own preferences) | `ShopInspectSubCommand` |
| `/shop fee [list]` | `bartershops.economy.fee`, `bartershops.create`, `bartershops.admin` | Yes | No | `ShopFeeSubCommand` |
| `/shop tax [info\|calculate <amount>]` | `bartershops.economy.tax`, `bartershops.create`, `bartershops.admin` | Yes | No | `ShopTaxSubCommand` |
| `/shop region <info\|status>` | `bartershops.create`, `bartershops.admin` | Yes (`info` needs coordinates) | No | `ShopRegionSubCommand` |
| `/shop group <action> ...` | `bartershops.group.list`, `.info`, `.manage`, `.rename`, `.transfer`, `bartershops.admin` | Partial | Yes (most actions) | `ShopGroupSubCommand` |
| `/shop share <groupId> <player>` | `bartershops.group.coowner`, `bartershops.admin` | **No** | Yes | `ShopShareSubCommand` |
| `/shop unshare <groupId> <player>` | `bartershops.group.coowner`, `bartershops.admin` | **No** | Yes | `ShopUnshareSubCommand` |
| `/shop shared <groupId>` | `bartershops.group.info`, `bartershops.admin` | Yes | No | `ShopSharedSubCommand` |

### Admin commands (`bartershops.admin` only)

| Command | Console | Writes | Class |
|---------|---------|--------|-------|
| `/shop admin <reload\|stats\|cleanup [confirm]>` | Yes | `reload`; `cleanup confirm` | `ShopAdminSubCommand` |
| `/shop admingui [shops\|trades\|stats]` | **No** | No | `ShopAdminGUISubCommand` |
| `/shop clear <id\|x,y,z\|world,x,y,z>` | Yes | **Yes. It empties the chest.** | `ShopClearSubCommand` |
| `/shop reload` | Yes | Reloads config and caches | `ShopReloadSubCommand` |
| `/shop trade <player> <shopId> [qty]` | Yes | **Yes. It gives items with no payment.** | `ShopTradeSubCommand` |
| `/shop debug [action] ...` | Yes | Depends on the action, see [/shop debug](#shop-debug) | `ShopDebugSubCommand` |

---

## Shop lookup arguments

`/shop remove`, `/shop clear` and `/shop info` find the shop with `SignManager.findShop()`:

- a shop id (`42`),
- `x,y,z` in the player's current world (players only),
- `world,x,y,z`.

`/shop info` also accepts an owner name, tried after the id and coordinates. The lookup reads the
in-memory sign cache. When the record is in the database but the sign chunk is not loaded, `remove`
and `clear` answer `Shop exists in DB but its sign chunk is not loaded.` and ask you to go there.

---

## Player and owner commands

### /shop create

**This command does not create a shop** (#2462). It ignores its arguments and replies:

```
/shop create does not create shops.
To create a shop: place a chest, put a sign on or above it,
and write [barter] on line 1 of the sign.
```

Only the sign creates a shop. `SignManager.onSignChange()` reacts to `[barter]` on line 1 (case is
ignored). It needs `bartershops.create` and a chest or barrel. A wall sign binds the container behind
it; a standing sign binds the container below it. Replies: `Shop created!`,
`Shops can only be made on a chest or barrel.`, `That container already belongs to a shop.`,
`No container found! Place sign on a chest.`, `Invalid location! Place sign on or above a chest.`,
`You don't have permission to create shops.`

### /shop list

`/shop list [player] [page]`. With no argument it lists **all** shops, 10 per page. A number as the
first argument is a page. A name filters by owner (`Player not found: <name>` when that name never
joined).

### /shop info

`/shop info <id|username>`. Details of one shop. Examples in the jar: `/shop info 123`,
`/shop info Shad0melt`.

### /shop history

`/shop history <shopId> [page]`. Trade history, 5 records per page. The id must be a number
(`x Invalid shop ID: <arg>`).

### /shop nearby

`/shop nearby [radius]`. Players only. Default radius 50 blocks, limited to 1 to 200. Replies
`=== Shops within <r> blocks ===` or `No shops found within <r> blocks.`

### /shop remove

`/shop remove <id> [--confirm]`. A player must own the shop or hold `bartershops.admin`
(`You don't own this shop.`). Without `--confirm` it prints the owner and location and
`Run: /shop remove <id> --confirm`. With `--confirm` it removes the shop from the sign cache and the
container guard, sets the sign block to air, and deletes the database record. The chest and its items
stay. Reply: `Shop removed successfully.`

When the record exists but no sign is registered, the reply points to
`/shop debug remove <id>`.

### /shop rate

`/shop rate <shopId> <1-5> [review]`. A review has at most 200 characters. You cannot rate your own
shop (`✖ You cannot rate your own shop`). From the console the player name comes after the rating:
`/shop rate <shopId> <rating> <playerName> [review]`.

### /shop reviews

`/shop reviews <shopId>`. Average rating, a star breakdown and the reviews. There is no page
argument.

### /shop stats

| Form | Who can run it |
|------|----------------|
| `/shop stats` | a player, for themselves. The console gets `Console must specify a player or 'server'.` |
| `/shop stats <own name>` | the player themselves |
| `/shop stats <other player>` | `bartershops.admin` only (`x Admin permission required to view other players' statistics.`) |
| `/shop stats server` | `bartershops.admin` only (`x Admin permission required for server statistics.`) |

### /shop template

| Action | Console | Notes |
|--------|---------|-------|
| `save <name> [description] [category] [tags]` | No | Template names are unique across all owners. See [Known issues](#known-issues-found-while-writing-this-page). |
| `load <name>` | No | Loading another player's template needs `bartershops.admin`. |
| `list [player\|category:<name>\|tags:<tags>]` | Yes | A player sees their own templates by default; the console sees server presets. |
| `delete <name>` (alias `remove`) | Yes | A player deletes only their own, unless `bartershops.admin`. |
| `info <name>` | Yes | |

### /shop notifications

`/shop notifications [on|off|toggle <type>|list]`. No action, or `list`, shows the current settings.
From the console the first argument is an online player:
`/shop notifications <player> [on|off|toggle <type>|list]`.

`toggle` accepts only `shop_stock_low`, `shop_sale`, `review_received`, `price_change` and `system`
(`PLAYER_CONFIGURABLE_TYPES`). Other types answer `That notification type cannot be toggled.`

### /shop inspect

`/shop inspect [toggle|format|own]`. Players only. These are the player's own settings for the shop
info that a sneak + right-click on a sign shows.

| Action | Effect |
|--------|--------|
| (none) | show the current settings |
| `toggle` | info display on or off |
| `format <chat\|actionbar>` | where the info appears |
| `own` | show info for own shops only |

This is **not** a staff tool. For the full record of a shop, use `/shop debug info <id>`.

### /shop fee and /shop tax

- `/shop fee [list]`: the listing-fee schedule.
- `/shop tax [info|calculate <amount>]`: the trade-tax rate, or the tax on an amount.

A `bartershops.admin` sender also sees the total collected, when it is above zero.

### /shop region

- `status`: provider, enabled, available, auto-protect radius, max shops per player.
- `info`: protection at the player's location. The console gives coordinates:
  `/shop region info <x> <y> <z> [world]`.

### /shop group

| Action | Console | Notes |
|--------|---------|-------|
| `list [player]` | Yes, with a player name | The player argument is used only with `bartershops.admin`. |
| `info <groupId>` | Yes | |
| `rename <groupId> <name...>` | No | |
| `add <shopId> <groupId>` | No (`This action requires a player sender.`) | |
| `remove <shopId>` | No | |
| `transfer <groupId> <player>` | No | |
| `create <name...>` | No | |
| `delete <groupId>` | No | |
| `coowner <add\|remove> <groupId> <player>` | No | Handled, but not in the usage line. |

The class checks only that the sender holds one group node; it does not check the node that matches
each action. Ownership is checked in the group service.

### /shop share, /shop unshare, /shop shared

- `/shop share <groupId> <player>`: add a co-owner. Players only.
- `/shop unshare <groupId> <player>`: remove a co-owner. Players only.
- `/shop shared <groupId>`: list co-owners. Console allowed.

---

## Admin commands

### /shop admin

| Action | Effect |
|--------|--------|
| `reload` | reloads `config.yml` and calls `SignManager.loadSignsFromDatabase()`. Reply: `Configuration and shop data reloaded successfully!` |
| `stats` | total shops, active sessions, plugin version, memory |
| `cleanup` | lists deferred shops (world not loaded) and orphaned shops. **Read-only.** |
| `cleanup confirm` | deactivates every orphan in the list. Reply: `Deactivated <n> orphaned shop(s).` |

`/shop admin` with no action also prints
`Log level and seed commands: /shop debug loglevel | /shop debug seed`.

### /shop admingui

`/shop admingui [shops|trades|stats]`. Players only. No argument opens the shop browser. Aliases:
`shop` and `browser`; `trade` and `history`; `statistics` and `analytics`.

### /shop clear

`/shop clear <id|x,y,z|world,x,y,z>`. Empties the shop's container. **This cannot be undone**; the
items go to no one. Reply: `Shop inventory cleared!` and the number of stacks removed. The plugin
logs the action at INFO.

### /shop reload

Reloads `config.yml`, the database pool (when the storage backend did not change), the economy
settings, the enabled shop and sign types, the sign cache (`SignManager.reloadSignsFromDatabase()`)
and the templates. A changed storage backend needs a restart; the reply says so. When the database
cannot be read, it keeps the shops that are in memory and warns
`Configuration reloaded, but the shop database could not be read: ...` (#2119).

### /shop trade

`/shop trade <player> <shopId> [qty]`. Gives items from a shop to an **online** player with no
payment. The trade is recorded with source `ADMIN_OVERRIDE`. `qty` must be a positive multiple of the
shop's base offering amount; it defaults to that amount. Failure replies include
`x Player '<name>' is not online.`, `x Shop #<id> not found or not loaded.`,
`x Shop #<id> has no configured offering item.`, `x Quantity must be a multiple of <n> ...` and
`x Shop #<id> has insufficient stock. ...`. Success: `+ Traded <qty>x ...`.

### /shop debug

`bartershops.admin`, console allowed. With no action it prints the database type, fallback mode,
RVNKCore integration, uptime and log level.

| Action | Writes | Notes |
|--------|--------|-------|
| `loglevel [level]` | **Yes.** Saves `general.logLevel` to `config.yml`. | No level: shows the current value. The usage line offers `DEBUG\|INFO\|WARN\|OFF`. |
| `seed <minimal\|standard\|stress\|cleanup [uuid]\|status>` | **Yes**, except `status` | Seeds 10, 100 or 1000 base records, or deletes test data. Refused unless `debug.allow-test-data: true` (`Test-data commands are disabled on this server.`). Keep that key false outside RVNK Dev. |
| `diagnostics` | No | memory, manager status, service status |
| `changeowner <shopId> <playerName>` | **Yes** | transfers ownership and reports the sessions invalidated |
| `stock <shopId> [amount]` | **Yes** when `amount > 0` | no amount or 0: lists the chest contents. `amount > 0`: fills the chest with the configured offering. |
| `validate [shopId]` | No | checks the sign and chest of one shop, or of all shops |
| `rebind <shopId> <world> <x> <y> <z>` | **Yes** | moves the chest binding |
| `create <name> <world> <x> <y> <z> <ownerName>` | **Yes.** Places blocks and a DB row. | Refused unless `debug.allow-test-data: true`. The owner must have joined the server. Places a chest at x,y,z when that block is air, and an oak sign at y+1. |
| `remove <shopId>` | **Yes** | Force-deletes the DB record. When the sign world is loaded, it also clears the shop from the sign cache and the container guard and removes the sign block (#2824, 1.1.56). A new shop on the same block then does not take the old settings. Reply: `✓ Shop #<id> (<name>) removed from database.` |
| `rename <shopId> <name...>` | **Yes** | |
| `activate <shopId>`, `deactivate <shopId>` | **Yes** | sets the active flag |
| `info <shopId>` | No | name, owner UUID, type, active, sign and chest location, group, created time, and **every metadata key**, sorted by name (for example `shop_config_nonstack_mode`) |

---

## Permission nodes

From `src/main/resources/plugin.yml`. No other nodes exist in 1.1.56. Nodes that older docs name,
such as `bartershops.list`, `bartershops.admin.inspect`, `bartershops.admin.trade` or
`bartershops.template.save`, are not checked by any code.

| Node | Default | Checked by |
|------|---------|------------|
| `bartershops.use` | false | `list`, `info`, `history`, `nearby`, `rate`, `reviews`; customer clicks on a shop sign |
| `bartershops.create` | false | `create`, `remove`, `template`, `notifications`, `region`, `stats`, `fee`, `tax`; making a `[barter]` sign; owner configuration clicks |
| `bartershops.economy.fee` | op | `fee` |
| `bartershops.economy.tax` | op | `tax` |
| `bartershops.group.*` | false | parent of the six group nodes below |
| `bartershops.group.list` | false | `group` |
| `bartershops.group.info` | false | `group`, `shared` |
| `bartershops.group.rename` | false | `group` |
| `bartershops.group.manage` | false | `group` |
| `bartershops.group.coowner` | false | `share`, `unshare` (not `group`) |
| `bartershops.group.transfer` | false | `group` |
| `bartershops.admin` | op | every admin verb; the bypass on every other verb; breaking another player's sign; other players' stats |

---

## Help text that disagrees with the code

Strings in the 1.1.56 jar. The tables above describe what the code does.

| Where | Says | Code does |
|-------|------|-----------|
| `/shop debug seed` with no action (`SeedSubCommand.showUsage`, `getUsage`) | `/shop admin seed ...` | Seed runs only as `/shop debug seed ...`. `/shop admin seed` answers `Unknown admin action: seed`. |
| `/shop debug` usage line | leaves out `changeowner` | `changeowner` is handled and is listed in the `/shop debug` output |
| `/shop group` usage line | leaves out `coowner` | `coowner <add\|remove> <groupId> <player>` is handled |
| `/shop create <name>` usage line | takes a name | the name is ignored and nothing is created |
| `ShopTradeSubCommand` Javadoc | permission `bartershops.admin.trade` | checks `bartershops.admin` |

## Known issues found while writing this page

Not fixed here. Listed for triage.

- `/shop debug loglevel <value>` saves any string to `config.yml` and echoes it back. RVNKCore's
  `LogManager.parseLevel()` turns an unknown value (a typo) into INFO, so the reply and the file show
  a level that is not the one in effect.
- `/shop template save` stores a placeholder (type BARTER, no shop configuration).
  `/shop template load` says `Place a sign to create a shop with this template`, but no code applies
  the template to the next sign.
- `/shop group` lets a holder of any one group node run every action. The per-action nodes in
  `plugin.yml` are not checked.
