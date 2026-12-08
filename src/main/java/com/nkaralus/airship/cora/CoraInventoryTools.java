package com.nkaralus.airship.cora;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SmokerBlockEntity;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Cora's hands for inventories: fuzzy item names ("diamonds" -> minecraft:diamond), CRAFT_ITEM (the server's recipe manager, ingredients taken from the
 * player's inventory), SMELT_ITEM (loads a nearby furnace with the input and fuel) and COLLECT_DROPS. Everything says exactly what it did and what is
 * missing, and everything that changes an inventory registers its undo with {@link CoraWorldExecutor}.
 */
public final class CoraInventoryTools {
    public static final int MAX_CRAFT_OUTPUT = 64;
    public static final int FURNACE_REACH = 8;
    public static final int MAX_COLLECT_RADIUS = 16;
    private static final int TICKS_PER_SMELT = 200;

    private CoraInventoryTools() {}

    // ------------------------------------------------------------------------------------------------ item names

    /**
     * The item a player or a model means: {@code minecraft:diamond}, {@code diamond}, {@code diamonds}, {@code oak planks}, {@code iron sword}. An exact id wins,
     * then a singular of the plural, then the shortest id that contains the words. Null when nothing fits ("air" and unknown words never match).
     */
    @Nullable
    public static Item resolveItem(String wanted) {
        String w = wanted == null ? "" : wanted.trim().toLowerCase(Locale.ROOT).replace("minecraft:", "").replaceAll("\\s+", "_");
        if (w.isEmpty()) {
            return null;
        }
        List<String> tries = new ArrayList<>(List.of(w));
        if (w.endsWith("ies")) {
            tries.add(w.substring(0, w.length() - 3) + "y");
        }
        if (w.endsWith("es")) {
            tries.add(w.substring(0, w.length() - 2));
        }
        if (w.endsWith("s")) {
            tries.add(w.substring(0, w.length() - 1));
        }
        for (String t : tries) {
            ResourceLocation id = ResourceLocation.tryParse("minecraft:" + t);
            if (id != null && BuiltInRegistries.ITEM.containsKey(id) && !t.equals("air")) {
                return BuiltInRegistries.ITEM.get(id);
            }
        }
        for (String t : tries) {
            String best = null;
            for (ResourceLocation key : BuiltInRegistries.ITEM.keySet()) {
                if (key.getNamespace().equals("minecraft") && key.getPath().contains(t) && !key.getPath().equals("air")
                        && (best == null || key.getPath().length() < best.length())) {
                    best = key.getPath();
                }
            }
            if (best != null) {
                return BuiltInRegistries.ITEM.get(ResourceLocation.withDefaultNamespace(best));
            }
        }
        return null;
    }

