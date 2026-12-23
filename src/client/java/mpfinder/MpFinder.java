package mpfinder;

import com.google.gson.*;
import com.google.gson.reflect.TypeToken;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.component.CustomData;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.zip.GZIPInputStream;

public class MpFinder implements ClientModInitializer {
    private static final String ITEMS = "https://api.hypixel.net/v2/resources/skyblock/items";
    private static final String AUCTIONS = "https://api.hypixel.net/v2/skyblock/auctions?page=";
    private static final String NEU = "https://raw.githubusercontent.com/NotEnoughUpdates/NotEnoughUpdates-REPO/master/constants/misc.json";
    private static final List<String> TIERS = List.of("COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY", "MYTHIC");

    private final HttpClient http = HttpClient.newHttpClient();
    private final Gson gson = new Gson();
    private final Path file = FabricLoader.getInstance().getConfigDir().resolve("mpfinder.json");
    // bag page title -> (item id -> rarity, or "" if not recombobulated)
    private Map<String, Map<String, String>> pages = new HashMap<>();
    private volatile boolean busy;
    private volatile int seen; // accessory BIN listings found in the last search
    private String lastSeen = "no menu seen yet";
    private SlayerLevels slayers;

    // price is -1 when a crafting cost can't be worked out
    private record Offer(String id, String name, String command, long price, int gain, String tier, Kind kind) {}
    private enum Kind { BUY, CRAFT, RECOMB }
    private static final String BAZAAR = "https://api.hypixel.net/v2/skyblock/bazaar";
    private static final String RECIPES = "https://raw.githubusercontent.com/NotEnoughUpdates/NotEnoughUpdates-REPO/master/items/";
    // results of the last search, so changing page doesn't search again
    private List<Offer> lastPicks = List.of();
    private List<Offer> lastCrafts = List.of();
    // state for /talis read
    private boolean reading;
    private int totalPages;
    private String candidateTitle = "";
    private Map<String, String> candidate = Map.of();
    private int stableTicks;
    // sort mode for /talis, remembered between restarts
    private boolean sortMost;
    private final Path sortFile = FabricLoader.getInstance().getConfigDir().resolve("mpfinder-sort.txt");
    private List<Offer> lastOffers = List.of();
    private static final List<String> SUFFIXES = List.of("_TALISMAN", "_RING", "_ARTIFACT", "_RELIC", "_HEIRLOOM");
    // id -> every higher tier of it, rebuilt on each search
    private volatile Map<String, Set<String>> families = Map.of();

