package companion;

import java.util.*;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.screen.CraftingScreenHandler;
import net.minecraft.screen.FurnaceScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/** Shared verified world/inventory state and low-level motor/crafting/smelting helpers for Skills. */
final class SkillContext {
    static final List<Item> RAW_MEATS=List.of(Items.BEEF,Items.PORKCHOP,Items.MUTTON,Items.CHICKEN,Items.RABBIT);

    final MinecraftClient c;
    final Brain b;
    final Walk.Navigator nav=new Walk.Navigator();
    final Set<BlockPos> rejected=new HashSet<>();
    final boolean allowWorldModify;

    BlockPos home, table, furnace, bed;
    Item pendingBenchProduct=Items.WOODEN_PICKAXE;
    RecipeEngine.RecipePlan pendingDynamicRecipe;
    int benchTicks, furnaceTicks;
    int ticks, waitUntil, trips;
    String phase="";

    SkillContext(MinecraftClient client,Brain brain,boolean allowWorldModify) {
        this.c=client;
        this.b=brain;
        this.allowWorldModify=allowWorldModify;
        loadLandmarks();
    }

    void loadLandmarks() {
        if(table==null) table=parsePos(b.memory.getProperty("camp"));
        if(home==null) home=parsePos(b.memory.getProperty("shelter"));
        if(furnace==null) furnace=parsePos(b.memory.getProperty("furnace"));
        if(bed==null) bed=parsePos(b.memory.getProperty("bed"));
    }

    static BlockPos parsePos(String raw) {
        var cell=AStar.Cell.parse(raw);
        return cell==null?null:new BlockPos(cell.x(),cell.y(),cell.z());
    }

    void reject(BlockPos pos) {
        if(rejected.size()>256) rejected.clear();
        rejected.add(pos);
    }

    boolean isProtected(BlockPos q) {
        return home!=null && q.getSquaredDistance(home)<17 ||
               table!=null && q.getSquaredDistance(table)<7 ||
               furnace!=null && q.getSquaredDistance(furnace)<5 ||
               bed!=null && q.getSquaredDistance(bed)<6;
    }

    boolean hasShelter() { return home!=null || b.memory.containsKey("shelter"); }
    boolean hasFurnace() { return furnace!=null || b.memory.containsKey("furnace"); }
    boolean hasBed() { return bed!=null || b.memory.containsKey("bed"); }

    boolean hasWorkbench() {
        loadLandmarks();
        return table!=null && c.world!=null && (!c.world.isChunkLoaded(table) || c.world.getBlockState(table).isOf(Blocks.CRAFTING_TABLE));
    }

    int campDistance() {
        loadLandmarks();
        BlockPos anchor=home!=null?home:table;
        if(anchor==null || c.player==null) return -1;
        return (int)Math.round(Math.sqrt(c.player.getBlockPos().getSquaredDistance(anchor)));
    }

    void label(String activity) {
        Journal.activity=activity;
        if(!phase.equals(activity)) {
            phase=activity;
            System.out.println("OUTING "+phase+" at "+c.player.getBlockPos().toShortString());
        }
        if(ticks%10==1) c.inGameHud.setOverlayMessage(Text.literal("Steve  |  "+phase),false);
    }

    void intent(String task,String caption) {
        if(!Journal.project.equals(task)) {
            Journal.project=task;
            Journal.say("Plan",caption);
        }
    }

    // ----------------- Inventory & Crafting Helpers -----------------

    int count(Item item) { return c.player.getInventory().count(item); }

    int countTag(TagKey<Item> tag) {
        int total=0;
        for(var s:c.player.getInventory().main) if(s.isIn(tag)) total+=s.getCount();
        return total;
    }

    int countRawMeat() {
        int total=0;
        for(var item:RAW_MEATS) total+=count(item);
        return total;
    }

    int countFuel() {
        return count(Items.COAL)+count(Items.CHARCOAL)+countTag(ItemTags.PLANKS)+countTag(ItemTags.LOGS);
    }