    static String id(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    private static String describe(Map<Item, Integer> counts) {
        return counts.entrySet().stream().map(e -> e.getValue() + "x " + id(e.getKey())).collect(Collectors.joining(", "));
    }

    private static void giveOrDrop(ServerPlayer player, ItemStack stack) {
        if (!stack.isEmpty() && !player.getInventory().add(stack)) {
            player.drop(stack, false);
        }
    }

    private static int count(Inventory inv, Item item) {
        return inv.countItem(item);
    }

    // ------------------------------------------------------------------------------------------------ CRAFT_ITEM

    /** The ingredients of a recipe, empty slots left out. */
    private static List<Ingredient> needs(CraftingRecipe recipe) {
        return recipe.getIngredients().stream().filter(i -> !i.isEmpty()).toList();
    }

    /** Which inventory slots (0-35) would pay for one craft, given what is left in {@code left}; null when one ingredient is missing. */
    @Nullable
    private static List<Integer> pay(Inventory inv, int[] left, List<Ingredient> ingredients) {
        List<Integer> slots = new ArrayList<>();
        int[] copy = left.clone();
        for (Ingredient ing : ingredients) {
            int found = -1;
            for (int i = 0; i < copy.length; i++) {
                if (copy[i] > 0 && ing.test(inv.items.get(i))) {
                    found = i;
                    break;
                }
            }
            if (found < 0) {
                return null;
            }
            copy[found]--;
            slots.add(found);
        }
        System.arraycopy(copy, 0, left, 0, left.length);
        return slots;
    }

    /**
     * CRAFT_ITEM {@code item}, {@code count} (how many items, default 1, at most 64): finds a crafting recipe for the item in the server's recipe manager
     * and crafts it from the player's inventory, as many times as the ingredients allow up to {@code count}. Says what it used, or what is missing.
     */
    public static String craft(ServerLevel level, @Nullable ServerPlayer player, JsonObject args) {
        if (player == null) {
            return "Blocked: there is no player whose inventory I can use";
        }
        String name = CoraWorldExecutor.text(args, "item");
        if (name.isEmpty()) {
            name = CoraWorldExecutor.text(args, "result");
        }
        Item target = resolveItem(name);
        if (target == null) {
            return "Blocked: I do not know an item called \"" + name + "\"";
        }
        int wanted = Math.max(1, Math.min(MAX_CRAFT_OUTPUT, CoraWorldExecutor.intArg(args, "count", 1)));
        List<RecipeHolder<CraftingRecipe>> recipes = level.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING).stream()
                .filter(r -> r.value().getResultItem(level.registryAccess()).is(target)).toList();
        if (recipes.isEmpty()) {
            return "Blocked: there is no crafting recipe for " + id(target) + " (smelt it, find it, or ask for another item)";
        }
        Inventory inv = player.getInventory();
        String missing = "";
        for (RecipeHolder<CraftingRecipe> holder : recipes) {
            CraftingRecipe recipe = holder.value();
            List<Ingredient> ingredients = needs(recipe);
            int perCraft = Math.max(1, recipe.getResultItem(level.registryAccess()).getCount());
            int[] left = new int[inv.items.size()];
            for (int i = 0; i < left.length; i++) {
                left[i] = inv.items.get(i).getCount();
            }
            List<List<Integer>> plan = new ArrayList<>();
            while (plan.size() * perCraft < wanted) {
                List<Integer> slots = pay(inv, left, ingredients);
                if (slots == null) {
                    break;
                }
                plan.add(slots);
            }
            if (plan.isEmpty()) {
                missing = missingList(inv, ingredients, id(target));
                continue;
            }
            Map<Item, Integer> used = new LinkedHashMap<>();
            List<ItemStack> consumed = new ArrayList<>();
            for (List<Integer> slots : plan) {
                for (int slot : slots) {
                    ItemStack one = inv.items.get(slot).copyWithCount(1);
                    inv.items.get(slot).shrink(1);
                    consumed.add(one);
                    used.merge(one.getItem(), 1, Integer::sum);
                }
            }
            int made = plan.size() * perCraft;
            giveOrDrop(player, recipe.getResultItem(level.registryAccess()).copyWithCount(made));
            inv.setChanged();
            CoraWorldExecutor.recordUndo((lvl, pl) -> {
                if (pl == null || count(pl.getInventory(), target) < made) {
                    throw new IllegalStateException("the " + made + "x " + id(target) + " I crafted are no longer in your inventory");
                }
                int toRemove = made;
                for (ItemStack s : pl.getInventory().items) {
                    if (toRemove > 0 && s.is(target)) {
                        int take = Math.min(toRemove, s.getCount());
                        s.shrink(take);
                        toRemove -= take;
                    }
                }
                consumed.forEach(c -> giveOrDrop(pl, c.copy()));
                return "took back the " + made + "x " + id(target) + " and returned " + describe(used);
            });
            return "Crafted " + made + "x " + id(target) + " (used " + describe(used) + ")" + (made < wanted ? "; that is all the ingredients allowed" : "");
        }
        return "Blocked: " + missing;
    }

    private static String missingList(Inventory inv, List<Ingredient> ingredients, String what) {
        Map<String, Integer> need = new LinkedHashMap<>();
        for (Ingredient ing : ingredients) {
            ItemStack[] options = ing.getItems();
            String label = options.length == 0 ? "something" : options.length == 1 ? id(options[0].getItem()) : "any of " + id(options[0].getItem()) + " and kin";
            need.merge(label, 1, Integer::sum);
        }
        return "you lack the ingredients for " + what + ": it needs " + need.entrySet().stream().map(e -> e.getValue() + "x " + e.getKey()).collect(Collectors.joining(", "));
    }

    // ------------------------------------------------------------------------------------------------ SMELT_ITEM

    private static <T extends AbstractCookingRecipe> boolean cooks(ServerLevel level, RecipeType<T> type, ItemStack stack) {
        return level.getRecipeManager().getRecipeFor(type, new SingleRecipeInput(stack), level).isPresent();
    }