    @Override
    public void onInitializeClient() {
        keepOldData(); // must run before anything reads the config files
        slayers = new SlayerLevels();
        load();
        try {
            sortMost = Files.exists(sortFile) && Files.readString(sortFile).trim().equals("most");
        } catch (Exception e) {
            System.err.println("[mpfinder] could not load sort mode: " + e);
        }
        ClientTickEvents.END_CLIENT_TICK.register(this::scan);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> {
            // /talis slayer            shows your saved levels
            // /talis slayer wolf 5     sets one
            var slayer = ClientCommands.literal("slayer").executes(c -> {
                showSlayers(c.getSource());
                return 1;
            });
            for (String type : SlayerLevels.TYPES) {
                slayer.then(ClientCommands.literal(type).then(
                    ClientCommands.argument("level", IntegerArgumentType.integer(0, type.equals("vampire") ? 5 : 9)).executes(c -> {
                        int level = IntegerArgumentType.getInteger(c, "level");
                        slayers.set(type, level);
                        c.getSource().sendFeedback(say("Set ", 0xAAAAAA).append(text(capitalize(type), 0x55FFFF)).append(text(" slayer to level ", 0xAAAAAA)).append(text(String.valueOf(level), 0x55FF55)));
                        return 1;
                    })));
            }
            dispatcher.register(ClientCommands.literal("talis")
                .then(slayer)
                .then(ClientCommands.literal("debug").executes(c -> {
                    c.getSource().sendFeedback(say("Last menu " + lastSeen + " | saved pages: " + pages.size(), 0xAAAAAA));
                    return 1;
                }))
                .executes(c -> start(c.getSource()))
                .then(ClientCommands.literal("read").executes(c -> startReading(c.getSource())))
                .then(ClientCommands.literal("sort")
                    .then(ClientCommands.literal("cheapest").executes(c -> setSort(c.getSource(), false)))
                    .then(ClientCommands.literal("highest").executes(c -> setSort(c.getSource(), true))))
                .then(ClientCommands.literal("page").then(
                    ClientCommands.argument("number", IntegerArgumentType.integer(1)).executes(c -> {
                        showPage(c.getSource(), IntegerArgumentType.getInteger(c, "number"));
                        return 1;
                    })))
                .then(ClientCommands.literal("reset").executes(c -> {
                    pages.clear();
                    reading = false;
                    lastOffers = List.of();
                    lastPicks = List.of();
                    lastCrafts = List.of();
                    save();
                    c.getSource().sendFeedback(say("Cleared your saved bag. Run ", 0xAAAAAA).append(text("/talis read", 0xFFD700)).append(text(" to scan it again.", 0xAAAAAA)));
                    return 1;
                })));
        });
    }

    // Reads the accessory bag page that is currently open. Never clicks anything.
    private void scan(Minecraft mc) {
        if (!(mc.gui.screen() instanceof AbstractContainerScreen<?> screen)) {
            return;
        }
        // Strip colour codes so they can't break the title check
        String title = screen.getTitle().getString().replaceAll("\u00a7.", "").trim();
        boolean isBag = title.contains("Accessory Bag") && !title.contains("Thaumaturgy");

        Map<String, String> found = new HashMap<>();
        int items = 0;
        for (Slot slot : screen.getMenu().slots) {
            if (slot.container instanceof Inventory) continue;
            if (!slot.getItem().isEmpty()) items++;
            CustomData data = slot.getItem().get(DataComponents.CUSTOM_DATA);
            if (data == null) continue;
            CompoundTag tag = data.copyTag();
            String id = tag.getStringOr("id", "");
            if (!id.isEmpty()) found.put(id, tag.getIntOr("rarity_upgrades", 0) > 0 ? "RECOMB" : "");
        }
        lastSeen = "\"" + title + "\": " + items + " items, " + found.size() + " with a SkyBlock ID, counted as bag: " + isBag;
        if (!isBag) return;
        if (!reading || items == 0 || mc.player == null) return;

        // Wait until the page stops changing, so a half-loaded page isn't saved
        if (!title.equals(candidateTitle) || !found.equals(candidate)) {
            candidateTitle = title;
            candidate = found;
            stableTicks = 0;
            return;
        }
        if (++stableTicks < 10) return;

        if (totalPages == 0) totalPages = pageCountOf(title);
        boolean newPage = !pages.containsKey(title);
        pages.put(title, found);
        if (!newPage) return;

        mc.player.sendSystemMessage(say("Reading accessory bag: ", 0xAAAAAA).append(text(pages.size() + "/" + totalPages, 0x55FFFF)));
        if (pages.size() >= totalPages) {
            reading = false;
            save();
            mc.player.sendSystemMessage(say("All pages read!", 0x55FF55));
        }
    }

    private int startReading(FabricClientCommandSource source) {
        // Forget the old bag, same as /talis reset
        pages.clear();
        save();
        lastOffers = List.of();
        lastPicks = List.of();
        lastCrafts = List.of();
        totalPages = 0;
        candidateTitle = "";
        candidate = Map.of();
        stableTicks = 0;
        reading = true;
        source.sendFeedback(say("Open every page of your accessory bag.", 0xFFD700));
        return 1;
    }

    private int setSort(FabricClientCommandSource source, boolean most) {
        sortMost = most;
        try {
            Files.writeString(sortFile, most ? "most" : "cheapest");
        } catch (Exception e) {
            System.err.println("[mpfinder] could not save sort mode: " + e);
        }
        source.sendFeedback(say("Sorting by ", 0xAAAAAA).append(text(most ? "highest MP per upgrade" : "lowest cost per MP", 0x55FFFF)));
        if (!lastOffers.isEmpty()) show(source, lastOffers);
        return 1;
    }

    // "Accessory Bag (2/3)" -> 3. A bag with a single page has no number.
    private static int pageCountOf(String title) {
        var match = java.util.regex.Pattern.compile("\\d+\\s*/\\s*(\\d+)").matcher(title);
        return match.find() ? Integer.parseInt(match.group(1)) : 1;
    }

    private int start(FabricClientCommandSource source) {
        if (reading) {
            source.sendFeedback(say("Still reading. Open the rest of your bag pages first.", 0xFF5555));
            return 0;
        }
        if (pages.isEmpty()) {
            source.sendFeedback(say("Run ", 0xAAAAAA).append(text("/talis read", 0xFFD700)).append(text(" first.", 0xAAAAAA)));
            return 0;
        }
        if (busy) {
            source.sendFeedback(say("A search is already running.", 0xFF5555));
            return 0;
        }
        busy = true;
        source.sendFeedback(say("Searching the Auction House. This may take a minute.", 0xAAAAAA));
        Map<String, String> owned = new HashMap<>();
        pages.values().forEach(owned::putAll);

        Thread thread = new Thread(() -> {
            try {
                List<Offer> offers = search(owned);
                source.getClient().execute(() -> show(source, offers));
            } catch (Exception e) {
                source.getClient().execute(() -> source.sendError(say("The search failed: " + e, 0xFF5555)));
            } finally {
                busy = false;
            }
        }, "mpfinder");
        thread.setDaemon(true);
        thread.start();
        return 1;
    }

    private void show(FabricClientCommandSource source, List<Offer> results) {
        lastOffers = results;
        Comparator<Offer> order = sortMost
            ? Comparator.<Offer>comparingInt(Offer::gain).reversed()
                .thenComparingLong(o -> o.price() < 0 ? Long.MAX_VALUE : o.price())
            : Comparator.comparingDouble(o -> o.price() < 0 ? Double.MAX_VALUE : (double) o.price() / o.gain());
        List<Offer> offers = new ArrayList<>(results);
        offers.sort(order);

        if (offers.isEmpty()) {
            source.sendFeedback(say("No upgrades found. Accessory BIN listings checked: " + seen + ".", 0xFF5555));
            return;
        }
        // Best priced options, one per upgrade line (recombs are separate)
        List<Offer> picks = new ArrayList<>();
        for (Offer o : offers) {
            if (o.price() < 0) continue;
            boolean repeat = o.kind() != Kind.RECOMB && picks.stream().anyMatch(p -> p.kind() != Kind.RECOMB
                && (p.id().equals(o.id())
                    || families.getOrDefault(p.id(), Set.of()).contains(o.id())
                    || families.getOrDefault(o.id(), Set.of()).contains(p.id())));
            if (!repeat) picks.add(o);
        }
        lastPicks = picks;
        lastCrafts = offers.stream().filter(o -> o.kind() == Kind.CRAFT).limit(8).toList();
        showPage(source, 1);
    }

    private void showPage(FabricClientCommandSource source, int page) {
        if (lastPicks.isEmpty() && lastCrafts.isEmpty()) {
            source.sendFeedback(say("Run ", 0xAAAAAA).append(text("/talis", 0xFFD700)).append(text(" first.", 0xAAAAAA)));
            return;
        }
        // 5 per page: the AH and Bazaar results first, then the craft upgrades
        int pickPages = (lastPicks.size() + 4) / 5;
        int craftPages = (lastCrafts.size() + 4) / 5;
        int pageCount = Math.max(1, pickPages + craftPages);
        int current = Math.min(page, pageCount);

        boolean crafting = current > pickPages;
        List<Offer> shown = crafting ? lastCrafts : lastPicks;
        int from = (crafting ? current - pickPages - 1 : current - 1) * 5;
        String title = crafting ? "Upgrade What You Own" : (sortMost ? "Highest" : "Cheapest") + " MP";

        source.sendFeedback(header(title, crafting ? 0x55FFFF : 0xFFAA00));
        list(source, shown.subList(from, Math.min(from + 5, shown.size())), from + 1);

        source.sendFeedback(pageButton("[\u00AB Prev]", current - 1, current > 1)
            .append(text("  Page " + current + "/" + pageCount + "  ", 0xFFFFFF))
            .append(pageButton("[Next \u00BB]", current + 1, current < pageCount)));
    }

    private static MutableComponent pageButton(String label, int page, boolean enabled) {
        if (!enabled) return text(label, 0x555555);
        return text(label, 0x55FF55).withStyle(s -> s.withClickEvent(new ClickEvent.RunCommand("/talis page " + page)));
    }

    private void list(FabricClientCommandSource source, List<Offer> offers, int number) {
        for (Offer o : offers) {
            String cost = o.price() < 0 ? "cost unknown"
                : shortCoins(o.price());
            String tag = switch (o.kind()) {
                case BUY -> "  [AH]";
                case CRAFT -> "  [CRAFT]";
                case RECOMB -> "  [BZ]";
            };
            // Line 1 is the item, line 2 is what you get and what it costs
            var name = text(number++ + ". ", 0x777777)
                .append(text(o.name(), colorOf(o.tier())));
            var details = text("     +" + o.gain() + " MP", 0x55FFFF)
                .append(text("  \u2502  ", 0x555555))
                .append(text(cost, 0xFFD700))
                .append(text(tag, 0x55FF55));
            ClickEvent click = new ClickEvent.RunCommand(o.command());
            source.sendFeedback(name.withStyle(s -> s.withClickEvent(click)));
            source.sendFeedback(details.withStyle(s -> s.withClickEvent(click)));
            // Each gap has a different length so chat mods don't stack them as repeats
            source.sendFeedback(Component.literal(" ".repeat(1 + number % 40)));
        }
    }

    // Renames config files saved under the mod's old name
    private static void keepOldData() {
        Path dir = FabricLoader.getInstance().getConfigDir();
        for (String end : List.of(".json", "-slayers.json", "-sort.txt")) {
            Path old = dir.resolve("talisfinder" + end);
            Path now = dir.resolve("mpfinder" + end);
            try {
                if (Files.exists(old) && !Files.exists(now)) Files.move(old, now);
            } catch (Exception e) {
                System.err.println("[mpfinder] could not move " + old + ": " + e);
            }
        }
    }

    // Every message from the mod starts with the same gold tag
    private static MutableComponent say(String message, int color) {
        return text("[MpFinder] ", 0xFFAA00).append(text(message, color));
    }

    // A thin line on each side of a bold title
    private static MutableComponent header(String title, int color) {
        return Component.literal("\n")
            .append(line())
            .append(text("  " + title + "  ", color).withStyle(s -> s.withBold(true)))
            .append(line());
    }

    private static MutableComponent line() {
        return text("            ", 0x555555).withStyle(s -> s.withStrikethrough(true));
    }

    private static String capitalize(String word) {
        return Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }

    private void showSlayers(FabricClientCommandSource source) {
        source.sendFeedback(header("Your Slayer Levels", 0xFFAA00));
        for (String type : SlayerLevels.TYPES) {
            int level = slayers.get(type);
            int max = type.equals("vampire") ? 5 : 9;
            int color = switch (type) {
                case "zombie" -> 0x55FF55;
                case "spider" -> 0xFF5555;
                case "wolf" -> 0xDDDDDD;
                case "enderman" -> 0xCC66FF;
                case "blaze" -> 0xFFAA00;
                default -> 0xCC2244; // vampire
            };
            // Every bar has 10 blocks so the names line up
            int filled = level * 10 / max;
            source.sendFeedback(text(" " + "\u25A0".repeat(filled), color)
                .append(text("\u25A0".repeat(10 - filled), 0x444444))
                .append(text("  " + capitalize(type), color))
                .append(text("  " + level + "/" + max, level == max ? 0xFFD700 : 0xFFFFFF)));
        }
    }

    private static MutableComponent text(String value, int color) {
        return Component.literal(value).withColor(color);
    }

    private static int colorOf(String tier) {
        return switch (tier) {
            case "UNCOMMON" -> 0x55FF55;
            case "RARE" -> 0x5555FF;
            case "EPIC" -> 0xAA00AA;
            case "LEGENDARY" -> 0xFFAA00;
            case "MYTHIC" -> 0xFF55FF;
            case "SPECIAL", "VERY_SPECIAL" -> 0xFF5555;
            default -> 0xFFFFFF;
        };
    }

    private static String shortCoins(long coins) {
        if (coins >= 1_000_000_000) return String.format(Locale.US, "%.2fB", coins / 1_000_000_000.0);
        if (coins >= 1_000_000) return String.format(Locale.US, "%.1fM", coins / 1_000_000.0);
        if (coins >= 1_000) return String.format(Locale.US, "%.1fk", coins / 1_000.0);
        return String.valueOf(coins);
    }

    // Ask for compressed responses, which are much smaller to download
    private static HttpRequest request(String url) {
        return HttpRequest.newBuilder(URI.create(url)).header("Accept-Encoding", "gzip").build();
    }

    private static JsonObject parse(HttpResponse<byte[]> res) throws Exception {
        if (res.statusCode() != 200) throw new IllegalStateException("HTTP " + res.statusCode());
        InputStream body = new ByteArrayInputStream(res.body());
        if (res.headers().firstValue("Content-Encoding").orElse("").equalsIgnoreCase("gzip")) body = new GZIPInputStream(body);
        try (Reader reader = new InputStreamReader(body, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private JsonObject get(String url) throws Exception {
        return parse(http.send(request(url), HttpResponse.BodyHandlers.ofByteArray()));
    }

    private static int magicPower(String tier) {
        return switch (tier) {
            case "UNCOMMON", "VERY_SPECIAL" -> 5;
            case "RARE" -> 8;
            case "EPIC" -> 12;
            case "LEGENDARY" -> 16;
            case "MYTHIC" -> 22;
            default -> 3;
        };
    }

    private static String bump(String tier) {
        if (tier.equals("SPECIAL")) return "VERY_SPECIAL";
        int i = TIERS.indexOf(tier);
        return i < 0 || i == TIERS.size() - 1 ? tier : TIERS.get(i + 1);
    }

    private static void addAbove(String id, Map<String, List<String>> up, Set<String> out) {
        for (String next : up.getOrDefault(id, List.of())) {
            if (out.add(next)) addAbove(next, up, out);
        }
    }

    private List<Offer> search(Map<String, String> owned) throws Exception {
        Map<String, String> tiers = new HashMap<>();
        Set<String> locked = new HashSet<>();
        Set<String> noRecomb = new HashSet<>();
        Map<String, String> names = new HashMap<>();
        for (JsonElement e : get(ITEMS).getAsJsonArray("items")) {
            JsonObject item = e.getAsJsonObject();
            if (!item.has("category") || !item.get("category").getAsString().contains("ACCESSORY")) continue;
            tiers.put(item.get("id").getAsString(), item.has("tier") ? item.get("tier").getAsString() : "COMMON");
            names.put(item.get("id").getAsString(), item.get("name").getAsString());
            if (item.has("can_recombobulate") && !item.get("can_recombobulate").getAsBoolean()) noRecomb.add(item.get("id").getAsString());
            if (!slayers.meets(item)) locked.add(item.get("id").getAsString());
        }

        JsonObject misc = get(NEU);
        Map<String, List<String>> up = gson.fromJson(misc.get("talisman_upgrades"), new TypeToken<Map<String, List<String>>>() {}.getType());
        Set<String> ignored = gson.fromJson(misc.get("ignored_talisman"), new TypeToken<Set<String>>() {}.getType());

        // id -> every higher tier of it
        Map<String, Set<String>> above = new HashMap<>();
        for (String id : tiers.keySet()) {
            Set<String> set = new HashSet<>();
            addAbove(id, up, set);
            above.put(id, set);
        }
        // The downloaded list misses some lines (e.g. Fish Affinity), so also match by ID ending
        for (String id : tiers.keySet()) {
            for (int i = 0; i < SUFFIXES.size(); i++) {
                if (!id.endsWith(SUFFIXES.get(i))) continue;
                String base = id.substring(0, id.length() - SUFFIXES.get(i).length());
                for (int j = i + 1; j < SUFFIXES.size(); j++) {
                    String higher = base + SUFFIXES.get(j);
                    if (tiers.containsKey(higher)) above.get(id).add(higher);
                }
            }
        }
        families = above;

        Map<String, Offer> best = new HashMap<>();
        Map<String, Long> lowestBin = new HashMap<>();
        int total = 1;
        seen = 0;
        // auction pages that are downloading ahead of the one being read
        Map<Integer, CompletableFuture<HttpResponse<byte[]>>> pending = new HashMap<>();
        int requested = 0;
        for (int page = 0; page < total; page++) {
            JsonObject json;
            try {
                while (requested < total && requested < page + 8) {
                    pending.put(requested, http.sendAsync(request(AUCTIONS + requested), HttpResponse.BodyHandlers.ofByteArray()));
                    requested++;
                }
                json = parse(pending.remove(page).join());
            } catch (IllegalStateException e) {
                if (page > 0) break; // the page count can shrink while we read
                throw e;
            }
            total = json.get("totalPages").getAsInt();
            for (JsonElement e : json.getAsJsonArray("auctions")) {
                JsonObject a = e.getAsJsonObject();
                if (!a.has("bin") || !a.get("bin").getAsBoolean()) continue;
                if (a.get("end").getAsLong() < System.currentTimeMillis()) continue;

                JsonElement bytes = a.get("item_bytes");
                CompoundTag item = itemOf(bytes.isJsonObject() ? bytes.getAsJsonObject().get("data").getAsString() : bytes.getAsString());
                String id = item.getCompoundOrEmpty("tag").getCompoundOrEmpty("ExtraAttributes").getStringOr("id", "");
                long price = a.get("starting_bid").getAsLong();
                lowestBin.merge(id, price / Math.max(1, item.getByteOr("Count", (byte) 1)), Math::min);

                if (!tiers.containsKey(id)) continue;
                seen++;
                if (ignored.contains(id) || locked.contains(id) || hasIdOrHigher(id, owned, above)) continue;

                String lower = lowerOwned(id, owned, above);
                int gain = magicPower(a.get("tier").getAsString()) - currentMp(lower, owned, tiers);
                if (gain <= 0) continue;

                Offer old = best.get(id);
                if (old == null || price < old.price()) {
                    String name = a.get("item_name").getAsString();
                    if (lower != null) name = names.get(lower) + " \u2192 " + name;
                    best.put(id, new Offer(id, name, "/viewauction " + a.get("uuid").getAsString(),
                        price, gain, a.get("tier").getAsString(), Kind.BUY));
                }
            }
        }
        List<Offer> offers = new ArrayList<>(best.values());

        JsonObject bazaar = get(BAZAAR).getAsJsonObject("products");
        long recomb = bazaarPrice(bazaar, "RECOMBOBULATOR_3000");

        for (var entry : owned.entrySet()) {
            String id = entry.getKey();
            String tier = tiers.get(id);
            if (tier == null || ignored.contains(id)) continue;
            // Skip items made pointless by a higher tier you also own
            if (above.get(id).stream().anyMatch(owned::containsKey)) continue;

            // Recombobulate something you already have
            if (entry.getValue().isEmpty() && recomb > 0 && !noRecomb.contains(id)) {
                int gain = magicPower(bump(tier)) - magicPower(tier);
                if (gain > 0) {
                    offers.add(new Offer(id, "Recomb " + names.get(id), "/bz Recombobulator 3000",
                        recomb, gain, bump(tier), Kind.RECOMB));
                }
            }

            // Craft a higher tier out of something you already have
            for (String higher : above.get(id)) {
                if (locked.contains(higher) || ignored.contains(higher) || hasIdOrHigher(higher, owned, above)) continue;
                int gain = magicPower(tiers.get(higher)) - currentMp(id, owned, tiers);
                if (gain <= 0) continue;
                Map<String, Integer> recipe = recipeOf(higher);
                if (!recipe.containsKey(id)) continue; // not crafted directly from yours

                long cost = 0;
                for (var part : recipe.entrySet()) {
                    int amount = part.getKey().equals(id) ? part.getValue() - 1 : part.getValue();
                    if (amount <= 0) continue;
                    String material = part.getKey().replace('-', ':');
                    long each = material.equals("SKYBLOCK_COIN") ? 1 : bazaarPrice(bazaar, material);
                    if (each < 0) each = lowestBin.getOrDefault(part.getKey(), -1L);
                    if (each < 0) {
                        cost = -1;
                        break;
                    }
                    cost += each * amount;
                }
                offers.add(new Offer(higher, names.get(id) + " \u2192 " + names.get(higher), "/viewrecipe " + higher,
                    cost, gain, tiers.get(higher), Kind.CRAFT));
            }
        }
        return offers;
    }

    private static CompoundTag itemOf(String base64) throws Exception {
        CompoundTag root = NbtIo.readCompressed(new ByteArrayInputStream(Base64.getDecoder().decode(base64)), NbtAccounter.unlimitedHeap());
        return root.getListOrEmpty("i").getCompoundOrEmpty(0);
    }

    private static boolean hasIdOrHigher(String id, Map<String, String> owned, Map<String, Set<String>> above) {
        return owned.containsKey(id) || above.get(id).stream().anyMatch(owned::containsKey);
    }

    // The highest lower tier of this item that you own, or null
    private static String lowerOwned(String id, Map<String, String> owned, Map<String, Set<String>> above) {
        String result = null;
        for (String have : owned.keySet()) {
            if (above.getOrDefault(have, Set.of()).contains(id)
                && (result == null || above.getOrDefault(result, Set.of()).contains(have))) result = have;
        }
        return result;
    }

    private static int currentMp(String id, Map<String, String> owned, Map<String, String> tiers) {
        if (id == null) return 0;
        String tier = tiers.get(id);
        return magicPower(owned.get(id).isEmpty() ? tier : bump(tier));
    }

    private static long bazaarPrice(JsonObject products, String id) {
        if (!products.has(id)) return -1;
        double price = products.getAsJsonObject(id).getAsJsonObject("quick_status").get("buyPrice").getAsDouble();
        return price > 0 ? (long) Math.ceil(price) : -1;
    }

    // Ingredient id -> amount. Empty if there is no crafting or forge recipe.
    private Map<String, Integer> recipeOf(String id) {
        Map<String, Integer> parts = new HashMap<>();
        try {
            JsonObject item = get(RECIPES + id + ".json");
            JsonObject recipe = item.has("recipe") ? item.getAsJsonObject("recipe")
                : item.has("recipes") ? item.getAsJsonArray("recipes").get(0).getAsJsonObject() : null;
            if (recipe == null) return parts;
            List<String> inputs = new ArrayList<>();
            if (recipe.has("inputs")) {
                recipe.getAsJsonArray("inputs").forEach(e -> inputs.add(e.getAsString()));
            } else {
                for (String row : List.of("A", "B", "C")) {
                    for (int column = 1; column <= 3; column++) {
                        if (recipe.has(row + column)) inputs.add(recipe.get(row + column).getAsString());
                    }
                }
            }
            for (String input : inputs) {
                if (input.isEmpty()) continue;
                String[] split = input.split(":");
                int amount = split.length > 1 ? (int) Double.parseDouble(split[1]) : 1;
                parts.merge(split[0], amount, Integer::sum);
            }
        } catch (Exception e) {
            System.err.println("[mpfinder] no recipe for " + id + ": " + e);
        }
        return parts;
    }

    private void load() {
        try {
            if (Files.exists(file)) {
                Map<String, Map<String, String>> saved = gson.fromJson(Files.readString(file),
                    new TypeToken<Map<String, Map<String, String>>>() {}.getType());
                if (saved != null) pages = saved;
            }
        } catch (Exception e) {
            System.err.println("[mpfinder] could not load: " + e);
        }
    }

    private void save() {
        try {
            Files.writeString(file, gson.toJson(pages));
        } catch (Exception e) {
            System.err.println("[mpfinder] could not save: " + e);
        }
    }
}