    /** Returns the highest count of any single wool color (beds need 3 matching wool in vanilla). */
    int bestWoolCount() {
        var counts=new HashMap<Item,Integer>();
        for(var s:c.player.getInventory().main)
            if(s.isIn(ItemTags.WOOL)) counts.merge(s.getItem(),s.getCount(),Integer::sum);
        int best=0;
        for(int v:counts.values()) if(v>best) best=v;
        return best;
    }

    Item matchingWoolForBed() {
        var counts=new HashMap<Item,Integer>();
        for(var s:c.player.getInventory().main)
            if(s.isIn(ItemTags.WOOL)) counts.merge(s.getItem(),s.getCount(),Integer::sum);
        for(var e:counts.entrySet()) if(e.getValue()>=3) return e.getKey();
        return null;
    }

    int findBedSlot() { return findTagSlot(ItemTags.BEDS,1); }

    boolean selectBed() {
        int i=findBedSlot();
        if(i<0) return false;
        if(i<36) {
            click(i,7,SlotActionType.SWAP);
            i=43;
        }
        c.player.getInventory().selectedSlot=i-36;
        return true;
    }

    int findSlot(Item item) {
        var h=c.player.currentScreenHandler;
        int start=h instanceof CraftingScreenHandler?10:h instanceof FurnaceScreenHandler?3:9;
        for(int i=start;i<h.slots.size();i++)
            if(h.getSlot(i).getStack().isOf(item)) return i;
        return -1;
    }

    int findTagSlot(TagKey<Item> tag,int minCount) {
        var h=c.player.currentScreenHandler;
        int start=h instanceof CraftingScreenHandler?10:h instanceof FurnaceScreenHandler?3:9;
        for(int i=start;i<h.slots.size();i++) {
            var stack=h.getSlot(i).getStack();
            if(stack.isIn(tag) && stack.getCount()>=minCount) return i;
        }
        return -1;
    }

    int findSmeltableSlot() {
        for(var meat:RAW_MEATS) {
            int s=findSlot(meat);
            if(s>=0) return s;
        }
        return findSlot(Items.RAW_IRON);
    }

    int findFuelSlot() {
        int s=findSlot(Items.COAL);
        if(s>=0) return s;
        s=findSlot(Items.CHARCOAL);
        if(s>=0) return s;
        s=findTagSlot(ItemTags.PLANKS,1);
        if(s>=0) return s;
        return findTagSlot(ItemTags.LOGS,1);
    }

    boolean select(Item item) {
        int i=findSlot(item);
        if(i<0) return false;
        if(i<36) {
            click(i,7,SlotActionType.SWAP);
            i=43;
        }
        c.player.getInventory().selectedSlot=i-36;
        return true;
    }

    boolean hasPickaxe() {
        return count(Items.NETHERITE_PICKAXE)>0 || count(Items.DIAMOND_PICKAXE)>0 ||
               count(Items.IRON_PICKAXE)>0 || count(Items.STONE_PICKAXE)>0 || count(Items.WOODEN_PICKAXE)>0;
    }

    boolean hasStoneTierPickaxe() {
        return count(Items.NETHERITE_PICKAXE)>0 || count(Items.DIAMOND_PICKAXE)>0 ||
               count(Items.IRON_PICKAXE)>0 || count(Items.STONE_PICKAXE)>0;
    }

    boolean selectBestPickaxe() {
        return select(Items.NETHERITE_PICKAXE) || select(Items.DIAMOND_PICKAXE) ||
               select(Items.IRON_PICKAXE) || select(Items.STONE_PICKAXE) || select(Items.WOODEN_PICKAXE);
    }

    boolean isLog(BlockPos p) { return c.world.getBlockState(p).isIn(BlockTags.LOGS); }

