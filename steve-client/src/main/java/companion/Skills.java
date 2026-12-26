package companion;

import java.util.*;
import net.minecraft.block.Blocks;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.*;

/**
 * Concrete reusable skills with explicit preconditions, bounded retries, A* navigation,
 * and world/inventory postcondition verification.
 */
final class Skills {

    // -------------------------------------------------------------------------
    // 1. Safe (Non-world-modifying) Skills
    // -------------------------------------------------------------------------

    static final class RestSkill implements Skill {
        private int endTick;
        private final int durationTicks;
        RestSkill(int durationTicks) { this.durationTicks=durationTicks; }
        public String id() { return "rest"; }
        public String project() { return "Take a breather"; }
        public boolean worldModifying() { return false; }
        public boolean canRun(SkillContext ctx) { return true; }
        public boolean isSatisfied(SkillContext ctx) { return ctx.ticks>=endTick; }
        public void onStart(SkillContext ctx) {
            ctx.nav.clear();
            endTick=ctx.ticks+durationTicks;
            ctx.intent(project(),"Pausing for a moment to take in the surroundings.");
            ctx.label("Resting");
        }
        public Status tick(SkillContext ctx) {
            ctx.label("Resting");
            return isSatisfied(ctx)?Status.SUCCEEDED:Status.RUNNING;
        }
    }

