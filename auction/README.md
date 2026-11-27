# Auction

A player auction for a Paper/Purpur 26.2 server without money: lots are paid in items, diamonds by default.
`/ah` opens it as a classic chest menu.

## For players

| Command | What it does |
|---|---|
| `/ah` (`/auction`, `/auc`, `/аук`, `/аукцион`) | open the market: 45 lots per page, newest first |
| `/ah sell <price>` | put the item in your hand up for sale for diamonds |
| `/ah sell <price> <currency>` | for other items: emerald, iron_ingot, gold_ingot, netherite_ingot... |
| `/ah my` | your lots; click one to take it back |
| `/ah box` | your box: earnings, bought items that did not fit, expired and withdrawn lots |
| `/ah search <word>` | lots whose item id, custom name or seller matches |

Click a lot, then "Купить" in the confirmation window. The price is taken from the buyer's inventory (only plain
items count: no custom name, no enchantments) and waits in the seller's box. A lot that is not sold within
`duration-hours` (48) goes back to the seller's box; players with something in the box are told when they join.

## Safety

- Every click in an auction menu is cancelled; items only move through the plugin's own code (no shift-click,
  number-key, drag or double-click tricks).
- A purchase re-checks the lot on the click (bought, withdrawn or expired lots cannot be bought twice) and is one
  step: the lot leaves the market and the payment goes to the seller's box together.
- `plugins/Auction/data.yml` is rewritten after every change through a temp file and an atomic move, and the
  player's inventory is saved right after each trade, so a crash cannot duplicate or lose items.
- No selling in creative mode (`auction.creative` allows it), a limit of lots per player (`max-listings`,
  `auction.unlimited` lifts it), optional `banned-items`.
- Every sale, purchase, withdrawal and expiry is written to `plugins/Auction/trades.log`.
- Admins (`auction.admin`, op): Shift + right click on a lot sends it back to the seller's box; `/ah reload`.

## Build

```
./build.sh        # needs ../claude-bridge/build/libs; writes dist/Auction-<version>.jar
```
