package companion;

import java.util.*;
import net.minecraft.block.*;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.item.PickaxeItem;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.util.math.*;
import net.minecraft.world.LightType;
import net.minecraft.world.RaycastContext;

/**
 * Physical natural cave exploration skill (mine:cave):
 * - Zero x-ray: discovers ONLY visible/contiguous air-connected natural cave openings and lateral gallery frontiers.
 * - Rejects structures, trees, narrow 1x2 strip-mine shafts, fluids, and unsafe fall drops.
 * - Gates entry on CaveRules (8 torches, tier>=2 pick with >=48 durability, hp>=15, hunger>=14, >=2 safe meals, >=12 nutrition).
 * - Verifies every placed torch via actual block / block-light rise, reserving final 3 torches for breadcrumb retreat.
 * - Cools down depleted galleries, enforces max excursion bounds, and extracts visible fluid-safe exposed ore veins inline.
 */
final class CaveSkill implements Skill {
    private static final Map<Long,Integer> DEPLETED_UNTIL=new HashMap<>();

    private BlockPos entryPos, targetFrontier, activeBreak, pendingTorchPos, lastRetreatPos, lastStepMetricPos;
    private int pendingTorchLightBefore, pendingTorchTicks, torchesPlaced, torchFails, darkTorchFails;
    private BlockPos lastOre;
    private int minLightObserved, darkSteps, visibleOresSpotted, oreItemsAtStart;
    private final List<BlockPos> breadcrumbs=new ArrayList<>();
    private final Set<BlockPos> visitedFrontiers=new HashSet<>();
    private final Set<BlockPos> rejectedTorchSpots=new HashSet<>();
    private final Set<BlockPos> spottedOres=new HashSet<>();
    private final Deque<BlockPos> veinQueue=new ArrayDeque<>();
    private final Set<BlockPos> veinSeen=new HashSet<>();
    private int stepsDone, oreBroken, pickupTicks, aimTicks, replans, staleTicks, retreatTicks, retreatBudget, retreatMoves, crumbFails, startTick;
    private double retreatStartDist;
    private boolean retreating,returnRequested;
    private String failReason="";

    CaveSkill() {}

    public String id() { return "mine"; }
    public String project() { return "Explore cave"; }
    public boolean worldModifying() { return true; }
    public String failureReason() { return failReason; }

    /** Best remaining durability among carried pickaxes of tier >= 2 (0 if none). */
    static int bestTier2PickDurability(SkillContext ctx) {
        if(ctx==null || ctx.c==null || ctx.c.player==null) return 0;
        int best=0;
        for(var s:ctx.c.player.getInventory().main) {
            if(s.isEmpty() || !(s.getItem() instanceof PickaxeItem)) continue;
            if(RecipeEngine.harvestTier(s)<CaveRules.MIN_PICK_TIER) continue;
            int rem=s.isDamageable()?Math.max(0,s.getMaxDamage()-s.getDamage()):250;
            if(rem>best) best=rem;
        }
        return best;
    }

    private static boolean isGalleryDepleted(int nowTick,BlockPos pos) {
        if(pos==null) return false;
        long key=CaveRules.galleryKey(pos.getX(),pos.getY(),pos.getZ());
        Integer until=DEPLETED_UNTIL.get(key);
        if(until==null) return false;
        if(nowTick>=until) { DEPLETED_UNTIL.remove(key); return false; }
        return true;
    }

    private static void markGalleryDepleted(int nowTick,BlockPos pos) {
        if(pos==null) return;
        if(DEPLETED_UNTIL.size()>64) DEPLETED_UNTIL.entrySet().removeIf(e->nowTick>=e.getValue());
        if(DEPLETED_UNTIL.size()>64) DEPLETED_UNTIL.clear();
        DEPLETED_UNTIL.put(CaveRules.galleryKey(pos.getX(),pos.getY(),pos.getZ()),nowTick+CaveRules.DEPLETED_COOLDOWN_TICKS);
    }

    /** Availability gate called by planner/SkillRunner: requires full supply preflight + a visible reachable natural cave opening/gallery. */
    static boolean available(SkillContext ctx) {
        return supplied(ctx) && findVisibleCaveFrontier(ctx,Set.of(),ctx.c.player.getBlockPos())!=null;
    }

    // Return control to the planner at an opening instead of finishing a long walk or tunneling past it.
    static boolean noticedAlongRoute(SkillContext ctx) {
        var p=ctx.c.player;
        if(!p.isOnGround() || ctx.ticks<ctx.nextGalleryNotice || !supplied(ctx)) return false;
        var next=findVisibleCaveFrontier(ctx,Set.of(),p.getBlockPos());
        if(next==null) return false;
        ctx.nextGalleryNotice=ctx.ticks+600;
        Journal.say("Discovery","I can see a dry opening at "+next.toShortString()+". I have "+ctx.count(Items.TORCH)+" torches.");
        System.out.println("CAVE opportunity pos="+p.getBlockPos().toShortString()+" opening="+next.toShortString());
        ctx.nav.clear();
        return true;
    }