    static final class ReturnToCampSkill implements Skill {
        private int replans;
        public String id() { return "camp"; }
        public String project() { return "Return to camp"; }
        public boolean worldModifying() { return false; }
        public boolean canRun(SkillContext ctx) {
            return ctx.campDistance()>6;
        }
        public boolean isSatisfied(SkillContext ctx) {
            int d=ctx.campDistance();
            return d>=0 && d<=5;
        }
        public void onStart(SkillContext ctx) {
            replans=0;
            ctx.nav.clear();
            BlockPos anchor=ctx.home!=null?ctx.home:ctx.table;
            ctx.intent(project(),"Time to head back. My camp is at "+anchor.toShortString()+".");
            planHome(ctx);
        }
        private boolean planHome(SkillContext ctx) {
            BlockPos anchor=ctx.home!=null?ctx.home.south(3):ctx.table;
            return ctx.nav.plan(ctx.c.world,ctx.c.player.getBlockPos(),
                q->q.getSquaredDistance(anchor)<=5,anchor,3500,72);
        }
        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) return Status.SUCCEEDED;
            if(!ctx.nav.active()) {
                if(++replans>3 || !planHome(ctx)) return Status.FAILED;
            }
            ctx.label("Returning to camp  |  "+ctx.nav.remaining()+" steps");
            var res=ctx.nav.follow(ctx.c,true);
            if(res==Walk.Navigator.StepResult.STUCK) {
                if(++replans>3) return Status.FAILED;
                planHome(ctx);
            } else if(res==Walk.Navigator.StepResult.ARRIVED) {
                return isSatisfied(ctx)?Status.SUCCEEDED:Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    static final class ExploreAreaSkill implements Skill {
        private BlockPos target;
        private BlockPos startPos;
        private int replans;
        public String id() { return "explore"; }
        public String project() { return "Explore area"; }
        public boolean worldModifying() { return false; }
        public boolean canRun(SkillContext ctx) { return true; }
        public boolean isSatisfied(SkillContext ctx) {
            return target!=null && ctx.c.player.getBlockPos().getSquaredDistance(target)<=25;
        }
        public void onStart(SkillContext ctx) {
            replans=0;
            ctx.nav.clear();
            startPos=ctx.c.player.getBlockPos();
            BlockPos origin=ctx.home!=null?ctx.home:startPos;
            double angle=Math.random()*Math.PI*2;
            int radius=ctx.home!=null?30:22;
            target=origin.add((int)(Math.cos(angle)*radius),0,(int)(Math.sin(angle)*radius));
            ctx.trips++;
            ctx.intent("Explore near camp",switch(ctx.trips%3) {
                case 1 -> "I'll head toward "+target.toShortString()+" and look for wildlife.";
                case 2 -> "I want to see what's on the "+(target.getX()<origin.getX()?"west":"east")+" side.";
                default -> "I'm going to scout around "+target.toShortString()+".";
            });
            planScout(ctx);
        }
        private boolean planScout(SkillContext ctx) {
            return ctx.nav.plan(ctx.c.world,ctx.c.player.getBlockPos(),
                q->q.getSquaredDistance(target)<36,target,2200,48);
        }
        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) return Status.SUCCEEDED;
            if(!ctx.nav.active()) {
                if(ctx.c.player.getBlockPos().getSquaredDistance(startPos)>=16*16) return Status.SUCCEEDED;
                if(++replans>2 || !planScout(ctx)) return Status.FAILED;
            }
            ctx.label("Exploring  |  "+ctx.nav.remaining()+" steps");
            var res=ctx.nav.follow(ctx.c,true);
            if(res==Walk.Navigator.StepResult.STUCK) {
                if(++replans>2) return Status.FAILED;
                planScout(ctx);
            } else if(res==Walk.Navigator.StepResult.ARRIVED) {
                return Status.SUCCEEDED;
            }
            return Status.RUNNING;
        }
    }

    // -------------------------------------------------------------------------
    // 2. World-Modifying Survival Skills (gated by ctx.allowWorldModify)
    // -------------------------------------------------------------------------

    static final class HarvestWoodSkill implements Skill {
        private BlockPos trunk;
        private int startLogs, aimTicks, replans;
        public String id() { return "wood"; }
        public String project() { return "Gather timber"; }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) { return ctx.allowWorldModify; }
        public boolean isSatisfied(SkillContext ctx) {
            return ctx.countTag(ItemTags.LOGS)>startLogs && trunk==null;
        }
        public void onStart(SkillContext ctx) {
            trunk=null; aimTicks=0; replans=0;
            startLogs=ctx.countTag(ItemTags.LOGS);
            ctx.nav.clear();
            ctx.intent(project(),"Looking for a nearby tree to chop.");
        }
        public void onStop(SkillContext ctx) { ctx.c.options.attackKey.setPressed(false); }

        private boolean searchTree(SkillContext ctx) {
            var p=ctx.c.player.getBlockPos();
            var w=ctx.c.world;
            // Find nearest reachable standing position adjacent to a 2-high log column.
            final BlockPos[] foundTrunk={null};
            boolean ok=ctx.nav.plan(w,p,pos->{
                for(var d:Direction.Type.HORIZONTAL) {
                    var q=pos.offset(d);
                    if(w.isChunkLoaded(q) && ctx.isLog(q) && ctx.isLog(q.up()) && !ctx.rejected.contains(q)) {
                        foundTrunk[0]=q;
                        return true;
                    }
                }
                return false;
            },null,6500,64);
            trunk=foundTrunk[0];
            if(trunk==null) {
                while(ctx.nav.route.size()>26) ctx.nav.route.removeLast();
            }
            return ok;
        }

        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) { ctx.b.reward(25); return Status.SUCCEEDED; }
            var p=ctx.c.player;
            if(ctx.nav.active()) {
                ctx.label("Walking to timber  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK) {
                    trunk=null;
                    if(++replans>4) return Status.FAILED;
                }
                return Status.RUNNING;
            }
            if(trunk==null) {
                ctx.label("Looking for timber");
                if(++replans>6 || !searchTree(ctx)) return Status.FAILED;
                aimTicks=0;
                return Status.RUNNING;
            }
            if(++aimTicks>600) {
                ctx.reject(trunk);
                trunk=null;
                return Status.FAILED;
            }
            for(int dy:new int[]{1,0,2,3,4,5}) {
                var q=trunk.up(dy);
                if(!ctx.isLog(q) || p.getEyePos().distanceTo(q.toCenterPos())>4.45) continue;
                ctx.label("Chopping wood");
                Walk.face(ctx.c,q.toCenterPos());
                if(ctx.c.crosshairTarget instanceof BlockHitResult hit &&
                   (hit.getBlockPos().equals(q) || ctx.c.world.getBlockState(hit.getBlockPos()).isIn(BlockTags.LEAVES))) {
                    ctx.c.options.attackKey.setPressed(true);
                }
                return Status.RUNNING;
            }
            ctx.label("Picking up logs");
            for(var item:ctx.c.world.getEntitiesByClass(ItemEntity.class,p.getBoundingBox().expand(4),e->e.getStack().isIn(ItemTags.LOGS))) {
                if(item.distanceTo(p)>0.55) Walk.moveToward(ctx.c,item.getPos(),false);
                return Status.RUNNING;
            }
            if(ctx.countTag(ItemTags.LOGS)>startLogs) {
                trunk=null;
                ctx.b.reward(25);
                return Status.SUCCEEDED;
            }
            if(p.getPos().distanceTo(Vec3d.ofBottomCenter(trunk))>0.7) Walk.moveToward(ctx.c,Vec3d.ofBottomCenter(trunk),false);
            else trunk=null;
            return Status.RUNNING;
        }
    }

    static final class SetupCampSkill implements Skill {
        private int recipeStart, placeRetries;
        private boolean craftingTable;
        public String id() { return "workbench"; }
        public String project() { return "Set up workbench"; }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) {
            return ctx.allowWorldModify && !ctx.hasWorkbench() &&
                (ctx.count(Items.CRAFTING_TABLE)>0 || ctx.countTag(ItemTags.PLANKS)>=4 || ctx.countTag(ItemTags.LOGS)>=1);
        }
        public boolean isSatisfied(SkillContext ctx) {
            return ctx.hasWorkbench() && ctx.b.memory.containsKey("camp");
        }
        public void onStart(SkillContext ctx) {
            recipeStart=0; placeRetries=0; craftingTable=false;
            ctx.nav.clear();
            ctx.intent(project(),"Turning logs into a workbench.");
        }
        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            var h=p.playerScreenHandler;
            if(ctx.table!=null && ctx.c.world.getBlockState(ctx.table).isOf(Blocks.CRAFTING_TABLE)) {
                if(!ctx.b.memory.containsKey("camp")) {
                    ctx.b.memory.setProperty("camp",ctx.table.toShortString());
                    ctx.b.remember("I built my workbench at "+ctx.table.toShortString());
                    ctx.b.reward(45);
                }
                ctx.label("Workbench built!");
                return Status.SUCCEEDED;
            }
            if(recipeStart>0) {
                ctx.label(craftingTable?"Crafting a workbench":"Crafting planks");
                if(ctx.ticks-recipeStart<10) return Status.RUNNING;
                var out=h.getSlot(0).getStack();
                if(craftingTable?out.isOf(Items.CRAFTING_TABLE):out.isIn(ItemTags.PLANKS)) {
                    ctx.click(0,0,SlotActionType.QUICK_MOVE);
                    recipeStart=0;
                    ctx.waitUntil=ctx.ticks+10;
                    return Status.RUNNING;
                }
                if(ctx.ticks-recipeStart>60) {
                    for(int i=1;i<=4;i++) if(h.getSlot(i).hasStack()) ctx.click(i,0,SlotActionType.QUICK_MOVE);
                    recipeStart=0;
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            if(ctx.count(Items.CRAFTING_TABLE)>0) {
                ctx.label("Setting up camp");
                if(!ctx.select(Items.CRAFTING_TABLE)) return Status.FAILED;
                for(var dir:Direction.Type.HORIZONTAL) {
                    var q=p.getBlockPos().offset(dir);
                    if(!ctx.c.world.isAir(q) || !Walk.safe(ctx.c.world,q) || ctx.rejected.contains(q)) continue;
                    Walk.face(ctx.c,Vec3d.ofBottomCenter(q));
                    if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(q.down()) && hit.getSide()==Direction.UP) {
                        ctx.table=q;
                        ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                        p.swingHand(Hand.MAIN_HAND);
                        ctx.waitUntil=ctx.ticks+15;
                        return Status.RUNNING;
                    }
                    if(++placeRetries>50) { ctx.reject(q); placeRetries=0; }
                    return Status.RUNNING;
                }
                return Status.FAILED;
            }
            int planks=ctx.findTagSlot(ItemTags.PLANKS,4);
            if(planks>=0) {
                startInventoryCraft(ctx,planks,true);
                return Status.RUNNING;
            }
            int wood=ctx.findTagSlot(ItemTags.LOGS,1);
            if(wood>=0) {
                startInventoryCraft(ctx,wood,false);
                return Status.RUNNING;
            }
            return Status.FAILED;
        }
        private void startInventoryCraft(SkillContext ctx,int source,boolean bench) {
            var h=ctx.c.player.playerScreenHandler;
            if(!h.getCursorStack().isEmpty()) return;
            for(int i=1;i<=4;i++) if(h.getSlot(i).hasStack()) return;
            craftingTable=bench;
            ctx.click(source,0,SlotActionType.PICKUP);
            for(int i=1;i<=(bench?4:1);i++) ctx.click(i,1,SlotActionType.PICKUP);
            if(!h.getCursorStack().isEmpty()) ctx.click(source,0,SlotActionType.PICKUP);
            recipeStart=ctx.ticks;
        }
    }

    static final class MineStoneSkill implements Skill {
        private final int targetQuota;
        private BlockPos ore, pillar;
        private int miningTicks, replans;
        MineStoneSkill(int targetQuota) { this.targetQuota=targetQuota; }
        public String id() { return "mine"; }
        public String project() { return "Mine cobblestone"; }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) {
            return ctx.allowWorldModify && ctx.hasPickaxe() && ctx.count(Items.COBBLESTONE)<targetQuota;
        }
        public boolean isSatisfied(SkillContext ctx) {
            return pillar==null && ctx.count(Items.COBBLESTONE)>=targetQuota;
        }
        public void onStart(SkillContext ctx) {
            ore=null; pillar=null; miningTicks=0; replans=0;
            ctx.nav.clear();
            ctx.intent(project(),"Mining cobblestone ("+ctx.count(Items.COBBLESTONE)+" / "+targetQuota+").");
        }
        public void onStop(SkillContext ctx) { ctx.c.options.attackKey.setPressed(false); }

        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            int count=ctx.count(Items.COBBLESTONE);
            int refY=ctx.table!=null?ctx.table.getY():(ctx.home!=null?ctx.home.getY():p.getBlockY());

            // Always climb out of quarry before finishing or continuing.
            if(pillar!=null || p.getBlockY()<refY-1 && count>0) {
                ctx.label("Climbing out of the quarry");
                if(pillar==null) {
                    if(!p.isOnGround()) return Status.RUNNING;
                    pillar=p.getBlockPos();
                }
                if(!ctx.c.world.isAir(pillar)) {
                    pillar=null;
                    ctx.waitUntil=ctx.ticks+12;
                    return Status.RUNNING;
                }
                Vec3d base=Vec3d.ofBottomCenter(pillar);
                if(p.getPos().subtract(base).horizontalLength()>0.21) {
                    Walk.moveToward(ctx.c,base,false);
                    return Status.RUNNING;
                }
                if(!ctx.select(Items.COBBLESTONE)) { pillar=null; return Status.FAILED; }
                Walk.face(ctx.c,base);
                if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(pillar.down()) && hit.getSide()==Direction.UP) {
                    if(p.isOnGround()) ctx.c.options.jumpKey.setPressed(true);
                    if(p.getY()-pillar.getY()>1.02) {
                        ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                        p.swingHand(Hand.MAIN_HAND);
                    }
                }
                return Status.RUNNING;
            }

            if(isSatisfied(ctx)) return Status.SUCCEEDED;
            if(!ctx.selectBestPickaxe()) return Status.FAILED;

            if(ctx.nav.active()) {
                ctx.label("Prospecting for stone  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK) {
                    if(++replans>4) return Status.FAILED;
                }
                return Status.RUNNING;
            }

            ctx.label("Mining stone  |  "+count+" / "+targetQuota+" cobblestone");
            if(ore!=null && !ctx.c.world.getBlockState(ore).isOf(Blocks.STONE)) {
                if(++miningTicks<8) return Status.RUNNING;
                if(Walk.safe(ctx.c.world,ore) && p.getPos().distanceTo(Vec3d.ofBottomCenter(ore))>0.6 && miningTicks<40) {
                    Walk.moveToward(ctx.c,Vec3d.ofBottomCenter(ore),false);
                    return Status.RUNNING;
                }
                ore=null; miningTicks=0;
            }
            if(ore==null) {
                for(var d:Direction.Type.HORIZONTAL) {
                    var q=p.getBlockPos().offset(d);
                    if(ctx.isMineableStone(q)) { ore=q; break; }
                    if(q.getY()>=refY && ctx.isMineableStone(q.down())) { ore=q.down(); break; }
                }
                if(ore==null) {
                    boolean found=ctx.nav.plan(ctx.c.world,p.getBlockPos(),pos->{
                        for(var d:Direction.Type.HORIZONTAL)
                            if(ctx.isMineableStone(pos.offset(d)) || pos.getY()>=refY && ctx.isMineableStone(pos.offset(d).down()))
                                return true;
                        return false;
                    },null,4500,48);
                    if(!found || ++replans>5) return Status.FAILED;
                    return Status.RUNNING;
                }
            }
            Walk.face(ctx.c,ore.toCenterPos());
            if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(ore)) {
                ctx.c.options.attackKey.setPressed(true);
                miningTicks=0;
            } else if(++miningTicks>35) {
                ctx.reject(ore);
                ore=null; miningTicks=0;
            }
            return Status.RUNNING;
        }
    }

    static final class BuildShelterSkill implements Skill {
        private BlockPos site;
        private int retries, replans;
        public String id() { return "shelter"; }
        public String project() { return "Build a shelter"; }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) {
            return ctx.allowWorldModify && !ctx.hasShelter() && ctx.count(Items.COBBLESTONE)>=16;
        }
        public boolean isSatisfied(SkillContext ctx) {
            return ctx.hasShelter();
        }
        public void onStart(SkillContext ctx) {
            site=null; retries=0; replans=0;
            ctx.nav.clear();
            ctx.intent(project(),"I have enough cobblestone to put up a shelter.");
        }
        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) return Status.SUCCEEDED;
            var p=ctx.c.player;
            if(ctx.nav.active()) {
                ctx.label("Finding shelter site  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK) {
                    if(++replans>4) return Status.FAILED;
                }
                return Status.RUNNING;
            }
            if(site==null) {
                if(!ctx.isFlat3x3(p.getBlockPos())) {
                    if(++replans>4 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),ctx::isFlat3x3,null,3500,40))
                        return Status.FAILED;
                    return Status.RUNNING;
                }
                site=p.getBlockPos();
            }
            Vec3d center=Vec3d.ofBottomCenter(site);
            if(p.getPos().subtract(center).horizontalLength()>0.19) {
                Walk.moveToward(ctx.c,center,false);
                return Status.RUNNING;
            }
            List<BlockPos> shell=new ArrayList<>(16);
            for(int y=0;y<2;y++) {
                for(int x:new int[]{-1,1}) for(int z:new int[]{-1,1}) shell.add(site.add(x,y,z));
                for(var d:List.of(Direction.NORTH,Direction.WEST,Direction.EAST)) shell.add(site.offset(d).up(y));
            }
            shell.add(site.north().up(2));
            shell.add(site.up(2));
            for(int i=0;i<shell.size();i++) {
                var q=shell.get(i);
                if(ctx.c.world.getBlockState(q).isOf(Blocks.COBBLESTONE)) continue;
                ctx.label("Building a shelter  |  "+i+" / 16");
                if(!ctx.select(Items.COBBLESTONE)) return Status.FAILED;
                var anchor=i==15?q.north():q.down();
                var side=i==15?Direction.SOUTH:Direction.UP;
                if(i==14 && p.isOnGround()) ctx.c.options.jumpKey.setPressed(true);
                Walk.face(ctx.c,anchor.toCenterPos().offset(side,0.5));
                if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(anchor) && hit.getSide()==side) {
                    ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                    p.swingHand(Hand.MAIN_HAND);
                    ctx.waitUntil=ctx.ticks+7;
                    retries=0;
                } else if(++retries>80) {
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            ctx.home=site;
            ctx.b.memory.setProperty("shelter",site.toShortString());
            ctx.b.remember("I built a stone shelter at "+site.toShortString());
            ctx.b.reward(70);
            ctx.label("Shelter complete");
            return Status.SUCCEEDED;
        }
    }

    static final class CraftToolSkill implements Skill {
        private final Item product;
        private int recipeStart, retries, replans;
        private BlockPos placingFurnace;

        CraftToolSkill(Item product) { this.product=product; }
        public String id() { return "craft"; }
        public String project() {
            if(product==Items.WOODEN_PICKAXE) return "Craft a wooden pickaxe";
            if(product==Items.STONE_PICKAXE) return "Craft a stone pickaxe";
            return "Set up a furnace";
        }
        public boolean worldModifying() { return true; }

        public boolean canRun(SkillContext ctx) {
            if(!ctx.allowWorldModify || !ctx.hasWorkbench()) return false;
            if(product==Items.WOODEN_PICKAXE) {
                return !ctx.hasPickaxe() &&
                    (ctx.countTag(ItemTags.PLANKS)>=5 || ctx.countTag(ItemTags.PLANKS)>=3 && ctx.count(Items.STICK)>=2 ||
                     ctx.countTag(ItemTags.LOGS)>=1 && (ctx.countTag(ItemTags.PLANKS)>=1 || ctx.count(Items.STICK)>=2));
            }
            if(product==Items.STONE_PICKAXE) {
                return ctx.count(Items.STONE_PICKAXE)==0 && ctx.count(Items.COBBLESTONE)>=3 &&
                    (ctx.count(Items.STICK)>=2 || ctx.countTag(ItemTags.PLANKS)>=2 || ctx.countTag(ItemTags.LOGS)>=1);
            }
            if(product==Items.FURNACE) {
                return !ctx.hasFurnace() && (ctx.count(Items.FURNACE)>0 || ctx.count(Items.COBBLESTONE)>=8);
            }
            return false;
        }

        public boolean isSatisfied(SkillContext ctx) {
            if(product==Items.FURNACE) return ctx.hasFurnace();
            return ctx.count(product)>0;
        }

        public void onStart(SkillContext ctx) {
            recipeStart=0; retries=0; replans=0; placingFurnace=null;
            ctx.nav.clear();
            ctx.pendingBenchProduct=product;
            ctx.intent(project(),"Heading to my workbench at "+ctx.table.toShortString()+".");
        }

        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            var h=p.playerScreenHandler;
            if(placingFurnace!=null && ctx.c.world.getBlockState(placingFurnace).isOf(Blocks.FURNACE)) {
                ctx.furnace=placingFurnace;
                ctx.b.memory.setProperty("furnace",placingFurnace.toShortString());
                ctx.b.remember("I put a furnace beside camp at "+placingFurnace.toShortString()+".");
                ctx.b.reward(45);
                return Status.SUCCEEDED;
            }
            if(isSatisfied(ctx)) return Status.SUCCEEDED;

            // Handle in-inventory stick/plank prerequisite crafting before bench.
            if(recipeStart>0) {
                ctx.label("Crafting materials");
                if(ctx.ticks-recipeStart<10) return Status.RUNNING;
                var out=h.getSlot(0).getStack();
                if(!out.isEmpty()) {
                    ctx.click(0,0,SlotActionType.QUICK_MOVE);
                    recipeStart=0;
                    ctx.waitUntil=ctx.ticks+10;
                    return Status.RUNNING;
                }
                if(ctx.ticks-recipeStart>60) {
                    for(int i=1;i<=4;i++) if(h.getSlot(i).hasStack()) ctx.click(i,0,SlotActionType.QUICK_MOVE);
                    recipeStart=0;
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            if(product!=Items.FURNACE && ctx.count(Items.STICK)<2) {
                int planks=ctx.findTagSlot(ItemTags.PLANKS,2);
                if(planks>=0) { craftInInv(ctx,planks,true); return Status.RUNNING; }
                int logs=ctx.findTagSlot(ItemTags.LOGS,1);
                if(logs>=0) { craftInInv(ctx,logs,false); return Status.RUNNING; }
                return Status.FAILED;
            }
            if(product==Items.WOODEN_PICKAXE && ctx.countTag(ItemTags.PLANKS)<3) {
                int logs=ctx.findTagSlot(ItemTags.LOGS,1);
                if(logs>=0) { craftInInv(ctx,logs,false); return Status.RUNNING; }
                return Status.FAILED;
            }

            if(ctx.nav.active()) {
                ctx.label("Walking to workbench  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK) {
                    if(++replans>4) return Status.FAILED;
                }
                return Status.RUNNING;
            }

            // Place crafted furnace near workbench.
            if(product==Items.FURNACE && ctx.count(Items.FURNACE)>0) {
                ctx.select(Items.FURNACE);
                ctx.label("Placing furnace");
                var center=Vec3d.ofBottomCenter(p.getBlockPos());
                if(center.subtract(p.getPos()).horizontalLength()>0.17) {
                    Walk.moveToward(ctx.c,center,false);
                    return Status.RUNNING;
                }
                for(var d:Direction.Type.HORIZONTAL) {
                    var q=p.getBlockPos().offset(d);
                    if(!Walk.safe(ctx.c.world,q) || !ctx.c.world.isAir(q) ||
                       ctx.home!=null && q.getSquaredDistance(ctx.home)<6 ||
                       ctx.rejected.contains(q) || p.getBoundingBox().intersects(new Box(q))) continue;
                    Walk.face(ctx.c,Vec3d.ofBottomCenter(q));
                    if(++retries>60) {
                        retries=0;
                        ctx.reject(q);
                        Journal.say("Setback","I can't place it here. I'll try another spot.");
                        return Status.RUNNING;
                    }
                    if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(q.down()) && hit.getSide()==Direction.UP) {
                        placingFurnace=q;
                        ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                        p.swingHand(Hand.MAIN_HAND);
                        ctx.waitUntil=ctx.ticks+15;
                    }
                    return Status.RUNNING;
                }
                if(++replans>4 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),
                    q->q.getSquaredDistance(ctx.table)<7 && (ctx.home==null || q.getSquaredDistance(ctx.home)>12) && !q.equals(p.getBlockPos()),
                    ctx.table,1500,24)) {
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            if(p.getEyePos().distanceTo(ctx.table.toCenterPos())>3.7) {
                if(++replans>4 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(ctx.table)<=3,ctx.table,3500,64))
                    return Status.FAILED;
                return Status.RUNNING;
            }

            ctx.label("Using the workbench");
            ctx.pendingBenchProduct=product;
            Walk.face(ctx.c,ctx.table.toCenterPos());
            if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(ctx.table)) {
                ctx.benchTicks=0;
                retries=0;
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                ctx.waitUntil=ctx.ticks+12;
            } else if(++retries>30) {
                retries=0;
                if(++replans>3) return Status.FAILED;
                ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(ctx.table)<=1 && !q.equals(p.getBlockPos()),ctx.table,600,12);
            }
            return Status.RUNNING;
        }

        private void craftInInv(SkillContext ctx,int source,boolean sticks) {
            var h=ctx.c.player.playerScreenHandler;
            if(!h.getCursorStack().isEmpty()) return;
            for(int i=1;i<=4;i++) if(h.getSlot(i).hasStack()) return;
            ctx.click(source,0,SlotActionType.PICKUP);
            ctx.click(1,1,SlotActionType.PICKUP);
            if(sticks) ctx.click(3,1,SlotActionType.PICKUP);
            if(!h.getCursorStack().isEmpty()) ctx.click(source,0,SlotActionType.PICKUP);
            recipeStart=ctx.ticks;
        }
    }
}
