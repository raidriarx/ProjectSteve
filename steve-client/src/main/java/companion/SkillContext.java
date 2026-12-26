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
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

/** Shared verified world/inventory state and low-level motor/crafting helpers for Skills. */
final class SkillContext {
    final MinecraftClient c;
    final Brain b;
    final Walk.Navigator nav=new Walk.Navigator();
    final Set<BlockPos> rejected=new HashSet<>();
    final boolean allowWorldModify;

    BlockPos home, table, furnace;
    Item pendingBenchProduct=Items.WOODEN_PICKAXE;
    int benchTicks;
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
               furnace!=null && q.getSquaredDistance(furnace)<5;
    }

    boolean hasShelter() { return home!=null || b.memory.containsKey("shelter"); }
    boolean hasFurnace() { return furnace!=null || b.memory.containsKey("furnace"); }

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

    int findSlot(Item item) {
        var h=c.player.currentScreenHandler;
        for(int i=h instanceof CraftingScreenHandler?10:9;i<h.slots.size();i++)
            if(h.getSlot(i).getStack().isOf(item)) return i;
        return -1;
    }

    int findTagSlot(TagKey<Item> tag,int minCount) {
        var h=c.player.currentScreenHandler;
        for(int i=h instanceof CraftingScreenHandler?10:9;i<h.slots.size() && i<=45;i++) {
            var stack=h.getSlot(i).getStack();
            if(stack.isIn(tag) && stack.getCount()>=minCount) return i;
        }
        return -1;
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

    boolean selectBestPickaxe() {
        return select(Items.NETHERITE_PICKAXE) || select(Items.DIAMOND_PICKAXE) ||
               select(Items.IRON_PICKAXE) || select(Items.STONE_PICKAXE) || select(Items.WOODEN_PICKAXE);
    }

    boolean isLog(BlockPos p) { return c.world.getBlockState(p).isIn(BlockTags.LOGS); }

    boolean isMineableStone(BlockPos q) {
        if(isProtected(q) || rejected.contains(q)) return false;
        return c.world.getBlockState(q).isOf(Blocks.STONE) && Walk.safe(c.world,q.up()) &&
            c.world.getBlockState(q.down()).isSideSolidFullSquare(c.world,q.down(),net.minecraft.util.math.Direction.UP);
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

    /** Handles 3x3 CraftingScreen interaction for pickaxes and furnace. */
    void handleCraftingBench() {
        if(!(c.player.currentScreenHandler instanceof CraftingScreenHandler h)) return;
        benchTicks++;
        if(benchTicks==10) {
            if(pendingBenchProduct==Items.FURNACE) distribute(findSlot(Items.COBBLESTONE),1,2,3,4,6,7,8,9);
            else distribute(pendingBenchProduct==Items.STONE_PICKAXE?findSlot(Items.COBBLESTONE):findTagSlot(ItemTags.PLANKS,3),1,2,3);
        }
        if(benchTicks==20 && pendingBenchProduct!=Items.FURNACE) distribute(findSlot(Items.STICK),5,8);
        if(benchTicks>=32 && h.getSlot(0).getStack().isOf(pendingBenchProduct)) {
            click(0,0,SlotActionType.QUICK_MOVE);
            System.out.println("OUTING crafted "+pendingBenchProduct);
            if(findSlot(pendingBenchProduct)>=0)
                Journal.say("Crafted","I made a "+pendingBenchProduct.getName().getString().toLowerCase(Locale.ROOT)+".");
        }
        if(benchTicks>=48) c.player.closeHandledScreen();
    }
}
