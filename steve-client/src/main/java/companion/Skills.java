package companion;

import java.util.*;
import java.util.function.Predicate;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.passive.*;
import net.minecraft.item.*;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.*;

/**
 * Universal, parameterized Minecraft motor primitives (zero hard-coded item recipes or per-item scripts!).
 * Qwen's Mind chooses what to gather, craft, place, smelt, hunt, interact with, or move toward;
 * these primitives execute safely with A* navigation, tool selection, and postcondition verification.
 */
final class Skills {

    // -------------------------------------------------------------------------
    // 1. Universal Block Gatherer: gather("logs" | "stone" | "coal_ore" | "iron_ore" | <any block>)
    // -------------------------------------------------------------------------
    static final class GatherSkill implements Skill {
        private final String query;
        private final int batchGoal;
        private BlockPos targetBlock;
        private int gathered, aimTicks, replans, pickupTicks, staleTicks;
        private String failReason="";

        GatherSkill(String target) {
            String q=(target==null || target.isBlank())?"logs":target.toLowerCase(Locale.ROOT).strip().replace(' ','_');
            if(q.equals("wood") || q.equals("tree") || q.equals("trees") || q.equals("timber")) q="logs";
            if(q.equals("cobble") || q.equals("cobblestone") || q.equals("rock")) q="stone";
            if(q.equals("coal")) q="coal_ore";
            if(q.equals("iron")) q="iron_ore";
            this.query=q;
            this.batchGoal="logs".equals(q)?4:("stone".equals(q)?8:4);
        }

        public String id() { return "gather"; }
        public String project() { return "Gather "+query; }
        public boolean worldModifying() { return true; }
        public String failureReason() { return failReason; }

        private boolean matchesBlock(SkillContext ctx,BlockState st) {
            if(st.isAir() || Walk.hazard(st)) return false;
            String classified=SkillContext.classifyResource(st);
            if(classified!=null && classified.equals(query)) return true;
            String id=Registries.BLOCK.getId(st.getBlock()).toString();
            String path=Registries.BLOCK.getId(st.getBlock()).getPath();
            return path.equals(query) || id.equals(query) || path.contains(query);
        }

        private boolean canBreak(SkillContext ctx,BlockPos q) {
            if(ctx.isProtected(q) || ctx.isRejected(q)) return false;
            var st=ctx.c.world.getBlockState(q);
            if(!matchesBlock(ctx,st) || st.getHardness(ctx.c.world,q)<0) return false;
            // Require suitable tool if block requires a tool (e.g., stone/ore needs pickaxe; logs/dirt don't!).
            if(st.isToolRequired()) {
                for(var s:ctx.c.player.getInventory().main) if(s.isSuitableFor(st)) return true;
                return false;
            }
            return true;
        }

        public boolean canRun(SkillContext ctx) {
            if(!ctx.allowWorldModify) return false;
            return findNearestTarget(ctx)!=null;
        }

        public boolean isSatisfied(SkillContext ctx) { return gathered>=batchGoal && pickupTicks>=10; }

        private static boolean isDryOpen(net.minecraft.client.world.ClientWorld w,BlockPos pos) {
            if(!w.isChunkLoaded(pos) || !w.getFluidState(pos).isEmpty()) return false;
            var st=w.getBlockState(pos);
            return st.isAir() || st.isReplaceable();
        }

        private static boolean hasDryStandNearby(net.minecraft.client.world.ClientWorld w,BlockPos q) {
            for(int dx=-3;dx<=3;dx++) {
                for(int dz=-3;dz<=3;dz++) {
                    if(dx*dx+dz*dz>10) continue;
                    for(int dy=-2;dy<=1;dy++) {
                        var stand=q.add(dx,dy,dz);
                        if(Walk.safe(w,stand) && w.getFluidState(stand).isEmpty() && w.getFluidState(stand.up()).isEmpty())
                            return true;
                    }
                }
            }
            return false;
        }

        private BlockPos findNearestTarget(SkillContext ctx) {
            // Prefer dry, exposed blocks with a reachable dry standing tile nearby (skip submerged riverbed stone & water-locked trees!).
            var w=ctx.c.world;
            var origin=ctx.c.player.getBlockPos();
            BlockPos bestDryExposed=null, bestExposed=null, bestAny=null;
            double bestDrySq=Double.POSITIVE_INFINITY, bestExpSq=Double.POSITIVE_INFINITY, bestAnySq=Double.POSITIVE_INFINITY;
            int radius=44;
            for(int dx=-radius;dx<=radius;dx++) {
                for(int dz=-radius;dz<=radius;dz++) {
                    int dist2=dx*dx+dz*dz;
                    if(dist2>radius*radius || (bestDryExposed!=null && dist2>bestDrySq)) continue;
                    for(int dy=-6;dy<=10;dy++) {
                        var q=origin.add(dx,dy,dz);
                        if(ctx.isRejected(q) || ctx.isProtected(q) || !w.isChunkLoaded(q)) continue;
                        var st=w.getBlockState(q);
                        if(!matchesBlock(ctx,st) || st.getHardness(w,q)<0) continue;
                        if(st.isToolRequired() && !hasSuitableTool(ctx,st)) continue;
                        // Skip blocks submerged under water (water.isReplaceable() is true, so riverbed stone otherwise looks "exposed"!).
                        if(!w.getFluidState(q.up()).isEmpty()) continue;
                        double sq=origin.getSquaredDistance(q);
                        boolean topOpen=isDryOpen(w,q.up());
                        boolean sideOpen=false;
                        for(var d:Direction.Type.HORIZONTAL) {
                            if(isDryOpen(w,q.offset(d))) { sideOpen=true; break; }
                        }
                        if(!topOpen && !sideOpen) continue;
                        boolean goodExposure=topOpen || (sideOpen && q.getY()>=origin.getY()-1);
                        if(goodExposure && sq<bestDrySq && hasDryStandNearby(w,q)) { bestDrySq=sq; bestDryExposed=q; }
                        if(goodExposure && sq<bestExpSq) { bestExpSq=sq; bestExposed=q; }
                        if(sq<bestAnySq) { bestAnySq=sq; bestAny=q; }
                    }
                }
            }
            if(bestDryExposed!=null) return bestDryExposed;
            return bestExposed!=null?bestExposed:bestAny;
        }

        private boolean hasSuitableTool(SkillContext ctx,BlockState st) {
            for(var s:ctx.c.player.getInventory().main) if(s.isSuitableFor(st)) return true;
            return false;
        }

        public void onStart(SkillContext ctx) {
            targetBlock=null; gathered=0; aimTicks=0; replans=0; pickupTicks=0; staleTicks=0; failReason="";
            ctx.nav.clear();
            ctx.intent(project(),"Heading to gather "+query+".");
        }
        public void onStop(SkillContext ctx) { ctx.c.options.attackKey.setPressed(false); }

        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            var w=ctx.c.world;

            // Collect nearby dropped items right after breaking blocks.
            if(pickupTicks>0) {
                pickupTicks++;
                var drops=w.getEntitiesByClass(ItemEntity.class,p.getBoundingBox().expand(4.5),e->e.isAlive());
                if(!drops.isEmpty() && pickupTicks<45) {
                    var nearest=drops.get(0);
                    ctx.label("Picking up drops");
                    if(nearest.distanceTo(p)>0.6) Walk.moveToward(ctx.c,nearest.getPos(),false);
                    return Status.RUNNING;
                }
                pickupTicks=0;
                if(gathered>=batchGoal) { ctx.b.reward(25); return Status.SUCCEEDED; }
            }

            if(++staleTicks>700) {
                if(targetBlock!=null) ctx.reject(targetBlock);
                failReason="timeout";
                if(gathered==0) System.out.println("GATHER fail target="+query+" reason="+failReason);
                return gathered>0?Status.SUCCEEDED:Status.FAILED;
            }
            if(ctx.nav.active()) {
                ctx.label("Moving to "+query+"  |  "+ctx.nav.remaining()+" steps");
                var stepRes=ctx.nav.follow(ctx.c,true);
                if(stepRes==Walk.Navigator.StepResult.STUCK ||
                   (stepRes==Walk.Navigator.StepResult.ARRIVED && targetBlock!=null && p.getEyePos().distanceTo(targetBlock.toCenterPos())>4.5)) {
                    if(targetBlock!=null) ctx.reject(targetBlock);
                    targetBlock=null;
                    if(++replans>4) {
                        failReason=stepRes==Walk.Navigator.StepResult.STUCK?"nav_stuck":"out_of_reach";
                        if(gathered==0) System.out.println("GATHER fail target="+query+" reason="+failReason);
                        return gathered>0?Status.SUCCEEDED:Status.FAILED;
                    }
                }
                return Status.RUNNING;
            }

            if(targetBlock!=null && !canBreak(ctx,targetBlock)) {
                var curSt=w.getBlockState(targetBlock);
                boolean stillSolid=!curSt.isAir() && !curSt.isReplaceable();
                // If the block is still there and requires a tool we no longer have, our pickaxe broke — abort immediately!
                if(stillSolid && curSt.isToolRequired() && !ctx.hasSuitableToolFor(curSt)) {
                    return gathered>0?Status.SUCCEEDED:Status.FAILED;
                }
                gathered++;
                targetBlock=null;
                aimTicks=0;
                staleTicks=0;
                // Check if another matching block is right next to us (e.g., upper trunk logs or adjacent stone vein!).
                var next=ctx.findNearestBlock(st->matchesBlock(ctx,st) && (!st.isToolRequired() || hasSuitableTool(ctx,st)), 4);
                if(next!=null && p.getEyePos().distanceTo(next.toCenterPos())<=4.4 && gathered<batchGoal) {
                    targetBlock=next;
                } else {
                    pickupTicks=1;
                }
                return Status.RUNNING;
            }

            if(targetBlock==null) {
                var found=findNearestTarget(ctx);
                if(found==null) {
                    failReason="no_target";
                    if(gathered==0) System.out.println("GATHER fail target="+query+" reason="+failReason);
                    return gathered>0?Status.SUCCEEDED:Status.FAILED;
                }
                targetBlock=found;
                aimTicks=0;
                Vec3d foundCenter=found.toCenterPos();
                if(p.getEyePos().distanceTo(foundCenter)>4.2) {
                    int dist=(int)Math.ceil(Math.sqrt(p.getBlockPos().getSquaredDistance(found)));
                    // Plan to exact eye-height reach (pos.y + 1.62) and reject non-reaching partial paths upfront!
                    boolean planned=ctx.nav.plan(w,p.getBlockPos(),
                        pos->Vec3d.ofBottomCenter(pos).add(0,1.62,0).distanceTo(foundCenter)<=3.6,found,5000,Math.max(48,dist+14));
                    BlockPos endCell=planned?ctx.nav.route.peekLast():null;
                    boolean reaches=endCell!=null && Vec3d.ofBottomCenter(endCell).add(0,1.62,0).distanceTo(foundCenter)<=4.1;
                    if(!planned || !reaches) {
                        ctx.nav.clear();
                        ctx.reject(found);
                        targetBlock=null;
                        if(++replans>4) {
                            failReason="unreachable_block";
                            if(gathered==0) System.out.println("GATHER fail target="+query+" reason="+failReason);
                            return gathered>0?Status.SUCCEEDED:Status.FAILED;
                        }
                    }
                    return Status.RUNNING;
                }
            }

            Vec3d tbCenter=targetBlock.toCenterPos();
            if(p.getEyePos().distanceTo(tbCenter)>4.5) {
                int dist=(int)Math.ceil(Math.sqrt(p.getBlockPos().getSquaredDistance(targetBlock)));
                boolean planned=ctx.nav.plan(w,p.getBlockPos(),
                    pos->Vec3d.ofBottomCenter(pos).add(0,1.62,0).distanceTo(tbCenter)<=3.6,targetBlock,4000,Math.max(44,dist+12));
                BlockPos endCell=planned?ctx.nav.route.peekLast():null;
                boolean reaches=endCell!=null && Vec3d.ofBottomCenter(endCell).add(0,1.62,0).distanceTo(tbCenter)<=4.1;
                if(!planned || !reaches) {
                    ctx.nav.clear();
                    ctx.reject(targetBlock); targetBlock=null;
                    if(++replans>4) {
                        failReason="out_of_reach";
                        if(gathered==0) System.out.println("GATHER fail target="+query+" reason="+failReason);
                        return gathered>0?Status.SUCCEEDED:Status.FAILED;
                    }
                }
                return Status.RUNNING;
            }

