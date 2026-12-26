# BarterShops QA runbook

How to check a BarterShops release in game: the hand test for a person, the bot test on RVNK Dev, and
the checks after a deploy. Put the results on the GitHub issue, not in this file.

Written against **1.1.48** (2026-12-24). If a sign text or chat line differs, read the code before you
call it a bug.

## Order for a release

1. Deploy to RVNK Dev. Do the [checks after a deploy](#checks-after-a-deploy).
2. Run the [bot test](#bot-test-on-rvnk-dev) on Dev.
3. Stage the jar on RVNK Event. After the restart, do the checks again.
4. A person does the [hand test](#hand-test) on Event. The QA bot stays read-only there.
5. Production follows only on the operator's order. Production is never a test target.

## Sign controls

| Who | Click | Result |
|---|---|---|
| Owner | Right-click | Next screen: board, `[Setup]`, `[Shop Type]`, `[DELETE?]`. Back to the board after 10 seconds |
| Owner | Left-click on `[Setup]` with an item | First click sets the item offered, with the amount in the hand. The next clicks set the price |
| Owner | Left-click on `[Shop Type]`, twice | Next type: Barter, We Sell, We Buy. This clears the price |
| Owner | Left-click on the board with the offered item | **Adds the amount in the hand to the offer.** It does not trade |
| Owner | Left-click on `[DELETE?]`, twice | Deletes the shop. The items in the chest stay |
| Customer | Left-click with the correct item | Trades |

- A customer is not the owner and is in **survival mode**. In creative mode nothing trades.
- Set the shop type before the item and the price.
- An owner cannot buy from their own shop.

## Hand test

About 10 minutes. Steps 5 and 6 need a second player. Leave the test shops in place until the records
and the website are checked.

**You need:** `bartershops.create` for the owner and `bartershops.use` for the customer. Both are off by
default. The second player must not have `bartershops.admin` (operators have it).

| # | Do this | Expect |
|---|---|---|
| 1 | Put a sign on a chest or barrel. Type `[barter]` on the first line | Chat: "Shop created!" |
| 1b | Put a second sign on the same chest and type `[barter]` | Chat: "That container already belongs to a shop." |
| 2 | Make a shop that sells an enchanted sword or book. Put the item in the chest | The sign shows the item and the price. The website shows the shop with its enchantments |
| 3 | Make a We Buy shop for an item that stacks, such as logs. Put the payment in the chest | The board shows `[We Buy]`, the item and the price |
| 3b | As a customer, hold the logs and left-click | The sign shows "Sold". The logs go to the chest and the payment comes to you |
| 4 | As a customer, buy from a shop that was there before the release | The sign shows "Purchased". Only the correct items move |
| 5 | Fill the chest of your shop and stay online. The second player tries to trade | Second player: sign "Shop is / full" and a chat line that ends "Nothing was taken." Owner: one chat line, "Your shop at ... is full". No second one for 5 minutes |
| 6 | The second player tries to break the shop sign, then the chest | "You cannot break this shop sign." and "This chest belongs to a shop." Nothing breaks |

For step 3 do not use a sword, a tool or another item that does not stack
([#2823](https://github.com/fourz/Ravenkaft-Dev/issues/2823)).

### After the hand test

The session that supports the test does these checks (read-only):

1. `/shop debug info <id>` for each test shop: type, item, price and **Created** time are correct.
2. `GET /bartershops/shops`: the test shops are in the list, and `createdAt` is the correct UTC time.
3. `barter_trade_records`: one row for each trade that worked, none for a refused trade. For a We Buy
   shop the row names the payment as the item, because the shop gives the payment.
4. The website `/barter` page: the shops, their items and their enchantments show.

Then the owner deletes each test shop from its sign (right-click to `[DELETE?]`, left-click twice).
Do not use `/shop debug remove` for this: it leaves the shop in memory until a restart
([#2824](https://github.com/fourz/Ravenkaft-Dev/issues/2824)).

## Shop modes (1.1.51, #2845)

Read [Inventory Types](user-guide.md#inventory-types) first. Expected results depend on the mode:

| Mode | Case | Expect |
|---|---|---|
| Exact | only a look-alike in the chest (plain sword for "Raven Blade") | "Out of stock", nothing moves |
| Exact | owner puts a look-alike in the chest | refused by the chest |
| Exact | exact copy and look-alike in the chest | the exact copy sells; the look-alike stays |
| Bin | buyer left-clicks with the payment | a "Pick an item" menu with the stock (arrows past 45 items); the picked item, then confirm |
| Bin | picked item gone before confirm | refused, nothing taken |
| Bin | three different hats | the picked hat arrives with its model, name and lore; again after a restart |
| Any | non-stacking item, full inventory | it drops at the feet: "! 1 item dropped at your feet" |
| Setup | second click with the offer | toggles Exact <-> Bin; the sign shows the item name or "Any item" |

Test world on Dev: `barter_qa` (flat, no monsters). The bot plays the customer in survival.

## Bot test on RVNK Dev

The bot is `wizardofire`. Ask the operator before you use the account. Bot commands and rules are in the
parent repo: `scripts/minecraft/CLAUDE.md` and the `rvnk-bot-qa` skill.

**Set up:** `/shop debug create <name> <world> <x> <y> <z> <owner>` places a chest and a sign. It works
only where `debug.allow-test-data` is true (Dev). Let the bot own the shop while you set it up, then give
it to another player with `/shop debug changeowner <id> <player>`, so the bot becomes a customer.

**Cases:** run each one and compare the items in the inventory and the chest before and after.

| Case | We Buy | We Sell and Barter |
|---|---|---|
| Normal trade | "Sold / 16x" | "Purchased / 16x" |
| Wrong item in the hand | "Hold the item / to sell" | refused, nothing moves |
| Customer has too few items | "Need: 16" | refused, nothing moves |
| Shop cannot give its side | "Shop cannot / pay now" | "Out of / stock" |
| Shop chest full (27 full stacks) | "Shop is / full" | "Shop is / full" |
| Item that does not stack | refused (#2823) | "Confirm Trade" menu: slot 21 confirms, slot 23 cancels |

**Traps**

- List the bot's inventory in the test world before you change it. Each world group has its own.
- Before survival mode, check that the blocks at the bot's feet and head, and next to them, are air. A bot
  that overlaps a block suffocates and drops its items. Creative mode hides this.
- A chat command over about 250 characters disconnects the bot. Send long commands from the console.
- The bot has admin permission. It cannot test that a visitor is refused (hand test step 6).
- The owner notice needs the owner online (hand test step 5).

**Clean up:** give the shops back to the bot, delete them from their signs, remove the blocks, and restore
the inventory. Then compare the shop list and the inventory with the lists from before the test.

## Checks after a deploy

1. `version BarterShops`: the number is the new one.
2. `/shop debug validate`: each shop in a loaded world is OK. "sign world '...' not loaded" is normal
   after a restart, because its shops load with the world.
3. `/shop admin cleanup` **without** `confirm`: it only lists. Shops in unloaded worlds are "Deferred".
   Expect "No orphaned shops found."
4. `/shop admin stats`: "Total Shops" plus the deferred shops equals the active shops in the database.
5. The startup log has no BarterShops WARN or ERROR line. Event does not print the "Hydrated" line; use
   steps 3 and 4 there.

A full shop chest logs "Trade failed, rolling back: Shop inventory full" at ERROR. That is a normal
refusal.

**First start on 1.1.48 or later:** older versions stored shop and group times in US Eastern time. Correct
the old rows once for each server: save a copy, then run the UPDATE from
[pull request #22](https://github.com/fourz/BarterShops/pull/22) (issue
[#2821](https://github.com/fourz/Ravenkaft-Dev/issues/2821)). Done on Dev and Event (2026-12-24), not on
production. Never run it twice on one server.