    private static boolean smeltable(ServerLevel level, AbstractFurnaceBlockEntity furnace, ItemStack stack) {
        if (furnace instanceof BlastFurnaceBlockEntity) {
            return cooks(level, RecipeType.BLASTING, stack);
        }
        if (furnace instanceof SmokerBlockEntity) {
            return cooks(level, RecipeType.SMOKING, stack);
        }
        return cooks(level, RecipeType.SMELTING, stack);
    }

    @Nullable
    private static AbstractFurnaceBlockEntity nearestFurnace(ServerLevel level, BlockPos center) {
        AbstractFurnaceBlockEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-FURNACE_REACH, -FURNACE_REACH, -FURNACE_REACH), center.offset(FURNACE_REACH, FURNACE_REACH, FURNACE_REACH))) {
            if (level.hasChunkAt(pos) && level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity f && pos.distSqr(center) < bestDist) {
                bestDist = pos.distSqr(center);
                best = f;
            }
        }
        return best;
    }

    /**
     * SMELT_ITEM {@code item}, {@code count} (default: all the player has, at most one stack): puts the item into the nearest furnace's input slot and enough
     * fuel (coal, charcoal, wood...) into its fuel slot from the player's inventory. The furnace then cooks by itself; the output is collected with
     * OPEN_AND_TRANSFER take. Refuses what a furnace cannot cook, a furnace that is busy with something else, and a missing fuel.
     */
    public static String smelt(ServerLevel level, @Nullable ServerPlayer player, JsonObject args) {
        if (player == null) {
            return "Blocked: there is no player whose inventory I can use";
        }
        AbstractFurnaceBlockEntity furnace = nearestFurnace(level, player.blockPosition());
        if (furnace == null) {
            return "Blocked: no furnace within " + FURNACE_REACH + " blocks";
        }
        String where = "[" + furnace.getBlockPos().getX() + "," + furnace.getBlockPos().getY() + "," + furnace.getBlockPos().getZ() + "]";
        String name = CoraWorldExecutor.text(args, "item");
        Item input = resolveItem(name);
        if (input == null) {
            return "Blocked: I do not know an item called \"" + name + "\"";
        }
        Inventory inv = player.getInventory();
        if (count(inv, input) == 0) {
            return "Blocked: you have no " + id(input);
        }
        if (!smeltable(level, furnace, new ItemStack(input))) {
            return "Blocked: a " + BuiltInRegistries.BLOCK.getKey(furnace.getBlockState().getBlock()).getPath() + " cannot cook " + id(input);
        }
        ItemStack inSlot = furnace.getItem(0);
        if (!inSlot.isEmpty() && !inSlot.is(input)) {
            return "Blocked: the furnace " + where + " is busy cooking " + id(inSlot.getItem());
        }
        int room = input.getDefaultMaxStackSize() - inSlot.getCount();
        int n = Math.min(Math.min(count(inv, input), room), Math.max(1, CoraWorldExecutor.intArg(args, "count", 64)));
        if (n <= 0) {
            return "Blocked: the furnace " + where + " input slot is full";
        }
        // fuel: what is already there, else the best the player carries (never the input itself)
        long needTicks = (long) (inSlot.getCount() + n) * TICKS_PER_SMELT;
        ItemStack fuelSlot = furnace.getItem(1);
        int fuelTake = 0;
        Item fuelItem = fuelSlot.isEmpty() ? null : fuelSlot.getItem();
        if (!fuelSlot.isEmpty() && fuelSlot.getBurnTime(RecipeType.SMELTING) <= 0) {
            return "Blocked: the furnace " + where + " fuel slot holds " + id(fuelSlot.getItem()) + ", which does not burn";
        }
        long haveTicks = fuelSlot.isEmpty() ? 0 : (long) fuelSlot.getCount() * fuelSlot.getBurnTime(RecipeType.SMELTING);
        if (haveTicks < needTicks) {
            if (fuelItem == null) {
                for (ItemStack s : inv.items) {
                    if (!s.isEmpty() && !s.is(input) && s.getBurnTime(RecipeType.SMELTING) > 0) {
                        fuelItem = s.getItem();
                        break;
                    }
                }
            }
            if (fuelItem == null) {
                return "Blocked: you have no fuel (coal, charcoal or wood) to burn";
            }
            int burn = new ItemStack(fuelItem).getBurnTime(RecipeType.SMELTING);
            int wantFuel = (int) Math.ceil((needTicks - haveTicks) / (double) burn);
            fuelTake = Math.min(Math.min(wantFuel, count(inv, fuelItem)), fuelItem.getDefaultMaxStackSize() - fuelSlot.getCount());
            if (fuelTake <= 0 && haveTicks == 0) {
                return "Blocked: the furnace " + where + " fuel slot is full of something else";
            }
        }
        removeFromInventory(inv, input, n);
        furnace.setItem(0, inSlot.isEmpty() ? new ItemStack(input, n) : inSlot.copyWithCount(inSlot.getCount() + n));
        Item fuel = fuelItem;
        int fuelMoved = Math.max(0, fuelTake);
        if (fuelMoved > 0) {
            removeFromInventory(inv, fuel, fuelMoved);
            furnace.setItem(1, fuelSlot.isEmpty() ? new ItemStack(fuel, fuelMoved) : fuelSlot.copyWithCount(fuelSlot.getCount() + fuelMoved));
        }
        furnace.setChanged();
        BlockPos fixed = furnace.getBlockPos();
        CoraWorldExecutor.recordUndo((lvl, pl) -> {
            if (pl == null || !(lvl.getBlockEntity(fixed) instanceof AbstractFurnaceBlockEntity f)) {
                throw new IllegalStateException("the furnace is gone");
            }
            ItemStack now = f.getItem(0);
            if (!now.is(input) || now.getCount() < n) {
                throw new IllegalStateException("the furnace has already cooked some of the " + id(input));
            }
            f.setItem(0, now.getCount() == n ? ItemStack.EMPTY : now.copyWithCount(now.getCount() - n));
            giveOrDrop(pl, new ItemStack(input, n));
            if (fuelMoved > 0 && f.getItem(1).is(fuel) && f.getItem(1).getCount() >= fuelMoved) {
                ItemStack fs = f.getItem(1);
                f.setItem(1, fs.getCount() == fuelMoved ? ItemStack.EMPTY : fs.copyWithCount(fs.getCount() - fuelMoved));
                giveOrDrop(pl, new ItemStack(fuel, fuelMoved));
            }
            f.setChanged();
            return "took the " + id(input) + " back out of the furnace";
        });
        return "Loaded " + n + "x " + id(input) + (fuelMoved > 0 ? " and " + fuelMoved + "x " + id(fuel) + " as fuel" : "") + " into furnace " + where
                + "; it cooks by itself (take the output from it when it is done)";
    }

    private static void removeFromInventory(Inventory inv, Item item, int amount) {
        int left = amount;
        for (ItemStack s : inv.items) {
            if (left > 0 && s.is(item)) {
                int take = Math.min(left, s.getCount());
                s.shrink(take);
                left -= take;
            }
        }
        inv.setChanged();
    }

    // ------------------------------------------------------------------------------------------------ COLLECT_DROPS

    /** COLLECT_DROPS {@code radius} (default 8, at most 16): picks the dropped items around the player up into the player's inventory. */
    public static String collectDrops(ServerLevel level, @Nullable ServerPlayer player, JsonObject args) {
        if (player == null) {
            return "Blocked: there is no player whose inventory I can use";
        }
        int radius = Math.max(1, Math.min(MAX_COLLECT_RADIUS, CoraWorldExecutor.intArg(args, "radius", 8)));
        AABB box = player.getBoundingBox().inflate(radius);
        Map<Item, Integer> got = new LinkedHashMap<>();
        int left = 0;
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, box, ItemEntity::isAlive)) {
            ItemStack stack = drop.getItem();
            int before = stack.getCount();
            ItemStack copy = stack.copy();
            player.getInventory().add(copy);
            int taken = before - copy.getCount();
            if (taken > 0) {
                got.merge(stack.getItem(), taken, Integer::sum);
            }
            if (copy.isEmpty()) {
                drop.discard();
            } else {
                drop.setItem(copy);
                left += copy.getCount();
            }
        }
        if (got.isEmpty()) {
            return left > 0 ? "Blocked: your inventory is full" : "Nothing to collect within " + radius + " blocks";
        }
        return "Collected " + describe(got) + (left > 0 ? " (" + left + " more did not fit)" : "");
    }
}
