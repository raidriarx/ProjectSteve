package companion;

import java.util.*;
import net.minecraft.block.*;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.Items;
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

    private BlockPos entryPos, targetFrontier, activeBreak, pendingTorchPos;
    private int pendingTorchCount, pendingTorchTicks, torchesPlaced;
    private final Deque<BlockPos> breadcrumbs=new ArrayDeque<>();
    private final Set<BlockPos> visitedFrontiers=new HashSet<>();
    private final Set<BlockPos> rejectedTorchSpots=new HashSet<>();
    private final Deque<BlockPos> veinQueue=new ArrayDeque<>();
    private final Set<BlockPos> veinSeen=new HashSet<>();
    private int stepsDone, oreBroken, pickupTicks, aimTicks, replans, staleTicks, retreatTicks, startTick;
    private boolean retreating;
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
        return findVisibleCaveFrontier(ctx,Set.of(),pos)!=null;
    }

    public boolean canRun(SkillContext ctx) {
        return available(ctx);
    }

    public boolean isSatisfied(SkillContext ctx) {
        return retreating && breadcrumbs.isEmpty() &&
            (entryPos==null || ctx.c.player.getBlockPos().getSquaredDistance(entryPos)<=16);
    }

    public void onStart(SkillContext ctx) {
        entryPos=ctx.c.player.getBlockPos();
        targetFrontier=null; activeBreak=null; pendingTorchPos=null;
        pendingTorchCount=0; pendingTorchTicks=0; torchesPlaced=0;
        breadcrumbs.clear(); visitedFrontiers.clear(); rejectedTorchSpots.clear();
        veinQueue.clear(); veinSeen.clear();
        stepsDone=0; oreBroken=0; pickupTicks=0; aimTicks=0; replans=0; staleTicks=0; retreatTicks=0;
        retreating=false; failReason="";
        startTick=ctx.ticks;
        ctx.nav.clear();
        breadcrumbs.addLast(entryPos);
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

    private Status finishCave(SkillContext ctx,Status status,String reason) {
        if(status==Status.FAILED) failReason=reason;
        int elapsedSec=Math.max(0,(ctx.ticks-startTick)/20);
        int endY=ctx.c.player!=null?ctx.c.player.getBlockPos().getY():0;
        System.out.println("CAVE stop status="+status+" reason="+reason+
            " frontiers="+stepsDone+" ores="+oreBroken+" torches="+torchesPlaced+" endY="+endY+" sec="+elapsedSec);
        return status;
    }

    public Status tick(SkillContext ctx) {
        var p=ctx.c.player;
        var w=ctx.c.world;
        var pos=p.getBlockPos();

        // 1. Verify any just-placed torch via actual world block or light-level increase!
        if(pendingTorchPos!=null) {
            pendingTorchTicks++;
            boolean blockIsTorch=w.isChunkLoaded(pendingTorchPos) &&
                (w.getBlockState(pendingTorchPos).isOf(Blocks.TORCH) || w.getBlockState(pendingTorchPos).isOf(Blocks.WALL_TORCH));
            boolean lightRose=w.isChunkLoaded(pendingTorchPos) && w.getLightLevel(LightType.BLOCK,pendingTorchPos)>=10;
            boolean spentTorch=ctx.count(Items.TORCH)<pendingTorchCount;
            if(blockIsTorch || lightRose || spentTorch) {
                torchesPlaced++;
                pendingTorchPos=null;
                pendingTorchTicks=0;
            } else if(pendingTorchTicks>=5) {
                rejectedTorchSpots.add(pendingTorchPos);
                pendingTorchPos=null;
                pendingTorchTicks=0;
                int before=ctx.count(Items.TORCH);
                var retry=WorldSkills.MineSkill.placeVerifiedTorch(ctx,rejectedTorchSpots);
                if(retry!=null) {
                    pendingTorchPos=retry;
                    pendingTorchCount=before;
                    pendingTorchTicks=0;
                    return Status.RUNNING;
                }
            } else {
                return Status.RUNNING;
            }
        }

        // 2. Collect dropped ore items right after breaking a vein.
        if(pickupTicks>0) {
            pickupTicks++;
            var drops=w.getEntitiesByClass(ItemEntity.class,p.getBoundingBox().expand(4.5),e->e.isAlive());
            if(!drops.isEmpty() && pickupTicks<40) {
                if(drops.get(0).distanceTo(p)>0.6) Walk.moveToward(ctx.c,drops.get(0).getPos(),false);
                return Status.RUNNING;
            }
            pickupTicks=0;
        }

        // 3. Record dry safe breadcrumbs every 5 blocks of forward progress.
        if(!retreating && Walk.safe(w,pos) && w.getFluidState(pos).isEmpty() &&
           (breadcrumbs.isEmpty() || breadcrumbs.peekLast().getSquaredDistance(pos)>=25)) {
            if(breadcrumbs.size()>=48) breadcrumbs.removeFirst();
            breadcrumbs.addLast(pos);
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
            retreating=true;
            activeBreak=null;
            veinQueue.clear();
            targetFrontier=null;
            ctx.nav.clear();
            failReason=stopWhy;
        }
        if(retreating) return tickRetreat(ctx);

        // 5. Keep dark cave galleries lit BEFORE pushing deeper (reserving final 3 torches for return!).
        if(!w.isSkyVisible(pos) && w.getLightLevel(LightType.BLOCK,pos)<=5 && ctx.count(Items.TORCH)>CaveRules.RESERVE_RETURN_TORCHES) {
            int before=ctx.count(Items.TORCH);
            var placed=WorldSkills.MineSkill.placeVerifiedTorch(ctx,rejectedTorchSpots);
            if(placed!=null) {
                pendingTorchPos=placed;
                pendingTorchCount=before;
                pendingTorchTicks=0;
                ctx.label("Lighting cave gallery ("+torchesPlaced+" torches)");
                return Status.RUNNING;
            }
        }

        // 6. Mine any visible, fluid-safe exposed useful ore vein inline!
        if(activeBreak!=null || !veinQueue.isEmpty()) {
            return tickOreVein(ctx);
        }
        if(!ctx.nav.active()) {
            var ore=findVisibleExposedOre(ctx,8);
            if(ore!=null) {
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
                    retreating=true;
                    failReason="blocked_gallery";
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
            retreating=true;
            failReason="no_more_frontiers";
            return tickRetreat(ctx);
        }
        var next=findVisibleCaveFrontier(ctx,visitedFrontiers,pos);
        if(next==null) {
            markGalleryDepleted(ctx.ticks,pos);
            if(entryPos!=null) markGalleryDepleted(ctx.ticks,entryPos);
            retreating=true;
            failReason="cave_exhausted";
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
                retreating=true;
                failReason="unreachable_frontier";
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
        boolean madeProgress=stepsDone>0 || oreBroken>0 || torchesPlaced>0;
        if(++retreatTicks>320) {
            ctx.nav.clear();
            String reason=failReason.isEmpty()?"retreat_timeout":(failReason+":retreat_timeout");
            return finishCave(ctx,Status.FAILED,reason);
        }
        // Use reserved return torches if retreating through an unlit dark stretch!
        if(!w.isSkyVisible(pos) && w.getLightLevel(LightType.BLOCK,pos)<=3 && ctx.count(Items.TORCH)>0) {
            int before=ctx.count(Items.TORCH);
            var placed=WorldSkills.MineSkill.placeVerifiedTorch(ctx,rejectedTorchSpots);
            if(placed!=null) {
                pendingTorchPos=placed;
                pendingTorchCount=before;
                pendingTorchTicks=0;
                return Status.RUNNING;
            }
        }
        if(ctx.nav.active()) {
            ctx.label("Retreating along cave breadcrumbs  |  "+ctx.nav.remaining()+" steps");
            var res=ctx.nav.follow(ctx.c,true);
            if(res==Walk.Navigator.StepResult.STUCK) ctx.nav.clear();
            else return Status.RUNNING;
        }
        while(!breadcrumbs.isEmpty() && breadcrumbs.peekLast().getSquaredDistance(pos)<=12) {
            breadcrumbs.removeLast();
        }
        if(breadcrumbs.isEmpty()) {
            if(entryPos==null || pos.getSquaredDistance(entryPos)<=16) {
                if(!ctx.isTrulyUnderground()) ctx.deliberateUnderground=false;
                if(madeProgress) ctx.b.reward(25);
                return finishCave(ctx,madeProgress?Status.SUCCEEDED:Status.FAILED,failReason.isEmpty()?"explored":failReason);
            }
            boolean toEntry=ctx.nav.planWithGrid(caveGrid(w),w,pos,q->q.getSquaredDistance(entryPos)<=9,entryPos,2400,36);
            if(!toEntry) {
                String reason=failReason.isEmpty()?"retreat_unreachable":(failReason+":retreat_unreachable");
                return finishCave(ctx,Status.FAILED,reason);
            }
            return Status.RUNNING;
        }
        BlockPos crumb=breadcrumbs.removeLast();
        ctx.nav.planWithGrid(caveGrid(w),w,pos,q->q.getSquaredDistance(crumb)<=9,crumb,2000,32);
        return Status.RUNNING;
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
            if(p.getEyePos().distanceTo(activeBreak.toCenterPos())>4.2) {
                if(++replans>3 || !ctx.nav.planWithGrid(caveGrid(w),w,p.getBlockPos(),
                    q->Vec3d.ofBottomCenter(q).add(0,1.62,0).distanceTo(activeBreak.toCenterPos())<=3.8,activeBreak,1600,18)) {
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
        pickupTicks=1;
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
        double bestScore=Double.NEGATIVE_INFINITY;
        int expanded=0;
        while(!queue.isEmpty() && expanded<420) {
            var cur=queue.poll();
            expanded++;
            int distSq=(int)origin.getSquaredDistance(cur);
            if(distSq>=9 && distSq<=22*22 && !ctx.isRejected(cur) && !isGalleryDepleted(ctx.ticks,cur) &&
               !nearAny(cur,visited,16) && isNaturalCaveCell(ctx,w,cur)) {
                boolean visible=hasClearLineOfSight(w,eye,cur.toCenterPos().add(0,0.8,0),cur);
                if(visible || ctx.isTrulyUnderground()) {
                    int light=w.getLightLevel(LightType.BLOCK,cur);
                    boolean darkUnlit=light<=5;
                    boolean hasOre=hasVisibleOreNear(ctx,w,cur,4);
                    double dist=Math.sqrt(distSq);
                    double score=(hasOre?40.0:0.0)+(darkUnlit?22.0:4.0)+(visible?12.0:0.0)
                        +(cur.getY()<=origin.getY()?6.0:0.0)-Math.abs(dist-10.0)*1.1;
                    if(score>bestScore) { bestScore=score; best=cur; }
                }
            }
            for(var d:Direction.Type.HORIZONTAL) {
                var adj=cur.offset(d);
                if(Math.abs(adj.getX()-origin.getX())>22 || Math.abs(adj.getZ()-origin.getZ())>22) continue;
                for(int dy:new int[]{0,-1,1}) {
                    var next=adj.up(dy);
                    if(Math.abs(next.getY()-origin.getY())>6 || !seen.add(next)) continue;
                    if(!Walk.safe(w,next) || !w.getFluidState(next).isEmpty() || !w.getFluidState(next.down()).isEmpty()) continue;
                    if(dy==1 && !Walk.clear(w,cur.up(2))) continue;
                    if(dy==-1 && !Walk.clear(w,adj.up(1))) continue;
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

    private static boolean hasVisibleOreNear(SkillContext ctx,ClientWorld w,BlockPos center,int r) {
        for(int dx=-r;dx<=r;dx++) for(int dz=-r;dz<=r;dz++) for(int dy=-2;dy<=3;dy++) {
            var q=center.add(dx,dy,dz);
            if(!w.isChunkLoaded(q)) continue;
            var st=w.getBlockState(q);
            if(SkillContext.isOre(st) && ctx.hasSuitableToolFor(st) && SkillContext.isBlockExposed(w,q) &&
               !WorldSkills.MineSkill.hasAdjacentFluidHazard(ctx,q)) return true;
        }
        return false;
    }

    private static boolean nearAny(BlockPos q,Set<BlockPos> set,int maxDistSq) {
        for(var v:set) if(v.getSquaredDistance(q)<=maxDistSq) return true;
        return false;
    }

    private static boolean hasClearLineOfSight(ClientWorld w,Vec3d from,Vec3d to,BlockPos targetBlock) {
        var mc=net.minecraft.client.MinecraftClient.getInstance();
        if(mc==null || mc.player==null) return false;
        var hit=w.raycast(new RaycastContext(from,to,RaycastContext.ShapeType.COLLIDER,RaycastContext.FluidHandling.NONE,mc.player));
        return hit.getType()==net.minecraft.util.hit.HitResult.Type.MISS ||
            hit.getBlockPos().equals(targetBlock) ||
            hit.getBlockPos().getSquaredDistance(targetBlock)<=2;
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