            var st=w.getBlockState(targetBlock);
            ctx.selectBestToolFor(st);
            if(st.isToolRequired() && !p.getMainHandStack().isSuitableFor(st)) {
                if(!ctx.hasSuitableToolFor(st)) return gathered>0?Status.SUCCEEDED:Status.FAILED;
                return Status.RUNNING; // wait 1 tick for tool swap to settle instead of punching bare-handed
            }
            ctx.label("Gathering "+query+" ("+gathered+"/"+batchGoal+")");
            Walk.face(ctx.c,targetBlock.toCenterPos());
            var hit=ctx.eyeRaycast(targetBlock);
            if(hit!=null) {
                var hitPos=hit.getBlockPos();
                var hitSt=w.getBlockState(hitPos);
                boolean safeClearFoliage=!ctx.isProtected(hitPos) &&
                    (hitSt.isIn(BlockTags.LEAVES) || (hitSt.isReplaceable() && !(hitSt.getBlock() instanceof net.minecraft.block.CropBlock)));
                if(hitPos.equals(targetBlock) || (!ctx.isProtected(hitPos) && matchesBlock(ctx,hitSt)) || safeClearFoliage) {
                    ctx.mineBlock(hitPos,hit.getSide());
                    aimTicks=0;
                    return Status.RUNNING;
                }
            }
            if(++aimTicks>24) {
                ctx.reject(targetBlock);
                targetBlock=null;
                aimTicks=0;
                if(++replans>5) {
                    failReason="occluded";
                    if(gathered==0) System.out.println("GATHER fail target="+query+" reason="+failReason);
                    return gathered>0?Status.SUCCEEDED:Status.FAILED;
                }
            }
            return Status.RUNNING;
        }
    }

    // -------------------------------------------------------------------------
    // 2. Universal RecipeManager Crafter: craft(<any vanilla or modded item>)
    //    Auto-resolves 2x2 inventory prerequisites (logs -> planks -> sticks) + 3x3 workbench recipes!
    // -------------------------------------------------------------------------
    static final class CraftSkill implements Skill {
        private final String query;
        private Item targetItem, lastStepOut;
        private RecipeEngine.RecipePlan stepPlan;
        private int startCount, invRecipeTick, invAttempts, benchAttempts, retries, replans, totalTicks, stillTicks, tableSwaps;
        private Vec3d lastMoveAnchor;
        private boolean freedSpace;
        private String failReason="";

        CraftSkill(String target) { this.query=Objects.toString(target,"").strip(); }
        public String id() { return "craft"; }
        public String project() { return "Craft "+(targetItem!=null?targetItem.getName().getString().toLowerCase(Locale.ROOT):query); }
        public boolean worldModifying() { return true; }
        public String failureReason() { return failReason; }

        public boolean canRun(SkillContext ctx) {
            if(!ctx.allowWorldModify) return false;
            targetItem=RecipeEngine.resolveItem(ctx.c,query);
            if(targetItem==null) return false;
            stepPlan=RecipeEngine.findNextCraftStep(ctx.c,targetItem);
            if(stepPlan==null) return false;
            return stepPlan.fits2x2() || ctx.hasLocalWorkbench();
        }

        public boolean isSatisfied(SkillContext ctx) {
            return targetItem!=null && ctx.count(targetItem)>startCount;
        }

        public void onStart(SkillContext ctx) {
            invRecipeTick=0; invAttempts=0; benchAttempts=0; retries=0; replans=0; totalTicks=0; stillTicks=0; tableSwaps=0;
            lastStepOut=null;
            lastMoveAnchor=ctx.c.player!=null?ctx.c.player.getPos():null;
            freedSpace=false; failReason="";
            ctx.benchTicks=0;
            targetItem=RecipeEngine.resolveItem(ctx.c,query);
            startCount=targetItem==null?0:ctx.count(targetItem);
            ctx.nav.clear();
            ctx.intent(project(),"Crafting "+(targetItem!=null?targetItem.getName().getString().toLowerCase(Locale.ROOT):query)+".");
        }

        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) { ctx.b.reward(25); return Status.SUCCEEDED; }
            if(++totalTicks>400) {
                failReason=ctx.nav.active()?"unreachable_table":"timeout";
                if(ctx.table!=null && ctx.nav.active()) ctx.markStationUnreachable(ctx.table,1800);
                return Status.FAILED;
            }
            // Free at most one inventory slot per craft attempt so a full bag never wedges output or drop-pickup loops!
            if(!freedSpace && ctx.freeInventorySlots()==0) {
                freedSpace=true;
                if(ctx.dropExcessBulkIfFull(2)) {
                    ctx.waitUntil=ctx.ticks+8;
                    return Status.RUNNING;
                }
            }
            var p=ctx.c.player;
            var h=p.playerScreenHandler;

            // Waiting for 2x2 inventory recipe output.
            if(invRecipeTick>0) {
                ctx.label("Crafting in inventory");
                if(ctx.ticks-invRecipeTick<8) return Status.RUNNING;
                var out=h.getSlot(0).getStack();
                if(!out.isEmpty()) {
                    var name=out.getName().getString().toLowerCase(Locale.ROOT);
                    ctx.click(0,0,SlotActionType.QUICK_MOVE);
                    Journal.say("Crafted","Crafted "+name+".");
                    invRecipeTick=0;
                    invAttempts++;
                    ctx.waitUntil=ctx.ticks+8;
                    return Status.RUNNING;
                }
                if(ctx.ticks-invRecipeTick>45) {
                    for(int i=1;i<=4;i++) if(h.getSlot(i).hasStack()) ctx.click(i,0,SlotActionType.QUICK_MOVE);
                    invRecipeTick=0;
                    failReason="recipe_stalled";
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            if(invAttempts>=3 && !isSatisfied(ctx)) {
                for(int i=1;i<=4;i++) if(h.getSlot(i).hasStack()) ctx.click(i,0,SlotActionType.QUICK_MOVE);
                failReason=ctx.freeInventorySlots()==0?"inventory_full":"no_output_gain";
                return Status.FAILED;
            }

            // Recompute the next craftable step (automatically progresses logs -> planks -> sticks -> final item!).
            stepPlan=RecipeEngine.findNextCraftStep(ctx.c,targetItem);
            if(stepPlan==null) return Status.FAILED;

            // Case A: Fits in 2x2 player inventory grid — craft directly right here without a workbench!
            if(stepPlan.fits2x2()) {
                if(RecipeEngine.fillGrid(ctx,stepPlan)) {
                    invRecipeTick=ctx.ticks;
                    return Status.RUNNING;
                }
                return Status.FAILED;
            }

            // Case B: Needs 3x3 crafting table — walk to nearest local crafting table and open it!
            if(!ctx.hasLocalWorkbench() || ctx.table==null) {
                failReason="no_table";
                System.out.println("CRAFT fail target="+query+" reason="+failReason);
                return Status.FAILED;
            }
            if(ctx.nav.active()) {
                ctx.label("Walking to workbench  |  "+ctx.nav.remaining()+" steps");
                var curPos=p.getPos();
                if(lastMoveAnchor==null || curPos.distanceTo(lastMoveAnchor)>=1.0) {
                    lastMoveAnchor=curPos;
                    stillTicks=0;
                } else {
                    stillTicks++;
                }
                var stepRes=ctx.nav.follow(ctx.c,true);
                if(stillTicks>=80 || (stepRes==Walk.Navigator.StepResult.STUCK && ++replans>2)) {
                    BlockPos badTable=ctx.table;
                    ctx.markStationUnreachable(badTable,1800);
                    ctx.nav.clear();
                    ctx.table=null;
                    stillTicks=0;
                    replans=0;
                    if(++tableSwaps<3 && ctx.hasLocalWorkbench() && ctx.table!=null && !ctx.table.equals(badTable)) {
                        return Status.RUNNING;
                    }
                    failReason=stillTicks>=80?"unreachable_table":"nav_stuck";
                    System.out.println("CRAFT fail target="+query+" reason="+failReason+" table="+(badTable!=null?badTable.toShortString():"none"));
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            Vec3d tableCenter=ctx.table.toCenterPos();
            boolean sameLedge=Math.abs(p.getBlockY()-ctx.table.getY())<=1;
            var directHit=sameLedge?ctx.visibleBlockHitFrom(p.getEyePos(),ctx.table,3.8):null;
            if(directHit==null) {
                boolean planned=++replans<=4 && ctx.nav.plan(ctx.c.world,p.getBlockPos(),
                    q->Math.abs(q.getY()-ctx.table.getY())<=1 && ctx.canReachBlockFrom(q,ctx.table,3.5),
                    ctx.table,3500,68);
                BlockPos endCell=planned?ctx.nav.route.peekLast():null;
                boolean reaches=endCell!=null && Math.abs(endCell.getY()-ctx.table.getY())<=1 &&
                    ctx.canReachBlockFrom(endCell,ctx.table,3.85);
                if(!planned || !reaches) {
                    BlockPos badTable=ctx.table;
                    ctx.nav.clear();
                    ctx.markStationUnreachable(badTable,1800);
                    ctx.table=null;
                    replans=0;
                    stillTicks=0;
                    if(++tableSwaps<3 && ctx.hasLocalWorkbench() && ctx.table!=null && !ctx.table.equals(badTable)) {
                        return Status.RUNNING;
                    }
                    failReason="unreachable_table";
                    System.out.println("CRAFT fail target="+query+" reason="+failReason+" table="+(badTable!=null?badTable.toShortString():"none"));
                    return Status.FAILED;
                }
                lastMoveAnchor=p.getPos();
                stillTicks=0;
                return Status.RUNNING;
            }
            ctx.label("Using workbench for "+stepPlan.output().getName().getString().toLowerCase(Locale.ROOT));
            ctx.pendingRecipe=stepPlan;
            if(lastStepOut!=stepPlan.output()) {
                lastStepOut=stepPlan.output();
                retries=0;
                benchAttempts=0;
            }
            if(ctx.benchTicks>0) {
                ctx.benchTicks=0;
                if(++benchAttempts>=2 && !isSatisfied(ctx)) {
                    failReason=ctx.freeInventorySlots()==0?"inventory_full":"bench_no_output";
                    System.out.println("CRAFT fail target="+query+" reason="+failReason);
                    return Status.FAILED;
                }
                retries=0;
            }
            Walk.face(ctx.c,directHit.getPos());
            if(retries==0 || retries%8==0) {
                ctx.benchTicks=0;
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,directHit);
                ctx.waitUntil=ctx.ticks+12;
            }
            if(++retries>24) {
                BlockPos badTable=ctx.table;
                ctx.markStationUnreachable(badTable,1800);
                ctx.table=null;
                retries=0;
                replans=0;
                stillTicks=0;
                if(++tableSwaps<3 && ctx.hasLocalWorkbench() && ctx.table!=null && !ctx.table.equals(badTable)) {
                    return Status.RUNNING;
                }
                failReason="table_occluded";
                System.out.println("CRAFT fail target="+query+" reason="+failReason+" table="+(badTable!=null?badTable.toShortString():"none"));
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    // -------------------------------------------------------------------------
    // 3. Universal Block Placer: place(<any BlockItem in inventory>)
    //    Automatically remembers placed stations (crafting_table, furnace, bed) in memory!
    // -------------------------------------------------------------------------
    static final class PlaceSkill implements Skill {
        private final String query;
        private Item item;
        private BlockPos placedPos;
        private int retries, startCount;

        PlaceSkill(String target) { this.query=Objects.toString(target,"").strip(); }
        public String id() { return "place"; }
        public String project() { return "Place "+(item!=null?item.getName().getString().toLowerCase(Locale.ROOT):query); }
        public boolean worldModifying() { return true; }

        public boolean canRun(SkillContext ctx) {
            if(!ctx.allowWorldModify || ctx.c.player==null || ctx.c.world==null) return false;
            if(ctx.c.player.isTouchingWater() || !ctx.c.world.getFluidState(ctx.c.player.getBlockPos()).isEmpty()) return false;
            item=RecipeEngine.resolveItem(ctx.c,query);
            return item instanceof BlockItem && ctx.count(item)>0;
        }

        public boolean isSatisfied(SkillContext ctx) {
            return placedPos!=null && !ctx.c.world.getBlockState(placedPos).isReplaceable() && ctx.count(item)<startCount;
        }

        public void onStart(SkillContext ctx) {
            retries=0; placedPos=null;
            item=RecipeEngine.resolveItem(ctx.c,query);
            startCount=item==null?0:ctx.count(item);
            ctx.nav.clear();
            ctx.intent(project(),"Placing "+(item!=null?item.getName().getString().toLowerCase(Locale.ROOT):query)+" nearby.");
        }

        private boolean validSpot(SkillContext ctx,BlockPos q,boolean isBed,boolean isChest) {
            var w=ctx.c.world;
            var p=ctx.c.player;
            if(!w.isChunkLoaded(q) || ctx.isRejected(q)) return false;
            if(!w.getBlockState(q).isReplaceable() || !w.getFluidState(q).isEmpty()) return false;
            var below=w.getBlockState(q.down());
            if(below.getCollisionShape(w,q.down()).isEmpty() || Walk.hazard(below) ||
               below.isIn(BlockTags.LEAVES) || below.isIn(BlockTags.LOGS)) return false;
            if(p.getBoundingBox().intersects(new Box(q))) return false;
            // Never plug the player's last physically traversable exit (exact Walk edge validity — checks headroom/step-down!).
            var origin=p.getBlockPos();
            if(origin.getManhattanDistance(q)==1 && !Walk.hasWalkableExit(w,origin,q)) return false;
            if(item==Items.COMPOSTER && (below.isOf(Blocks.FARMLAND) || !w.getBlockState(q.up()).isAir())) return false;
            if(isChest && w.getBlockState(q.up()).isSolidBlock(w,q.up())) return false;
            if(isBed) {
                // Bed requires a 2-block footprint; check the far side along player->q direction.
                var d=Direction.fromVector(q.getX()-p.getBlockPos().getX(),0,q.getZ()-p.getBlockPos().getZ());
                if(d==null || d.getAxis()==Direction.Axis.Y) d=Direction.NORTH;
                var q2=q.offset(d);
                if(!w.getBlockState(q2).isReplaceable() || !w.getFluidState(q2).isEmpty()) return false;
                var b2=w.getBlockState(q2.down());
                if(b2.getCollisionShape(w,q2.down()).isEmpty() || Walk.hazard(b2) ||
                   b2.isIn(BlockTags.LEAVES) || b2.isIn(BlockTags.LOGS)) return false;
            }
            return true;
        }

        private BlockPos findAdjacentSpot(SkillContext ctx,BlockPos origin,boolean isBed,boolean isChest) {
            for(int dy:new int[]{0,-1,1}) {
                for(var d:Direction.Type.HORIZONTAL) {
                    var q=origin.offset(d).up(dy);
                    if(validSpot(ctx,q,isBed,isChest)) return q;
                }
            }
            return null;
        }

        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            var w=ctx.c.world;
            if(isSatisfied(ctx)) {
                var st=w.getBlockState(placedPos);
                if(st.isOf(Blocks.COMPOSTER)) {
                    ctx.b.memory.setProperty(CompostSkill.key(ctx),placedPos.toShortString());
                } else if(st.isOf(Blocks.CRAFTING_TABLE)) {
                    ctx.table=placedPos;
                    ctx.b.memory.setProperty("camp",placedPos.toShortString());
                    ctx.b.remember("Placed a crafting table at "+placedPos.toShortString()+".");
                } else if(st.isOf(Blocks.FURNACE)) {
                    ctx.placedStation("furnace",placedPos);
                    ctx.b.remember("Placed a furnace at "+placedPos.toShortString()+".");
                } else if(SkillContext.isStorageBlock(st)) {
                    ctx.placedStation("chest",placedPos);
                    ctx.b.remember("Placed storage chest at "+placedPos.toShortString()+".");
                } else if(st.isIn(BlockTags.BEDS)) {
                    ctx.bed=placedPos;
                    ctx.bedBound=true;
                    ctx.b.memory.setProperty("bed",placedPos.toShortString());
                    ctx.b.remember("Placed a bed at "+placedPos.toShortString()+".");
                    // Right-click once to bind respawn point right away!
                    Walk.face(ctx.c,placedPos.toCenterPos());
                    var bhit=ctx.eyeRaycast(placedPos);
                    if(bhit!=null && w.getBlockState(bhit.getBlockPos()).isIn(BlockTags.BEDS))
                        ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,bhit);
                }
                ctx.b.reward(35);
                return Status.SUCCEEDED;
            }
            if(item==null || !ctx.select(item)) return Status.FAILED;
            boolean isBed=new ItemStack(item).isIn(ItemTags.BEDS);
            boolean isChest=item==Items.CHEST || item==Items.TRAPPED_CHEST;
            ctx.label("Placing "+item.getName().getString().toLowerCase(Locale.ROOT));
            if(ctx.nav.active()) {
                if(ctx.nav.follow(ctx.c,false)==Walk.Navigator.StepResult.STUCK && ++retries>3) return Status.FAILED;
                return Status.RUNNING;
            }
            var q=findAdjacentSpot(ctx,p.getBlockPos(),isBed,isChest);
            if(q==null) {
                // Current ledge/slope has no adjacent flat tile: walk a few steps to a nearby flat spot!
                if(++retries>2) return Status.FAILED;
                if(!ctx.nav.plan(w,p.getBlockPos(),pos->findAdjacentSpot(ctx,pos,isBed,isChest)!=null,p.getBlockPos(),800,12))
                    return Status.FAILED;
                return Status.RUNNING;
            }
            var center=Vec3d.ofBottomCenter(p.getBlockPos());
            if(center.subtract(p.getPos()).horizontalLength()>0.28) { Walk.moveToward(ctx.c,center,false); return Status.RUNNING; }
            Walk.face(ctx.c,Vec3d.ofBottomCenter(q));
            var hit=ctx.eyeRaycast(Vec3d.ofBottomCenter(q));
            if(hit!=null &&
               (hit.getBlockPos().equals(q.down()) && hit.getSide()==Direction.UP || hit.getBlockPos().equals(q))) {
                placedPos=q;
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                p.swingHand(Hand.MAIN_HAND);
                ctx.waitUntil=ctx.ticks+12;
                return Status.RUNNING;
            } else if(++retries==6 && p.getEyePos().distanceTo(Vec3d.ofBottomCenter(q))<=4.0) {
                placedPos=q;
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,new BlockHitResult(Vec3d.ofBottomCenter(q),Direction.UP,q.down(),false));
                p.swingHand(Hand.MAIN_HAND);
                ctx.waitUntil=ctx.ticks+12;
                return Status.RUNNING;
            }
            if(retries>35) { ctx.reject(q); retries=0; }
            return Status.RUNNING;
        }
    }

    // -------------------------------------------------------------------------
    // 4. Universal Smelter: smelt(<any RecipeType.SMELTING item in bag>)
    // -------------------------------------------------------------------------
    static final class SmeltSkill implements Skill {
        private BlockPos collectFrom;
        private final String query;
        private int retries, replans, totalTicks, stillTicks, furnaceSwaps;
        private Vec3d lastMoveAnchor;
        SmeltSkill(String target) { this.query=Objects.toString(target,"").toLowerCase(Locale.ROOT).strip(); }
        public String id() { return "smelt"; }
        public String project() { return "Smelt "+(query.isEmpty()?"items":query); }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) {
            if(!ctx.allowWorldModify || !ctx.hasLocalFurnace()) return false;
            if("collect".equals(query)) return ctx.furnaceReadyTick()>0 && ctx.furnaceReadyTick()<=ctx.ticks;
            return !RecipeEngine.smeltableInBag(ctx.c).isEmpty() && RecipeEngine.hasUsableFuel(ctx.c);
        }
        public boolean isSatisfied(SkillContext ctx) { return ctx.smeltDone; }
        public void onStart(SkillContext ctx) {
            retries=0; replans=0; totalTicks=0; stillTicks=0; furnaceSwaps=0;
            lastMoveAnchor=ctx.c.player!=null?ctx.c.player.getPos():null;
            ctx.smeltDone=false; ctx.smeltFailed=false;
            ctx.pendingSmeltTarget=query;
            collectFrom="collect".equals(query)?ctx.furnace:null;
            ctx.nav.clear();
            ctx.intent(project(),"Heading to the furnace to smelt "+(query.isEmpty()?"supplies":query)+".");
        }
        public Status tick(SkillContext ctx) {
            if(ctx.smeltFailed) return Status.FAILED;
            if(isSatisfied(ctx)) { ctx.b.reward(30); return Status.SUCCEEDED; }
            if(!ctx.hasLocalFurnace() || ctx.furnace==null || ++totalTicks>640 ||
               (collectFrom!=null && !collectFrom.equals(ctx.furnace))) {
                ctx.deferBatch(collectFrom);
                return Status.FAILED;
            }
            var p=ctx.c.player;
            if(ctx.nav.active()) {
                ctx.label("Walking to furnace  |  "+ctx.nav.remaining()+" steps");
                var curPos=p.getPos();
                if(lastMoveAnchor==null || curPos.distanceTo(lastMoveAnchor)>=1.0) {
                    lastMoveAnchor=curPos;
                    stillTicks=0;
                } else {
                    stillTicks++;
                }
                var stepRes=ctx.nav.follow(ctx.c,true);
                if(stillTicks>=80 || (stepRes==Walk.Navigator.StepResult.STUCK && ++replans>2)) {
                    BlockPos badF=ctx.furnace;
                    ctx.markStationUnreachable(badF,1800);
                    ctx.nav.clear();
                    ctx.furnace=null;
                    stillTicks=0;
                    replans=0;
                    if(!"collect".equals(query) && ++furnaceSwaps<3 && ctx.hasLocalFurnace() && ctx.furnace!=null && !ctx.furnace.equals(badF)) {
                        return Status.RUNNING;
                    }
                    ctx.deferBatch(collectFrom);
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            var directHit=ctx.visibleBlockHitFrom(p.getEyePos(),ctx.furnace,3.8);
            if(directHit==null) {
                boolean planned=++replans<=4 && ctx.nav.plan(ctx.c.world,p.getBlockPos(),
                    q->ctx.canReachBlockFrom(q,ctx.furnace,3.6),ctx.furnace,3500,68);
                BlockPos endCell=planned?ctx.nav.route.peekLast():null;
                boolean reaches=endCell!=null && ctx.canReachBlockFrom(endCell,ctx.furnace,3.95);
                if(!planned || !reaches) {
                    BlockPos badF=ctx.furnace;
                    ctx.nav.clear();
                    ctx.markStationUnreachable(badF,1800);
                    ctx.furnace=null;
                    replans=0;
                    stillTicks=0;
                    if(!"collect".equals(query) && ++furnaceSwaps<3 && ctx.hasLocalFurnace() && ctx.furnace!=null && !ctx.furnace.equals(badF)) {
                        return Status.RUNNING;
                    }
                    System.out.println("SMELT fail target="+query+" reason=unreachable_furnace furnace="+(badF!=null?badF.toShortString():"none"));
                    ctx.deferBatch(collectFrom);
                    return Status.FAILED;
                }
                lastMoveAnchor=p.getPos();
                stillTicks=0;
                return Status.RUNNING;
            }
            ctx.label("Using furnace");
            Walk.face(ctx.c,directHit.getPos());
            if(retries==0 || retries%8==0) {
                ctx.furnaceTicks=0;
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,directHit);
                ctx.waitUntil=ctx.ticks+15;
            }
            if(++retries>24) {
                BlockPos badF=ctx.furnace;
                ctx.markStationUnreachable(badF,1800);
                ctx.furnace=null;
                retries=0;
                replans=0;
                stillTicks=0;
                if(!"collect".equals(query) && ++furnaceSwaps<3 && ctx.hasLocalFurnace() && ctx.furnace!=null && !ctx.furnace.equals(badF)) {
                    return Status.RUNNING;
                }
                System.out.println("SMELT fail target="+query+" reason=furnace_occluded furnace="+(badF!=null?badF.toShortString():"none"));
                ctx.deferBatch(collectFrom);
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    // -------------------------------------------------------------------------
    // 5. Universal Hunter: hunt("sheep" | "cow" | "pig" | "food" | <any entity>)
    // -------------------------------------------------------------------------
    static final class HuntSkill implements Skill {
        private static final Map<Integer,Long> UNREACHABLE_PREY=new HashMap<>();
        private final String query;
        private final ClassBrain.Archetype arch;
        private LivingEntity prey;
        private BlockPos lastPlanPos;
        private Vec3d killPos;
        private int chaseTicks, pickupTicks, staleTicks, unseenTicks, navFails;
        private float startPreyHp;
        private boolean dealtDamage, needMeal;
        private final Map<Item,Integer> before=new HashMap<>();
        private final Set<Item> seenLoot=new HashSet<>();
        private double bestDist=Double.POSITIVE_INFINITY;
        private String failReason="";
        HuntSkill(String target,ClassBrain.Archetype arch) {
            this.query=(target==null || target.isBlank())?"food":target.toLowerCase(Locale.ROOT).strip();
            this.arch=arch;
        }
        public String id() { return "hunt"; }
        public String project() { return "Hunt "+query; }
        public boolean worldModifying() { return false; }
        public String failureReason() { return failReason; }

        private boolean matchesEntity(Entity e) {
            if(!(e instanceof LivingEntity le) || !le.isAlive()) return false;
            if(le instanceof AnimalEntity a && a.isBaby()) return false;
            boolean foodAnimal=le instanceof SheepEntity || le instanceof CowEntity || le instanceof PigEntity ||
                le instanceof ChickenEntity || le instanceof RabbitEntity;
            if("food".equals(query) || "animal".equals(query) || "any".equals(query)) return foodAnimal;
            String id=Registries.ENTITY_TYPE.getId(le.getType()).getPath().toLowerCase(Locale.ROOT);
            return id.equals(query) || id.contains(query);
        }

        /** Ownership safeguard: protects named, tamed/pet, and penned/enclosed livestock from hunting! */
        static boolean isProtectedLivestock(net.minecraft.client.world.ClientWorld w,Entity e) {
            if(e==null) return true;
            boolean named=e.hasCustomName();
            boolean pet=e instanceof net.minecraft.entity.passive.TameableEntity ||
                e instanceof net.minecraft.entity.passive.AbstractHorseEntity ||
                e instanceof net.minecraft.entity.passive.TurtleEntity ||
                e instanceof net.minecraft.entity.passive.FoxEntity ||
                e instanceof net.minecraft.entity.passive.PolarBearEntity ||
                e instanceof net.minecraft.entity.passive.PandaEntity ||
                e instanceof net.minecraft.entity.passive.BeeEntity ||
                e instanceof net.minecraft.entity.passive.VillagerEntity ||
                e instanceof net.minecraft.entity.passive.IronGolemEntity;
            boolean penned=false;
            if(!named && !pet && w!=null && e instanceof AnimalEntity) {
                // Generalized bounded flood-fill detects ANY irregular pen shape (rounded CTOV sheep rings, L-pens, wall-backed pens)!
                penned=Walk.isInsideBoundedEnclosure(w,e.getBlockPos(),180);
            }
            return PastureRules.isProtectedPrey(named,pet,penned);
        }

        static boolean isReachablePrey(net.minecraft.client.MinecraftClient c,Entity e) {
            if(c.player==null || c.world==null || e==null) return false;
            if(isProtectedLivestock(c.world,e)) return false;
            Long until=UNREACHABLE_PREY.get(e.getId());
            if(until!=null && c.world.getTime()<until) return false;
            return Math.abs(e.getY()-c.player.getY())<=12.0;
        }

        private LivingEntity findPrey(SkillContext ctx) {
            var p=ctx.c.player;
            var w=ctx.c.world;
            if(w!=null && UNREACHABLE_PREY.size()>32) {
                long now=w.getTime();
                UNREACHABLE_PREY.values().removeIf(t->now>=t);
            }
            boolean sky=w!=null && p!=null && EscapeSkill.onOpenSurface(w,p.getBlockPos());
            LivingEntity best=null;
            double bestDist=64.0;
            for(var e:w.getEntities()) {
                if(!matchesEntity(e) || !isReachablePrey(ctx.c,e)) continue;
                double d=p.distanceTo(e);
                if(d<bestDist && (p.canSee(e) || (sky && w.isSkyVisible(e.getBlockPos())))) { bestDist=d; best=(LivingEntity)e; }
            }
            return best;
        }

        private boolean collected(SkillContext ctx) {
            for(var stack:ctx.c.player.getInventory().main) {
                if(stack.isEmpty()) continue;
                var item=stack.getItem();
                if(!Combat.isSafeFood(stack) && (needMeal || !seenLoot.contains(item))) continue;
                if(ctx.count(item)>before.getOrDefault(item,0)) return true;
            }
            return false;
        }

        public boolean canRun(SkillContext ctx) { return findPrey(ctx)!=null; }
        public boolean isSatisfied(SkillContext ctx) { return prey!=null && !prey.isAlive() && pickupTicks>=32 && collected(ctx); }
        public void onStart(SkillContext ctx) {
            prey=findPrey(ctx);
            chaseTicks=0; pickupTicks=0; staleTicks=0; unseenTicks=0; navFails=0;
            lastPlanPos=null; killPos=null; dealtDamage=false; seenLoot.clear(); failReason="";
            startPreyHp=prey!=null?prey.getHealth():0f;
            before.clear();
            for(var stack:ctx.c.player.getInventory().main)
                if(!stack.isEmpty()) before.merge(stack.getItem(),stack.getCount(),Integer::sum);
            needMeal="food".equals(query) || (prey instanceof AnimalEntity &&
                ctx.c.player.getHungerManager().getFoodLevel()<15 && Combat.countSafeFood(ctx.c.player)==0);
            bestDist=prey!=null?ctx.c.player.distanceTo(prey):Double.POSITIVE_INFINITY;
            ctx.nav.clear();
            String species=prey!=null?prey.getType().getName().getString().toLowerCase(Locale.ROOT):query;
            if(prey!=null) System.out.println("HUNT start "+species+" dist="+Math.round(bestDist)+"m at "+prey.getBlockPos().toShortString());
            ctx.intent(project(),"Hunting "+species+".");
        }
        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            if(prey==null) { failReason="no_prey"; return Status.FAILED; }
            if(!prey.isAlive()) {
                // Minecraft mob drops spawn at end of the 20-tick death animation! Wait at killPos, then collect all drops cleanly.
                if(pickupTicks==0) {
                    killPos=prey.getPos();
                    System.out.println("HUNT kill "+prey.getType().getName().getString().toLowerCase(Locale.ROOT)+" after "+chaseTicks+"t at "+prey.getBlockPos().toShortString());
                }
                pickupTicks++;
                var drops=ctx.c.world.getEntitiesByClass(ItemEntity.class,p.getBoundingBox().expand(8.5),
                    e->e.isAlive() && e.getPos().squaredDistanceTo(killPos)<=16 &&
                       (!needMeal || Combat.isSafeFood(e.getStack())));
                if(!drops.isEmpty()) {
                    drops.sort(Comparator.comparingInt((ItemEntity e)->Combat.isSafeFood(e.getStack())?0:1)
                        .thenComparingDouble(e->e.squaredDistanceTo(p)));
                    for(var drop:drops) seenLoot.add(drop.getStack().getItem());
                    if(ctx.freeInventorySlots()==0) ctx.dropExcessBulkIfFull(1);
                    ctx.label("Collecting hunt drops ("+drops.size()+")");
                    if(drops.get(0).distanceTo(p)>0.55) Walk.moveToward(ctx.c,drops.get(0).getPos(),true);
                    if(pickupTicks<110) return Status.RUNNING;
                } else if(pickupTicks<32) {
                    ctx.label("Waiting for hunt drops");
                    if(p.getPos().distanceTo(killPos)>1.4) Walk.moveToward(ctx.c,killPos,false);
                    return Status.RUNNING;
                }
                if(collected(ctx)) {
                    System.out.println("HUNT collected drops verified, food required="+needMeal);
                    return Status.SUCCEEDED;
                }
                failReason="no_pickup";
                System.out.println("HUNT fail reason="+failReason);
                return Status.FAILED;
            }
            if(prey.getHealth()<startPreyHp-0.1f) dealtDamage=true;
            killPos=prey.getPos();
            if(++chaseTicks>1000) {
                failReason=dealtDamage?"damage_without_kill":"timeout";
                System.out.println("HUNT fail reason="+failReason+" dist="+Math.round(p.distanceTo(prey))+"m hp="+prey.getHealth());
                return Status.FAILED;
            }
            double dist=p.distanceTo(prey);
            if(dist<bestDist-1.5) { bestDist=dist; staleTicks=0; unseenTicks=0; }
            else if(++staleTicks>180) {
                failReason=dealtDamage?"damage_without_kill":"unreachable";
                if("unreachable".equals(failReason)) UNREACHABLE_PREY.put(prey.getId(),ctx.c.world.getTime()+1800L);
                System.out.println("HUNT fail reason="+failReason+" dist="+Math.round(dist)+"m best="+Math.round(bestDist)+"m");
                return Status.FAILED;
            }
            if(p.canSee(prey)) unseenTicks=0;
            else if(++unseenTicks>300 && staleTicks>100 && dist>16.0) {
                failReason=dealtDamage?"damage_without_kill":"lost_sight";
                System.out.println("HUNT fail reason="+failReason+" dist="+Math.round(dist)+"m");
                return Status.FAILED;
            }
            ctx.label("Hunting "+prey.getType().getName().getString().toLowerCase(Locale.ROOT)+" ("+Math.round(dist)+"m)");
            int w=Combat.findBestWeapon(p,arch);
            if(w>=0) p.getInventory().selectedSlot=w;
            Walk.face(ctx.c,prey.getEyePos());
            // Only swing strictly within Minecraft server's 3.0m eye-to-box reach (<=2.85m feet) so swings never whiff!
            if(dist<2.85 && p.canSee(prey)) {
                staleTicks=0;
                navFails=0;
                if(p.getAttackCooldownProgress(0)>=0.92f) {
                    ctx.c.interactionManager.attackEntity(p,prey);
                    p.swingHand(Hand.MAIN_HAND);
                    if(!dealtDamage) System.out.println("HUNT first_strike "+prey.getType().getName().getString().toLowerCase(Locale.ROOT)+" dist="+String.format(Locale.ROOT,"%.1f",dist));
                    dealtDamage=true;
                }
                if(dist>1.6) Walk.moveToward(ctx.c,prey.getPos(),true);
                if(p.horizontalCollision && p.isOnGround()) ctx.c.options.jumpKey.setPressed(true);
                return Status.RUNNING;
            }
            // Close-range line-of-sight pursuit: sprint directly after panicked sheep/cows/chickens so A* replans don't lag!
            if(dist<9.5 && p.canSee(prey) && Math.abs(prey.getY()-p.getY())<=2.5 && !p.isTouchingWater()) {
                ctx.nav.clear();
                Walk.moveToward(ctx.c,prey.getPos(),true);
                if(p.horizontalCollision && p.isOnGround()) ctx.c.options.jumpKey.setPressed(true);
                return Status.RUNNING;
            }
            boolean preyMoved=lastPlanPos==null || prey.getBlockPos().getSquaredDistance(lastPlanPos)>16;
            if(!ctx.nav.active() || (preyMoved && chaseTicks%20==0)) {
                lastPlanPos=prey.getBlockPos();
                boolean planned=ctx.nav.plan(ctx.c.world,p.getBlockPos(),pos->pos.getSquaredDistance(prey.getBlockPos())<=6,prey.getBlockPos(),2400,68);
                if(!planned) {
                    if(++navFails>4) {
                        failReason=dealtDamage?"damage_without_kill":"unreachable";
                        if("unreachable".equals(failReason)) UNREACHABLE_PREY.put(prey.getId(),ctx.c.world.getTime()+1800L);
                        System.out.println("HUNT fail reason="+failReason+" navFails="+navFails+" dist="+Math.round(dist)+"m");
                        return Status.FAILED;
                    }
                    // Step directly toward prey with jump-assist instead of quitting immediately when prey stands on tall grass/slope!
                    Walk.moveToward(ctx.c,prey.getPos(),true);
                    if(p.horizontalCollision && p.isOnGround()) ctx.c.options.jumpKey.setPressed(true);
                    return Status.RUNNING;
                }
                navFails=0;
            }
            if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK) {
                ctx.nav.clear();
                lastPlanPos=null;
                if(++navFails>5) {
                    failReason=dealtDamage?"damage_without_kill":"unreachable";
                    return Status.FAILED;
                }
            }
            return Status.RUNNING;
        }
    }

    // -------------------------------------------------------------------------
    // 6. Universal Block Interactor: interact("bed" | "door" | "chest" | "waystone" | <any block>)
    // -------------------------------------------------------------------------
    static final class InteractSkill implements Skill {
        private final String query;
        private BlockPos targetPos;
        private int retries, replans, clicks, started;
        private boolean borrowed, slept;
        InteractSkill(String target) { this.query=(target==null || target.isBlank())?"bed":target.toLowerCase(Locale.ROOT).strip(); }
        public String id() { return "interact"; }
        public String project() { return "Use "+query; }
        public boolean worldModifying() { return false; }

        private boolean matches(BlockState st) {
            if("bed".equals(query) || "sleep".equals(query)) return st.isIn(BlockTags.BEDS);
            if("door".equals(query)) return st.isIn(BlockTags.DOORS);
            return Registries.BLOCK.getId(st.getBlock()).getPath().contains(query);
        }

        private BlockPos locate(SkillContext ctx) {
            if("bed".equals(query) || "sleep".equals(query)) return ctx.sleepTarget();
            return ctx.findNearestBlock(this::matches,32);
        }

        public boolean canRun(SkillContext ctx) { return locate(ctx)!=null; }
        public boolean isSatisfied(SkillContext ctx) { return clicks>0 && !ctx.c.player.isSleeping() && (!borrowed || slept); }
        public void onStart(SkillContext ctx) {
            retries=0; replans=0; clicks=0;
            targetPos=locate(ctx);
            started=ctx.ticks;
            borrowed=("bed".equals(query) || "sleep".equals(query)) && targetPos!=null && !targetPos.equals(ctx.bed);
            slept=false;
            ctx.nav.clear();
            ctx.intent(project(),"Heading to "+query+" at "+(targetPos!=null?targetPos.toShortString():"nearby")+".");
        }
        public void onStop(SkillContext ctx) {
            if(clicks==0 && targetPos!=null && (ctx.c.player==null || !ctx.c.player.isSleeping()) && (replans>=2 || ctx.nav.active())) {
                ctx.markStationUnreachable(targetPos,900);
            }
        }
        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            if(p.isSleeping()) { slept=true; ctx.label("Sleeping until morning"); return Status.RUNNING; }
            if(clicks>0) {
                if("bed".equals(query) || "sleep".equals(query)) {
                    if(borrowed) {
                        if(!slept && ctx.c.world.getTimeOfDay()%24000>=12000) {
                            ctx.markStationUnreachable(targetPos,600);
                            return Status.FAILED;
                        }
                        Journal.say("Memory","Slept in a village bed. My own bed location is unchanged.");
                        return Status.SUCCEEDED;
                    }
                    ctx.markBedBound(targetPos);
                    if((ctx.c.world.getTimeOfDay()%24000)<12000) {
                        Journal.say("Memory","Rested and bound respawn point at bed "+targetPos.toShortString()+".");
                    }
                }
                return Status.SUCCEEDED;
            }
            if(borrowed && (!ctx.freeBed(targetPos) || ctx.ticks-started>300 ||
                !PastureRules.villageBedAvailable(ctx.c.world.getTimeOfDay(),false,true,true))) {
                ctx.nav.clear();
                ctx.markStationUnreachable(targetPos,900);
                return Status.FAILED;
            }
            if(targetPos==null) return Status.FAILED;
            if(ctx.nav.active()) {
                ctx.label("Walking to "+query+"  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK && ++replans>3) {
                    ctx.markStationUnreachable(targetPos,1800);
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            if(p.getEyePos().distanceTo(targetPos.toCenterPos())>3.8) {
                if(++replans>4 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(targetPos)<=4,targetPos,3000,64)) {
                    ctx.markStationUnreachable(targetPos,1800);
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            ctx.label("Using "+query);
            Walk.face(ctx.c,targetPos.toCenterPos());
            var hit=ctx.eyeRaycast(borrowed?targetPos.toCenterPos().add(0,-0.25,0):targetPos.toCenterPos());
            if(borrowed && (hit==null || !hit.getBlockPos().equals(targetPos))) {
                if(++retries>12) {ctx.markStationUnreachable(targetPos,900);return Status.FAILED;}
                return Status.RUNNING;
            }
            if(hit!=null && matches(ctx.c.world.getBlockState(hit.getBlockPos()))) {
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                p.swingHand(Hand.MAIN_HAND);
                clicks++;
                ctx.waitUntil=ctx.ticks+25;
            } else if(++retries==8 && p.getEyePos().distanceTo(targetPos.toCenterPos())<=3.8) {
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,new BlockHitResult(targetPos.toCenterPos(),Direction.UP,targetPos,false));
                p.swingHand(Hand.MAIN_HAND);
                clicks++;
                ctx.waitUntil=ctx.ticks+25;
            } else if(retries>36) {
                ctx.markStationUnreachable(targetPos,1800);
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    // -------------------------------------------------------------------------
    // 7. Universal Navigator & Open-Water / Cave Escape: move("land"|"camp"|"explore"|"north"|"south"|"east"|"west")
    // -------------------------------------------------------------------------
    static final class MoveSkill implements Skill {
        private final String target;
        private int moveTicks, legs, replans, stillTicks;
        private Vec3d progressAnchor;
        private String blockedReason="";
        public String failureReason(){return blockedReason;}
        private boolean scouted(SkillContext ctx){
            var pos=ctx.c.player.getBlockPos();
            return startPos!=null && ActionHistory.verifiedExcursion(target,
                pos.getX()-startPos.getX(),pos.getZ()-startPos.getZ());
        }
        private Vec3d heading;
        private BlockPos goalPos, lastLegPos, startPos;
        private String startBiome="";
        private EscapeSkill canopyHelper;
        private boolean foodScouting, seekingBank;
        MoveSkill(String target) {
            this.target=(target==null || target.isBlank())?"explore":target.toLowerCase(Locale.ROOT).strip();
        }
        public String id() { return "move"; }
        public String project() { return "Move toward "+target; }
        public boolean worldModifying() { return false; }
        public boolean canRun(SkillContext ctx) {
            if(target.startsWith("base_")) return ctx.playerMemory!=null && ctx.playerMemory.oldBase(ctx.c,target)!=null;
            if("range".equals(target)) return ctx.playerMemory!=null && ctx.playerMemory.trips(ctx.c).contains("move:range");
            return true;
        }
        boolean isFixedTravel() {
            return target.startsWith("base_") || "farm".equals(target) || "bed".equals(target) || "furnace".equals(target) ||
                   "camp".equals(target) || "death_loot".equals(target);
        }
        public boolean isSatisfied(SkillContext ctx) {
            var p=ctx.c.player;
            if("outside".equals(target)) return outside(ctx,p.getBlockPos());
            if(target.startsWith("base_")) return goalPos!=null && p.getBlockPos().getSquaredDistance(goalPos)<=12*12;
            if("land".equals(target)) return !p.isTouchingWater() && EscapeSkill.onOpenSurface(ctx.c.world,p.getBlockPos());
            if("bed".equals(target)) return goalPos!=null && p.getBlockPos().getSquaredDistance(goalPos)<=24*24 && ctx.hasLocalBed();
            if("farm".equals(target)) return goalPos!=null && p.getBlockPos().getSquaredDistance(goalPos)<=14*14;
            if("furnace".equals(target)) return goalPos!=null && p.getBlockPos().getSquaredDistance(goalPos)<=12*12 && ctx.hasLocalFurnace();
            if("camp".equals(target) || "shelter".equals(target)) return ctx.campDistance()>=0 && ctx.campDistance()<=4;
            if("death_loot".equals(target)) {
                if(goalPos!=null && p.getBlockPos().getSquaredDistance(goalPos)<=12) { ctx.clearDeathLoot(); return true; }
                return !ctx.hasRecentDeathLoot();
            }
            return goalPos!=null && p.getBlockPos().getSquaredDistance(goalPos)<=16;
        }

        static BlockPos scanNearestLand(net.minecraft.client.world.ClientWorld w,BlockPos origin) {
            double[][] dirs={{1,0},{-1,0},{0,1},{0,-1},{0.707,0.707},{-0.707,0.707},{0.707,-0.707},{-0.707,-0.707}};
            BlockPos best=null;
            double bestDist=Double.POSITIVE_INFINITY;
            for(double[] d:dirs) {
                for(int r=4;r<=72;r+=3) {
                    int x=origin.getX()+(int)Math.round(d[0]*r);
                    int z=origin.getZ()+(int)Math.round(d[1]*r);
                    if(!w.isChunkLoaded(new BlockPos(x,64,z))) break;
                    int topY=w.getTopY(net.minecraft.world.Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,x,z);
                    var cand=new BlockPos(x,topY,z);
                    if(Walk.safe(w,cand) && !w.getBlockState(cand.down()).isOf(Blocks.WATER)) {
                        double dist=origin.getSquaredDistance(cand);
                        if(dist<bestDist) { bestDist=dist; best=cand; }
                        break;
                    }
                }
            }
            return best;
        }

        public void onStart(SkillContext ctx) {
            moveTicks=0; legs=0; replans=0; goalPos=null; heading=null; canopyHelper=null; foodScouting=false; seekingBank=false;
            ctx.nav.clear();
            var p=ctx.c.player.getBlockPos();
            startPos=p; progressAnchor=ctx.c.player.getPos(); stillTicks=0; blockedReason="";
            lastLegPos=p;
            startBiome=ctx.c.world.getBiome(p).getKey().map(k->k.getValue().getPath()).orElse("");
            if(ctx.playerMemory!=null && (ActionHistory.openEndedTravel(target) || target.startsWith("base_")))
                ctx.playerMemory.departure(ctx.c,true);
            if("outside".equals(target)) {
                ctx.intent(project(),"Looking for a walkable exit to daylight.");
                return;
            }
            boolean needFood=Combat.countSafeFood(ctx.c.player)<2 || ctx.c.player.getHungerManager().getFoodLevel()<=14;
            if("land".equals(target)) {
                if(ctx.c.world.getBlockState(p.down()).isIn(BlockTags.LEAVES) && ctx.allowWorldModify) {
                    canopyHelper=new EscapeSkill();
                    canopyHelper.onStart(ctx);
                    return;
                }
                goalPos=scanNearestLand(ctx.c.world,p);
            } else if("death_loot".equals(target)) {
                goalPos=ctx.deathPos;
            } else if("farm".equals(target)) {
                goalPos=ctx.mainFarmTarget();
            } else if("furnace".equals(target)) {
                goalPos=ctx.furnace!=null?ctx.furnace:(ctx.playerMemory!=null?ctx.playerMemory.rememberedStation(ctx.c,"furnace"):null);
            } else if("bed".equals(target)) {
                goalPos=ctx.bed;
            } else if("camp".equals(target) || "shelter".equals(target)) {
                goalPos=ctx.campAnchor();
            } else if(target.startsWith("base_")) {
                goalPos=ctx.playerMemory.oldBase(ctx.c,target);
            } else if("range".equals(target)) {
                var origin=ctx.playerMemory.departure(ctx.c,false);
                double angle=p.getSquaredDistance(origin)>24*24
                    ?Math.atan2(p.getZ()-origin.getZ(),p.getX()-origin.getX())
                    :Double.isNaN(ctx.lastExploreAngle)?Math.random()*2*Math.PI:ctx.lastExploreAngle;
                angle+=(Math.random()-0.5)*1.1;
                ctx.lastExploreAngle=angle;
                ctx.lastExploreTick=ctx.ticks;
                goalPos=p.add((int)Math.round(64*Math.cos(angle)),0,(int)Math.round(64*Math.sin(angle)));
            } else if("explore".equals(target)) {
                boolean daytime=(ctx.c.world.getTimeOfDay()%24000)<12000;
                // Keep sustained outward momentum across consecutive explore trips so Alden actually ventures far into new biomes!
                boolean continuingExpedition=!Double.isNaN(ctx.lastExploreAngle) && (ctx.ticks-ctx.lastExploreTick)<=3600;
                if(!continuingExpedition && needFood && daytime && ctx.c.player.getHealth()>9f && ctx.playerMemory!=null) {
                    BlockPos remembered=ctx.playerMemory.foodTarget(ctx.c);
                    if(remembered!=null) {
                        goalPos=remembered;
                        foodScouting=true;
                    }
                }
                if(goalPos==null) {
                    double a;
                    var camp=ctx.campAnchor();
                    BlockPos prodFarm=ctx.mainFarmTarget();
                    boolean hasLocalTrail=ctx.playerMemory!=null && ctx.playerMemory.foodTarget(ctx.c)!=null;
                    boolean stayNearFarm=PastureRules.shouldStayNearFarm(needFood,ctx.emptyFoodExplores,hasLocalTrail);
                    boolean farOutwardFood=needFood && !stayNearFarm;
                    if(stayNearFarm && prodFarm!=null && p.getSquaredDistance(prodFarm)>85*85 && p.getSquaredDistance(prodFarm)<=220*220) {
                        double toward=Math.atan2(prodFarm.getZ()-p.getZ(),prodFarm.getX()-p.getX());
                        a=toward+(Math.random()-0.5)*1.2;
                    } else if(farOutwardFood && prodFarm!=null && p.getSquaredDistance(prodFarm)<=340*340) {
                        if(continuingExpedition) {
                            a=ctx.lastExploreAngle+(Math.random()-0.5)*0.45;
                        } else {
                            double away=Math.atan2(p.getZ()-prodFarm.getZ(),p.getX()-prodFarm.getX());
                            a=(p.getSquaredDistance(prodFarm)>16*16?away:Math.random()*Math.PI*2)+(Math.random()-0.5)*0.9;
                        }
                    } else if(camp!=null && p.getSquaredDistance(camp)>(farOutwardFood?380*380:240*240)) {
                        // Far from home (>240m): arc gently back toward the home valley instead of marching 800m out into open ocean!
                        double toward=Math.atan2(camp.getZ()-p.getZ(),camp.getX()-p.getX());
                        a=toward+(Math.random()-0.5)*1.4;
                    } else if(continuingExpedition) {
                        a=ctx.lastExploreAngle+(Math.random()-0.5)*0.65;
                    } else {
                        // Bias initial expedition away from camp so we explore genuinely new ground!
                        if(camp!=null && p.getSquaredDistance(camp)>16*16) {
                            double away=Math.atan2(p.getZ()-camp.getZ(),p.getX()-camp.getX());
                            a=away+(Math.random()-0.5)*1.4;
                        } else {
                            a=Math.random()*Math.PI*2;
                        }
                    }
                    ctx.lastExploreAngle=a;
                    ctx.lastExploreTick=ctx.ticks;
                    int legLen=farOutwardFood?78:((stayNearFarm && prodFarm!=null && p.getSquaredDistance(prodFarm)<=96*96)?42:64);
                    goalPos=p.add((int)Math.round(Math.cos(a)*legLen),0,(int)Math.round(Math.sin(a)*legLen));
                    foodScouting=needFood;
                } else {
                    ctx.lastExploreAngle=Math.atan2(goalPos.getZ()-p.getZ(),goalPos.getX()-p.getX());
                    ctx.lastExploreTick=ctx.ticks;
                }
            } else {
                heading=switch(target) {
                    case "north","n" -> new Vec3d(0,0,-1);
                    case "south","s" -> new Vec3d(0,0,1);
                    case "east","e" -> new Vec3d(1,0,0);
                    case "west","w" -> new Vec3d(-1,0,0);
                    case "ne","northeast" -> new Vec3d(0.707,0,-0.707);
                    case "nw","northwest" -> new Vec3d(-0.707,0,-0.707);
                    case "se","southeast" -> new Vec3d(0.707,0,0.707);
                    case "sw","southwest" -> new Vec3d(-0.707,0,0.707);
                    default -> new Vec3d(Math.cos(Math.random()*Math.PI*2),0,Math.sin(Math.random()*Math.PI*2));
                };
                ctx.lastExploreAngle=Math.atan2(heading.z,heading.x);
                ctx.lastExploreTick=ctx.ticks;
                foodScouting=needFood;
                // Real expedition leg (~72 blocks) so choosing a compass direction genuinely travels into new terrain!
                goalPos=p.add((int)Math.round(heading.x*72),0,(int)Math.round(heading.z*72));
            }
            if(heading==null && goalPos!=null) heading=Vec3d.ofBottomCenter(goalPos).subtract(ctx.c.player.getPos()).normalize();
            if(heading==null) heading=new Vec3d(1,0,0);
            ctx.intent(project(),"Moving toward "+target+".");
        }

        public void onStop(SkillContext ctx) {
            if(canopyHelper!=null) canopyHelper.onStop(ctx);
            ctx.c.options.attackKey.setPressed(false);
        }

        private static boolean seesLiveFoodAnimal(SkillContext ctx) {
            var p=ctx.c.player;
            var w=ctx.c.world;
            if(p==null || w==null) return false;
            for(var e:w.getEntities()) {
                if(e instanceof AnimalEntity a && a.isAlive() && !a.isBaby() && !a.hasCustomName() &&
                   HuntSkill.isReachablePrey(ctx.c,a) &&
                   p.squaredDistanceTo(a)<=36*36 && (p.canSee(a) || w.isSkyVisible(a.getBlockPos()))) {
                    String id=Registries.ENTITY_TYPE.getId(a.getType()).getPath();
                    if("sheep".equals(id) || "cow".equals(id) || "pig".equals(id) || "chicken".equals(id) || "rabbit".equals(id))
                        return true;
                }
            }
            return false;
        }

        private int bankRetry;
        private boolean bankRoute;
        private boolean swimToBank(SkillContext ctx) {
            var p=ctx.c.player;
            var w=ctx.c.world;
            var pos=p.getBlockPos();
            // Keep the original destination. Find a connected landing, not a cliff top seen from the water.
            if(p.isSubmergedInWater() && (w.isSkyVisible(pos) || Walk.waterSurface(w,pos.up()))) {
                ctx.c.options.jumpKey.setPressed(true);
                ctx.label("Swimming up to find a bank");
                return true;
            }
            if(!bankRoute || !ctx.nav.active()) {
                if(ctx.ticks<bankRetry) return false;
                bankRetry=ctx.ticks+30;
                bankRoute=false;
                ctx.nav.clear();
                java.util.function.Predicate<BlockPos> landing=q->Walk.safe(w,q) &&
                    w.getFluidState(q.down()).isEmpty() &&
                    !w.getBlockState(q.down()).isIn(BlockTags.LEAVES) &&
                    !Walk.isSealedInTinyBurrow(w,q);
                var path=Walk.findPath(w,pos,landing,null,ctx.nav.activeBlocked(),2400,32,true);
                if(path.isEmpty() || !landing.test(path.getLast())) return false;
                ctx.nav.route.addAll(path);
                bankRoute=true;
            }
            ctx.label("Swimming to a reachable bank  |  "+ctx.nav.remaining()+" steps");
            ctx.c.options.jumpKey.setPressed(true);
            var result=ctx.nav.follow(ctx.c,false);
            if(result!=Walk.Navigator.StepResult.MOVING) {
                bankRoute=false;
                ctx.nav.clear();
            }
            return true;
        }

        private boolean outside(SkillContext ctx,BlockPos pos) {
            var w=ctx.c.world;
            return w.isSkyVisible(pos) && w.getFluidState(pos).isEmpty() &&
                w.getFluidState(pos.down()).isEmpty() && Walk.safe(w,pos);
        }

        private Status walkOutside(SkillContext ctx) {
            var here=ctx.c.player.getBlockPos();
            if(outside(ctx,here)) return Status.SUCCEEDED;
            if(++moveTicks>240 || replans>=3) {
                blockedReason="exit_blocked";
                return Status.FAILED;
            }
            if(!ctx.nav.active()) {
                replans++;
                // No target coordinates or digging. Accept only a complete walk to dry open ground.
                var path=Walk.findPath(ctx.c.world,here,q->outside(ctx,q),null,ctx.nav.activeBlocked(),1600,24);
                if(path.isEmpty() || !outside(ctx,path.getLast())) {
                    blockedReason="no_walkable_exit";
                    return Status.FAILED;
                }
                ctx.nav.route.addAll(path);
            }
            ctx.label("Walking outside  |  "+ctx.nav.remaining()+" steps");
            if(ctx.nav.follow(ctx.c,false)==Walk.Navigator.StepResult.STUCK) ctx.nav.clear();
            return Status.RUNNING;
        }

        public Status tick(SkillContext ctx) {
            if("outside".equals(target)) return walkOutside(ctx);
            if(canopyHelper!=null) return canopyHelper.tick(ctx);
            boolean expedition=ActionHistory.openEndedTravel(target);
            if(isSatisfied(ctx) && (!expedition || scouted(ctx))) return Status.SUCCEEDED;
            // A* can keep replanning while the body remains pinned. Measure across route changes.
            var body=ctx.c.player;
            var now=body.getPos();
            if(Math.hypot(now.x-progressAnchor.x,now.z-progressAnchor.z)>=1.5 ||
                (body.isOnGround() && Math.abs(now.y-progressAnchor.y)>=2)) {
                progressAnchor=now;
                stillTicks=0;
            } else if(++stillTicks==100) {
                if(body.isTouchingWater()) seekingBank=true;
                var next=ctx.nav.route.peekFirst();
                if(next!=null) ctx.nav.markBlocked(next,240);
                ctx.nav.clear();
                System.out.println("TRAVEL stalled "+target+" at "+now+" next="+next+" yaw="+body.getYaw()+" collision="+body.horizontalCollision);
            } else if(stillTicks>=200) {
                ctx.nav.clear();
                if("furnace".equals(target) && goalPos!=null) ctx.markStationUnreachable(goalPos,1800);
                blockedReason="blocked_no_displacement";
                return Status.FAILED;
            }
            boolean longTravel=target.startsWith("base_") || expedition || "farm".equals(target) || "bed".equals(target) || "furnace".equals(target);
            int maxTicks=target.startsWith("base_")?2400:longTravel?700:300;
            if(++moveTicks>maxTicks) {
                ctx.nav.clear();
                // isSatisfied was checked above. Timed exploration may finish anywhere.
                return scouted(ctx)?Status.SUCCEEDED:Status.FAILED;
            }
            // While scouting for food, yield once we've moved >=10m and a reachable live edible animal comes into view!
            if(foodScouting && moveTicks>=20 && moveTicks%10==0 && startPos!=null &&
               ctx.c.player.getBlockPos().getSquaredDistance(startPos)>=10*10 && seesLiveFoodAnimal(ctx)) {
                ctx.emptyFoodExplores=0;
                ctx.nav.clear();
                return Status.SUCCEEDED;
            }
            if(expedition && !foodScouting && moveTicks%30==0 && scouted(ctx) &&
               ctx.c.world.getTimeOfDay()%24000<11500 && CaveSkill.noticedAlongRoute(ctx))
                return Status.SUCCEEDED;
            // During long expeditions, pause to take in a brand-new biome once we've traveled at least 36 blocks!
            if(expedition && moveTicks%20==0 && startPos!=null && !startBiome.isEmpty() &&
               ctx.c.player.getBlockPos().getSquaredDistance(startPos)>=36*36) {
                String curBiome=ctx.c.world.getBiome(ctx.c.player.getBlockPos()).getKey().map(k->k.getValue().getPath()).orElse("");
                if(!curBiome.isEmpty() && !curBiome.equals(startBiome)) {
                    ctx.b.remember("Discovered "+curBiome.replace('_',' ')+" at "+ctx.c.player.getBlockPos().toShortString()+".");
                    ctx.nav.clear();
                    return Status.SUCCEEDED;
                }
            }
            var p=ctx.c.player;
            // Stay smoothly in swim mode while bobbing on the water surface (don't flicker Swimming <-> Moving (land) every 0.3s!).
            boolean feetInFluid=!ctx.c.world.getFluidState(p.getBlockPos()).isEmpty();
            boolean bobbingOverWater=!p.isOnGround() && (feetInFluid || !ctx.c.world.getFluidState(p.getBlockPos().down()).isEmpty());
            boolean inWater=p.isTouchingWater() || bobbingOverWater;
            if(!inWater && bankRoute) { ctx.nav.clear(); bankRoute=false; seekingBank=false; }
            if(inWater) {
                if("land".equals(target) || p.horizontalCollision ||
                    (isFixedTravel() && goalPos!=null && goalPos.getY()-p.getY()>3 &&
                     p.getBlockPos().getSquaredDistance(goalPos.withY(p.getBlockY()))<144)) seekingBank=true;
                if(seekingBank && swimToBank(ctx)) return Status.RUNNING;
                ctx.nav.clear();
                boolean fixedDest=isFixedTravel();
                BlockPos swimTarget=goalPos;
                if(!fixedDest && (swimTarget==null || moveTicks%25==0)) {
                    var shore=scanNearestLand(ctx.c.world,p.getBlockPos());
                    if(shore!=null) { goalPos=shore; heading=Vec3d.ofBottomCenter(shore).subtract(p.getPos()).normalize(); swimTarget=shore; }
                } else if(fixedDest && swimTarget==null) {
                    swimTarget=scanNearestLand(ctx.c.world,p.getBlockPos());
                }
                Vec3d steer=swimTarget!=null?Vec3d.ofBottomCenter(swimTarget):p.getPos().add(heading.x*20,0,heading.z*20);
                ctx.label("Swimming toward "+(fixedDest?target+" ("+Math.round(p.getPos().distanceTo(steer))+"m)":(swimTarget!=null?"shore ("+Math.round(p.getPos().distanceTo(steer))+"m)":target)));
                Walk.moveToward(ctx.c,steer,true);
                if(feetInFluid || p.isSubmergedInWater() || p.horizontalCollision) ctx.c.options.jumpKey.setPressed(true);
                return Status.RUNNING;
            }
            if(!ctx.nav.active()) {
                var dest=goalPos!=null?goalPos:p.getBlockPos().add((int)Math.round(heading.x*24),0,(int)Math.round(heading.z*24));
                boolean planned=ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(dest)<=16,dest,2400,48);
                if(!planned && "farm".equals(target)) {
                    planned=ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(dest)<=10*10,dest,2600,56);
                }
                // Universal cove/island/river escape: if dry-only A* fails or yields a tiny <4m stub toward a distant goal,
                // allow penalized water-surface traversal (+4.5/step) so Eine can swim around sea-cliff coves or cross rivers!
                BlockPos dryEnd=planned?ctx.nav.route.peekLast():null;
                boolean tinyStub=planned && dryEnd!=null && p.getBlockPos().getSquaredDistance(dest)>12*12 &&
                    dryEnd.getSquaredDistance(p.getBlockPos())<16;
                if((!planned || tinyStub) && !"land".equals(target)) {
                    ctx.nav.clear();
                    planned=ctx.nav.planWithGrid(Walk.worldGrid(ctx.c.world,true),ctx.c.world,p.getBlockPos(),
                        q->q.getSquaredDistance(dest)<=16,dest,2600,56);
                }
                if(!planned) {
                    // During food/explore scouting, pivot to a fresh open direction instead of failing immediately on one blocked heading!
                    if("explore".equals(target) && ++replans<=3) {
                        BlockPos alt=foodScouting && ctx.playerMemory!=null?ctx.playerMemory.foodTarget(ctx.c):null;
                        if(alt!=null && !alt.equals(goalPos)) goalPos=alt;
                        else {
                            double a=Math.random()*Math.PI*2;
                            goalPos=p.getBlockPos().add((int)(Math.cos(a)*34),0,(int)(Math.sin(a)*34));
                        }
                        heading=Vec3d.ofBottomCenter(goalPos).subtract(p.getPos()).normalize();
                        return Status.RUNNING;
                    }
                    return Status.FAILED;
                }
                lastLegPos=p.getBlockPos();
            }
            ctx.label("Moving ("+target+")  |  "+ctx.nav.remaining()+" steps");
            var res=ctx.nav.follow(ctx.c,true);
            if(res==Walk.Navigator.StepResult.STUCK) {
                ctx.nav.clear();
                if(++replans>3) return Status.FAILED;
                if("explore".equals(target)) {
                    double a=Math.random()*Math.PI*2;
                    goalPos=p.getBlockPos().add((int)(Math.cos(a)*34),0,(int)(Math.sin(a)*34));
                    heading=Vec3d.ofBottomCenter(goalPos).subtract(p.getPos()).normalize();
                }
                return Status.RUNNING;
            }
            if(res==Walk.Navigator.StepResult.ARRIVED) {
                boolean movedMeaningfully=lastLegPos==null || p.getBlockPos().getSquaredDistance(lastLegPos)>=9;
                if(!isSatisfied(ctx) && !movedMeaningfully) {
                    if("explore".equals(target) && ++replans<=3) {
                        double a=Math.random()*Math.PI*2;
                        goalPos=p.getBlockPos().add((int)(Math.cos(a)*34),0,(int)(Math.sin(a)*34));
                        heading=Vec3d.ofBottomCenter(goalPos).subtract(p.getPos()).normalize();
                        ctx.nav.clear();
                        return Status.RUNNING;
                    }
                    // Trapped on a tiny ledge/canopy where A* can only take 1-2 steps and makes zero real progress!
                    ctx.nav.clear();
                    return Status.FAILED;
                }
                // If A* stopped on a partial leg toward a distant camp/goal, continue with another leg instead of quitting halfway!
                if(!isSatisfied(ctx) && goalPos!=null && ++legs<=(target.startsWith("base_")?32:3)) {
                    lastLegPos=p.getBlockPos();
                    ctx.nav.clear();
                    return Status.RUNNING;
                }
                boolean doneOk=expedition?scouted(ctx):isSatisfied(ctx);
                if(doneOk && expedition && foodScouting) {
                    if(seesLiveFoodAnimal(ctx)) ctx.emptyFoodExplores=0;
                    else ctx.emptyFoodExplores=Math.min(12,ctx.emptyFoodExplores+1);
                }
                return doneOk?Status.SUCCEEDED:Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    /** Escapes flooded caves, enclosed pits, open water, or tall tree canopies to open dry ground. */
    static final class EscapeSkill implements Skill {
        private int replans, digTicks;
        private boolean diggingOut, openWaterSwim, descendCanopy, shortExit;
        private BlockPos lastDryCheck, unchangedTarget;
        private int unchangedTicks;

        private static boolean daylight(SkillContext ctx,BlockPos q) {
            var w=ctx.c.world;
            return w.isSkyVisible(q) && Walk.safe(w,q) && w.getFluidState(q).isEmpty() &&
                w.getFluidState(q.down()).isEmpty() && !w.getBlockState(q.down()).isIn(BlockTags.LEAVES);
        }

        private boolean tryDaylight(SkillContext ctx,BlockPos from) {
            if(from.equals(lastDryCheck)) return false;
            lastDryCheck=from;
            if(ctx.c.world.isSkyVisible(from)) return false;
            var path=Walk.findPath(ctx.c.world,from,q->daylight(ctx,q),null,ctx.nav.activeBlocked(),400,12);
            if(path.isEmpty() || !daylight(ctx,path.getLast())) return false;
            // A skylight or cliff shelf can be in the very pocket that triggered escape.
            // Do not interrupt an upward staircase just to walk back onto that tile.
            if(Walk.sealedPocket(ctx.c.world,path.getLast(),65)) return false;
            ctx.nav.clear();
            ctx.nav.route.addAll(path);
            shortExit=true;
            diggingOut=false;
            ctx.intent(project(),"Walking out from under cover.");
            return true;
        }
        private MoveSkill swimHelper;
        private Direction stairDir=Direction.EAST;
        private BlockPos digTarget, stepGoal;
        public String id() { return "escape"; }
        public String project() { return "Escape to open ground"; }
        public boolean worldModifying() { return false; }

        static boolean onOpenSurface(net.minecraft.client.world.ClientWorld w,BlockPos start) {
            if(!Walk.safe(w,start) || !w.isSkyVisible(start)) return false;
            if(w.getBlockState(start.down()).isIn(BlockTags.LEAVES)) return false;
            var q=new ArrayDeque<BlockPos>();
            var seen=new HashSet<BlockPos>();
            int openSky=0;
            q.add(start); seen.add(start);
            while(!q.isEmpty() && seen.size()<60) {
                var cur=q.remove();
                if(w.isSkyVisible(cur) && !w.getBlockState(cur.down()).isIn(BlockTags.LEAVES) &&
                   cur.getY()>=start.getY()-1 && ++openSky>=16) return true;
                for(var d:Direction.Type.HORIZONTAL) {
                    var adj=cur.offset(d);
                    for(int dy:new int[]{0,1,-1}) {
                        var n=adj.up(dy);
                        if(seen.contains(n) || !Walk.safe(w,n)) continue;
                        if(dy==1 && !Walk.clear(w,cur.up(2))) continue;
                        if(dy==-1 && !Walk.clear(w,adj.up(1))) continue;
                        seen.add(n); q.add(n); break;
                    }
                }
            }
            return false;
        }

        /** Returns vertical drop (1..maxDrop) below a canopy block to a safe landing cell, or -1 if unsafe/too deep. */
        private static int safeCanopyDrop(net.minecraft.client.world.ClientWorld w,BlockPos blockToBreak,int maxDrop) {
            for(int drop=1;drop<=maxDrop;drop++) {
                var land=blockToBreak.down(drop-1);
                var support=land.down();
                if(!w.isChunkLoaded(support)) return -1;
                var st=w.getBlockState(support);
                if(Walk.hazard(st)) return -1;
                if(!st.getCollisionShape(w,support).isEmpty()) {
                    // Ensure headroom at land and land.up() (note blockToBreak itself will be broken!).
                    if(drop==1 || (Walk.clear(w,land) && (land.up().equals(blockToBreak) || Walk.clear(w,land.up())))) {
                        return drop;
                    }
                    return -1;
                }
            }
            return -1;
        }

        /** Finds the shallowest safe breakable leaf/log spot on the current connected canopy so Alden climbs down gently. */
        private static BlockPos findBestCanopyDescentSpot(net.minecraft.client.world.ClientWorld w,BlockPos start,int maxDrop) {
            var q=new ArrayDeque<BlockPos>();
            var seen=new HashSet<BlockPos>();
            q.add(start); seen.add(start);
            BlockPos best=null;
            int bestScore=Integer.MAX_VALUE;
            while(!q.isEmpty() && seen.size()<64) {
                var cur=q.remove();
                var under=cur.down();
                var st=w.getBlockState(under);
                if(st.isIn(BlockTags.LEAVES) || st.isIn(BlockTags.LOGS)) {
                    int drop=safeCanopyDrop(w,under,maxDrop);
                    if(drop>0) {
                        int dist=(int)Math.sqrt(start.getSquaredDistance(cur));
                        int score=drop*10+dist+(st.isIn(BlockTags.LOGS)?2:0);
                        if(score<bestScore) { bestScore=score; best=cur; }
                    }
                }
                for(var d:Direction.Type.HORIZONTAL) {
                    var adj=cur.offset(d);
                    for(int dy:new int[]{0,1,-1,-2}) {
                        var n=adj.up(dy);
                        if(seen.contains(n) || !Walk.safe(w,n)) continue;
                        if(dy==1 && !Walk.clear(w,cur.up(2))) continue;
                        if(dy==-1 && !Walk.clear(w,adj.up(1))) continue;
                        if(dy==-2 && (!Walk.clear(w,adj.up(1)) || !Walk.clear(w,adj))) continue;
                        var underN=w.getBlockState(n.down());
                        if(!underN.isIn(BlockTags.LEAVES) && !underN.isIn(BlockTags.LOGS)) continue;
                        seen.add(n); q.add(n); break;
                    }
                }
            }
            return best;
        }

        public boolean canRun(SkillContext ctx) {
            var pos=ctx.c.player.getBlockPos();
            return ctx.c.player.isTouchingWater() || !onOpenSurface(ctx.c.world,pos);
        }
        public boolean isSatisfied(SkillContext ctx) {
            var p=ctx.c.player;
            var w=ctx.c.world;
            var pos=p.getBlockPos();
            if(p.isTouchingWater()) return false;
            return (shortExit && daylight(ctx,pos)) || onOpenSurface(w,pos);
        }
        public void onStart(SkillContext ctx) {
            shortExit=false; lastDryCheck=null; unchangedTarget=null; unchangedTicks=0;
            replans=0; digTicks=0; diggingOut=false; openWaterSwim=false; descendCanopy=false; swimHelper=null; digTarget=null; stepGoal=null;
            ctx.nav.clear();
            var w=ctx.c.world;
            var start=ctx.c.player.getBlockPos();
            if(ctx.c.player.isTouchingWater() && (w.isSkyVisible(start) || Walk.waterSurface(w,start))) {
                openWaterSwim=true;
                swimHelper=new MoveSkill("land");
                swimHelper.onStart(ctx);
                return;
            }
            if(tryDaylight(ctx,start)) return;
            var path=Walk.findPath(w,start,p->onOpenSurface(w,p),null,ctx.nav.activeBlocked(),3000,40,true);
            if(!path.isEmpty() && onOpenSurface(w,path.get(path.size()-1))) {
                ctx.nav.route.addAll(path);
                ctx.intent(project(),"Heading out to open ground.");
            } else if(ctx.nav.climbTunnel(w,start)) {
                ctx.intent(project(),"Following an existing tunnel uphill.");
            } else if(ctx.allowWorldModify && w.getBlockState(start.down()).isIn(BlockTags.LEAVES)) {
                descendCanopy=true;
                ctx.intent(project(),"Climbing down safely through the tree canopy.");
            } else if(ctx.allowWorldModify) {
                diggingOut=true;
                ctx.intent(project(),"Boxed in underground — carving stairs up to open ground.");
            }
        }
        public void onStop(SkillContext ctx) { ctx.c.options.attackKey.setPressed(false); }
        private boolean clearable(SkillContext ctx,BlockPos q) {
            var w=ctx.c.world;
            if(!w.isChunkLoaded(q)) return false;
            var st=w.getBlockState(q);
            return !st.isAir() && !st.getCollisionShape(w,q).isEmpty() && st.getHardness(w,q)>=0 && !Walk.hazard(st) && !SkillContext.isStationBlock(st);
        }
        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) return Status.SUCCEEDED;
            // Air recovery can end with feet still one cell below a covered water surface.
            // Switch out of the digging fallback as soon as a swimmable channel appears.
            if(!openWaterSwim && ctx.c.player.isTouchingWater()) {
                var feet=ctx.c.player.getBlockPos();
                if(Walk.waterSurface(ctx.c.world,feet) || Walk.waterSurface(ctx.c.world,feet.up())) {
                    openWaterSwim=true;
                    swimHelper=new MoveSkill("land");
                    swimHelper.onStart(ctx);
                }
            }
            if(openWaterSwim && swimHelper!=null) return swimHelper.tick(ctx);
            if(descendCanopy) {
                var p=ctx.c.player;
                var w=ctx.c.world;
                var cur=p.getBlockPos();
                if(!p.isOnGround()) return Status.RUNNING;
                // Check if A* now has a direct path to solid open ground (e.g. after dropping to a lower branch!).
                if(!ctx.nav.active() && !w.getBlockState(cur.down()).isIn(BlockTags.LEAVES) && !w.getBlockState(cur.down()).isIn(BlockTags.LOGS)) {
                    var path=Walk.findPath(w,cur,q->onOpenSurface(w,q),null,ctx.nav.activeBlocked(),2000,32,false);
                    if(!path.isEmpty() && onOpenSurface(w,path.get(path.size()-1))) {
                        descendCanopy=false;
                        ctx.nav.route.addAll(path);
                        return Status.RUNNING;
                    }
                    return Status.FAILED;
                }
                int maxDrop=p.getHealth()>=16f?7:4;
                if(stepGoal==null || (!w.getBlockState(stepGoal.down()).isIn(BlockTags.LEAVES) && !w.getBlockState(stepGoal.down()).isIn(BlockTags.LOGS))) {
                    stepGoal=findBestCanopyDescentSpot(w,cur,maxDrop);
                    digTicks=0;
                    ctx.nav.clear();
                    if(stepGoal==null) return Status.FAILED;
                }
                if(!cur.equals(stepGoal)) {
                    if(!ctx.nav.active()) {
                        if(!ctx.nav.plan(w,cur,stepGoal::equals,stepGoal,400,16)) {
                            stepGoal=null;
                            if(++replans>4) return Status.FAILED;
                            return Status.RUNNING;
                        }
                    }
                    ctx.label("Moving to canopy descent spot  |  "+ctx.nav.remaining()+" steps");
                    var r=ctx.nav.follow(ctx.c,false);
                    if(r==Walk.Navigator.StepResult.STUCK) {
                        stepGoal=null; ctx.nav.clear();
                        if(++replans>4) return Status.FAILED;
                    }
                    return Status.RUNNING;
                }
                var under=cur.down();
                var st=w.getBlockState(under);
                if(!st.isIn(BlockTags.LEAVES) && !st.isIn(BlockTags.LOGS)) {
                    stepGoal=null; return Status.RUNNING;
                }
                ctx.label("Clearing canopy branch to climb down (Y="+cur.getY()+")");
                ctx.selectBestToolFor(st);
                Walk.face(ctx.c,under.toCenterPos());
                var hit=ctx.eyeRaycast(under);
                if(hit!=null && hit.getBlockPos().equals(under)) {
                    ctx.mineBlock(under,hit.getSide());
                    digTicks=0;
                } else {
                    if(++digTicks>12) Walk.moveToward(ctx.c,Vec3d.ofBottomCenter(cur),false);
                    if(digTicks>45) {
                        stepGoal=null; digTicks=0;
                        if(++replans>6) return Status.FAILED;
                    }
                }
                return Status.RUNNING;
            }
            if(!diggingOut) {
                if(!ctx.nav.active()) return Status.FAILED;
                ctx.label("Escaping  |  "+ctx.nav.remaining()+" steps");
                var res=ctx.nav.follow(ctx.c,true);
                if(res==Walk.Navigator.StepResult.STUCK) return Status.FAILED;
                if(res!=Walk.Navigator.StepResult.ARRIVED) return Status.RUNNING;
                if(isSatisfied(ctx)) return Status.SUCCEEDED;
                return ctx.nav.climbTunnel(ctx.c.world,ctx.c.player.getBlockPos())?Status.RUNNING:Status.FAILED;
            }
            var p=ctx.c.player;
            var w=ctx.c.world;
            var cur=p.getBlockPos();
            if(stepGoal!=null) {
                if(cur.equals(stepGoal) || p.getPos().distanceTo(Vec3d.ofBottomCenter(stepGoal))<0.55) {
                    stepGoal=null; digTicks=0;
                    if(isSatisfied(ctx)) return Status.SUCCEEDED;
                } else if(++digTicks<50) {
                    ctx.label("Climbing escape stairs");
                    Walk.moveToward(ctx.c,Vec3d.ofBottomCenter(stepGoal),false);
                    if(p.isTouchingWater() || (p.isOnGround() && stepGoal.getY()>cur.getY()))
                        ctx.c.options.jumpKey.setPressed(true);
                    return Status.RUNNING;
                } else {
                    ctx.nav.markBlocked(stepGoal,240);
                    stepGoal=null; digTicks=0;
                    stairDir=stairDir.rotateYClockwise();
                    if(++replans>6) return Status.FAILED;
                }
            }
            // In a flooded stairwell, take a dry ledge before opening another wall.
            if(p.isTouchingWater() && Walk.clear(w,cur.up(2))) {
                for(var dir:Direction.Type.HORIZONTAL) {
                    var ledge=cur.offset(dir).up();
                    if(!ctx.nav.activeBlocked().contains(ledge) && Walk.safe(w,ledge) &&
                       w.getFluidState(ledge).isEmpty() && w.getFluidState(ledge.down()).isEmpty()) {
                        stepGoal=ledge; stairDir=dir; digTicks=0;
                        return Status.RUNNING;
                    }
                }
            }
            for(int i=0;i<4;i++) {
                var ahead=cur.offset(stairDir);
                boolean hazard=Walk.hazard(w.getBlockState(ahead.up(1))) || Walk.hazard(w.getBlockState(ahead.up(2))) || Walk.hazard(w.getBlockState(cur.up(2)));
                boolean needsMissingPick=!ctx.hasPickaxe() && (w.getBlockState(ahead.up(1)).isToolRequired() || w.getBlockState(ahead.up(2)).isToolRequired());
                if(!hazard && !needsMissingPick) break;
                stairDir=stairDir.rotateYClockwise();
            }
            // Fallback if all 4 directions are stone: at least avoid lava/fluid hazards.
            for(int i=0;i<4;i++) {
                var ahead=cur.offset(stairDir);
                if(!Walk.hazard(w.getBlockState(ahead.up(1))) && !Walk.hazard(w.getBlockState(ahead.up(2))) && !Walk.hazard(w.getBlockState(cur.up(2)))) break;
                stairDir=stairDir.rotateYClockwise();
            }
            var ahead=cur.offset(stairDir);
            BlockPos nextBlock=null;
            if(tryDaylight(ctx,cur)) return Status.RUNNING;
            if(clearable(ctx,cur.up(2))) nextBlock=cur.up(2);
            else if(clearable(ctx,ahead.up(1))) nextBlock=ahead.up(1);
            else if(clearable(ctx,ahead.up(2))) nextBlock=ahead.up(2);
            else if(Walk.safe(w,ahead.up(1))) { stepGoal=ahead.up(1); digTicks=0; return Status.RUNNING; }
            else if(Walk.safe(w,ahead)) { stepGoal=ahead; digTicks=0; return Status.RUNNING; }
            else if(clearable(ctx,ahead)) nextBlock=ahead;
            else { stairDir=stairDir.rotateYClockwise(); return ++replans>8?Status.FAILED:Status.RUNNING; }

            // A successful raycast is not progress. Never mine through a roof or station to escape.
            var block=w.getBlockState(nextBlock);
            if(block.isIn(BlockTags.SLABS) || block.isIn(BlockTags.STAIRS) || block.isIn(BlockTags.PLANKS) ||
                block.isIn(BlockTags.LOGS) || block.hasBlockEntity()) return Status.FAILED;
            if(!nextBlock.equals(unchangedTarget)) { unchangedTarget=nextBlock; unchangedTicks=0; }
            if(++unchangedTicks>180) return Status.FAILED;
            ctx.label("Digging stairs up (Y="+cur.getY()+")");
            ctx.selectBestToolFor(w.getBlockState(nextBlock));
            if(!nextBlock.equals(digTarget)) { digTarget=nextBlock; digTicks=0; }
            Walk.face(ctx.c,digTarget.toCenterPos());
            var hit=ctx.eyeRaycast(digTarget);
            if(hit!=null && (hit.getBlockPos().equals(digTarget) || w.getBlockState(hit.getBlockPos()).isReplaceable())) {
                ctx.mineBlock(hit.getBlockPos(),hit.getSide()); digTicks=0;
            } else if(++digTicks>45) {
                Walk.moveToward(ctx.c,Vec3d.ofBottomCenter(cur),false);
                if(digTicks>90) { stairDir=stairDir.rotateYClockwise(); digTarget=null; digTicks=0; if(++replans>12) return Status.FAILED; }
            }
            return Status.RUNNING;
        }
    }

    // -------------------------------------------------------------------------
    // 8. Quick Shelter, RPG Level-Up, and Rest Primitives
    // -------------------------------------------------------------------------
    static final class BuildShelterSkill implements Skill {
        private BlockPos site;
        private int retries, replans;
        public String id() { return "shelter"; }
        public String project() { return "Build a shelter"; }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) {
            return ctx.allowWorldModify && ctx.count(Items.COBBLESTONE)>=16;
        }
        public boolean isSatisfied(SkillContext ctx) { return site!=null && ctx.home!=null && ctx.home.equals(site); }
        public void onStart(SkillContext ctx) {
            site=null; retries=0; replans=0;
            ctx.nav.clear();
            ctx.intent(project(),"Building a stone shelter for cover.");
        }
        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) return Status.SUCCEEDED;
            var p=ctx.c.player;
            if(ctx.nav.active()) {
                ctx.label("Finding shelter site  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK && ++replans>4) return Status.FAILED;
                return Status.RUNNING;
            }
            if(site==null) {
                if(!ctx.isFlat3x3(p.getBlockPos())) {
                    if(++replans>4 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),ctx::isFlat3x3,null,3500,40)) return Status.FAILED;
                    return Status.RUNNING;
                }
                site=p.getBlockPos();
            }
            Vec3d center=Vec3d.ofBottomCenter(site);
            if(p.getPos().subtract(center).horizontalLength()>0.19) { Walk.moveToward(ctx.c,center,false); return Status.RUNNING; }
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
                ctx.label("Building shelter  |  "+i+" / 16");
                if(!ctx.select(Items.COBBLESTONE)) return Status.FAILED;
                var anchor=i==15?q.north():q.down();
                var side=i==15?Direction.SOUTH:Direction.UP;
                if(i==14 && p.isOnGround()) ctx.c.options.jumpKey.setPressed(true);
                Vec3d aimPos=anchor.toCenterPos().offset(side,0.5);
                Walk.face(ctx.c,aimPos);
                var hit=ctx.eyeRaycast(aimPos);
                if(hit!=null && hit.getBlockPos().equals(anchor) && hit.getSide()==side) {
                    ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                    p.swingHand(Hand.MAIN_HAND);
                    ctx.waitUntil=ctx.ticks+7;
                    retries=0;
                } else if(++retries==6 && p.getEyePos().distanceTo(aimPos)<=4.2) {
                    ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,new BlockHitResult(aimPos,side,anchor,false));
                    p.swingHand(Hand.MAIN_HAND);
                    ctx.waitUntil=ctx.ticks+7;
                    retries=0;
                } else if(retries>60) return Status.FAILED;
                return Status.RUNNING;
            }
            ctx.home=site;
            ctx.b.memory.setProperty("shelter",site.toShortString());
            ctx.b.remember("Built a stone shelter at "+site.toShortString()+".");
            ctx.b.reward(70);
            return Status.SUCCEEDED;
        }
    }

    static final class LevelUpSkill implements Skill {
        private final ClassBrain.Archetype arch;
        private final int caution;
        private ClassBrain.SkillNodeCandidate pick;
        private int sentAt,spentBefore;
        private boolean done;
        LevelUpSkill(ClassBrain.Archetype arch,int caution) { this.arch=arch; this.caution=caution; }
        public String id() { return "levelup"; }
        public String project() { return "Upgrade "+arch.id+" build"; }
        public boolean worldModifying() { return false; }
        public boolean canRun(SkillContext ctx) {
            var tree=ClassBrain.ModBridge.inspectSkillTrees();
            return tree.totalPointsLeft()>0 && !tree.affordable().isEmpty();
        }
        public boolean isSatisfied(SkillContext ctx) { return done; }
        public void onStart(SkillContext ctx) { done=false; pick=null; ctx.nav.clear(); }
        public Status tick(SkillContext ctx) {
            var tree=ClassBrain.ModBridge.inspectSkillTrees();
            if(pick==null) {
                pick=ClassBrain.pickBestNode(arch,tree.affordable(),caution);
                if(pick==null || !ClassBrain.ModBridge.unlockSkillNode(pick.categoryId(),pick.skillId()))
                    return Status.FAILED;
                sentAt=ctx.ticks;
                spentBefore=tree.totalSpentPoints();
                return Status.RUNNING;
            }
            // Wait for the synchronized skill tree before recording credit for a purchase.
            if(tree.totalSpentPoints()>spentBefore && tree.affordable().stream().noneMatch(n->
                n.categoryId().equals(pick.categoryId()) && n.skillId().equals(pick.skillId()))) {
                done=true;
                String msg="Unlocked "+pick.title()+" ("+pick.categoryTitle()+") for my "+arch.id+" build.";
                ctx.b.remember(msg);
                Journal.say("Build",msg);
                ctx.b.reward(35);
                return Status.SUCCEEDED;
            }
            return ctx.ticks-sentAt>=80?Status.FAILED:Status.RUNNING;
        }
    }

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
            ctx.intent(project(),"Holding position and watching the area.");
            ctx.label("Resting");
        }
        public Status tick(SkillContext ctx) {
            ctx.label("Resting");
            return isSatisfied(ctx)?Status.SUCCEEDED:Status.RUNNING;
        }
    }

    /** Calm Long Think pause: switches briefly to first-person for unobstructed vision & gazes gently around while thinking. */
    static final class PonderSkill implements Skill {
        private int startTick;
        private float baseYaw;
        private net.minecraft.client.option.Perspective prevPerspective;
        public String id() { return "ponder"; }
        public String project() { return "Ponder & plan"; }
        public boolean worldModifying() { return false; }
        public boolean canRun(SkillContext ctx) { return true; }
        public boolean isSatisfied(SkillContext ctx) { return ctx.ticks-startTick>=4800; }
        public void onStart(SkillContext ctx) {
            ctx.nav.clear();
            startTick=ctx.ticks;
            baseYaw=ctx.c.player!=null?ctx.c.player.getYaw():0f;
            prevPerspective=ctx.c.options.getPerspective();
            ctx.c.options.setPerspective(net.minecraft.client.option.Perspective.FIRST_PERSON);
            ctx.intent(project(),"Pausing to look around and think deeply about my next steps.");
            ctx.label("Pondering & planning...");
        }
        public void onStop(SkillContext ctx) {
            if(prevPerspective!=null) ctx.c.options.setPerspective(prevPerspective);
        }
        public Status tick(SkillContext ctx) {
            ctx.label("Pondering & planning...");
            var p=ctx.c.player;
            if(p!=null) {
                // Slow, natural gaze sweep while thinking
                double phase=(ctx.ticks-startTick)*0.025;
                p.setYaw(baseYaw+(float)(Math.sin(phase)*32.0));
                p.setPitch((float)(Math.sin(phase*0.7)*8.0-4.0));
            }
            return isSatisfied(ctx)?Status.SUCCEEDED:Status.RUNNING;
        }
    }
}
