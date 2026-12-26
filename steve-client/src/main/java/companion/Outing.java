package companion;

import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.block.Blocks;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.Items;
import net.minecraft.item.Item;
import net.minecraft.screen.CraftingScreenHandler;
import net.minecraft.registry.tag.*;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.*;

/** Local live-world project. All harvesting and crafting go through the player's controls. */
final class Outing {
    final MinecraftClient c;
    final Deque<BlockPos> route=new ArrayDeque<>();
    final Set<BlockPos> blocked=new HashSet<>();
    final Set<BlockPos> rejected=new HashSet<>();
    BlockPos trunk, table, site, ore, pillar;
    int benchTicks, miningTicks;
    boolean sticks;
    BlockPos home;
    boolean returning;
    String request="";
    Item product=Items.WOODEN_PICKAXE;
    int quota=16;
    int retries, trips, restUntil;
    BlockPos furnace;
    boolean working() { return !route.isEmpty() || !request.isEmpty() || ore!=null || pillar!=null; }
    boolean resting() { return ticks<restUntil; }
    void request(String action) {
        if(request.isEmpty()) request=action;
    }
    void direct(String action) {
        if(ore!=null || pillar!=null) return;
        switch(action) {
            case "rest" -> {
                route.clear(); request=""; restUntil=ticks+240;
                intent("Take a breather","Pausing for a moment to take in the surroundings.");
                label("Resting");
            }
            case "camp" -> {
                route.clear(); request=""; returning=true; restUntil=0; nextSearch=0;
            }
            case "explore" -> {
                route.clear(); request=""; returning=false; restUntil=0; nextSearch=0;
            }
            case "mine", "craft" -> {
                route.clear(); request=action; restUntil=0; nextSearch=0;
            }
        }
    }
    void intent(String task,String caption) {
        if(!Journal.project.equals(task)) {
            Journal.project=task;
            Journal.say("Plan",caption);
        }
    }
    String phase="";
    int ticks, stuck, aim, wait, recipe, nextSearch;
    boolean makingTable;
    Outing(MinecraftClient client) { c=client; }

    void label(String activity) {
        Journal.activity=activity;
        if(!phase.equals(activity)) {
            phase=activity;
            System.out.println("OUTING "+phase+" at "+c.player.getBlockPos().toShortString());
        }
        if(ticks%10==1) c.inGameHud.setOverlayMessage(Text.literal("Steve  |  "+phase),false);
    }

    boolean log(BlockPos p) { return c.world.getBlockState(p).isIn(BlockTags.LOGS); }

    // Find a walkable route to the foot of a tree instead of oscillating against a cliff.
    void plan(java.util.function.Predicate<BlockPos> stop, String purpose) {
        var start=c.player.getBlockPos();
        var queue=new ArrayDeque<BlockPos>();
        var parent=new HashMap<BlockPos,BlockPos>();
        queue.add(start); parent.put(start,null);
        BlockPos best=start;
        double far=0;
        while(!queue.isEmpty() && parent.size()<14500) {
            var pos=queue.remove();
            if(stop!=null && stop.test(pos)) { best=pos;break; }
            double dist=pos.getSquaredDistance(start);
            if(dist>far) { best=pos; far=dist; }
            for(var dir:Direction.Type.HORIZONTAL) {
                var q=pos.offset(dir);
                if(!c.world.isChunkLoaded(q)) continue;
                if(stop==null && log(q) && log(q.up()) && !rejected.contains(q)) {
                    trunk=q; best=pos; queue.clear(); break;
                }
                if(dist>90*90 || blocked.contains(q)) continue;
                for(int dy:new int[]{0,1,-1}) {
                    var n=q.up(dy);
                    if(parent.containsKey(n)) break;
                    if(blocked.contains(n) || !Walk.safe(c.world,n)) continue;
                    if(dy==1 && !c.world.isAir(pos.up(2)) || dy==-1 && !c.world.isAir(q.up())) continue;
                    parent.put(n,pos); queue.add(n); break;
                }
            }
        }
        for(var p=best;parent.get(p)!=null;p=parent.get(p)) route.addFirst(p);
        if(stop!=null) {
            System.out.println("OUTING "+purpose+" via "+route.size()+" steps to "+best);
        } else if(trunk==null) {
            while(route.size()>30) route.removeLast();
            nextSearch=ticks+80;
            System.out.println("OUTING survey "+parent.size()+" cells, heading for "+best);
        } else System.out.println("OUTING tree "+trunk+" steps "+route.size());
    }