    boolean isValuableOre(BlockPos q) {
        if(isProtected(q) || rejected.contains(q)) return false;
        var st=c.world.getBlockState(q);
        boolean coal=st.isOf(Blocks.COAL_ORE) || st.isOf(Blocks.DEEPSLATE_COAL_ORE);
        boolean iron=hasStoneTierPickaxe() && (st.isOf(Blocks.IRON_ORE) || st.isOf(Blocks.DEEPSLATE_IRON_ORE));
        return (coal || iron) && Walk.safe(c.world,q.up());
    }

    boolean isMineableBlock(BlockPos q) {
        if(isProtected(q) || rejected.contains(q)) return false;
        if(isValuableOre(q)) return true;
        return c.world.getBlockState(q).isOf(Blocks.STONE) && Walk.safe(c.world,q.up()) &&
            c.world.getBlockState(q.down()).isSideSolidFullSquare(c.world,q.down(),Direction.UP);
    }

    boolean isFlat3x3(BlockPos center) {
        for(var q:BlockPos.iterate(center.add(-1,0,-1),center.add(1,0,1))) {
            if(!Walk.safe(c.world,q) || !c.world.isAir(q) || !c.world.isAir(q.up()) || !c.world.isAir(q.up(2))) return false;
        }
        return true;
    }

    void click(int slot,int button,SlotActionType action) {
        c.interactionManager.clickSlot(c.player.currentScreenHandler.syncId,slot,button,action,c.player);
    }

    void distribute(int source,int... targets) {
        if(source<0) return;
        click(source,0,SlotActionType.PICKUP);
        for(int i:targets) click(i,1,SlotActionType.PICKUP);
        if(!c.player.currentScreenHandler.getCursorStack().isEmpty()) click(source,0,SlotActionType.PICKUP);
    }

    /** Handles 3x3 CraftingScreen interaction (dynamic RecipeManager plan OR built-in survival recipes). */
    void handleCraftingBench() {
        if(!(c.player.currentScreenHandler instanceof CraftingScreenHandler h)) return;
        benchTicks++;
        if(pendingDynamicRecipe!=null) {
            if(benchTicks==10) RecipeEngine.fillCraftingGrid(this,pendingDynamicRecipe);
            if(benchTicks>=28 && !h.getSlot(0).getStack().isEmpty()) {
                var craftedName=h.getSlot(0).getStack().getName().getString().toLowerCase(Locale.ROOT);
                click(0,0,SlotActionType.QUICK_MOVE);
                System.out.println("OUTING crafted (dynamic) "+craftedName);
                Journal.say("Crafted","I crafted "+craftedName+" using the recipe book.");
                pendingDynamicRecipe=null;
                c.player.closeHandledScreen();
                return;
            }
            if(benchTicks>=48) { pendingDynamicRecipe=null; c.player.closeHandledScreen(); }
            return;
        }
        if(benchTicks==10) {
            if(pendingBenchProduct==Items.FURNACE) distribute(findSlot(Items.COBBLESTONE),1,2,3,4,6,7,8,9);
            else if(pendingBenchProduct==Items.STONE_PICKAXE) distribute(findSlot(Items.COBBLESTONE),1,2,3);
            else if(pendingBenchProduct==Items.IRON_PICKAXE) distribute(findSlot(Items.IRON_INGOT),1,2,3);
            else if(pendingBenchProduct==Items.WOODEN_PICKAXE) distribute(findTagSlot(ItemTags.PLANKS,3),1,2,3);
            else if(pendingBenchProduct==Items.STONE_SWORD) distribute(findSlot(Items.COBBLESTONE),2,5);
            else if(pendingBenchProduct==Items.IRON_SWORD) distribute(findSlot(Items.IRON_INGOT),2,5);
            else if(pendingBenchProduct==Items.SHIELD) distribute(findTagSlot(ItemTags.PLANKS,6),1,3,4,5,6,8);
            else if(pendingBenchProduct==Items.IRON_CHESTPLATE) distribute(findSlot(Items.IRON_INGOT),1,3,4,5,6,7,8,9);
            else if(pendingBenchProduct==Items.IRON_LEGGINGS) distribute(findSlot(Items.IRON_INGOT),1,2,3,4,6,7,9);
            else if(pendingBenchProduct==Items.IRON_HELMET) distribute(findSlot(Items.IRON_INGOT),1,2,3,4,6);
            else if(pendingBenchProduct==Items.IRON_BOOTS) distribute(findSlot(Items.IRON_INGOT),4,6,7,9);
            else if(pendingBenchProduct==Items.TORCH) {
                int fuel=findSlot(Items.COAL)>=0?findSlot(Items.COAL):findSlot(Items.CHARCOAL);
                distribute(fuel,2);
            } else if(pendingBenchProduct==Items.WHITE_BED) {
                var wool=matchingWoolForBed();
                if(wool!=null) distribute(findSlot(wool),4,5,6);
            }
        }
        if(benchTicks==20) {
            if(pendingBenchProduct==Items.WOODEN_PICKAXE || pendingBenchProduct==Items.STONE_PICKAXE || pendingBenchProduct==Items.IRON_PICKAXE)
                distribute(findSlot(Items.STICK),5,8);
            else if(pendingBenchProduct==Items.STONE_SWORD || pendingBenchProduct==Items.IRON_SWORD)
                distribute(findSlot(Items.STICK),8);
            else if(pendingBenchProduct==Items.SHIELD)
                distribute(findSlot(Items.IRON_INGOT),2);
            else if(pendingBenchProduct==Items.TORCH)
                distribute(findSlot(Items.STICK),5);
            else if(pendingBenchProduct==Items.WHITE_BED)
                distribute(findTagSlot(ItemTags.PLANKS,3),7,8,9);
        }
        if(benchTicks>=32 && (h.getSlot(0).getStack().isOf(pendingBenchProduct) ||
           (pendingBenchProduct==Items.WHITE_BED && h.getSlot(0).getStack().isIn(ItemTags.BEDS)))) {
            var craftedName=h.getSlot(0).getStack().getName().getString().toLowerCase(Locale.ROOT);
            click(0,0,SlotActionType.QUICK_MOVE);
            System.out.println("OUTING crafted "+craftedName);
            Journal.say("Crafted","I made a "+craftedName+".");
        }
        if(benchTicks>=48) c.player.closeHandledScreen();
    }