    private static boolean supplied(SkillContext ctx) {
        if(ctx==null || !ctx.allowWorldModify || ctx.c==null || ctx.c.player==null || ctx.c.world==null) return false;
        var p=ctx.c.player;
        var pos=p.getBlockPos();
        if(p.isTouchingWater() || !ctx.c.world.getFluidState(pos).isEmpty()) return false;
        if(!CaveRules.canStart(
            p.getHealth(),
            p.getHungerManager().getFoodLevel(),
            ctx.count(Items.TORCH),
            ctx.bestPickaxeTier(),
            bestTier2PickDurability(ctx),
            Combat.countSafeFood(ctx.c),
            Combat.totalSafeNutrition(ctx.c),
            ctx.freeInventorySlots())) return false;
        return true;
    }

    public boolean canRun(SkillContext ctx) {
        return available(ctx);
    }

    public boolean isSatisfied(SkillContext ctx) {
        return retreating && breadcrumbs.isEmpty() &&
            (entryPos==null || ctx.c.player.getBlockPos().getSquaredDistance(entryPos)<=16);
    }

    private static int countCarriedOreDrops(SkillContext ctx) {
        if(ctx==null || ctx.c==null || ctx.c.player==null) return 0;
        int total=0;
        for(var s:ctx.c.player.getInventory().main) {
            if(s.isEmpty()) continue;
            String path=net.minecraft.registry.Registries.ITEM.getId(s.getItem()).getPath();
            if(CaveRules.oreDrop(path)) {
                total+=s.getCount();
            }
        }
        return total;
    }

    public void onStart(SkillContext ctx) {
        entryPos=ctx.c.player.getBlockPos();
        targetFrontier=null; activeBreak=null; pendingTorchPos=null; lastRetreatPos=null; lastStepMetricPos=entryPos;
        pendingTorchLightBefore=0; pendingTorchTicks=0; torchesPlaced=0; torchFails=0; darkTorchFails=0;
        minLightObserved=15; darkSteps=0; visibleOresSpotted=0;
        oreItemsAtStart=countCarriedOreDrops(ctx);
        breadcrumbs.clear(); visitedFrontiers.clear(); rejectedTorchSpots.clear(); spottedOres.clear();
        veinQueue.clear(); veinSeen.clear();
        stepsDone=0; oreBroken=0; pickupTicks=0; aimTicks=0; replans=0; staleTicks=0;
        retreatTicks=0; retreatBudget=400; retreatMoves=0; crumbFails=0; retreatStartDist=0.0;
        retreating=false; returnRequested=false; failReason="";
        startTick=ctx.ticks;
        ctx.nav.clear();
        breadcrumbs.add(entryPos);
        visitedFrontiers.add(entryPos);
        ctx.deliberateUnderground=true;
        ctx.intent(project(),"Exploring visible natural cave gallery safely with torches.");
    }

    public void onStop(SkillContext ctx) {
        ctx.c.options.attackKey.setPressed(false);
        ctx.c.options.jumpKey.setPressed(false);
        if(ctx.c.world!=null && ctx.c.player!=null && !ctx.isTrulyUnderground()) {
            ctx.deliberateUnderground=false;
        }
    }

    void requestReturn() {returnRequested=true;}

    private void beginRetreat(SkillContext ctx,BlockPos pos,String reason) {
        if(retreating) return;
        retreating=true;
        activeBreak=null;
        veinQueue.clear();
        targetFrontier=null;
        ctx.nav.clear();
        failReason=reason;
        lastRetreatPos=pos;
        retreatMoves=0;
        crumbFails=0;
        double routeDist=0.0;
        BlockPos prev=pos;
        for(int i=breadcrumbs.size()-1;i>=0;i--) {
            BlockPos c=breadcrumbs.get(i);
            routeDist+=Math.sqrt(prev.getSquaredDistance(c));
            prev=c;
        }
        retreatStartDist=entryPos==null?routeDist:Math.max(routeDist,Math.sqrt(pos.getSquaredDistance(entryPos)));
        retreatBudget=CaveRules.retreatBudgetTicks(retreatStartDist,breadcrumbs.size());
    }

