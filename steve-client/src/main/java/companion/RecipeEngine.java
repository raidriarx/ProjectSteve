package companion;

import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.recipe.*;
import net.minecraft.registry.Registries;
import net.minecraft.screen.CraftingScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Identifier;

/**
 * Universal recipe solver reading Minecraft's live RecipeManager (vanilla + all modded recipes!).
 * Allows Steve to craft ANY item Qwen thinks of (bed, boat, door, bow, chest, modded RPG weapons/armor)
 * without hard-coding grid layouts.
 */
final class RecipeEngine {
    record RecipePlan(Item output,int width,int height,List<Ingredient> ingredients,boolean shaped) {}

    /** Resolves an item name or ID (e.g. "oak_boat", "minecraft:bow", "paladins:iron_claymore") to a registered Item. */
    static Item resolveItem(String query) {
        if(query==null || query.isBlank()) return null;
        String clean=query.toLowerCase(Locale.ROOT).strip().replace(' ','_');
        if(clean.equals("bed")) clean="minecraft:white_bed";
        Identifier exact=Identifier.tryParse(clean.contains(":")?clean:"minecraft:"+clean);
        if(exact!=null && Registries.ITEM.containsId(exact)) {
            var item=Registries.ITEM.get(exact);
            if(item!=Items.AIR) return item;
        }
        // Fuzzy suffix/path search across all vanilla and modded items.
        for(var id:Registries.ITEM.getIds()) {
            if(id.getPath().equals(clean) || id.toString().equals(clean)) return Registries.ITEM.get(id);
        }
        for(var id:Registries.ITEM.getIds()) {
            if(id.getPath().contains(clean)) return Registries.ITEM.get(id);
        }
        return null;
    }

    /** Finds a crafting recipe for targetItem whose ingredients Steve currently has in inventory! */
    static RecipePlan findCraftableRecipe(MinecraftClient c,Item targetItem) {
        if(c.world==null || c.player==null || targetItem==null || targetItem==Items.AIR) return null;
        var reg=c.world.getRegistryManager();
        for(var entry:c.world.getRecipeManager().listAllOfType(RecipeType.CRAFTING)) {
            var recipe=entry.value();
            ItemStack result=recipe.getResult(reg);
            if(!result.isOf(targetItem)) continue;
            RecipePlan plan=toPlan(targetItem,recipe);
            if(plan!=null && hasAllIngredients(c,plan)) return plan;
        }
        return null;
    }

    /** Returns a compact list of craftable items Steve currently has materials for (for Qwen awareness). */
    static List<String> craftableNow(MinecraftClient c,int maxItems) {
        if(c.world==null || c.player==null) return List.of();
        var reg=c.world.getRegistryManager();
        var found=new LinkedHashSet<String>();
        for(var entry:c.world.getRecipeManager().listAllOfType(RecipeType.CRAFTING)) {
            var recipe=entry.value();
            ItemStack result=recipe.getResult(reg);
            if(result.isEmpty()) continue;
            var plan=toPlan(result.getItem(),recipe);
            if(plan!=null && hasAllIngredients(c,plan)) {
                found.add(Registries.ITEM.getId(result.getItem()).getPath());
                if(found.size()>=maxItems) break;
            }
        }
        return List.copyOf(found);
    }

    private static RecipePlan toPlan(Item out,CraftingRecipe recipe) {
        if(recipe instanceof ShapedRecipe shaped) {
            return new RecipePlan(out,shaped.getWidth(),shaped.getHeight(),shaped.getIngredients(),true);
        }
        if(recipe instanceof ShapelessRecipe shapeless) {
            return new RecipePlan(out,3,3,shapeless.getIngredients(),false);
        }
        return null;
    }

    static boolean hasAllIngredients(MinecraftClient c,RecipePlan plan) {
        // Simulate consuming counts from copies of main inventory stacks.
        var avail=new ArrayList<ItemStack>();
        for(var s:c.player.getInventory().main) if(!s.isEmpty()) avail.add(s.copy());
        for(var ing:plan.ingredients()) {
            if(ing.isEmpty()) continue;
            boolean matched=false;
            for(var s:avail) {
                if(s.getCount()>0 && ing.test(s)) {
                    s.decrement(1);
                    matched=true;
                    break;
                }
            }
            if(!matched) return false;
        }
        return true;
    }

    /** Places every required Ingredient of a RecipePlan into the open 3x3 CraftingScreenHandler. */
    static boolean fillCraftingGrid(SkillContext ctx,RecipePlan plan) {
        if(!(ctx.c.player.currentScreenHandler instanceof CraftingScreenHandler h)) return false;
        if(plan.shaped()) {
            for(int row=0;row<plan.height();row++) {
                for(int col=0;col<plan.width();col++) {
                    int idx=row*plan.width()+col;
                    if(idx>=plan.ingredients().size()) continue;
                    var ing=plan.ingredients().get(idx);
                    if(ing.isEmpty()) continue;
                    int gridSlot=1+row*3+col;
                    if(!placeOneMatching(ctx,h,ing,gridSlot)) return false;
                }
            }
        } else {
            int gridSlot=1;
            for(var ing:plan.ingredients()) {
                if(ing.isEmpty()) continue;
                if(gridSlot>9 || !placeOneMatching(ctx,h,ing,gridSlot++)) return false;
            }
        }
        return true;
    }

    private static boolean placeOneMatching(SkillContext ctx,CraftingScreenHandler h,Ingredient ing,int gridSlot) {
        for(int i=10;i<h.slots.size();i++) {
            var stack=h.getSlot(i).getStack();
            if(!stack.isEmpty() && ing.test(stack)) {
                ctx.click(i,0,SlotActionType.PICKUP);
                ctx.click(gridSlot,1,SlotActionType.PICKUP);
                if(!h.getCursorStack().isEmpty()) ctx.click(i,0,SlotActionType.PICKUP);
                return true;
            }
        }
        return false;
    }
}