    /** Handles FurnaceScreen interaction: loads smeltable + fuel and harvests cooked outputs. */
    void handleFurnaceScreen() {
        if(!(c.player.currentScreenHandler instanceof FurnaceScreenHandler h)) return;
        furnaceTicks++;
        if(furnaceTicks==8 && !h.getSlot(2).getStack().isEmpty()) {
            var out=h.getSlot(2).getStack().getName().getString();
            click(2,0,SlotActionType.QUICK_MOVE);
            Journal.say("Smelted","Collected "+out+" from the furnace.");
        }
        if(furnaceTicks==16 && h.getSlot(0).getStack().isEmpty()) {
            int raw=findSmeltableSlot();
            if(raw>=0) click(raw,0,SlotActionType.QUICK_MOVE);
        }
        if(furnaceTicks==24 && h.getSlot(1).getStack().isEmpty()) {
            int fuel=findFuelSlot();
            if(fuel>=0) {
                click(fuel,0,SlotActionType.PICKUP);
                click(1,1,SlotActionType.PICKUP);
                click(1,1,SlotActionType.PICKUP);
                if(!h.getCursorStack().isEmpty()) click(fuel,0,SlotActionType.PICKUP);
            }
        }
        // Wait briefly for smelting progress or collect if ready, then close so Steve isn't stuck in UI.
        if(furnaceTicks>30 && !h.getSlot(2).getStack().isEmpty()) {
            var out=h.getSlot(2).getStack().getName().getString();
            click(2,0,SlotActionType.QUICK_MOVE);
            Journal.say("Smelted","Smelted "+out+" at camp.");
            c.player.closeHandledScreen();
            return;
        }
        if(furnaceTicks>=260 || (furnaceTicks>36 && !h.isBurning() && h.getSlot(2).getStack().isEmpty())) {
            c.player.closeHandledScreen();
        }
    }
}