    private Status finishCave(SkillContext ctx,Status status,String reason) {
        if(status==Status.FAILED) failReason=reason;
        int elapsedSec=Math.max(0,(ctx.ticks-startTick)/20);
        BlockPos endPos=ctx.c.player!=null?ctx.c.player.getBlockPos():null;
        int endY=endPos!=null?endPos.getY():0;
        int endDist=(endPos!=null && entryPos!=null)?(int)Math.round(Math.sqrt(endPos.getSquaredDistance(entryPos))):0;
        int oresGained=Math.max(0,countCarriedOreDrops(ctx)-oreItemsAtStart);
        System.out.println("CAVE stop status="+status+" reason="+reason+
            " frontiers="+stepsDone+" oresBroken="+oreBroken+" oresGained="+oresGained+" visibleOres="+visibleOresSpotted+
            " torches="+torchesPlaced+" torchFails="+torchFails+" minLight="+minLightObserved+" darkSteps="+darkSteps+
            " retreatMoves="+retreatMoves+" startDist="+Math.round(retreatStartDist)+" endDist="+endDist+
            " budget="+retreatBudget+" endY="+endY+" sec="+elapsedSec);
        return status;
    }

    public Status tick(SkillContext ctx) {
        var p=ctx.c.player;
        var w=ctx.c.world;
        var pos=p.getBlockPos();
        int curBlockLight=w.getLightLevel(LightType.BLOCK,pos);
        if(!w.isSkyVisible(pos)) {
            minLightObserved=Math.min(minLightObserved,curBlockLight);
            if(lastStepMetricPos==null || !pos.equals(lastStepMetricPos)) {
                lastStepMetricPos=pos;
                if(curBlockLight<=5) darkSteps++;
            }
            if(curBlockLight>5) darkTorchFails=0;
        }

        // 1. Verify any just-placed torch strictly via actual world block OR real light rise vs before (never spentTorch alone!).
        if(pendingTorchPos!=null) {
            pendingTorchTicks++;
            boolean blockIsTorch=w.isChunkLoaded(pendingTorchPos) &&
                (w.getBlockState(pendingTorchPos).isOf(Blocks.TORCH) || w.getBlockState(pendingTorchPos).isOf(Blocks.WALL_TORCH));
            int lightAfter=w.isChunkLoaded(pendingTorchPos)?w.getLightLevel(LightType.BLOCK,pendingTorchPos):0;
            if(CaveRules.torchPlacementVerified(blockIsTorch,pendingTorchLightBefore,lightAfter)) {
                torchesPlaced++;
                darkTorchFails=0;
                pendingTorchPos=null;
                pendingTorchTicks=0;
            } else if(pendingTorchTicks>=6) {
                rejectedTorchSpots.add(pendingTorchPos);
                torchFails++;
                if(!w.isSkyVisible(pos) && curBlockLight<=5) darkTorchFails++;
                pendingTorchPos=null;
                pendingTorchTicks=0;
                if(!retreating && darkTorchFails>=3) {
                    beginRetreat(ctx,pos,"dark_unlightable");
                    return tickRetreat(ctx);
                }
            } else {
                return Status.RUNNING;
            }
        }

        // 3. Record actual traversed dry safe breadcrumbs every 4 blocks (collapsing loops back to earlier crumbs!).
        if(!retreating && Walk.safe(w,pos) && w.getFluidState(pos).isEmpty()) {
            int earlierLoop=-1;
            for(int i=0;i<breadcrumbs.size()-1;i++) {
                if(breadcrumbs.get(i).getSquaredDistance(pos)<=12) { earlierLoop=i; break; }
            }
            if(earlierLoop>=0) {
                while(breadcrumbs.size()>earlierLoop+1) breadcrumbs.remove(breadcrumbs.size()-1);
            } else if(breadcrumbs.isEmpty() || breadcrumbs.get(breadcrumbs.size()-1).getSquaredDistance(pos)>=16) {
                if(breadcrumbs.size()>=48) breadcrumbs.remove(1); // preserve entryPos at index 0!
                breadcrumbs.add(pos);
            }
        }

        // 4. Retreat check on danger, return torch reserve (<=3), worn pickaxe, hunger, full bag, or excursion bounds.
        ctx.dropExcessBulkIfFull(2);
        double distFromEntry=entryPos==null?0.0:Math.sqrt(pos.getSquaredDistance(entryPos));
        String stopWhy=CaveRules.retreatReason(
            p.getHealth(),
            p.getHungerManager().getFoodLevel(),
            ctx.count(Items.TORCH),
            ctx.bestPickaxeTier(),
            bestTier2PickDurability(ctx),
            ctx.freeInventorySlots(),
            stepsDone,
            distFromEntry,
            ctx.ticks-startTick);
        if(!retreating && !stopWhy.isEmpty()) {
            beginRetreat(ctx,pos,stopWhy);
        }
        if(returnRequested && !retreating && pickupTicks==0 && activeBreak==null)
            beginRetreat(ctx,pos,"change_of_plan");
        if(retreating) return tickRetreat(ctx);

        // 5. Keep dark cave galleries lit BEFORE pushing deeper (aligned maxBlockLight=7; retreat if truly dark & unlightable!).
        if(!w.isSkyVisible(pos) && curBlockLight<=7 && ctx.count(Items.TORCH)>CaveRules.RESERVE_RETURN_TORCHES &&
           !CaveRules.torchCooldownActive(ctx.ticks,ctx.lastTorchPlaceTick,null)) {
            int lightBefore=curBlockLight;
            var placed=WorldSkills.MineSkill.placeVerifiedTorch(ctx,rejectedTorchSpots,7);
            if(placed!=null) {
                pendingTorchPos=placed;
                pendingTorchLightBefore=w.isChunkLoaded(placed)?w.getLightLevel(LightType.BLOCK,placed):lightBefore;
                pendingTorchTicks=0;
                ctx.label("Lighting cave gallery ("+torchesPlaced+" torches)");
                return Status.RUNNING;
            } else if(curBlockLight<=5 && !WorldSkills.MineSkill.hasNearbyTorch(w,pos,3)) {
                torchFails++;
                if(++darkTorchFails>=3) {
                    beginRetreat(ctx,pos,"dark_unlightable");
                    return tickRetreat(ctx);
                }
            }
        }

        // Give server drops time to appear even when the vein queue became empty.
        if(pickupTicks>0 && collectOre(ctx)) return Status.RUNNING;

        // 6. Mine any visible, fluid-safe exposed useful ore vein inline (including spotting ore mid-walk!).
        if(activeBreak!=null || !veinQueue.isEmpty()) {
            return tickOreVein(ctx);
        }
        if(!ctx.nav.active() || ctx.ticks%10==0) {
            var ore=findVisibleExposedOre(ctx,12);
            if(ore!=null) {
                if(spottedOres.add(ore)) visibleOresSpotted++;
                ctx.nav.clear();
                seedVisibleVein(ctx,ore);
                if(!veinQueue.isEmpty()) return tickOreVein(ctx);
            }
        }

        // 7. Follow safe cave path toward the current visible gallery frontier.
        if(ctx.nav.active()) {
            ctx.label("Exploring cave gallery  |  "+ctx.nav.remaining()+" steps");
            var res=ctx.nav.follow(ctx.c,false);
            if(res==Walk.Navigator.StepResult.STUCK) {
                ctx.nav.clear();
                if(targetFrontier!=null) { visitedFrontiers.add(targetFrontier); ctx.reject(targetFrontier); }
                targetFrontier=null;
                if(++replans>4) {
                    markGalleryDepleted(ctx.ticks,pos);
                    beginRetreat(ctx,pos,"blocked_gallery");
                    return tickRetreat(ctx);
                }
            } else if(res==Walk.Navigator.StepResult.ARRIVED) {
                if(targetFrontier!=null) visitedFrontiers.add(targetFrontier);
                visitedFrontiers.add(pos);
                targetFrontier=null;
                stepsDone++;
                staleTicks=0;
                replans=0;
            }
            return Status.RUNNING;
        }

        // 8. Pick next visible contiguous natural cave frontier (zero x-ray!).
        if(++staleTicks>180) {
            markGalleryDepleted(ctx.ticks,pos);
            beginRetreat(ctx,pos,"no_more_frontiers");
            return tickRetreat(ctx);
        }
        var next=findVisibleCaveFrontier(ctx,visitedFrontiers,pos);
        if(next==null) {
            markGalleryDepleted(ctx.ticks,pos);
            if(entryPos!=null) markGalleryDepleted(ctx.ticks,entryPos);
            beginRetreat(ctx,pos,"cave_exhausted");
            return tickRetreat(ctx);
        }
        targetFrontier=next;
        boolean planned=ctx.nav.planWithGrid(caveGrid(w),w,pos,q->q.getSquaredDistance(next)<=4,next,2200,28);
        if(!planned) {
            visitedFrontiers.add(next);
            ctx.reject(next);
            targetFrontier=null;
            if(++replans>4) {
                markGalleryDepleted(ctx.ticks,pos);
                beginRetreat(ctx,pos,"unreachable_frontier");
                return tickRetreat(ctx);
            }
            return Status.RUNNING;
        }
        return Status.RUNNING;
    }

