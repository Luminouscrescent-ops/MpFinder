package mpfinder;

import com.google.gson.*;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

// Stores your slayer levels and checks them against item requirements.
public class SlayerLevels {
    public static final List<String> TYPES = List.of("zombie", "spider", "wolf", "enderman", "blaze", "vampire");

    private final Gson gson = new Gson();
    private final Path file = FabricLoader.getInstance().getConfigDir().resolve("mpfinder-slayers.json");
    private final Map<String, Integer> levels = new ConcurrentHashMap<>();

    public SlayerLevels() {
        try {
            if (Files.exists(file)) {
                Map<String, Integer> saved = gson.fromJson(Files.readString(file), new TypeToken<Map<String, Integer>>() {}.getType());
                if (saved != null) levels.putAll(saved);
            }
        } catch (Exception e) {
            System.err.println("[mpfinder] could not load slayer levels: " + e);
        }
    }

    public void set(String type, int level) {
        levels.put(type, level);
        try {
            Files.writeString(file, gson.toJson(levels));
        } catch (Exception e) {
            System.err.println("[mpfinder] could not save slayer levels: " + e);
        }
    }

    public int get(String type) {
        return levels.getOrDefault(type, 0);
    }

    // True if every slayer requirement on the item is met. Unset slayers count as 0.
    public boolean meets(JsonObject item) {
        if (!item.has("requirements")) return true;
        for (JsonElement e : item.getAsJsonArray("requirements")) {
            JsonObject req = e.getAsJsonObject();
            if (!req.get("type").getAsString().equals("SLAYER")) continue;
            if (levels.getOrDefault(req.get("slayer_boss_type").getAsString(), 0) < req.get("level").getAsInt()) return false;
        }
        return true;
    }
}