    void walk(Vec3d target) {
        var p=c.player;
        var delta=target.subtract(p.getPos());
        Walk.face(c,new Vec3d(target.x,p.getEyeY()-.08,target.z));
        if(delta.horizontalLength()>.08 && p.getRotationVec(1).dotProduct(new Vec3d(delta.x,0,delta.z).normalize())>.72) {
            c.options.forwardKey.setPressed(true);
            if(p.isOnGround() && (delta.y>.45 || p.horizontalCollision)) c.options.jumpKey.setPressed(true);
        }
    }
    void click(int slot,int button,SlotActionType action) {
        c.interactionManager.clickSlot(c.player.currentScreenHandler.syncId,slot,button,action,c.player);
    }
    int slot(TagKey<net.minecraft.item.Item> tag,int count) {
        var h=c.player.currentScreenHandler;
        for(int i=h instanceof CraftingScreenHandler?10:9;i<h.slots.size() && i<=45;i++) {
            var stack=h.getSlot(i).getStack();
            if(stack.isIn(tag) && stack.getCount()>=count) return i;
        }
        return -1;
    }
    void craft(int source,boolean bench,boolean makeSticks) {
        var h=c.player.playerScreenHandler;
        if(!h.getCursorStack().isEmpty()) return;
        for(int i=1;i<=4;i++) if(h.getSlot(i).hasStack()) return;
        makingTable=bench;
        sticks=makeSticks;
        click(source,0,SlotActionType.PICKUP);
        for(int i=1;i<=(bench?4:1);i++) click(i,1,SlotActionType.PICKUP);
        if(sticks) click(3,1,SlotActionType.PICKUP);
        if(!h.getCursorStack().isEmpty()) click(source,0,SlotActionType.PICKUP);
        recipe=ticks;
    }
    int find(Item item) {
        var h=c.player.currentScreenHandler;
        for(int i=h instanceof CraftingScreenHandler?10:9;i<h.slots.size();i++)
            if(h.getSlot(i).getStack().isOf(item)) return i;
        return -1;
    }
    boolean select(Item item) {
        int i=find(item);
        if(i<0) return false;
        if(i<36) {
            click(i,7,SlotActionType.SWAP);
            i=43;
        }
        c.player.getInventory().selectedSlot=i-36;
        return true;
    }
    void distribute(int source,int... targets) {
        if(source<0) return;
        click(source,0,SlotActionType.PICKUP);
        for(int i:targets) click(i,1,SlotActionType.PICKUP);
        if(!c.player.currentScreenHandler.getCursorStack().isEmpty()) click(source,0,SlotActionType.PICKUP);
    }
    void bench() {
        if(!(c.player.currentScreenHandler instanceof CraftingScreenHandler h)) return;
        benchTicks++;
        if(benchTicks==10) {
            if(product==Items.FURNACE) distribute(find(Items.COBBLESTONE),1,2,3,4,6,7,8,9);
            else distribute(product==Items.STONE_PICKAXE?find(Items.COBBLESTONE):slot(ItemTags.PLANKS,3),1,2,3);
        }
        if(benchTicks==20 && product!=Items.FURNACE) distribute(find(Items.STICK),5,8);
        if(benchTicks>=32 && h.getSlot(0).getStack().isOf(product)) {
            click(0,0,SlotActionType.QUICK_MOVE);
            System.out.println("OUTING crafted "+product);
            if(find(product)>=0) Journal.say("Crafted","I made a "+product.getName().getString().toLowerCase(Locale.ROOT)+".");
        }
        if(benchTicks>=48) c.player.closeHandledScreen();
    }
    boolean stone(BlockPos q) {
        if(home!=null && (q.getSquaredDistance(home)<17 || q.getSquaredDistance(table)<7)) return false;
        return c.world.getBlockState(q).isOf(Blocks.STONE) && Walk.safe(c.world,q.up()) &&
            !rejected.contains(q) && c.world.getBlockState(q.down()).isSideSolidFullSquare(c.world,q.down(),Direction.UP);
    }
    boolean flat(BlockPos center) {
        for(var q:BlockPos.iterate(center.add(-1,0,-1),center.add(1,0,1))) {
            if(!Walk.safe(c.world,q) || !c.world.isAir(q) || !c.world.isAir(q.up()) || !c.world.isAir(q.up(2))) return false;
        }
        return true;
    }
    void quarry(Brain b) {
        var p=c.player;
        int count=p.getInventory().count(Items.COBBLESTONE);
        if(pillar!=null || p.getBlockY()<table.getY()-1 && count>0) {
            label("Climbing out of the quarry");
            if(pillar==null) {
                if(!p.isOnGround()) return;
                pillar=p.getBlockPos();
            }
            if(!c.world.isAir(pillar)) { pillar=null; wait=ticks+12;return; }
            Vec3d base=Vec3d.ofBottomCenter(pillar);
            if(p.getPos().subtract(base).horizontalLength()>.21) { walk(base);return; }
            select(Items.COBBLESTONE);
            Walk.face(c,base);
            if(c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(pillar.down()) && hit.getSide()==Direction.UP) {
                if(p.isOnGround()) c.options.jumpKey.setPressed(true);
                if(p.getY()-pillar.getY()>1.02) {
                    c.interactionManager.interactBlock(p,net.minecraft.util.Hand.MAIN_HAND,hit);
                    p.swingHand(net.minecraft.util.Hand.MAIN_HAND);
                }
            }
            return;
        }
        if(count>=16 || site!=null) {
            if(site==null) {
                if(!flat(p.getBlockPos())) { plan(this::flat,"Find level ground"); return; }
                site=p.getBlockPos();
            }
            build(b);return;
        }
        label("Mining stone  |  "+count+" / "+quota+" cobblestone");
        if(ore!=null && !c.world.getBlockState(ore).isOf(Blocks.STONE)) {
            if(++miningTicks<8) return;
            if(Walk.safe(c.world,ore) && p.getPos().distanceTo(Vec3d.ofBottomCenter(ore))>.6 && miningTicks<44) {
                walk(Vec3d.ofBottomCenter(ore));return;
            }
            ore=null; miningTicks=0;
        }
        if(ore==null) {
            for(var d:Direction.Type.HORIZONTAL) {
                var q=p.getBlockPos().offset(d);
                if(stone(q)) { ore=q;break; }
                if(q.getY()>=table.getY() && stone(q.down())) { ore=q.down();break; }
            }
            if(ore==null) {
                plan(pos->{
                    for(var d:Direction.Type.HORIZONTAL)
                        if(stone(pos.offset(d)) || pos.getY()>=table.getY() && stone(pos.offset(d).down())) return true;
                    return false;
                },"Prospect for stone");
                return;
            }
        }
        Walk.face(c,ore.toCenterPos());
        if(c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(ore)) {
            c.options.attackKey.setPressed(true);
            miningTicks=0;
        } else if(++miningTicks>35) {rejected.add(ore);ore=null;miningTicks=0;}
    }
    boolean improve(Brain b) {
        if(furnace!=null && c.world.getBlockState(furnace).isOf(Blocks.FURNACE)) {
            b.memory.setProperty("furnace",furnace.toShortString());
            b.remember("I put a furnace beside camp at "+furnace.toShortString()+".");
            furnace=null; request=""; b.reward(45);return true;
        }
        boolean upgrade=find(Items.STONE_PICKAXE)<0 && find(Items.STICK)>=0;
        boolean needFurnace=!b.memory.containsKey("furnace");
        if(request.equals("camp")) {request="";returning=true;return false;}
        boolean stock=!upgrade && !needFurnace && request.equals("mine");
        if(!upgrade && !needFurnace && !stock) {request="";return false;}
        product=upgrade?Items.STONE_PICKAXE:Items.FURNACE;
        quota=upgrade?3:8;
        var p=c.player;
        int count=p.getInventory().count(Items.COBBLESTONE);
        if(find(product)<0 && (count<quota || pillar!=null)) {
            if(!(select(Items.STONE_PICKAXE) || select(Items.WOODEN_PICKAXE))) {request="";return false;}
            request="mine";
            intent(upgrade?"Upgrade my pickaxe":stock?"Gather spare stone":"Build a furnace",
                upgrade?"I've got sticks. Three cobblestone and I can retire the wooden pick.":stock?
                "I'd like a few spare blocks for the next trip.":"A furnace would be handy back at camp. I'll need eight cobblestone.");
            quarry(b);return true;
        }
        ore=null;miningTicks=0;
        if(stock) {request="";return false;}
        request="craft";
        intent(upgrade?"Craft a stone pickaxe":"Set up a furnace",
            "That's enough stone. Back to my workbench at "+table.toShortString()+".");
        if(p.getEyePos().distanceTo(table.toCenterPos())>3.7 || !p.getWorld().getBlockState(table).isOf(Blocks.CRAFTING_TABLE)) {
            plan(q->q.getSquaredDistance(table)<=3,"Workbench");return true;
        }
        if(find(Items.FURNACE)>=0 && !upgrade) {
            select(Items.FURNACE);label("Placing furnace");
            var center=Vec3d.ofBottomCenter(p.getBlockPos());
            if(center.subtract(p.getPos()).horizontalLength()>.17) {walk(center);return true;}
            for(var d:Direction.Type.HORIZONTAL) {
                var q=p.getBlockPos().offset(d);
                if(!Walk.safe(c.world,q) || !c.world.isAir(q) || q.getSquaredDistance(home)<6 ||
                    rejected.contains(q) || p.getBoundingBox().intersects(new Box(q))) continue;
                Walk.face(c,Vec3d.ofBottomCenter(q));
                if(++retries>60) {
                    retries=0;rejected.add(q);
                    Journal.say("Setback","I can't place it here. I'll try the other side.");
                    return true;
                }
                if(c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(q.down()) && hit.getSide()==Direction.UP) {
                    furnace=q;
                    c.interactionManager.interactBlock(p,net.minecraft.util.Hand.MAIN_HAND,hit);
                    p.swingHand(net.minecraft.util.Hand.MAIN_HAND);wait=ticks+15;
                }
                return true;
            }
            plan(q->q.getSquaredDistance(table)<7 && q.getSquaredDistance(home)>12 && !q.equals(p.getBlockPos()),"Furnace site");
            return true;
        }
        label("Using the workbench");
        Walk.face(c,table.toCenterPos());
        if(c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(table)) {
            benchTicks=0; retries=0;
            c.interactionManager.interactBlock(p,net.minecraft.util.Hand.MAIN_HAND,hit);
            wait=ticks+12;
        } else if(++retries>30) {
            plan(q->q.getSquaredDistance(table)<=1 && !q.equals(p.getBlockPos()),"Better angle"); retries=0;
        }
        return true;
    }
    // A two-high stone shell with an open doorway and a roof over the player.
    void build(Brain b) {
        var p=c.player;
        Vec3d center=Vec3d.ofBottomCenter(site);
        if(p.getPos().subtract(center).horizontalLength()>.19) { walk(center);return; }
        List<BlockPos> shell=new ArrayList<>();
        for(int y=0;y<2;y++) {
            for(int x:new int[]{-1,1}) for(int z:new int[]{-1,1}) shell.add(site.add(x,y,z));
            for(var d:List.of(Direction.NORTH,Direction.WEST,Direction.EAST)) shell.add(site.offset(d).up(y));
        }
        shell.add(site.north().up(2));
        shell.add(site.up(2));
        for(int i=0;i<shell.size();i++) {
            var q=shell.get(i);
            if(c.world.getBlockState(q).isOf(Blocks.COBBLESTONE)) continue;
            label("Building a shelter  |  "+i+" / 16");
            if(!select(Items.COBBLESTONE)) return;
            var anchor=i==15?q.north():q.down();
            var side=i==15?Direction.SOUTH:Direction.UP;
            if(i==14 && p.isOnGround()) c.options.jumpKey.setPressed(true);
            Walk.face(c,anchor.toCenterPos().offset(side,.5));
            if(c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(anchor) && hit.getSide()==side) {
                c.interactionManager.interactBlock(p,net.minecraft.util.Hand.MAIN_HAND,hit);
                p.swingHand(net.minecraft.util.Hand.MAIN_HAND);
                wait=ticks+7;
            }
            return;
        }
        label("Shelter complete");
        b.memory.setProperty("shelter",site.toShortString());
        b.remember("I built a stone shelter at "+site.toShortString());
        b.reward(70);
    }
    void act(Brain b) {
        ticks++;
        var p=c.player;
        var h=p.playerScreenHandler;
        c.options.attackKey.setPressed(false);
        if(p.currentScreenHandler!=h) return;
        if(table==null && b.memory.containsKey("camp")) {
            String[] coords=b.memory.getProperty("camp").split(", ");
            table=new BlockPos(Integer.parseInt(coords[0]),Integer.parseInt(coords[1]),Integer.parseInt(coords[2]));
        }
        if(ticks<wait) { label(phase); return; }
        if(recipe>0) {
            label(sticks?"Making sticks":makingTable?"Crafting a workbench":"Crafting planks");
            if(ticks-recipe<10) return;
            var out=h.getSlot(0).getStack();
            if(sticks?out.isOf(Items.STICK):makingTable?out.isOf(Items.CRAFTING_TABLE):out.isIn(ItemTags.PLANKS)) {
                System.out.println("OUTING result "+out);
                click(0,0,SlotActionType.QUICK_MOVE);
                b.reward(20);
                recipe=0; wait=ticks+12;
            } else if(ticks-recipe>60) {
                for(int i=1;i<=4;i++) if(h.getSlot(i).hasStack()) click(i,0,SlotActionType.QUICK_MOVE);
                recipe=0; wait=ticks+30;
            }
            return;
        }
        if(table!=null && c.world.getBlockState(table).isOf(Blocks.CRAFTING_TABLE) && !b.memory.containsKey("camp")) {
            if(!b.memory.containsKey("camp")) {
                b.memory.setProperty("camp",table.toShortString());
                b.remember("I built my workbench at "+table.toShortString());
                label("Workbench built!"); b.reward(45); wait=ticks+60;
            }
            return;
        }
        for(int i=0;i<9;i++) if(p.getInventory().getStack(i).isOf(Items.CRAFTING_TABLE)) {
            label("Setting up camp");
            p.getInventory().selectedSlot=i;
            for(var dir:Direction.Type.HORIZONTAL) {
                var q=p.getBlockPos().offset(dir);
                if(!c.world.isAir(q) || !Walk.safe(c.world,q)) continue;
                Walk.face(c,Vec3d.ofBottomCenter(q));
                if(c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(q.down()) && hit.getSide()==Direction.UP) {
                    table=q;
                    c.interactionManager.interactBlock(p,net.minecraft.util.Hand.MAIN_HAND,hit);
                    p.swingHand(net.minecraft.util.Hand.MAIN_HAND); wait=ticks+15;
                }
                return;
            }
        }
        if(!route.isEmpty()) {
            label("Walking  |  "+route.size()+" steps");
            var next=route.peek();
            if(Vec3d.ofBottomCenter(next).distanceTo(p.getPos())<.55) {
                route.removeFirst(); stuck=0; return;
            }
            if(++stuck>38 || !Walk.safe(c.world,next)) {
                if(blocked.size()%4==0) Journal.say("Setback","I can't get through at "+next.toShortString()+". I'll try another route.");
                blocked.add(next); route.clear(); trunk=null; stuck=0; nextSearch=ticks+5; return;
            }
            walk(Vec3d.ofBottomCenter(next)); return;
        }
        int wood=slot(ItemTags.LOGS,1),planks=slot(ItemTags.PLANKS,4);
        if(table==null && planks>=0) { craft(planks,true,false); return; }
        if(b.memory.containsKey("shelter")) {
            if(home==null) {
                String[] xyz=b.memory.getProperty("shelter").split(", ");
                home=new BlockPos(Integer.parseInt(xyz[0]),Integer.parseInt(xyz[1]),Integer.parseInt(xyz[2]));
            }
            if(ticks<restUntil) { label("Resting"); return; }
            if(ticks<nextSearch) return;
            if(improve(b)) return;
            if(returning) {
                intent("Return to camp","Time to head back. My shelter is at "+home.toShortString()+".");
                label("Returning to camp");
                plan(q->q.getSquaredDistance(home.south(3))<4,"Camp");
            } else {
                var from=p.getBlockPos();
                double angle=Math.random()*Math.PI*2;
                var target=home.add((int)(Math.cos(angle)*32),0,(int)(Math.sin(angle)*32));
                trips++;
                intent("Explore near camp",switch(trips%3) {
                    case 1 -> "I'll head toward "+target.toShortString()+" and look for wildlife.";
                    case 2 -> "I want to see what's on the "+(target.getX()<home.getX()?"west":"east")+" side of camp.";
                    default -> "I'm going to scout around "+target.toShortString()+". I'll stay within a short walk of home.";
                });
                label("Surveying the area around camp");
                plan(q->q.getSquaredDistance(target)<36 || q.getSquaredDistance(from)>36*36,"Scout");
            }
            returning=!returning;
            nextSearch=ticks+40;
            return;
        }
        if(table!=null && select(Items.WOODEN_PICKAXE)) { quarry(b);return; }
        if(table!=null && slot(ItemTags.PLANKS,2)>=0 && find(Items.STICK)<0) {
            craft(slot(ItemTags.PLANKS,2),false,true); return;
        }
        if(table!=null && slot(ItemTags.PLANKS,3)>=0 && find(Items.STICK)>=0) {
            if(p.getEyePos().distanceTo(table.toCenterPos())>4) {
                plan(pos->pos.getSquaredDistance(table)<=3,"Return to camp");return;
            }
            label("Making a wooden pickaxe");
            Walk.face(c,table.toCenterPos());
            if(c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(table)) {
                benchTicks=0;
                c.interactionManager.interactBlock(p,net.minecraft.util.Hand.MAIN_HAND,hit);
                wait=ticks+12;
            }
            return;
        }
        if(wood>=0 && trunk==null) { craft(wood,false,false); return; }
        if(trunk==null) {
            label("Looking for timber");
            if(ticks>=nextSearch) { plan(null,"tree"); aim=0; }
            return;
        }
        if(++aim>650) { rejected.add(trunk); trunk=null; return; }
        for(int dy:new int[]{1,0,2,3,4,5}) {
            var q=trunk.up(dy);
            if(!log(q) || p.getEyePos().distanceTo(q.toCenterPos())>4.45) continue;
            label("Chopping wood");
            Walk.face(c,q.toCenterPos());
            if(c.crosshairTarget instanceof BlockHitResult hit && (hit.getBlockPos().equals(q) ||
               c.world.getBlockState(hit.getBlockPos()).isIn(BlockTags.LEAVES)))
                c.options.attackKey.setPressed(true);
            return;
        }
        label("Picking up logs");
        for(var item:c.world.getEntitiesByClass(ItemEntity.class,p.getBoundingBox().expand(4),e->e.getStack().isIn(ItemTags.LOGS))) {
            if(item.distanceTo(p)>.55) walk(item.getPos());
            return;
        }
        if(wood>=0) { trunk=null; b.reward(25); return; }
        if(p.getPos().distanceTo(Vec3d.ofBottomCenter(trunk))>.7) walk(Vec3d.ofBottomCenter(trunk));
        else trunk=null;
    }
}