    private Status tickRetreat(SkillContext ctx) {
        var p=ctx.c.player;
        var w=ctx.c.world;
        var pos=p.getBlockPos();
        if(lastRetreatPos==null) lastRetreatPos=pos;
        else if(!pos.equals(lastRetreatPos)) {
            retreatMoves+=(int)Math.max(1,Math.round(Math.sqrt(pos.getSquaredDistance(lastRetreatPos))));
            lastRetreatPos=pos;
        }
        boolean madeProgress=stepsDone>0 || oreBroken>0 || torchesPlaced>0;
        if(++retreatTicks>retreatBudget) {
            ctx.nav.clear();
            String reason=failReason.isEmpty()?"retreat_timeout":(failReason+":retreat_timeout");
            return finishCave(ctx,Status.FAILED,reason);
        }
        // Use reserved return torches if retreating through an unlit dark stretch!
        if(!w.isSkyVisible(pos) && w.getLightLevel(LightType.BLOCK,pos)<=3 && ctx.count(Items.TORCH)>0 &&
           !CaveRules.torchCooldownActive(ctx.ticks,ctx.lastTorchPlaceTick,null)) {
            var placed=WorldSkills.MineSkill.placeVerifiedTorch(ctx,rejectedTorchSpots,5);
            if(placed!=null) {
                pendingTorchPos=placed;
                pendingTorchLightBefore=w.isChunkLoaded(placed)?w.getLightLevel(LightType.BLOCK,placed):0;
                pendingTorchTicks=0;
                return Status.RUNNING;
            }
        }
        // Pop breadcrumbs ONLY once physically reached (never drop a crumb before arriving!).
        while(!breadcrumbs.isEmpty() && breadcrumbs.get(breadcrumbs.size()-1).getSquaredDistance(pos)<=12) {
            breadcrumbs.remove(breadcrumbs.size()-1);
            crumbFails=0;
        }
        if(entryPos!=null && pos.getSquaredDistance(entryPos)<=16) {
            breadcrumbs.clear();
            ctx.nav.clear();
            if(!ctx.isTrulyUnderground()) ctx.deliberateUnderground=false;
            int oresGained=Math.max(0,countCarriedOreDrops(ctx)-oreItemsAtStart);
            boolean realProgress=oresGained>0 || torchesPlaced>0 || stepsDone>0;
            if(realProgress) ctx.b.reward(25);
            return finishCave(ctx,realProgress?Status.SUCCEEDED:Status.FAILED,failReason.isEmpty()?"explored":failReason);
        }
        if(ctx.nav.active()) {
            ctx.label("Retreating along cave breadcrumbs  |  "+ctx.nav.remaining()+" steps");
            var res=ctx.nav.follow(ctx.c,true);
            if(res==Walk.Navigator.StepResult.STUCK) { ctx.nav.clear(); crumbFails++; }
            else return Status.RUNNING;
        }
        if(breadcrumbs.isEmpty()) {
            boolean toEntry=ctx.nav.planWithGrid(caveGrid(w),w,pos,q->q.getSquaredDistance(entryPos)<=9,entryPos,2600,40);
            if(!toEntry) {
                String reason=failReason.isEmpty()?"retreat_unreachable":(failReason+":retreat_unreachable");
                return finishCave(ctx,Status.FAILED,reason);
            }
            return Status.RUNNING;
        }
        BlockPos crumb=breadcrumbs.get(breadcrumbs.size()-1);
        boolean planned=ctx.nav.planWithGrid(caveGrid(w),w,pos,q->q.getSquaredDistance(crumb)<=9,crumb,2200,34);
        if(!planned || crumbFails>=2) {
            // Only skip an unreached crumb if planning to it actually failed — try next earlier crumb!
            breadcrumbs.remove(breadcrumbs.size()-1);
            crumbFails=0;
        }
        return Status.RUNNING;
    }

