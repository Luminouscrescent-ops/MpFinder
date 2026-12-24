
A client-side Fabric mod for Hypixel SkyBlock (Minecraft 26.2) that finds your next Magical Power upgrades: Auction House buys, crafts and recombobulations.

MpFinder never clicks, buys or opens menus for you. It reads your accessory bag while you browse it and looks up public prices.

## Disclaimer

**Use MpFinder at your own risk.** It is not approved by or affiliated with Hypixel or Mojang. By using it, you accept that you are responsible for following Hypixel’s rules. Luminouscrescent is not responsible for any bans, mutes, lost items or coins, or other penalties or damage resulting from using this mod or any modified copy of it.

Read Hypixel’s [Allowed Modifications](https://support.hypixel.net/hc/en-us/articles/6472550754962/) page before using it.

## Install

1. Install Fabric Loader for Minecraft 26.2.
2. Put Fabric API, [owo-lib](https://modrinth.com/mod/owo-lib) 0.13.1+26.2 and the MpFinder jar in your `mods` folder.

To build it yourself, install Java 25 and run `gradlew build` (`./gradlew build` on Mac or Linux). The jar is in `build/libs/`.

## Quick start

1. Set your slayer levels, for example `/talis slayer zombie 7`.
2. Run `/talis scan`, then open every page of your accessory bag and your Abiphone. Keep each page open for about a second, until you see **All pages read!**
3. Run `/talis` and wait for the search.
4. Click the button on a result to open it, then buy or craft it yourself.

Run `/talis scan` again after you buy, craft or recombobulate something.

## Commands

| Command | What it does |
| --- | --- |
| `/talis` | Search and open the MpFinder screen |
| `/talis scan` | Scan your accessory bag again |
| `/talis sort cheapest` | Lowest cost per MP first (default) |
| `/talis sort highest` | Most MP per upgrade first |
| `/talis slayer` | Open the slayer level screen |
| `/talis contacts <count>` | Set your Abiphone contacts, for Abicase Magical Power |
| `/talis slayer <type> <level>` | Set a level: zombie, spider, wolf, enderman, blaze (0–9) or vampire (0–5) |
| `/talis reset` | Clear your saved bag |
| `/talis debug` | Show the last menu the mod saw, for bug reports |

## Reading the results

- **View** opens a Buy It Now auction.
- **Bazaar** opens the Bazaar for a Recombobulator 3000.
- **Recipe** shows how to upgrade something you own. The cost is an estimate of the other ingredients.

## Limitations

- Only slayer requirements are checked, not collections, skills or dungeon levels.
- Prices change quickly, so an auction may be gone when you click it.
- Upgrade and recombobulation data can be incomplete. Check an item before spending a lot on it.
- Open your Abiphone once so the mod can read your contact count, and again after adding contacts.

## Data sources

Hypixel’s public API and the NotEnoughUpdates item repository.

## Credits

Idea, design and testing by Luminouscrescent. Code written with AI (Claude and another assistant). Maintained casually.

## License

MIT. See [LICENSE](LICENSE).
