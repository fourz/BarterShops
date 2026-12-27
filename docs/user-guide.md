# BarterShops User Guide

**Version**: 2.0-SNAPSHOT
**For**: Players and Shop Owners
**Last Updated**: February 10, 2026
**See Also**: [Sign UI/UX System Design](docs/SIGN_UI_UX.md) for detailed technical reference

Welcome to BarterShops, a modern item-for-item trading system for Minecraft. This guide will help you create and manage your own barter shops with the latest features including ratings, templates, statistics, and economy integration.

---

## Table of Contents

1. [Getting Started](#getting-started)
2. [Creating Your First Shop](#creating-your-first-shop)
3. [Shop Modes and Types](#shop-modes-and-types)
4. [Trading at Shops](#trading-at-shops)
5. [Rating and Reviewing Shops](#rating-and-reviewing-shops)
6. [Shop Templates](#shop-templates)
7. [Viewing Statistics](#viewing-statistics)
8. [Economy Features](#economy-features)
9. [Region Protection](#region-protection)
10. [Managing Your Shops](#managing-your-shops)
11. [Notifications](#notifications)
12. [Commands Reference](#commands-reference)
13. [Troubleshooting](#troubleshooting)

---

## Getting Started

### What is BarterShops?

BarterShops enables player-to-player trading without currency (barter mode) or with economy integration for buy/sell shops. You set up a shop by placing a chest and sign, then configure what items you want to trade. Other players can interact with your shop to exchange items.

**Key Features:**
- Item-for-item barter trading (no money required)
- Economy integration with Vault (buy/sell shops)
- Sign-based shop interfaces
- Chest-backed inventory storage
- Trade ratings and reviews
- Shop templates for quick setup
- Comprehensive statistics tracking
- Region protection (WorldGuard/GriefPrevention)
- Web API for external integrations

### Requirements

To create a barter shop, you need:
- **Permission**: `bartershops.create` to make and set up a shop. To trade at other players' shops
  you need `bartershops.use`. Both nodes are `default: false` in `plugin.yml`, so the server grants
  them; ask staff if a sign answers "You don't have permission to create shops."
- **Materials**:
  - 1 chest or barrel (to store traded items)
  - 1 sign (any wood type)
  - Items to trade

---

## Creating Your First Shop

### Step 1: Place Your Chest

1. Choose a location for your shop
2. Place a chest on the ground
3. This chest will store items from trades

**Tip**: Build in a protected region (WorldGuard/GriefPrevention) to prevent griefing.

### Step 2: Create the Shop Sign

A shop is made only with a sign. There is no command that makes one.

1. Put a sign **on the side of** your chest (a wall sign binds the chest behind it), or **on top
   of** it (a standing sign binds the chest below it).
2. Write `[barter]` on the first line (upper or lower case).
3. Chat says **"Shop created!"** and the sign changes to `[Setup]`.

`/shop create` does not make a shop. It only answers "/shop create does not create shops." and
repeats the steps above.

If the sign is refused, chat says why: "Shops can only be made on a chest or barrel.",
"That container already belongs to a shop.", "No container found! Place sign on a chest." or
"Invalid location! Place sign on or above a chest."

**Listing fees**: `/shop fee list` shows a fee schedule, but 1.1.56 does not charge a fee when you
make a shop.

### Step 3: Set What You Sell

The new sign is in **SETUP mode**:
```
[Setup]
L-Click with
item to set
offering
```

1. **Hold the item you want to sell**, in the amount for one trade (for example 16 oak logs).
2. **Left-click the sign.** Chat says "+ Offering set: 16x Oak Log".
3. The item locks the shop's inventory type (see [Inventory Types](#inventory-types)). A stackable
   item makes a stackable shop. A non-stacking item makes an Exact shop; click again with the same
   item to make it a Bin.

Putting the first item in the chest also locks the inventory type, but it does **not** set the
offering. You still need the left-click in step 3.

### Step 4: Set the Price

1. **Hold the payment item** (what customers must give you), in the amount you want per trade.
   - Example: 3 diamonds
2. **Left-click the sign** again.
   - **Barter** shop: each left-click adds that item as a payment option, or adds the held amount to
     it. Sneak + left-click lowers it, and removes it at zero. A shop can accept several payments.
   - **Sell / We Buy** shop: the first left-click sets the currency item at a price of 1. Later
     clicks with the same item add the held amount; sneak + left-click lowers it by the held amount.
     A click with a different item changes the currency and resets the price to 1.
3. The payment cannot be the same item as the offering; chat says so if you try.

The sign goes back to the board 10 seconds after your last click. If that happens between step 3
and step 4, right-click once to return to `[Setup]`.

### Step 5: Open Your Shop

1. Wait 10 seconds, or right-click until the sign shows the board (SETUP → TYPE → DELETE → BOARD).
2. The sign shows your offer and price.
3. Put stock in the chest. **Your shop is now open for business!**

### Understanding Shop Types

After setup, your shop type is **locked in** and cannot be changed without deleting the shop:

- **Stackable Shop**: Trading multiples of one item type
  - Example: "Trade 64 dirt for 10 emeralds"
  - Only the locked item type allowed in chest
  - Perfect for bulk trading

- **Non-Stackable Shop**: Trading single pieces (tools, gear, hats, named or lore items), as
  - **Exact**: one specific item ("Raven Blade for 5 diamonds"), or
  - **Bin**: any item in the chest at one price; the customer picks it from a menu.
  See [Inventory Types](#inventory-types).

---

## Shop Modes and Types

### Inventory Types

A shop's inventory type is set by the first item: the first `[Setup]` click, or the first item put
in the chest. It is then locked until the shop is deleted. There are three (#2845, 1.1.51):

| Type | Sells | Chest accepts | Sign |
|------|-------|---------------|------|
| **Stackable** | the offer, in bulk ("16x Oak Log for 3 Diamond") | that item type and the payment | item + price |
| **Exact** (non-stacking) | one specific item: same name, enchantments, damage and contents | **only exact copies** of that item | item name + price; "Out of stock" when no copy is left |
| **Bin** (non-stacking) | **any** item in the chest, at one price ("any sword for 5 diamonds") | any non-stacking item | "Any item" + price |

**Which items are non-stacking:** an item whose max stack is 1 (tools, armor, swords), **or** one with
a custom model, a custom name or lore. A hat (a carved pumpkin with a model, a name and lore) is
therefore sold one at a time and keeps all its data. The item itself is not changed.

**Exact or Bin:** the first `[Setup]` click with a non-stacking item makes an **Exact** shop for that
item. Click again with the same item to switch to **Bin**; click once more to switch back. Chat says
which mode is on. A non-stacking shop made before 1.1.51 is a **Bin**.

**Buying from a Bin:** left-click the sign with the payment. A chest menu shows every item in stock;
click the one you want, then confirm. All items cost the same.

### Sign Modes (State Machine)

Signs cycle through modes for different purposes. Right-click to advance mode.

| Mode | Display | What You Do |
|------|---------|-----------|
| **SETUP** | [Setup] L-Click to set item/price | Place items, configure payment |
| **TYPE** | [Type Mode] or [✗ Type LOCKED] | View/cycle shop economy mode (BARTER/BUY/SELL). Shows inventory type lock status. |
| **BOARD** | [Barter Shop] Shows trade | Shop is active - customers trade here |
| **DELETE** | [DELETE?] L-Click to confirm | Confirm shop removal (2-step safety) |

**Mode Cycling** (code: `ShopMode.getNextMode`): BOARD → SETUP → TYPE → DELETE → BOARD. Right-click advances; any screen but the board goes back to the board after 10 seconds.

### Inventory Type Lock Mechanism

**Key Rule**: Once a shop's **inventory type** is detected (STACKABLE vs UNSTACKABLE), it becomes **LOCKED** and cannot be changed.

**Inventory Types:**
- **STACKABLE** (Locked): Detected when you place a stackable item (dirt, diamonds, etc.)
  - Sells multiples of the SAME item type only
  - Rejects different item types and unstackable items
  - Perfect for bulk trading (64x dirt, 32x wood, 10x emeralds)

- **UNSTACKABLE** (Locked): Detected when you place an unstackable item (enchanted sword, player head, etc.)
  - Sells individual unique items (any unstackable items mixed OK)
  - Rejects all stackable items
  - Perfect for enchanted gear and rare items

**Lock Behavior:**
- **When locked?** After first item placed in chest
- **Why locked?** Prevents accidentally mixing item types or breaking validation rules
- **Sign display**: Shows "✗ Type LOCKED" with locked inventory type in TYPE mode
- **How to change?** Delete shop (/shop remove <id>) and recreate with different item type

**Note**: You can still cycle **SHOP TYPES** (BARTER ↔ BUY ↔ SELL) via left-click in TYPE mode - this is separate from inventory type locking

For detailed technical information about sign modes, type detection, and the interaction system, see [Sign UI/UX System Design](docs/SIGN_UI_UX.md).

---

## Trading at Shops

### How to Trade

1. **Find a shop** using `/shop nearby [radius]`.
2. **Hold the payment** in your main hand:
   - **Barter** shop: one of the payment items the sign shows.
   - **Sell** shop: the price item.
   - **We Buy** shop: the item the shop buys (the shop pays you).
3. **Left-click the sign.** Left-click is the trade click.
   - **Stackable** shop: the trade happens at once. (A player whose auto-exchange preference is
     off gets a confirm menu; the default is on.)
   - **Exact** shop: a confirm menu opens; confirm to trade.
   - **Bin** shop: a menu shows the items in stock; click one, then confirm.
   - **We Buy** shop: the sale happens at once.

Right-click does **not** trade. On a Barter shop with more than one payment option, right-click
shows the next option. Sneak + right-click shows the shop's details in chat; sneak + right-click
again turns them off.

When something is missing, the sign shows it for a moment: "Hold payment item", "Need: 3 Diamond",
"Out of stock", "Not configured".

### Trade Requirements

To complete a trade, you must:
- Be in **Survival** mode. Owners and co-owners cannot trade at their own shop.
- Hold `bartershops.use` (or `bartershops.create`). Without it the sign answers
  "Permission needed for access to BarterShops".
- Have the full payment in your inventory
- Have enough inventory space to receive items
- Meet economy requirements (if applicable)

### Trade Taxes

If economy features are enabled:
- Default tax rate: 5% of trade value
- View tax info: `/shop tax info`
- Calculate tax: `/shop tax calculate <amount>`
- Tax revenue can be configured by server admins

---

## Rating and Reviewing Shops

Help other players find quality shops by leaving ratings and reviews!

### Rate a Shop

```
/shop rate <shopId> <1-5> [review]
```

**Examples:**
```bash
/shop rate 42 5 Excellent shop, always stocked!
/shop rate 17 4 Good prices but slow to restock
/shop rate 8 3
```

**Rating Scale:**
- ★★★★★ (5) - Excellent
- ★★★★☆ (4) - Good
- ★★★☆☆ (3) - Average
- ★★☆☆☆ (2) - Below Average
- ★☆☆☆☆ (1) - Poor

**Notes:**
- You cannot rate your own shops
- Reviews are limited to 200 characters
- Console usage: `/shop rate <shopId> <rating> <playerName> [review]`

### View Shop Reviews

```
/shop reviews <shopId>
```

Displays:
- Average rating
- Individual ratings with review text
- Reviewer names and dates
- Star display for quick reference

---

## Shop Templates

Save time creating multiple shops with similar configurations!

### Save a Template

```
/shop template save <name> [description]
```

**Example:**
```bash
/shop template save DiamondShop Sells diamonds for emeralds
```

**Permission**: `bartershops.template.save`

### Load a Template

```
/shop template load <name>
```

Apply a saved template to create a new shop quickly.

**Permission**: `bartershops.template.load`

### List Templates

```
/shop template list                    # Your templates
/shop template list <player>           # Another player's templates
/shop template list category:<name>    # Filter by category
/shop template list tags:<tags>        # Filter by tags
```

### Template Management

```
/shop template info <name>     # View template details
/shop template delete <name>   # Delete a template
```

**Server Presets**: Admins can create server-wide templates with `bartershops.template.preset.create`.

---

## Viewing Statistics

Track your trading performance and see server-wide trends!

### Your Personal Stats

```
/shop stats
```

**Displays:**
- Shops owned
- Trades completed
- Items traded
- Average rating
- Most traded items (top 5)

**Example Output:**
```
===== YourName's Statistics =====

Shops Owned: 3
Trades Completed: 127
Items Traded: 2,458

Average Rating: ★★★★☆ (4.3/5.0)

Most Traded Items:
  1. Diamond x 245
  2. Emerald x 189
  3. Gold Ingot x 156
```

### View Another Player's Stats

```
/shop stats <player>
```

**Permission**: `bartershops.stats.admin` (for viewing other players)

### Server-Wide Statistics

```
/shop stats server
```

**Displays:**
- Total shops
- Active shops
- Total trades
- Items traded server-wide
- Top shops by trade count
- Most traded items
- Average trades per shop

**Permission**: `bartershops.stats.admin`

---

## Economy Features

BarterShops integrates with Vault for economy features. The plugin works fully without Vault (barter-based by nature). Economy commands are always available; fee/tax features activate when Vault is installed.

### Listing Fees

When creating shops, you may be charged:
- **Barter shops**: Base fee (default: 100 coins)
- **Currency shops**: Higher fee (default: 500 coins)

**Commands:**
```
/shop fee list               # View current fee structure
```

### Trade Taxes

Currency-based trades are taxed:
- **Default rate**: 5% of trade value
- Tax is deducted from the seller's earnings

**Commands:**
```
/shop tax info                    # View tax information
/shop tax calculate <amount>      # Calculate tax for amount
```

**Example:**
```bash
/shop tax calculate 1000
# Output: Tax on 1000 coins: 50 coins (5%)
#         Seller receives: 950 coins
```

### Mixed Trades

Combine items and currency in trades:
- Minimum currency amount: 1.0 (configurable)
- Enable with `economy.mixed_trades.enabled: true`

---

## Region Protection

Protect your shops from griefing with region protection!

### Supported Plugins

- **WorldGuard**: Automatic region creation around shops
- **GriefPrevention**: Claim integration
- **Auto-protection**: Default 3-block radius

### Check Protection Status

```
/shop region status         # View protection system status
/shop region info           # Check protection at current location
```

**Example Output:**
```
===== Region Protection Status =====
Status: ENABLED
Provider: WorldGuard
Auto-protect radius: 3 blocks
Max shops per player: 5

Your current location:
Protected: YES
Region: shop-42-protection
Owner: PlayerName
```

**Permission**: `bartershops.region.status`, `bartershops.region.info`

---

## Managing Your Shops

### List Your Shops

```
/shop list <your name> [page]
```

`/shop list` with no name lists every shop on the server, 10 per page.

**Shows:**
- Shop ID
- Shop name
- Location (world, coordinates)
- Shop type
- Status (Active/Inactive)

### View Shop Details

```
/shop info <shopId>
```

**Displays:**
- Owner
- Location
- Shop type and mode
- Trade configuration
- Creation date
- Last modified
- Ratings and statistics

### Find Nearby Shops

```
/shop nearby [radius]
```

**Default radius**: 50 blocks (configurable by admin)

**Example:**
```bash
/shop nearby        # Search 50 blocks
/shop nearby 100    # Search 100 blocks
```

**Output includes:**
- Shop ID and name
- Distance and direction
- Owner
- Trade configuration
- Ratings

### Remove a Shop

```
/shop remove <shopId>              # shows the shop and asks you to confirm
/shop remove <shopId> --confirm    # removes it
```

**What happens:**
1. Shop sign is removed
2. Shop data is deleted
3. Chest remains (items preserved)

You can also delete a shop on the sign: right-click to the DELETE screen, then left-click twice.

**Warning**: This action cannot be undone.

---

## Notifications

BarterShops keeps you informed about your shop activity!

### Notification Types

- **Trade Request**: When someone wants to trade
- **Trade Complete**: When a trade succeeds
- **Trade Cancelled**: When a trade is cancelled
- **Shop Stock Low**: When inventory runs low (default threshold: 5 items)
- **Shop Sale**: When someone buys from your shop
- **Review Received**: When someone rates your shop
- **Price Change**: When shop prices are modified (disabled by default)
- **System**: Important system messages

### Notification Channels

- **Chat**: Messages in chat
- **Action Bar**: Notification above hotbar
- **Title**: Large screen notification
- **Sound**: Audio notification

### Manage Notifications

```
/shop notifications                  # View current settings
/shop notifications <channel> <on|off>
```

**Examples:**
```bash
/shop notifications chat on       # Enable chat notifications
/shop notifications actionBar off # Disable action bar
/shop notifications sound on      # Enable sounds
/shop notifications title off     # Disable title notifications
```

**Permission**: `bartershops.notifications`

---

## Commands Reference

### Player Commands

Full reference, with console support and staff commands: [api/commands.md](api/commands.md).
`bartershops.admin` also passes every check below.

| Command | Description | Permission |
|---------|-------------|------------|
| `/shop create` | Explains how to make a shop with a `[barter]` sign. It does not make one. | `bartershops.create` |
| `/shop list [player] [page]` | List all shops, or one player's shops | `bartershops.use` |
| `/shop info <id\|username>` | View shop details | `bartershops.use` |
| `/shop remove <id> [--confirm]` | Delete a shop you own | `bartershops.create` |
| `/shop nearby [radius]` | Find shops near you (default 50, max 200) | `bartershops.use` |
| `/shop rate <shopId> <1-5> [review]` | Rate a shop | `bartershops.use` |
| `/shop reviews <shopId>` | View shop reviews | `bartershops.use` |
| `/shop history <shopId> [page]` | View a shop's trade history | `bartershops.use` |
| `/shop stats` | Your statistics (other players and `server` need `bartershops.admin`) | `bartershops.create` |
| `/shop template <action> [args]` | Manage templates | `bartershops.create` |
| `/shop notifications [on\|off\|toggle <type>]` | Manage notifications | `bartershops.create` |
| `/shop inspect [toggle\|format\|own]` | Settings for the sneak + right-click shop info | none |
| `/shop fee list` | View listing fees | `bartershops.economy.fee` or `bartershops.create` |
| `/shop tax info` | View tax information | `bartershops.economy.tax` or `bartershops.create` |
| `/shop tax calculate <amount>` | Calculate tax | `bartershops.economy.tax` or `bartershops.create` |
| `/shop region status` | Protection system status | `bartershops.create` |
| `/shop region info` | Check protection | `bartershops.create` |

### Command Aliases

- `/barter` - Alias for `/shop`
- `/shops` - Alias for `/shop`

---

## Troubleshooting

### Shop Creation Issues

**"You do not have permission to create this sign!"**
- Missing `bartershops.create` permission
- Contact a server administrator

**"A shop already exists at this location"**
- Sign is already a shop
- Use `/shop remove <id>` first or choose different sign

**"Insufficient funds for listing fee"**
- You need more money to create this shop type
- Check fees with `/shop fee list`

**"Maximum shops reached"**
- You've hit the shop creation limit
- Default: 5 shops per player (bypass with `bartershops.admin.unlimited`)

### Trading Issues

**"Trade validation failed"**
- You don't have required items
- Your inventory is full
- Shop chest is empty or full
- Items don't match exactly (wrong quantity/type)

**"You cannot rate your own shop"**
- You can only rate shops owned by other players

### Template Issues

**"Template not found"**
- Check template name spelling
- Use `/shop template list` to see available templates

**"Permission denied loading template"**
- Template is owned by another player
- Need `bartershops.template.load.other` permission

### Protection Issues

**"Cannot place shop here - region protected"**
- Location is protected by another plugin
- You don't have build permission in this region
- Move to a different location

---

## Tips & Best Practices

✅ **Stock Management**: Regularly check your shop chest to restock items

✅ **Fair Trades**: Set reasonable exchange rates to attract customers and get better ratings

✅ **Use Templates**: Save time creating multiple shops with similar configurations

✅ **Check Reviews**: Look at shop ratings before trading to find reliable shops

✅ **Protect Your Shops**: Build in protected regions to prevent griefing

✅ **Monitor Statistics**: Track which items are most popular and adjust inventory

✅ **Notification Setup**: Configure notifications to stay informed without spam

✅ **Economy Integration**: Use currency features for more flexible trading options

---

## Getting Help

If you encounter issues not covered in this guide:

1. **In-game**: Right-click a shop sign in HELP mode
2. **Commands**: Use `/shop help` for quick command reference
3. **Server Staff**: Contact administrators for assistance
4. **Documentation**: See [ADMIN_GUIDE.md](ADMIN_GUIDE.md) for configuration details
5. **Developers**: See [DEVELOPER_GUIDE.md](DEVELOPER_GUIDE.md) for API documentation

---

**Happy Trading!**

For administrator documentation, see [ADMIN_GUIDE.md](ADMIN_GUIDE.md)
For developer documentation, see [DEVELOPER_GUIDE.md](DEVELOPER_GUIDE.md)
For API documentation, see [API_REFERENCE.md](API_REFERENCE.md)