    private boolean collectOre(SkillContext ctx) {
        if(collectOre(ctx,lastOre,pickupTicks++)) return true;
        pickupTicks=0;
        return false;
    }

    static boolean collectOre(SkillContext ctx,BlockPos lastOre,int age) {
        var p=ctx.c.player;
        var w=ctx.c.world;
        var target=w.getEntitiesByClass(ItemEntity.class,new Box(lastOre).expand(2.5),
            e->e.isAlive() && e.squaredDistanceTo(p)<=36 &&
                CaveRules.oreDrop(net.minecraft.registry.Registries.ITEM.getId(e.getStack().getItem()).getPath()))
            .stream().min(Comparator.comparingDouble(e->e.squaredDistanceTo(p))).orElse(null);
        if(!CaveRules.awaitDrop(age,target!=null)) {
            ctx.nav.clear();
            return false;
        }
        ctx.label("Collecting ore");
        if(target!=null && ctx.freeInventorySlots()==0) {
            var drop=target.getStack();
            boolean fits=p.getInventory().main.stream().anyMatch(s->s.getCount()<s.getMaxCount() &&
                ItemStack.areItemsAndComponentsEqual(s,drop));
            if(!fits) ctx.dropExcessBulkIfFull(1);
        }
        if(target==null || target.squaredDistanceTo(p)<0.81) return true;
        // Keep the same reversible footing constraints as exploration. Never run blindly at a drop.
        if(!ctx.nav.active()) {
            var drop=target.getPos();
            boolean path=ctx.nav.planWithGrid(caveGrid(w),w,p.getBlockPos(),
                q->Vec3d.ofBottomCenter(q).squaredDistanceTo(drop)<=1.44,target.getBlockPos(),300,8);
            if(!path || ctx.nav.route.isEmpty() ||
                Vec3d.ofBottomCenter(ctx.nav.route.peekLast()).squaredDistanceTo(drop)>1.44) {
                ctx.nav.clear();
                return false;
            }
        }
        if(ctx.nav.follow(ctx.c,false)==Walk.Navigator.StepResult.STUCK) {
            ctx.nav.clear();
            return false;
        }
        return true;
    }

