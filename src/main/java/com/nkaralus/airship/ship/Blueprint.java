package com.nkaralus.airship.ship;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A ship plan ported block for block from the Bedrock add-on (data/airship/blueprint/*.json, written by tools/export_blueprints.py). Coordinates are
 * relative to the helm, the ship faces north (-Z) and the deck planks lie at y = -1. The helm itself is not in the list: the kit places it.
 */
public record Blueprint(String name, List<Entry> blocks) {
    public record Entry(int x, int y, int z, BlockState state) {}

    private static final Map<String, Blueprint> CACHE = new ConcurrentHashMap<>();

    public static Blueprint load(String name) {
        return CACHE.computeIfAbsent(name, Blueprint::read);
    }

    private static Blueprint read(String name) {
        String path = "/data/airship/blueprint/" + name.toLowerCase(Locale.ROOT) + ".json";
        try (InputStream in = Blueprint.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("missing ship blueprint " + path);
            }
            try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                List<BlockState> palette = new ArrayList<>();
                for (JsonElement element : root.getAsJsonArray("palette")) {
                    JsonObject entry = element.getAsJsonObject();
                    CompoundTag tag = new CompoundTag();
                    tag.putString("Name", entry.get("Name").getAsString());
                    if (entry.has("Properties")) {
                        CompoundTag props = new CompoundTag();
                        entry.getAsJsonObject("Properties").entrySet().forEach(p -> props.putString(p.getKey(), p.getValue().getAsString()));
                        tag.put("Properties", props);
                    }
                    palette.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), tag));
                }
                List<Entry> blocks = new ArrayList<>();
                for (JsonElement element : root.getAsJsonArray("blocks")) {
                    JsonArray b = element.getAsJsonArray();
                    blocks.add(new Entry(b.get(0).getAsInt(), b.get(1).getAsInt(), b.get(2).getAsInt(), palette.get(b.get(3).getAsInt())));
                }
                return new Blueprint(name, List.copyOf(blocks));
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot read ship blueprint " + path, e);
        }
    }

    public int minY() {
        return blocks.stream().mapToInt(Entry::y).min().orElse(0);
    }
}
