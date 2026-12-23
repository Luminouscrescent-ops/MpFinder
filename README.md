
# MpFinder

A client-side Fabric mod for Hypixel SkyBlock (Minecraft 26.2) that finds your next Magical Power upgrades: Auction House buys, crafts and recombobulations.

MpFinder never clicks, buys or opens menus for you. It reads your accessory bag while you browse it and looks up public prices.

## Disclaimer

**Use MpFinder at your own risk.** It is not approved by or affiliated with Hypixel or Mojang, and no one can promise it is allowed. By using it, you accept that you are responsible for following Hypixel’s rules. Luminouscrescent is not responsible for any bans, mutes, lost items or coins, or other penalties or damage resulting from using this mod or any modified copy of it.

Read Hypixel’s [Allowed Modifications](https://support.hypixel.net/hc/en-us/articles/6472550754962/) page before using it.

## Install

1. Install Fabric Loader for Minecraft 26.2.
2. Put Fabric API, **oωo-lib** (`0.13.1+26.2`), and the MpFinder jar in your `mods` folder.

To build it yourself, install Java 25 and run `gradlew build` (`./gradlew build` on Mac or Linux). The jar is in `build/libs/`.

## Quick start

1. Run `/talis slayer` to set your slayer levels in the GUI (Zombie, Spider, Wolf, Enderman, Blaze, and Vampire).
2. Run `/talis read`, then open every page of your accessory bag. Keep each page open for about a second, until you see **All pages read!**.
3. Run `/talis` and wait for the search.
4. Click a result to open it, then buy or craft it yourself.

Run `/talis read` again after you buy, craft or recombobulate something.

## Commands

| Command | What it does |
| --- | --- |
| `/talis` | Search and open the results GUI |
| `/talis read` | Scan your accessory bag again |
| `/talis sort cheapest` | Lowest cost per MP first (default) |
| `/talis sort highest` | Most MP per upgrade first |
| `/talis slayer` | Open the slayer levels GUI |
| `/talis slayer <type> <level>` | Set a level: zombie, spider, wolf, enderman, blaze (0-9) or vampire (0-5) |
| `/talis reset` | Clear your saved bag |
| `/talis debug` | Show the last menu the mod saw, for bug reports |

## Reading the results

- **[AH]** is a Buy It Now auction.
- **[BZ]** is a Recombobulator 3000 from the Bazaar.
- **[CRAFT]** upgrades something you own. The cost is an estimate of the other ingredients.

## Limitations

- Only slayer requirements are checked, not collections, skills or dungeon levels.
- Prices change quickly, so an auction may be gone when you click it.
- Upgrade and recombobulation data can be incomplete. Check an item before spending a lot on it.
- Magical Power bonuses such as Hegemony Artifact’s are not counted.

## Data sources

Hypixel’s public API and the NotEnoughUpdates item repository.

## Credits

Idea, design and testing by Luminouscrescent. Code written with Claude (AI). Maintained casually.

Discord: DM `Lumihimself`.

## License

MIT. See [LICENSE](LICENSE).