    private Status tickOreVein(SkillContext ctx) {
        var p=ctx.c.player;
        var w=ctx.c.world;
        if(ctx.nav.active()) {
            ctx.label("Moving to cave ore vein  |  "+ctx.nav.remaining()+" steps");
            if(ctx.nav.follow(ctx.c,false)==Walk.Navigator.StepResult.STUCK && ++replans>3) {
                ctx.nav.clear(); activeBreak=null; veinQueue.clear();
            }
            return Status.RUNNING;
        }
        if(activeBreak!=null) {
            var st=w.getBlockState(activeBreak);
            if(st.isAir() || st.isReplaceable()) {
                oreBroken++;
                lastOre=activeBreak;
                pickupTicks=1;
                activeBreak=null;
                aimTicks=0;
                replans=0;
                staleTicks=0;
                return Status.RUNNING;
            }
            if(WorldSkills.MineSkill.hasAdjacentFluidHazard(ctx,activeBreak) || !ctx.hasSuitableToolFor(st)) {
                activeBreak=null;
                return Status.RUNNING;
            }
            if(p.getEyePos().distanceTo(activeBreak.toCenterPos())>4.2 ||
               !hasClearLineOfSight(w,p.getEyePos(),activeBreak.toCenterPos(),activeBreak)) {
                if(++replans>3 || !ctx.nav.planWithGrid(caveGrid(w),w,p.getBlockPos(),
                    q->Vec3d.ofBottomCenter(q).add(0,1.62,0).distanceTo(activeBreak.toCenterPos())<=3.8 &&
                        hasClearLineOfSight(w,Vec3d.ofBottomCenter(q).add(0,1.62,0),activeBreak.toCenterPos(),activeBreak),
                    activeBreak,1600,18)) {
                    ctx.reject(activeBreak);
                    activeBreak=null;
                }
                return Status.RUNNING;
            }
            ctx.selectBestToolFor(st);
            if(st.isToolRequired() && !p.getMainHandStack().isSuitableFor(st)) return Status.RUNNING;
            ctx.label("Mining cave ore ("+oreBroken+")");
            Walk.face(ctx.c,activeBreak.toCenterPos());
            var hit=ctx.eyeRaycast(activeBreak);
            if(hit!=null && (hit.getBlockPos().equals(activeBreak) || w.getBlockState(hit.getBlockPos()).isReplaceable())) {
                ctx.mineBlock(hit.getBlockPos(),hit.getSide());
                aimTicks=0;
                return Status.RUNNING;
            }
            if(++aimTicks>24) {
                ctx.reject(activeBreak);
                activeBreak=null;
                aimTicks=0;
            }
            return Status.RUNNING;
        }
        while(!veinQueue.isEmpty()) {
            var next=veinQueue.poll();
            var st=w.getBlockState(next);
            if(!st.isAir() && !WorldSkills.MineSkill.hasAdjacentFluidHazard(ctx,next) && ctx.hasSuitableToolFor(st)) {
                activeBreak=next;
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private void seedVisibleVein(SkillContext ctx,BlockPos start) {
        var w=ctx.c.world;
        String kind=SkillContext.classifyResource(w.getBlockState(start));
        if(kind==null) return;
        veinSeen.clear();
        var bfs=new ArrayDeque<BlockPos>();
        bfs.add(start);
        veinSeen.add(start);
        while(!bfs.isEmpty() && veinQueue.size()<12) {
            var cur=bfs.poll();
            veinQueue.add(cur);
            for(var d:Direction.values()) {
                var nb=cur.offset(d);
                if(veinSeen.contains(nb) || !w.isChunkLoaded(nb)) continue;
                var st=w.getBlockState(nb);
                if(kind.equals(SkillContext.classifyResource(st)) && ctx.hasSuitableToolFor(st) &&
                   hasClearLineOfSight(w,ctx.c.player.getEyePos(),nb.toCenterPos(),nb) &&
                   !WorldSkills.MineSkill.hasAdjacentFluidHazard(ctx,nb)) {
                    veinSeen.add(nb);
                    bfs.add(nb);
                }
            }
        }
    }

    private static BlockPos findVisibleExposedOre(SkillContext ctx,int radius) {
        var p=ctx.c.player;
        var w=ctx.c.world;
        var eye=p.getEyePos();
        return ctx.findNearestBlockPos((q,st)->{
            if(!SkillContext.isOre(st)) return false;
            String kind=SkillContext.classifyResource(st);
            return !ctx.isResourceSaturated(kind)
                && RecipeEngine.isUsefulOreResource(ctx.c,kind)
                && ctx.hasSuitableToolFor(st)
                && SkillContext.isBlockExposed(w,q)
                && !WorldSkills.MineSkill.hasAdjacentFluidHazard(ctx,q)
                && hasClearLineOfSight(w,eye,q.toCenterPos(),q);
        },radius);
    }

    /**
     * Zero-x-ray BFS over contiguous open air cells from player's position to find a visible, walkable,
     * dry natural cave opening or lateral gallery frontier (never sees through solid rock!).
     */
    static BlockPos findVisibleCaveFrontier(SkillContext ctx,Set<BlockPos> visited,BlockPos origin) {
        var w=ctx.c.world;
        var p=ctx.c.player;
        if(w==null || p==null || origin==null) return null;
        var eye=p.getEyePos();
        var queue=new ArrayDeque<BlockPos>();
        var seen=new HashSet<BlockPos>();
        BlockPos start=Walk.resolveStart(w,origin);
        queue.add(start);
        seen.add(start);

        BlockPos best=null;
        var ore=findVisibleExposedOre(ctx,12);
        double bestScore=Double.NEGATIVE_INFINITY;
        int expanded=0;
        while(!queue.isEmpty() && expanded<420) {
            var cur=queue.poll();
            expanded++;
            int distSq=(int)origin.getSquaredDistance(cur);
            if(distSq>=9 && distSq<=22*22 && !ctx.isRejected(cur) && !isGalleryDepleted(ctx.ticks,cur) &&
               !nearAny(cur,visited,16) && isNaturalCaveCell(ctx,w,cur)) {
                boolean visible=hasClearLineOfSight(w,eye,cur.toCenterPos().add(0,0.8,0),cur.up());
                if(visible) {
                    int light=w.getLightLevel(LightType.BLOCK,cur);
                    boolean darkUnlit=light<=7;
                    boolean hasOre=ore!=null && cur.getSquaredDistance(ore)<=25;
                    boolean unlitOrFresh=darkUnlit || hasOre || !WorldSkills.MineSkill.hasNearbyTorch(w,cur,6);
                    // Skip already-lit tunnels with no exposed ore so mine:cave explores genuine new terrain & resources!
                    // An already lit walkway can lead to new ground. Expand it without selecting it.
                    double dist=Math.sqrt(distSq);
                    double yBias=cur.getY()<=origin.getY()?8.0:(cur.getY()>origin.getY()+2?-14.0:0.0);
                    double score=(hasOre?48.0:0.0)+(darkUnlit?24.0:4.0)+(visible?12.0:0.0)
                        +yBias-Math.abs(dist-10.0)*1.1;
                    if(unlitOrFresh && score>bestScore) { bestScore=score; best=cur; }
                }
            }
            for(var d:Direction.Type.HORIZONTAL) {
                var adj=cur.offset(d);
                if(Math.abs(adj.getX()-origin.getX())>22 || Math.abs(adj.getZ()-origin.getZ())>22) continue;
                for(int dy:new int[]{0,-1,1}) {
                    var next=adj.up(dy);
                    if(Math.abs(next.getY()-origin.getY())>6 || seen.contains(next)) continue;
                    if(!Walk.safe(w,next) || !w.getFluidState(next).isEmpty() || !w.getFluidState(next.down()).isEmpty()) continue;
                    if(dy==1 && !Walk.clear(w,cur.up(2))) continue;
                    if(dy==-1 && !Walk.clear(w,adj.up(1))) continue;
                    seen.add(next);
                    queue.add(next);
                    break;
                }
            }
        }
        return best;
    }

    /** True when q is a dry, safe, rock-roofed natural cave opening/gallery (never a tree, house, or narrow 1x2 strip tunnel). */
    private static boolean isNaturalCaveCell(SkillContext ctx,ClientWorld w,BlockPos q) {
        if(!Walk.safe(w,q) || !w.getFluidState(q).isEmpty() || !w.getFluidState(q.down()).isEmpty()) return false;
        if(ctx.isProtected(q) || hasCliffDropHazard(w,q)) return false;
        if(w.isSkyVisible(q)) return false;
        boolean foundNaturalRoof=false;
        for(int dy=2;dy<=14;dy++) {
            var up=q.up(dy);
            if(!w.isChunkLoaded(up)) break;
            var st=w.getBlockState(up);
            if(st.isAir() || st.isReplaceable()) continue;
            var blk=st.getBlock();
            if(st.isIn(BlockTags.LEAVES) || st.isIn(BlockTags.LOGS) || st.isIn(BlockTags.PLANKS) ||
               blk instanceof StairsBlock || blk instanceof SlabBlock || blk instanceof FenceBlock ||
               blk instanceof WallBlock || SkillContext.isStationBlock(st)) return false;
            foundNaturalRoof=st.isIn(BlockTags.BASE_STONE_OVERWORLD) || st.isIn(BlockTags.DIRT) ||
                st.isOf(Blocks.STONE) || st.isOf(Blocks.DEEPSLATE) || st.isOf(Blocks.TUFF) ||
                st.isOf(Blocks.ANDESITE) || st.isOf(Blocks.DIORITE) || st.isOf(Blocks.GRANITE) ||
                st.isOf(Blocks.GRAVEL) || st.isOf(Blocks.SANDSTONE) || st.isOf(Blocks.DRIPSTONE_BLOCK) ||
                SkillContext.isOre(st);
            break;
        }
        if(!foundNaturalRoof) return false;
        boolean openN=Walk.clear(w,q.north()) && Walk.clear(w,q.north().up());
        boolean openS=Walk.clear(w,q.south()) && Walk.clear(w,q.south().up());
        boolean openE=Walk.clear(w,q.east()) && Walk.clear(w,q.east().up());
        boolean openW=Walk.clear(w,q.west()) && Walk.clear(w,q.west().up());
        int headroom=0;
        for(int dy=0;dy<4;dy++) {
            if(Walk.clear(w,q.up(dy))) headroom++;
            else break;
        }
        return CaveRules.hasNaturalCaveGeometry(openN,openS,openE,openW,headroom);
    }

    private static boolean hasCliffDropHazard(ClientWorld w,BlockPos q) {
        for(var d:Direction.Type.HORIZONTAL) {
            var nb=q.offset(d);
            if(!w.isChunkLoaded(nb)) return true;
            var st=w.getBlockState(nb);
            if(Walk.hazard(st) || !st.getFluidState().isEmpty()) return true;
            var below=nb.down();
            if(Walk.hazard(w.getBlockState(below)) || !w.getFluidState(below).isEmpty()) return true;
        }
        return false;
    }

    private static boolean nearAny(BlockPos q,Set<BlockPos> set,int maxDistSq) {
        for(var v:set) if(v.getSquaredDistance(q)<=maxDistSq) return true;
        return false;
    }

    static boolean hasClearLineOfSight(ClientWorld w,Vec3d from,Vec3d to,BlockPos targetBlock) {
        var mc=net.minecraft.client.MinecraftClient.getInstance();
        if(mc==null || mc.player==null) return false;
        var hit=w.raycast(new RaycastContext(from,to,RaycastContext.ShapeType.COLLIDER,RaycastContext.FluidHandling.NONE,mc.player));
        return hit.getType()==net.minecraft.util.hit.HitResult.Type.MISS ||
            hit.getBlockPos().equals(targetBlock);
    }

    /** Strict dry cave A* grid that avoids fluids, hazards, and sheer 3+ block drops. */
    private static AStar.Grid caveGrid(ClientWorld w) {
        var base=Walk.worldGrid(w,false);
        return new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) {
                var p=new BlockPos(x,y,z);
                return base.isSafe(x,y,z) && w.getFluidState(p).isEmpty() && w.getFluidState(p.down()).isEmpty();
            }
            public boolean canLand(int x,int y,int z) { return base.canLand(x,y,z); }
            public boolean isClear(int x,int y,int z) { return base.isClear(x,y,z); }
            public boolean allowDrop2() { return false; } // Every cave move must be physically reversible (no one-way 2-block drops)!
            public double penalty(int x,int y,int z) {
                double pen=base.penalty(x,y,z);
                for(int i=0;i<4;i++) {
                    var adj=new BlockPos(x+AStar.DX[i],y-1,z+AStar.DZ[i]);
                    if(!w.isChunkLoaded(adj)) { pen+=12.0; continue; }
                    if(!w.getFluidState(adj).isEmpty() || Walk.hazard(w.getBlockState(adj))) pen+=18.0;
                    else if(w.getBlockState(adj).getCollisionShape(w,adj).isEmpty() &&
                            w.getBlockState(adj.down()).getCollisionShape(w,adj.down()).isEmpty() &&
                            w.getBlockState(adj.down(2)).getCollisionShape(w,adj.down(2)).isEmpty()) {
                        pen+=10.0; // Hug safe dry gallery ledges away from deep drops!
                    }
                }
                return pen;
            }
        };
    }
}
