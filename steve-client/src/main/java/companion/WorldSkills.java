package companion;

import java.util.*;
import net.minecraft.block.*;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.item.*;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.*;
import net.minecraft.world.LightType;

/**
 * Universal Minecraft world-mastery primitives (zero hard-coded item quests!):
 * - MineSkill: safe staircase descent, horizontal branch drift, connected ore vein mining, and surface return
 *   with fluid/lava/gravity safety checks and auto-torch lighting.
 * - FarmSkill: seed gathering, water-adjacent HoeItem tilling, universal CropBlock planting & mature harvesting.
 * - BreedSkill: universal AnimalEntity.isBreedingItem() husbandry with client-side cooldown tracking.
 * - StoreSkill: universal ChestBlock/Barrel storage deposit & withdraw via GenericContainerScreen.
 */
final class WorldSkills {

    // -------------------------------------------------------------------------
    // 1. Universal Underground Mining: mine("descend" | "branch" | "vein" | "surface")
    // -------------------------------------------------------------------------
    static final class MineSkill implements Skill {
        private final String mode;
        private final boolean shallowStone;
        private Direction heading=Direction.NORTH;
        private int stepsDone, maxSteps, aimTicks, settleTicks, replans, bestY, staleTicks, startY, startTick;
        private boolean surfaceDigFallback, walledOpenPit, inlineVein, relocatedFromProtected;
        private BlockPos activeBreak, lastStepPos, dryStartTarget;
        private final Deque<BlockPos> veinQueue=new ArrayDeque<>();
        private final Set<BlockPos> veinSeen=new HashSet<>();
        private int pickupTicks;
        private String failReason="";

        MineSkill(String mode) {
            String m=Objects.toString(mode,"branch").toLowerCase(Locale.ROOT).strip();
            this.shallowStone="stone".equals(m);
            this.mode=this.shallowStone?"descend":(m.isEmpty()?"branch":m);
        }

        public String id() { return "mine"; }
        public String project() { return "Mine ("+mode+")"; }
        public boolean worldModifying() { return true; }
        public String failureReason() { return failReason; }
        boolean isMiningOreVein() { return "vein".equals(mode) || inlineVein; }

        private Status finishMine(SkillContext ctx,Status status,String reason) {
            if(status==Status.FAILED) failReason=reason;
            int endY=ctx.c.player!=null?ctx.c.player.getBlockPos().getY():startY;
            int elapsedSec=Math.max(0,(ctx.ticks-startTick)/20);
            int tier=ctx.bestPickaxeTier();
            System.out.println("MINE stop mode="+mode+" status="+status+" reason="+reason+
                " startY="+startY+" minY="+bestY+" endY="+endY+" steps="+stepsDone+" sec="+elapsedSec+" pickTier="+tier);
            return status;
        }

        /** True when pos has no nearby fluid/lava, is outside protected home/build/station bounds (>=5m from stations), and has a diggable staircase envelope. */
        static boolean isDryInlandStart(SkillContext ctx,BlockPos pos) {
            return isDryInlandStart(ctx,pos,7);
        }

        static boolean isDryInlandStart(SkillContext ctx,BlockPos pos,int fluidRadius) {
            var w=ctx.c.world;
            if(w==null || pos==null || ctx.isRejected(pos)) return false;
            if(ctx.isProtected(pos) || ctx.isProtected(pos.down())) return false;
            boolean hasOpenDir=false;
            for(var d:Direction.Type.HORIZONTAL) {
                boolean dirClear=true;
                for(int step=1;step<=2 && dirClear;step++) {
                    var base=pos.offset(d,step);
                    for(int dy=-2;dy<=2;dy++) {
                        if(ctx.isProtected(base.up(dy))) { dirClear=false; break; }
                    }
                }
                if(dirClear) { hasOpenDir=true; break; }
            }
            if(!hasOpenDir) return false;
            int r2=fluidRadius*fluidRadius;
            for(int dx=-fluidRadius;dx<=fluidRadius;dx++) {
                for(int dz=-fluidRadius;dz<=fluidRadius;dz++) {
                    if(dx*dx+dz*dz>r2) continue;
                    for(int dy=-3;dy<=2;dy++) {
                        var q=pos.add(dx,dy,dz);
                        if(!w.isChunkLoaded(q)) continue;
                        var st=w.getBlockState(q);
                        if(!st.getFluidState().isEmpty() || st.isOf(Blocks.LAVA) || st.isOf(Blocks.MAGMA_BLOCK)) return false;
                        if(Math.abs(dx)<=5 && Math.abs(dz)<=5 && Math.abs(dy)<=2 && SkillContext.isStationBlock(st)) return false;
                    }
                }
            }
            return true;
        }

        /** Finds a dry inland starting spot (reusing dry remembered mineEntrance first, else nearest dry solid hill within 48m). */
        static BlockPos findDryMineSpot(SkillContext ctx,BlockPos origin) {
            return findDryMineSpot(ctx,origin,7);
        }

        static BlockPos findDryMineSpot(SkillContext ctx,BlockPos origin,int fluidRadius) {
            var w=ctx.c.world;
            if(w==null) return null;
            if(ctx.mineEntrance!=null && origin.getSquaredDistance(ctx.mineEntrance)<=64*64 &&
               w.isChunkLoaded(ctx.mineEntrance) && isDryInlandStart(ctx,ctx.mineEntrance,fluidRadius)) {
                return ctx.mineEntrance;
            }
            BlockPos best=null;
            double bestScore=Double.POSITIVE_INFINITY;
            for(int dx=-48;dx<=48;dx+=3) {
                for(int dz=-48;dz<=48;dz+=3) {
                    int d2=dx*dx+dz*dz;
                    if(d2>48*48) continue;
                    int x=origin.getX()+dx, z=origin.getZ()+dz;
                    if(!w.isChunkLoaded(new BlockPos(x,origin.getY(),z))) continue;
                    int topY=w.getTopY(net.minecraft.world.Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,x,z);
                    if(topY<64 || Math.abs(topY-origin.getY())>18) continue;
                    var q=new BlockPos(x,topY,z);
                    if(!Walk.safe(w,q) || w.getBlockState(q.down()).isIn(BlockTags.LEAVES)) continue;
                    if(!isDryInlandStart(ctx,q,fluidRadius)) continue;
                    double score=Math.sqrt(d2)-(topY-64)*1.5;
                    if(score<bestScore) { bestScore=score; best=q; }
                }
            }
            return best;
        }

        /** Scores all 4 cardinal directions for fluid hazards / protected stations / voids ahead and picks the driest heading. */
        static Direction pickDryHeading(SkillContext ctx,BlockPos pos,Direction preferred) {
            var w=ctx.c.world;
            Direction best=preferred.getAxis()==Direction.Axis.Y?Direction.NORTH:preferred;
            int bestScore=Integer.MIN_VALUE;
            for(var d:Direction.Type.HORIZONTAL) {
                int score=d==preferred?4:0;
                for(int step=1;step<=10;step++) {
                    var ahead=pos.offset(d,step).down(Math.min(step,5));
                    if(!w.isChunkLoaded(ahead)) { score-=20; break; }
                    boolean wet=false;
                    for(int dy=-1;dy<=2;dy++) {
                        var st=w.getBlockState(ahead.up(dy));
                        if(!st.getFluidState().isEmpty() || st.isOf(Blocks.LAVA) || st.isOf(Blocks.MAGMA_BLOCK)) { wet=true; break; }
                    }
                    if(wet) { score-=35*(11-step); break; }
                    if(ctx.isProtected(pos.offset(d,step))) score-=25;
                    score+=3;
                }
                if(score>bestScore) { bestScore=score; best=d; }
            }
            return best;
        }

        public boolean canRun(SkillContext ctx) {
            if(!ctx.allowWorldModify) return false;
            if("surface".equals(mode)) {
                return ctx.isTrulyUnderground() || (ctx.c.player.getBlockY()<56 && !Skills.EscapeSkill.onOpenSurface(ctx.c.world,ctx.c.player.getBlockPos()));
            }
            int pickTier=ctx.bestPickaxeTier();
            if(pickTier<=0) return false;
            if("vein".equals(mode)) return findNearbyOre(ctx,12)!=null;
            if("branch".equals(mode)) return pickTier>=2;
            if("descend".equals(mode)) return shallowStone?(ctx.count(Items.COBBLESTONE)<12):(pickTier>=2 || ctx.count(Items.COBBLESTONE)<12);
            return true;
        }

        public boolean isSatisfied(SkillContext ctx) {
            if("surface".equals(mode)) return Skills.EscapeSkill.onOpenSurface(ctx.c.world,ctx.c.player.getBlockPos());
            if("vein".equals(mode)) return veinQueue.isEmpty() && activeBreak==null && pickupTicks>12;
            // Shallow stone quarry completes as soon as enough cobblestone is gathered for pickaxe + furnace!
            if("descend".equals(mode) && (shallowStone || ctx.bestPickaxeTier()<2) && ctx.count(Items.COBBLESTONE)>=12) return true;
            return stepsDone>=maxSteps;
        }

        public void onStart(SkillContext ctx) {
            stepsDone=0; aimTicks=0; settleTicks=0; replans=0; pickupTicks=0; staleTicks=0;
            surfaceDigFallback=false; walledOpenPit=false; inlineVein=false; relocatedFromProtected=false; failReason="";
            activeBreak=null; dryStartTarget=null; veinQueue.clear(); veinSeen.clear();
            ctx.nav.clear();
            var p=ctx.c.player;
            var pos=p.getBlockPos();
            lastStepPos=pos;
            bestY=pos.getY();
            startY=pos.getY();
            startTick=ctx.ticks;
            heading=pickDryHeading(ctx,pos,p.getHorizontalFacing());
            if("descend".equals(mode)) {
                int dryRad=shallowStone?5:7;
                maxSteps=(shallowStone || ctx.bestPickaxeTier()<2)?12:32;
                // Clear stale wet or station-crowded mineEntrance so Eine never returns to a flooded/protected spot!
                if(ctx.mineEntrance!=null && ctx.c.world.isChunkLoaded(ctx.mineEntrance) && !isDryInlandStart(ctx,ctx.mineEntrance,dryRad)) {
                    ctx.mineEntrance=null;
                    ctx.b.memory.remove("mine");
                }
                // Check !isTrulyUnderground() (NOT merely isSkyVisible!) so standing under trees next to stations relocates outside the protected base!
                if(!ctx.isTrulyUnderground()) {
                    if(isDryInlandStart(ctx,pos,dryRad)) {
                        if(ctx.mineEntrance==null || pos.getSquaredDistance(ctx.mineEntrance)>96*96) {
                            ctx.mineEntrance=pos;
                            ctx.b.memory.setProperty("mine",pos.toShortString());
                            ctx.b.remember("Started a dry inland mine shaft at "+pos.toShortString()+".");
                        }
                    } else {
                        // Never start digging inside protected base footprint or near water: plan to an EXACT verified dry tile!
                        dryStartTarget=findDryMineSpot(ctx,pos,dryRad);
                        if(dryStartTarget==null) {
                            failReason="no_dry_site";
                        } else {
                            final BlockPos targetHint=dryStartTarget;
                            boolean planned=ctx.nav.plan(ctx.c.world,pos,
                                q->q.getSquaredDistance(targetHint)<=16 && isDryInlandStart(ctx,q,dryRad),targetHint,4000,64);
                            BlockPos endCell=planned?ctx.nav.route.peekLast():null;
                            if(!planned || endCell==null || !isDryInlandStart(ctx,endCell,dryRad)) {
                                ctx.nav.clear();
                                dryStartTarget=null;
                                failReason="unreachable_dry_site";
                            } else {
                                dryStartTarget=endCell;
                            }
                        }
                    }
                }
                ctx.deliberateUnderground=true;
            } else if("branch".equals(mode)) {
                maxSteps=20;
                ctx.deliberateUnderground=true;
            } else if("vein".equals(mode)) {
                maxSteps=16;
                if(!ctx.c.world.isSkyVisible(pos)) ctx.deliberateUnderground=true;
                var ore=findNearbyOre(ctx,12);
                if(ore!=null) seedVein(ctx,ore);
            } else if("surface".equals(mode)) {
                maxSteps=48;
            }
            ctx.intent(project(),"Mining underground ("+mode+").");
        }

        public void onStop(SkillContext ctx) {
            ctx.c.options.attackKey.setPressed(false);
            ctx.c.options.jumpKey.setPressed(false);
        }

        static BlockPos findNearbyOre(SkillContext ctx,int radius) {
            if(ctx.c.player==null || ctx.c.world==null) return null;
            var w=ctx.c.world;
            var p=ctx.c.player;
            var eye=p.getEyePos();
            var pos=p.getBlockPos();
            return ctx.findNearestBlockPos((q,st)->{
                if(!SkillContext.isOre(st)) return false;
                String kind=SkillContext.classifyResource(st);
                return !ctx.isResourceSaturated(kind)
                    && RecipeEngine.isUsefulOreResource(ctx.c,kind)
                    && ctx.hasSuitableToolFor(st)
                    && SkillContext.isBlockExposed(w,q)
                    && !hasAdjacentFluidHazard(ctx,q)
                    && (pos.getSquaredDistance(q)<=16 || CaveSkill.hasClearLineOfSight(w,eye,q.toCenterPos(),q));
            },radius);
        }

        private void seedVein(SkillContext ctx,BlockPos start) {
            var w=ctx.c.world;
            String kind=SkillContext.classifyResource(w.getBlockState(start));
            if(kind==null) return;
            var bfs=new ArrayDeque<BlockPos>();
            bfs.add(start);
            veinSeen.add(start);
            while(!bfs.isEmpty() && veinQueue.size()<16) {
                var cur=bfs.poll();
                veinQueue.add(cur);
                for(var d:Direction.values()) {
                    var nb=cur.offset(d);
                    if(veinSeen.contains(nb) || !w.isChunkLoaded(nb)) continue;
                    var st=w.getBlockState(nb);
                    if(kind.equals(SkillContext.classifyResource(st)) && ctx.hasSuitableToolFor(st)) {
                        veinSeen.add(nb);
                        bfs.add(nb);
                    }
                }
            }
        }

        /** Universal 5-neighbor fluid/magma hazard check before breaking any underground block! */
        static boolean hasAdjacentFluidHazard(SkillContext ctx,BlockPos q,boolean lavaOnly) {
            var w=ctx.c.world;
            BlockPos[] checks={q,q.up(),q.down(),q.north(),q.south(),q.east(),q.west()};
            for(var nb:checks) {
                if(!w.isChunkLoaded(nb)) return true;
                var st=w.getBlockState(nb);
                if(st.isOf(Blocks.LAVA) || st.isOf(Blocks.MAGMA_BLOCK)) return true;
                if(!lavaOnly && !st.getFluidState().isEmpty()) return true;
            }
            return false;
        }
        static boolean hasAdjacentFluidHazard(SkillContext ctx,BlockPos q) {
            return hasAdjacentFluidHazard(ctx,q,false);
        }

        static boolean tryPlaceTorch(SkillContext ctx) {
            return placeVerifiedTorch(ctx,Set.of(),Set.of(),null)!=null;
        }

        static BlockPos placeVerifiedTorch(SkillContext ctx,Set<BlockPos> rejectSpots) {
            return placeVerifiedTorch(ctx,rejectSpots,Set.of(),null,5);
        }

        static BlockPos placeVerifiedTorch(SkillContext ctx,Set<BlockPos> rejectSpots,int maxBlockLight) {
            return placeVerifiedTorch(ctx,rejectSpots,Set.of(),null,maxBlockLight);
        }

        static boolean hasNearbyTorch(net.minecraft.client.world.ClientWorld w,BlockPos origin,int radius) {
            for(int dx=-radius;dx<=radius;dx++) for(int dy=-2;dy<=2;dy++) for(int dz=-radius;dz<=radius;dz++) {
                var q=origin.add(dx,dy,dz);
                if(!w.isChunkLoaded(q)) continue;
                var st=w.getBlockState(q);
                if(st.isOf(Blocks.TORCH) || st.isOf(Blocks.WALL_TORCH) || st.isOf(Blocks.SOUL_TORCH) || st.isOf(Blocks.SOUL_WALL_TORCH))
                    return true;
            }
            return false;
        }

        private static boolean validTorchSupport(net.minecraft.client.world.ClientWorld w,BlockPos anchor,Direction face) {
            if(!w.isChunkLoaded(anchor)) return false;
            var st=w.getBlockState(anchor);
            if(st.getBlock() instanceof FallingBlock || st.getBlock() instanceof CropBlock || st.isOf(Blocks.FARMLAND))
                return false;
            return st.isSideSolidFullSquare(w,anchor,face);
        }

        /**
         * Places a torch on a verified solid dry floor or adjacent solid wall face (rejecting slabs/glass/fluids/sand/gravel),
         * sharing per-cell & global cooldowns in SkillContext and strictly excluding active dig-path & support blocks!
         */
        static BlockPos placeVerifiedTorch(SkillContext ctx,Set<BlockPos> rejectSpots,Set<BlockPos> excludedBlocks,Direction preferBack) {
            return placeVerifiedTorch(ctx,rejectSpots,excludedBlocks,preferBack,5);
        }

        static BlockPos placeVerifiedTorch(SkillContext ctx,Set<BlockPos> rejectSpots,Set<BlockPos> excludedBlocks,Direction preferBack,int maxBlockLight) {
            var p=ctx.c.player;
            var w=ctx.c.world;
            if(p==null || w==null || ctx.count(Items.TORCH)<=0) return null;
            if(CaveRules.torchCooldownActive(ctx.ticks,ctx.lastTorchPlaceTick,null)) return null;
            var pos=p.getBlockPos();
            boolean sky=w.isSkyVisible(pos);
            boolean night=(w.getTimeOfDay()%24000)>=12500;
            int blockLight=w.getLightLevel(LightType.BLOCK,pos);
            if(sky && !night) return null;
            if(blockLight>(sky?2:maxBlockLight)) return null;
            if(hasNearbyTorch(w,pos,3)) return null;

            BlockPos placeAt=null;
            BlockPos anchor=null;
            Direction face=Direction.UP;

            // 1. Prefer verified full-square dry floor behind player or side tiles before feet (never into excluded dig path!).
            List<BlockPos> floorSpots=new ArrayList<>(5);
            if(preferBack!=null) {
                floorSpots.add(pos.offset(preferBack));
                floorSpots.add(pos.offset(preferBack.rotateYClockwise()));
                floorSpots.add(pos.offset(preferBack.rotateYCounterclockwise()));
                floorSpots.add(pos);
            } else {
                floorSpots.add(pos);
                for(var d:Direction.Type.HORIZONTAL) floorSpots.add(pos.offset(d));
            }
            for(var spot:floorSpots) {
                var below=spot.down();
                if(ctx.isTorchCoolingDown(spot)) continue;
                if(rejectSpots!=null && rejectSpots.contains(spot)) continue;
                if(excludedBlocks!=null && (excludedBlocks.contains(spot) || excludedBlocks.contains(below))) continue;
                if(!w.isChunkLoaded(spot)) continue;
                var curSt=w.getBlockState(spot);
                if((curSt.isAir() || curSt.isReplaceable()) && w.getFluidState(spot).isEmpty() &&
                   validTorchSupport(w,below,Direction.UP)) {
                    placeAt=spot; anchor=below; face=Direction.UP; break;
                }
            }
            // 2. Fallback: wall-mount on an adjacent solid non-excluded wall face at eye/chest height (prefer side/back walls!).
            if(placeAt==null) {
                BlockPos[] wallSpots=preferBack!=null
                    ? new BlockPos[]{pos.offset(preferBack).up(),pos.up(),pos}
                    : new BlockPos[]{pos.up(),pos};
                Direction[] wallDirs=preferBack!=null
                    ? new Direction[]{preferBack.rotateYClockwise(),preferBack.rotateYCounterclockwise(),preferBack}
                    : new Direction[]{Direction.NORTH,Direction.SOUTH,Direction.EAST,Direction.WEST};
                outer:
                for(var spot:wallSpots) {
                    if(ctx.isTorchCoolingDown(spot)) continue;
                    if(rejectSpots!=null && rejectSpots.contains(spot)) continue;
                    if(excludedBlocks!=null && excludedBlocks.contains(spot)) continue;
                    if(!w.isChunkLoaded(spot)) continue;
                    var curSt=w.getBlockState(spot);
                    if(!(curSt.isAir() || curSt.isReplaceable()) || !w.getFluidState(spot).isEmpty()) continue;
                    for(var d:wallDirs) {
                        var wall=spot.offset(d);
                        if(excludedBlocks!=null && excludedBlocks.contains(wall)) continue;
                        if(validTorchSupport(w,wall,d.getOpposite())) {
                            placeAt=spot; anchor=wall; face=d.getOpposite(); break outer;
                        }
                    }
                }
            }
            if(placeAt==null || anchor==null) return null;
            if(!ctx.select(Items.TORCH)) return null;
            Vec3d aim=anchor.toCenterPos().add(face.getOffsetX()*0.5,face.getOffsetY()*0.5,face.getOffsetZ()*0.5);
            Walk.face(ctx.c,aim);
            var hit=new BlockHitResult(aim,face,anchor,false);
            var result=ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
            ctx.noteTorchAttempt(placeAt);
            if(!result.isAccepted()) return null;
            p.swingHand(Hand.MAIN_HAND);
            ctx.waitUntil=ctx.ticks+8;
            return placeAt;
        }

        private boolean tryPlaceDigSafeTorch(SkillContext ctx,int dyStep) {
            var p=ctx.c.player;
            if(p==null || heading==null) return false;
            var pos=p.getBlockPos();
            var excluded=new HashSet<BlockPos>();
            for(var cell:CaveRules.digPathExcludedCells(pos.getX(),pos.getY(),pos.getZ(),
                heading.getOffsetX(),heading.getOffsetZ(),dyStep)) {
                excluded.add(new BlockPos(cell.x(),cell.y(),cell.z()));
            }
            if(activeBreak!=null) excluded.add(activeBreak);
            return placeVerifiedTorch(ctx,Set.of(),excluded,heading.getOpposite())!=null;
        }

        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            var w=ctx.c.world;
            var pos=p.getBlockPos();

            if(settleTicks>0) {
                settleTicks--;
                Walk.moveToward(ctx.c,Vec3d.ofBottomCenter(pos.offset(heading.getOpposite())),false);
                return Status.RUNNING;
            }

            // Collect nearby ore drops when vein finishes.
            if(pickupTicks>0) {
                pickupTicks++;
                var drops=w.getEntitiesByClass(ItemEntity.class,p.getBoundingBox().expand(4.5),e->e.isAlive());
                if(!drops.isEmpty() && pickupTicks<40) {
                    if(drops.get(0).distanceTo(p)>0.6) Walk.moveToward(ctx.c,drops.get(0).getPos(),false);
                    return Status.RUNNING;
                }
                if(inlineVein) {
                    // Finished mining an inline ore vein uncovered in our staircase/branch — resume descending!
                    inlineVein=false;
                    pickupTicks=0;
                    activeBreak=null;
                    veinQueue.clear();
                    veinSeen.clear();
                    replans=0;
                    staleTicks=0;
                    ctx.nav.clear();
                    return Status.RUNNING;
                }
                return Status.SUCCEEDED;
            }

            if("surface".equals(mode)) {
                if(Skills.EscapeSkill.onOpenSurface(w,pos)) {
                    ctx.deliberateUnderground=false;
                    ctx.b.reward(20);
                    return Status.SUCCEEDED;
                }
                // Under open sky on a tiny island/bridge/rooftop (not actually underground!):
                // if A* to open surface fails, move/swim toward the nearest larger mainland shore instead of digging stairs in air!
                if(p.isTouchingWater() && w.isSkyVisible(pos)) {
                    var shore=Skills.MoveSkill.scanNearestLand(w,pos);
                    if(shore!=null) {
                        ctx.label("Swimming to shore ("+Math.round(p.getPos().distanceTo(Vec3d.ofBottomCenter(shore)))+"m)");
                        Walk.moveToward(ctx.c,Vec3d.ofBottomCenter(shore),true);
                        ctx.c.options.jumpKey.setPressed(true);
                        return Status.RUNNING;
                    }
                }
                if(!surfaceDigFallback) {
                    if(!ctx.nav.active()) {
                        var path=Walk.findPath(w,pos,q->Skills.EscapeSkill.onOpenSurface(w,q),ctx.mineEntrance,ctx.nav.activeBlocked(),4000,64);
                        if(!path.isEmpty() && Skills.EscapeSkill.onOpenSurface(w,path.get(path.size()-1))) {
                            ctx.nav.route.addAll(path);
                        } else {
                            // Dead end or skylight pit: immediately commit to carving an upward staircase to open surface!
                            surfaceDigFallback=true;
                        }
                    }
                    if(ctx.nav.active()) {
                        ctx.label("Returning to surface  |  "+ctx.nav.remaining()+" steps");
                        var res=ctx.nav.follow(ctx.c,false);
                        if(res==Walk.Navigator.StepResult.STUCK || (res==Walk.Navigator.StepResult.ARRIVED && !Skills.EscapeSkill.onOpenSurface(w,pos))) {
                            ctx.nav.clear();
                            surfaceDigFallback=true;
                        } else {
                            return Status.RUNNING;
                        }
                    }
                }
                // If already under open sky with no walkable dry exit (tiny island/rooftop surrounded by water/drop), step toward mainland;
                // if blocked by a 2-high pit wall (horizontalCollision > 25 ticks), switch immediately to carving stairs up!
                if(w.isSkyVisible(pos) && !walledOpenPit) {
                    var shore=Skills.MoveSkill.scanNearestLand(w,pos);
                    if(shore!=null && shore.getSquaredDistance(pos)>9) {
                        ctx.label("Leaving tiny island toward land ("+Math.round(p.getPos().distanceTo(Vec3d.ofBottomCenter(shore)))+"m)");
                        Walk.moveToward(ctx.c,Vec3d.ofBottomCenter(shore),true);
                        if(p.horizontalCollision) {
                            if(p.isOnGround() || p.isTouchingWater()) ctx.c.options.jumpKey.setPressed(true);
                            if(++aimTicks>25) { walledOpenPit=true; aimTicks=0; }
                        } else {
                            aimTicks=Math.max(0,aimTicks-1);
                        }
                        return Status.RUNNING;
                    }
                }
                return digStep(ctx,1);
            }

            if("vein".equals(mode)) {
                if(!ctx.hasPickaxe()) return stepsDone>0?Status.SUCCEEDED:Status.FAILED;
                return tickVein(ctx);
            }

            if(!ctx.hasPickaxe()) return finishMine(ctx,stepsDone>0?Status.SUCCEEDED:Status.FAILED,"no_pickaxe");

            // If descending from near shoreline/water, walk to the verified dry inland shaft entrance before digging!
            if("descend".equals(mode) && !failReason.isEmpty()) {
                return finishMine(ctx,Status.FAILED,failReason);
            }
            if(dryStartTarget!=null) {
                int dryRad=shallowStone?5:7;
                if(ctx.nav.active()) {
                    ctx.label("Moving to dry mine entrance  |  "+ctx.nav.remaining()+" steps");
                    if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK) {
                        ctx.nav.clear();
                        dryStartTarget=null;
                        if(!isDryInlandStart(ctx,pos,dryRad)) return finishMine(ctx,Status.FAILED,"unreachable_dry_site");
                    } else {
                        return Status.RUNNING;
                    }
                }
                dryStartTarget=null;
                startY=pos.getY();
                bestY=pos.getY();
                lastStepPos=pos;
                heading=pickDryHeading(ctx,pos,p.getHorizontalFacing());
                if(isDryInlandStart(ctx,pos,dryRad)) {
                    ctx.mineEntrance=pos;
                    ctx.b.memory.setProperty("mine",pos.toShortString());
                    ctx.b.remember("Started a dry inland mine shaft at "+pos.toShortString()+".");
                } else {
                    ctx.reject(pos);
                    return finishMine(ctx,Status.FAILED,"rejected_landing");
                }
            }

            // If we uncovered an exposed ore vein inline during descend/branch, mine the entire vein right here then keep digging!
            if(inlineVein) {
                var vStatus=tickVein(ctx);
                if(vStatus!=Status.RUNNING) {
                    inlineVein=false;
                    pickupTicks=0;
                    activeBreak=null;
                    veinQueue.clear();
                    veinSeen.clear();
                    replans=0;
                    staleTicks=0;
                    ctx.nav.clear();
                }
                return Status.RUNNING;
            }

            // "descend" or "branch": mine ONLY genuinely exposed, fluid-safe useful ore veins directly inline!
            // Never abort descent for buried ore behind solid stone that mine:vein cannot see.
            if(stepsDone>=1 && activeBreak==null) {
                int coalHave=ctx.count(Items.COAL)+ctx.count(Items.CHARCOAL);
                var eye=p.getEyePos();
                var exposedOre=ctx.findNearestBlockPos((q,st)->{
                    if(!SkillContext.isOre(st) || !ctx.hasSuitableToolFor(st)) return false;
                    if(!SkillContext.isBlockExposed(w,q) || hasAdjacentFluidHazard(ctx,q)) return false;
                    String kind=SkillContext.classifyResource(st);
                    if(ctx.isResourceSaturated(kind)) return false;
                    if(!RecipeEngine.isUsefulOreResource(ctx.c,kind)) return false;
                    if("descend".equals(mode) && coalHave>=8 && "coal_ore".equals(kind)) return false;
                    return pos.getSquaredDistance(q)<=16 || CaveSkill.hasClearLineOfSight(w,eye,q.toCenterPos(),q);
                },7);
                if(exposedOre!=null && pos.getSquaredDistance(exposedOre)<=49) {
                    String kind=SkillContext.classifyResource(w.getBlockState(exposedOre));
                    System.out.println("MINE inline_vein kind="+kind+" at="+exposedOre.toShortString()+" Y="+exposedOre.getY());
                    Journal.say("Mining","Spotted exposed "+kind+" at Y="+exposedOre.getY()+" — mining the vein!");
                    inlineVein=true;
                    veinQueue.clear();
                    veinSeen.clear();
                    replans=0;
                    seedVein(ctx,exposedOre);
                    return Status.RUNNING;
                }
            }
            int targetStopY=ctx.bestPickaxeTier()<=2?16:-54;
            if("descend".equals(mode) && pos.getY()<=targetStopY) {
                Journal.say("Mining","Reached target mining depth (Y="+pos.getY()+").");
                return finishMine(ctx,Status.SUCCEEDED,"target_depth");
            }
            if(stepsDone>=maxSteps) {
                ctx.b.reward(25);
                return finishMine(ctx,Status.SUCCEEDED,"batch_done");
            }
            int dyStep="descend".equals(mode)?-1:0;
            if(activeBreak==null && tryPlaceDigSafeTorch(ctx,dyStep)) return Status.RUNNING;
            return digStep(ctx,dyStep);
        }

        private Status tickVein(SkillContext ctx) {
            var p=ctx.c.player;
            var w=ctx.c.world;
            if(ctx.nav.active()) {
                ctx.label("Moving to ore vein  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,false)==Walk.Navigator.StepResult.STUCK && ++replans>3) return Status.FAILED;
                return Status.RUNNING;
            }
            if(activeBreak!=null) {
                var st=w.getBlockState(activeBreak);
                if(st.isAir() || st.isReplaceable()) {
                    // Don't burn staircase descent step budget on inline ore vein blocks so Alden still reaches Y=16..40!
                    if(!inlineVein) stepsDone++;
                    activeBreak=null;
                    aimTicks=0;
                    replans=0;
                    return Status.RUNNING;
                }
                if(hasAdjacentFluidHazard(ctx,activeBreak)) { activeBreak=null; return Status.RUNNING; }
                if(p.getEyePos().distanceTo(activeBreak.toCenterPos())>4.2) {
                    if(++replans>4 || !ctx.nav.plan(w,p.getBlockPos(),q->q.toCenterPos().distanceTo(activeBreak.toCenterPos())<=3.6,activeBreak,1500,20)) {
                        ctx.reject(activeBreak);
                        activeBreak=null;
                        if(replans>4) return stepsDone>0?Status.SUCCEEDED:Status.FAILED;
                    }
                    return Status.RUNNING;
                }
                return breakBlock(ctx,activeBreak,"Mining ore vein ("+stepsDone+")");
            }
            while(!veinQueue.isEmpty()) {
                var next=veinQueue.poll();
                var st=w.getBlockState(next);
                if(!st.isAir() && !hasAdjacentFluidHazard(ctx,next) && ctx.hasSuitableToolFor(st)) {
                    activeBreak=next;
                    return Status.RUNNING;
                }
            }
            pickupTicks=1;
            return Status.RUNNING;
        }

        /** Underground mining protects stations + their direct floor & active build boxes, while surface mining preserves full base protection! */
        private static boolean isMineProtected(SkillContext ctx,BlockPos playerPos,BlockPos q,boolean climbingUp) {
            var w=ctx.c.world;
            var st=w.getBlockState(q);
            if(climbingUp) return SkillContext.isStationBlock(st);
            if(ctx.isTrulyUnderground()) {
                if(SkillContext.isStationBlock(st) || SkillContext.isStationBlock(w.getBlockState(q.up()))) return true;
                if(ctx.mindset!=null && ctx.mindset.activeBuild!=null && ctx.mindset.activeBuild.hasAnchor) {
                    var bp=ctx.mindset.activeBuild;
                    if(q.getX()>=bp.anchorX-1 && q.getX()<=bp.anchorX+bp.widthX() &&
                       q.getY()>=bp.anchorY-1 && q.getY()<=bp.anchorY+bp.layers.size() &&
                       q.getZ()>=bp.anchorZ-1 && q.getZ()<=bp.anchorZ+bp.depthZ()) return true;
                }
                return false;
            }
            return ctx.isProtected(q);
        }

        /** Carves one safe step forward at dyStep (-1 descend, 0 branch, +1 surface), checking floor, fluids & gravel. */
        private Status digStep(SkillContext ctx,int dyStep) {
            var p=ctx.c.player;
            var w=ctx.c.world;
            // Stabilize Y while bobbing in water during upward surface climbs so block-break progress never flickers across integer Y!
            var pos=(p.isTouchingWater() && dyStep>0)
                ? BlockPos.ofFloored(p.getX(),Math.floor(p.getY()+0.35),p.getZ())
                : p.getBlockPos();
            if(p.isTouchingWater() && dyStep>0) ctx.c.options.jumpKey.setPressed(true);

            boolean madeProgress=false;
            if(dyStep>0 && pos.getY()>bestY) { bestY=pos.getY(); madeProgress=true; }
            else if(dyStep<0 && pos.getY()<bestY) { bestY=pos.getY(); madeProgress=true; }
            else if(dyStep==0 && lastStepPos!=null && (pos.getX()!=lastStepPos.getX() || pos.getZ()!=lastStepPos.getZ())) {
                madeProgress=true;
            }
            // Bare-handed stone breaking during emergency cave exit takes ~7.5s/block (3 blocks = 450t); give generous budget!
            int staleLimit=(dyStep>0 && !ctx.hasPickaxe())?720:300;
            if(madeProgress) {
                stepsDone++;
                lastStepPos=pos;
                aimTicks=0;
                staleTicks=0;
            } else if(++staleTicks>staleLimit) {
                activeBreak=null;
                heading=heading.rotateYClockwise();
                aimTicks=0;
                staleTicks=0;
                if(++replans>8) return finishMine(ctx,Status.FAILED,"stale");
                return Status.RUNNING;
            }

            // Commit to finishing an in-progress block break (especially underwater/bare-handed) before recomputing toClear!
            if(activeBreak!=null) {
                var ast=w.getBlockState(activeBreak);
                boolean protectedBlock=isMineProtected(ctx,pos,activeBreak,dyStep>0);
                if(ast.isAir() || ast.isReplaceable()) {
                    activeBreak=null;
                    staleTicks=0; // breaking a block is real forward progress toward exiting!
                } else if(ast.getHardness(w,activeBreak)<0 || protectedBlock ||
                   hasAdjacentFluidHazard(ctx,activeBreak,dyStep>0) || p.getEyePos().distanceTo(activeBreak.toCenterPos())>4.3) {
                    activeBreak=null;
                } else {
                    return breakBlock(ctx,activeBreak,"Mining "+mode+" Y="+pos.getY()+" ("+stepsDone+"/"+maxSteps+")");
                }
            }

            var stepPos=pos.offset(heading).up(dyStep);

            // Safety check: never step into an unguarded pit or fluid!
            // Allow smoothly re-entering an existing descending staircase (1 extra air step onto solid non-hazard floor).
            var floor=stepPos.down();
            boolean safeFloor=w.isChunkLoaded(floor) && !w.getBlockState(floor).getCollisionShape(w,floor).isEmpty() && !Walk.hazard(w.getBlockState(floor));
            boolean existingStairStep=dyStep<0 && w.isChunkLoaded(floor.down()) && w.getBlockState(floor).isAir() &&
                w.getFluidState(floor).isEmpty() && !w.getBlockState(floor.down()).getCollisionShape(w,floor.down()).isEmpty() &&
                !Walk.hazard(w.getBlockState(floor.down()));
            if(!safeFloor && !existingStairStep) {
                // When climbing up in an open cavern where the block ahead is air, step forward flat to reach a wall first!
                if(dyStep>0 && Walk.safe(w,pos.offset(heading))) {
                    return digStep(ctx,0);
                }
                heading=heading.rotateYClockwise();
                if(++replans>12) return stepsDone>0?Status.SUCCEEDED:Status.FAILED;
                return Status.RUNNING;
            }

            // Clearance order: always break blocks along direct line-of-sight first!
            // When climbing up (dyStep>0), stepPos (y+1 ahead) occludes stepPos.up(1) (y+2 ahead), so clear stepPos BEFORE stepPos.up(1)!
            var toClear=new ArrayList<BlockPos>();
            if(dyStep>0) {
                toClear.add(pos.up(2));
                toClear.add(stepPos);
                toClear.add(stepPos.up(1));
            } else {
                if(dyStep<0) toClear.add(pos.offset(heading).up(1));
                toClear.add(stepPos.up(1));
                toClear.add(stepPos);
                if(dyStep<0) toClear.add(stepPos.up(2));
            }

            for(var q:toClear) {
                var st=w.getBlockState(q);
                // Never mine air, replaceable foliage, or placed torches (torches are non-replaceable but zero-collision/passable!).
                if(st.isAir() || st.isReplaceable() || st.isOf(Blocks.TORCH) || st.isOf(Blocks.WALL_TORCH) ||
                   st.isOf(Blocks.SOUL_TORCH) || st.isOf(Blocks.SOUL_WALL_TORCH)) continue;
                // Protect stations/active builds without letting an underground workbench brick the tunnel walls!
                boolean protectedBlock=isMineProtected(ctx,pos,q,dyStep>0);
                boolean fluid=hasAdjacentFluidHazard(ctx,q,dyStep>0);
                if(st.getHardness(w,q)<0 || protectedBlock || fluid) {
                    heading=heading.rotateYClockwise();
                    if(++replans>12) {
                        String reason=fluid?"fluid_hazard":(protectedBlock?"protected_station":"unbreakable");
                        if(protectedBlock && stepsDone<=2 && (startY-pos.getY())<4) {
                            // Reject this protected start spot and relocate to a clean dry approach outside base footprint before failing!
                            ctx.reject(pos);
                            if("descend".equals(mode) && !ctx.isTrulyUnderground() && !relocatedFromProtected) {
                                int dryRad=shallowStone?5:7;
                                relocatedFromProtected=true;
                                dryStartTarget=findDryMineSpot(ctx,pos,dryRad);
                                if(dryStartTarget!=null) {
                                    final BlockPos targetHint=dryStartTarget;
                                    boolean planned=ctx.nav.plan(w,pos,
                                        cell->cell.getSquaredDistance(targetHint)<=16 && isDryInlandStart(ctx,cell,dryRad),targetHint,4000,64);
                                    BlockPos endCell=planned?ctx.nav.route.peekLast():null;
                                    if(planned && endCell!=null && isDryInlandStart(ctx,endCell,dryRad)) {
                                        dryStartTarget=endCell;
                                        replans=0;
                                        return Status.RUNNING;
                                    }
                                    ctx.nav.clear();
                                }
                                dryStartTarget=null;
                            }
                        }
                        boolean realDepth="descend".equals(mode) && (startY-pos.getY())>=4;
                        return finishMine(ctx,(realDepth || (!"descend".equals(mode) && stepsDone>0))?Status.SUCCEEDED:Status.FAILED,reason);
                    }
                    return Status.RUNNING;
                }
                activeBreak=q;
                return breakBlock(ctx,q,"Mining "+mode+" Y="+pos.getY()+" ("+stepsDone+"/"+maxSteps+")");
            }

            // Tunnel cell is clear -> step cleanly into stepPos!
            var targetCenter=Vec3d.ofBottomCenter(stepPos);
            if(targetCenter.subtract(p.getPos()).horizontalLength()<0.38 && Math.abs(p.getY()-stepPos.getY())<0.6) {
                stepsDone++;
                aimTicks=0;
                return Status.RUNNING;
            }
            ctx.label("Advancing "+mode+" Y="+pos.getY()+" ("+stepsDone+"/"+maxSteps+")");
            Walk.moveToward(ctx.c,targetCenter,false);
            if(dyStep>0 && (p.isOnGround() || p.isTouchingWater())) ctx.c.options.jumpKey.setPressed(true);
            if(++aimTicks>50) {
                heading=heading.rotateYClockwise();
                aimTicks=0;
                if(++replans>4) return stepsDone>0?Status.SUCCEEDED:Status.FAILED;
            }
            return Status.RUNNING;
        }

        private Status breakBlock(SkillContext ctx,BlockPos q,String label) {
            var w=ctx.c.world;
            var st=w.getBlockState(q);
            ctx.selectBestToolFor(st);
            if(st.isToolRequired() && !ctx.c.player.getMainHandStack().isSuitableFor(st)) {
                if(!ctx.hasSuitableToolFor(st)) {
                    if(!"surface".equals(mode)) return stepsDone>0?Status.SUCCEEDED:Status.FAILED;
                } else {
                    return Status.RUNNING; // wait 1 tick for swapped tool to be in hand
                }
            }
            ctx.label(label);
            Walk.face(ctx.c,q.toCenterPos());
            var hit=ctx.eyeRaycast(q);
            if(hit!=null) {
                var hp=hit.getBlockPos();
                var hst=w.getBlockState(hp);
                if(!hst.isOf(Blocks.TORCH) && !hst.isOf(Blocks.WALL_TORCH) &&
                   (hp.equals(q) || hst.isReplaceable())) {
                    // Gravel / sand overhead guard: if breaking under a FallingBlock, step back immediately after!
                    boolean fallingAbove=w.getBlockState(q.up()).getBlock() instanceof FallingBlock;
                    ctx.mineBlock(hp,hit.getSide());
                    aimTicks=0;
                    if(fallingAbove && w.getBlockState(q).getHardness(w,q)<=0.8f) settleTicks=12;
                    return Status.RUNNING;
                }
            }
            if(++aimTicks>("vein".equals(mode)?24:35)) {
                ctx.reject(q);
                activeBreak=null;
                heading=heading.rotateYClockwise();
                aimTicks=0;
                if(++replans>("vein".equals(mode)?2:4)) return stepsDone>0?Status.SUCCEEDED:Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    // -------------------------------------------------------------------------
    // 2. Universal Farming: farm("seeds" | "till" | "plant" | "harvest")
    //    Uses HoeItem, CropBlock.isMature(), and BlockItem(CropBlock) — works for vanilla & modded crops!
    // -------------------------------------------------------------------------
    static final class FarmSkill implements Skill {
        private final String mode;
        private BlockPos hoeAttempt;
        private static boolean ownSoil(SkillContext ctx,BlockPos soil) {
            return ctx.playerMemory!=null && ctx.playerMemory.tends(ctx.c,soil,null);
        }
        private static boolean ownCrop(SkillContext ctx,BlockPos crop) {
            var block=ctx.c.world.getBlockState(crop).getBlock();
            return ctx.playerMemory!=null && block instanceof CropBlock &&
                ctx.playerMemory.tends(ctx.c,crop.down(),Registries.BLOCK.getId(block).toString());
        }
        private void sow(SkillContext ctx,BlockPos soil,Vec3d top) {
            var p=ctx.c.player;
            if(!ownSoil(ctx,soil) || !ctx.c.world.isAir(soil.up()) ||
               !(p.getMainHandStack().getItem() instanceof BlockItem seed) ||
               !(seed.getBlock() instanceof CropBlock)) return;
            var result=ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,new BlockHitResult(top,Direction.UP,soil,false));
            if(result.isAccepted()) ctx.playerMemory.recordTile(ctx.c,soil,Registries.BLOCK.getId(seed.getBlock()).toString());
            p.swingHand(Hand.MAIN_HAND);
        }
        private BlockPos targetPlot;
        private int done, maxBatch, aimTicks, replans, pickupTicks, staleTicks;
        private String failReason="";

        FarmSkill(String mode) {
            String m=Objects.toString(mode,"harvest").toLowerCase(Locale.ROOT).strip();
            this.mode=m.isEmpty()?"harvest":m;
            // Bounded 2-4 tile adjacent expansion batch per safe visit ("till" tills + immediately plants carried seeds!).
            this.maxBatch="seeds".equals(this.mode)?10:("till".equals(this.mode)?4:("plant".equals(this.mode)?6:("grow".equals(this.mode)?12:8)));
        }

        public String id() { return "farm"; }
        public String project() { return "Farm ("+mode+")"; }
        public boolean worldModifying() { return true; }
        public String failureReason() { return failReason; }

        public boolean canRun(SkillContext ctx) {
            if(!ctx.allowWorldModify) return false;
            return switch(mode) {
                case "seeds" -> findGrassTarget(ctx)!=null;
                case "till" -> ctx.hasHoe() && findTillablePlot(ctx)!=null;
                case "plant" -> ctx.hasPlantableSeeds() && findEmptyFarmland(ctx)!=null;
                case "grow" -> ctx.count(Items.BONE_MEAL)>0 && findImmatureCrop(ctx)!=null;
                case "harvest" -> findMatureCrop(ctx)!=null;
                default -> false;
            };
        }

        public boolean isSatisfied(SkillContext ctx) { return done>=maxBatch; }

        public void onStart(SkillContext ctx) {
            targetPlot=null; done=0; aimTicks=0; replans=0; pickupTicks=0; staleTicks=0; failReason="";
            ctx.nav.clear();
            ctx.intent(project(),"Working the farm ("+mode+").");
        }
        public void onStop(SkillContext ctx) {
            ctx.c.options.attackKey.setPressed(false);
            ctx.c.options.jumpKey.setPressed(false);
        }

        static boolean isNearWater(SkillContext ctx,BlockPos ground) {
            var w=ctx.c.world;
            for(int dx=-4;dx<=4;dx++) {
                for(int dz=-4;dz<=4;dz++) {
                    for(int dy=0;dy<=1;dy++) {
                        var q=ground.add(dx,dy,dz);
                        if(w.isChunkLoaded(q) && w.getBlockState(q).isOf(Blocks.WATER)) return true;
                    }
                }
            }
            return false;
        }

        static BlockPos findGrassTarget(SkillContext ctx) {
            return ctx.findNearestBlock(st->st.isOf(Blocks.SHORT_GRASS) || st.isOf(Blocks.TALL_GRASS) || st.isOf(Blocks.FERN),24);
        }

        private static boolean bankSupplies(SkillContext ctx) {
            var player=ctx.c.player;
            long time=ctx.c.world.getTimeOfDay()%24000;
            return ctx.allowWorldModify && player.getHealth()>9 && player.getHungerManager().getFoodLevel()>6
                && time<12000 && ctx.count(Items.DIRT)>0 && ctx.hasHoe() && ctx.hasPlantableSeeds();
        }

        private static Direction bankSupport(SkillContext ctx,BlockPos q) {
            var w=ctx.c.world;
            if(!w.isChunkLoaded(q) || !w.getBlockState(q).isOf(Blocks.WATER) ||
                !w.getFluidState(q).isStill() || !w.isAir(q.up()) || !w.isAir(q.up(2)) ||
                w.getLightLevel(LightType.SKY,q.up())<9 || ctx.isRejected(q)) return null;
            int sources=0,planted=0;
            Direction support=null;
            for(var dir:Direction.Type.HORIZONTAL) {
                var nb=q.offset(dir);
                if(!w.isChunkLoaded(nb)) return null;
                var st=w.getBlockState(nb);
                if(st.isOf(Blocks.WATER) && w.getFluidState(nb).isStill()) sources++;
                if(st.isOf(Blocks.FARMLAND) && w.getBlockState(nb.up()).getBlock() instanceof CropBlock) {
                    support=dir;
                    planted++;
                }
            }
            boolean lit=w.isSkyVisible(q.up()) || w.getLightLevel(LightType.SKY,q.up())>=9;
            return PastureRules.canExtendBank(planted,sources,lit,ctx.isProtected(q))
                ?support:null;
        }

        private static Set<BlockPos> primaryPlot(SkillContext ctx,BlockPos center) {
            var w=ctx.c.world;
            var planted=new ArrayList<BlockPos>();
            for(int dx=-12;dx<=12;dx++) for(int dz=-12;dz<=12;dz++) for(int dy=-3;dy<=4;dy++) {
                var q=center.add(dx,dy,dz);
                if(w.isChunkLoaded(q) && w.getBlockState(q).isOf(Blocks.FARMLAND) &&
                   ownCrop(ctx,q.up())) planted.add(q);
            }
            planted.sort(Comparator.comparingDouble(q->q.getSquaredDistance(center)));
            return PastureRules.primaryPlot(planted,q->List.of(q.north(),q.south(),q.east(),q.west()));
        }

        // Search only the perimeter of the main component. A wider search after a failed
        // edge placement used to silently turn the next seed into a new outpost.
        private static BlockPos expandPlot(SkillContext ctx,BlockPos center,Set<BlockPos> plot) {
            if(plot.size()>=PastureRules.FARM_SOFT_TARGET_CROPS) return null;
            var w=ctx.c.world;
            boolean supplies=bankSupplies(ctx);
            BlockPos best=null;
            double bestScore=Double.MAX_VALUE;
            for(var q:plot) for(var dir:Direction.Type.HORIZONTAL) {
                var edge=q.offset(dir);
                if(plot.contains(edge) || !w.isChunkLoaded(edge) || ctx.isRejected(edge)) continue;
                var st=w.getBlockState(edge);
                boolean water=st.isOf(Blocks.WATER);
                if(water) {
                    if(!supplies || bankSupport(ctx,edge)==null) continue;
                } else if(!(st.isOf(Blocks.DIRT) || st.isOf(Blocks.GRASS_BLOCK) || st.isOf(Blocks.DIRT_PATH)) ||
                    ctx.isProtected(edge) || !w.getFluidState(edge.up()).isEmpty() ||
                    !w.getBlockState(edge.up()).isReplaceable() || w.getLightLevel(LightType.SKY,edge.up())<9 ||
                    !isNearWater(ctx,edge)) continue;
                double score=edge.getSquaredDistance(center)+(water?20:0);
                for(var side:Direction.Type.HORIZONTAL)
                    if(w.getBlockState(edge.offset(side)).isOf(Blocks.FARMLAND)) score-=200;
                if(score<bestScore) {best=edge;bestScore=score;}
            }
            return best;
        }

        static BlockPos findTillablePlot(SkillContext ctx) {
            var w=ctx.c.world;
            var origin=ctx.c.player.getBlockPos();
            // 1. Consolidate: ALWAYS expand strictly adjacent to the best existing farm cluster first!
            BlockPos bestFarm=ctx.mainFarmTarget();
            if(bestFarm!=null && origin.getSquaredDistance(bestFarm)<=260*260) {
                if(!w.isChunkLoaded(bestFarm) || origin.getSquaredDistance(bestFarm)>96*96) return null;
                var plot=primaryPlot(ctx,bestFarm);
                if(!plot.isEmpty()) return expandPlot(ctx,bestFarm,plot);
                // Rebuild a destroyed patch locally. Never relocate solely because the perimeter is blocked.
                return scanTillableAround(ctx,bestFarm,10,true);
            }
            // 2. Prefer irrigated ground near home/camp (<=80m) so crops stay loaded & ticking inside simulation-distance=6!
            var camp=ctx.campAnchor();
            if(camp!=null && origin.getSquaredDistance(camp)<=80*80 && w.isChunkLoaded(camp)) {
                BlockPos nearHome=scanTillableAround(ctx,camp,56,false);
                if(nearHome!=null) return nearHome;
            }
            return scanTillableAround(ctx,origin,60,false);
        }

        private static BlockPos scanTillableAround(SkillContext ctx,BlockPos center,int radius,boolean preferAdjacentCluster) {
            var w=ctx.c.world;
            var origin=ctx.c.player.getBlockPos();
            BlockPos best=null;
            double bestSq=Double.POSITIVE_INFINITY;
            for(int dx=-radius;dx<=radius;dx++) {
                for(int dz=-radius;dz<=radius;dz++) {
                    int d2=dx*dx+dz*dz;
                    if(d2>radius*radius) continue;
                    // Step 2 outside 16m to keep scanning instantaneous while finding riverbanks/ponds down at Y=62..63!
                    if(d2>256 && ((dx&1)!=0 || (dz&1)!=0)) continue;
                    int x=center.getX()+dx, z=center.getZ()+dz;
                    if(!w.isChunkLoaded(new BlockPos(x,center.getY(),z))) continue;
                    var candidates=new ArrayList<BlockPos>(2);
                    int topY=w.getTopY(net.minecraft.world.Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,x,z);
                    int dy=topY-1-center.getY();
                    if(dy>=-18 && dy<=10) {
                        var topPos=new BlockPos(x,topY-1,z);
                        if(w.getBlockState(topPos).isReplaceable()) topPos=topPos.down();
                        candidates.add(topPos);
                    }
                    // Also check direct 3D band around center.Y so overhanging birch branches/ledges never hide riverbank soil!
                    if(radius<=16 || d2<=256) {
                        for(int bdy=-3;bdy<=4;bdy++) {
                            var bp=new BlockPos(x,center.getY()+bdy,z);
                            if(!candidates.contains(bp)) candidates.add(bp);
                        }
                    }
                    for(var q:candidates) {
                        if(ctx.isRejected(q) || ctx.isProtected(q)) continue;
                        var st=w.getBlockState(q);
                        if(!(st.isOf(Blocks.GRASS_BLOCK) || st.isOf(Blocks.DIRT) || st.isOf(Blocks.DIRT_PATH))) continue;
                        // Never pick submerged riverbed blocks (WATER is replaceable!); allow forested riverbanks with sky light >= 9.
                        if(!w.getFluidState(q.up()).isEmpty() || !w.getBlockState(q.up()).isReplaceable()) continue;
                        boolean openSky=w.isSkyVisible(q.up());
                        if(!openSky && w.getLightLevel(LightType.SKY,q.up())<9) continue;
                        if(!isNearWater(ctx,q)) continue;
                        double sq=(preferAdjacentCluster?center.getSquaredDistance(q):origin.getSquaredDistance(q))+(openSky?0:16);
                        if(preferAdjacentCluster) {
                            // Strongly prioritize 4-neighbor edge-adjacent tiles next to existing planted hydrated farmland!
                            boolean touchesPlanted=false, touchesFarmland=false;
                            for(var d:Direction.Type.HORIZONTAL) {
                                var nb=q.offset(d);
                                var nst=w.getBlockState(nb);
                                if(nst.isOf(Blocks.FARMLAND) || w.getBlockState(nb.up()).getBlock() instanceof CropBlock) {
                                    touchesFarmland=true;
                                    if(w.getBlockState(nb.up()).getBlock() instanceof CropBlock) touchesPlanted=true;
                                }
                            }
                            if(touchesPlanted) sq-=1000;
                            else if(touchesFarmland) sq-=400;
                        }
                        if(sq<bestSq) { bestSq=sq; best=q; }
                    }
                }
            }
            return best;
        }

        static BlockPos findEmptyFarmland(SkillContext ctx) {
            var w=ctx.c.world;
            var origin=ctx.c.player.getBlockPos();
            // Ownership safeguard: ONLY plant on farmland belonging to Alden's own farm — never village or other players' fields!
            var mainFarm=ctx.mainFarmTarget();
            if(mainFarm!=null && origin.getSquaredDistance(mainFarm)<=96*96 && w.isChunkLoaded(mainFarm)) {
                return scanEmptyFarmlandAround(ctx,mainFarm,14);
            }
            if(ctx.farm!=null && origin.getSquaredDistance(ctx.farm)<=96*96 && w.isChunkLoaded(ctx.farm)) {
                return scanEmptyFarmlandAround(ctx,ctx.farm,14);
            }
            return null;
        }

        private static BlockPos scanEmptyFarmlandAround(SkillContext ctx,BlockPos center,int radius) {
            var w=ctx.c.world;
            var origin=ctx.c.player.getBlockPos();
            BlockPos best=null;
            double bestSq=Double.POSITIVE_INFINITY;
            for(int dx=-radius;dx<=radius;dx++) {
                for(int dz=-radius;dz<=radius;dz++) {
                    int d2=dx*dx+dz*dz;
                    if(d2>radius*radius) continue;
                    int x=center.getX()+dx, z=center.getZ()+dz;
                    if(!w.isChunkLoaded(new BlockPos(x,center.getY(),z))) continue;
                    int topY=w.getTopY(net.minecraft.world.Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,x,z);
                    int dyTop=topY-1-center.getY();
                    if(dyTop>=-18 && dyTop<=10) {
                        var q=new BlockPos(x,topY-1,z);
                        if(!ctx.isRejected(q) && w.getBlockState(q).isOf(Blocks.FARMLAND) && w.isAir(q.up()) && ownSoil(ctx,q)) {
                            double sq=origin.getSquaredDistance(q);
                            if(sq<bestSq) { bestSq=sq; best=q; }
                        }
                    }
                    // Also scan 3D band around center.Y so farmland under overhanging tree trunks/fences is never missed!
                    if(radius<=16 || d2<=256) {
                        for(int dy=-3;dy<=4;dy++) {
                            var q=new BlockPos(x,center.getY()+dy,z);
                            if(ctx.isRejected(q)) continue;
                            if(w.getBlockState(q).isOf(Blocks.FARMLAND) && w.isAir(q.up()) && ownSoil(ctx,q)) {
                                double sq=origin.getSquaredDistance(q);
                                if(sq<bestSq) { bestSq=sq; best=q; }
                            }
                        }
                    }
                }
            }
            return best;
        }

        /** Returns [totalCrops, matureCrops, maxAge] strictly for Alden's OWN planted/remembered farm(s) — never counts village/foreign farms! */
        static int[] cropStats(SkillContext ctx,int radius) {
            var w=ctx.c.world;
            if(w==null || ctx.c.player==null) return new int[]{0,0,0};
            var origin=ctx.c.player.getBlockPos();
            var seen=new HashSet<BlockPos>();
            var mainFarm=ctx.mainFarmTarget();
            if(mainFarm!=null && origin.getSquaredDistance(mainFarm)<=96*96 && w.isChunkLoaded(mainFarm))
                countCropsAround(w,mainFarm,14,seen);
            if(ctx.farm!=null && !ctx.farm.equals(mainFarm) && origin.getSquaredDistance(ctx.farm)<=96*96 && w.isChunkLoaded(ctx.farm))
                countCropsAround(w,ctx.farm,14,seen);
            int mature=0, maxAge=0;
            for(var q:seen) {
                if(!ownCrop(ctx,q)) continue;
                var st=w.getBlockState(q);
                if(st.getBlock() instanceof CropBlock crop) {
                    int age=crop.getAge(st);
                    if(age>maxAge) maxAge=age;
                    if(crop.isMature(st)) mature++;
                } else if(st.isOf(Blocks.NETHER_WART)) {
                    int age=st.get(NetherWartBlock.AGE);
                    if(age>maxAge) maxAge=age;
                    if(age>=3) mature++;
                }
            }
            return new int[]{seen.size(),mature,maxAge};
        }

        static int countPlantedCrops(SkillContext ctx,int radius) {
            return cropStats(ctx,radius)[0];
        }

        private static void countCropsAround(net.minecraft.world.World w,BlockPos center,int radius,Set<BlockPos> seen) {
            for(int dx=-radius;dx<=radius;dx++) {
                for(int dz=-radius;dz<=radius;dz++) {
                    int d2=dx*dx+dz*dz;
                    if(d2>radius*radius) continue;
                    int x=center.getX()+dx, z=center.getZ()+dz;
                    if(!w.isChunkLoaded(new BlockPos(x,center.getY(),z))) continue;
                    int topY=w.getTopY(net.minecraft.world.Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,x,z);
                    if(Math.abs(topY-center.getY())<=18) {
                        var q=new BlockPos(x,topY,z);
                        var st=w.getBlockState(q);
                        if(st.getBlock() instanceof CropBlock || st.isOf(Blocks.NETHER_WART)) seen.add(q);
                    }
                    // Direct 3D band around center.Y so crops growing under overhanging tree logs/canopies/fences are ALWAYS detected!
                    if(radius<=16 || d2<=256) {
                        for(int dy=-3;dy<=5;dy++) {
                            var q=new BlockPos(x,center.getY()+dy,z);
                            var st=w.getBlockState(q);
                            if(st.getBlock() instanceof CropBlock || st.isOf(Blocks.NETHER_WART)) seen.add(q);
                        }
                    }
                }
            }
        }

        static BlockPos findImmatureCrop(SkillContext ctx) {
            var w=ctx.c.world;
            var origin=ctx.c.player.getBlockPos();
            // Ownership safeguard: ONLY tend crops belonging to Alden's own farm — never village/foreign fields!
            var mainFarm=ctx.mainFarmTarget();
            if(mainFarm!=null && origin.getSquaredDistance(mainFarm)<=96*96 && w.isChunkLoaded(mainFarm)) {
                BlockPos near=scanCropAround(ctx,mainFarm,14,false);
                if(near!=null) return near;
            }
            if(ctx.farm!=null && !ctx.farm.equals(mainFarm) && origin.getSquaredDistance(ctx.farm)<=96*96 && w.isChunkLoaded(ctx.farm)) {
                return scanCropAround(ctx,ctx.farm,14,false);
            }
            return null;
        }

        static BlockPos findMatureCrop(SkillContext ctx) {
            var w=ctx.c.world;
            var origin=ctx.c.player.getBlockPos();
            // Ownership safeguard: ONLY harvest crops belonging to Alden's own farm — never village/foreign fields!
            var mainFarm=ctx.mainFarmTarget();
            if(mainFarm!=null && origin.getSquaredDistance(mainFarm)<=96*96 && w.isChunkLoaded(mainFarm)) {
                BlockPos near=scanCropAround(ctx,mainFarm,14,true);
                if(near!=null) return near;
            }
            if(ctx.farm!=null && !ctx.farm.equals(mainFarm) && origin.getSquaredDistance(ctx.farm)<=96*96 && w.isChunkLoaded(ctx.farm)) {
                return scanCropAround(ctx,ctx.farm,14,true);
            }
            return null;
        }

        private static boolean matchesCropState(BlockState st,boolean wantMature) {
            if(wantMature) {
                return (st.getBlock() instanceof CropBlock crop && crop.isMature(st)) ||
                       (st.isOf(Blocks.NETHER_WART) && st.get(NetherWartBlock.AGE)>=3);
            }
            return st.getBlock() instanceof CropBlock crop && !crop.isMature(st);
        }

        private static BlockPos scanCropAround(SkillContext ctx,BlockPos center,int radius,boolean wantMature) {
            var w=ctx.c.world;
            var origin=ctx.c.player.getBlockPos();
            BlockPos best=null;
            double bestSq=Double.POSITIVE_INFINITY;
            for(int dx=-radius;dx<=radius;dx++) {
                for(int dz=-radius;dz<=radius;dz++) {
                    int d2=dx*dx+dz*dz;
                    if(d2>radius*radius) continue;
                    int x=center.getX()+dx, z=center.getZ()+dz;
                    if(!w.isChunkLoaded(new BlockPos(x,center.getY(),z))) continue;
                    int topY=w.getTopY(net.minecraft.world.Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,x,z);
                    int dyTop=topY-center.getY();
                    if(dyTop>=-18 && dyTop<=10) {
                        var q=new BlockPos(x,topY,z);
                        if(!ctx.isRejected(q) && matchesCropState(w.getBlockState(q),wantMature) && ownCrop(ctx,q)) {
                            double sq=origin.getSquaredDistance(q);
                            if(sq<bestSq) { bestSq=sq; best=q; }
                        }
                    }
                    // Direct 3D band around center.Y so mature/growing crops under overhanging tree logs/fences are ALWAYS harvestable!
                    if(radius<=16 || d2<=256) {
                        for(int dy=-3;dy<=5;dy++) {
                            var q=new BlockPos(x,center.getY()+dy,z);
                            if(ctx.isRejected(q)) continue;
                            if(matchesCropState(w.getBlockState(q),wantMature) && ownCrop(ctx,q)) {
                                double sq=origin.getSquaredDistance(q);
                                if(sq<bestSq) { bestSq=sq; best=q; }
                            }
                        }
                    }
                }
            }
            return best;
        }

        /** Returns [crops, mature, maxAge, irrigatedTillable] via direct 3D scan around center.Y (immune to tree canopies & fences!). */
        static int[] patchStats(SkillContext ctx,BlockPos center,int radius) {
            var w=ctx.c.world;
            if(w==null || center==null) return new int[]{0,0,0,0};
            var seen=new HashSet<BlockPos>();
            int r=Math.min(radius,14);
            for(int dx=-r;dx<=r;dx++) {
                for(int dz=-r;dz<=r;dz++) {
                    if(dx*dx+dz*dz>r*r) continue;
                    int x=center.getX()+dx, z=center.getZ()+dz;
                    if(!w.isChunkLoaded(new BlockPos(x,center.getY(),z))) continue;
                    for(int dy=-3;dy<=4;dy++) {
                        var q=new BlockPos(x,center.getY()+dy,z);
                        if(ctx.isRejected(q)) continue;
                        var st=w.getBlockState(q);
                        if(st.getBlock() instanceof CropBlock || st.isOf(Blocks.NETHER_WART)) seen.add(q);
                    }
                }
            }
            int mature=0, maxAge=0;
            for(var q:seen) {
                if(!ownCrop(ctx,q)) continue;
                var st=w.getBlockState(q);
                if(st.getBlock() instanceof CropBlock crop) {
                    int age=crop.getAge(st);
                    if(age>maxAge) maxAge=age;
                    if(crop.isMature(st)) mature++;
                } else if(st.isOf(Blocks.NETHER_WART)) {
                    int age=st.get(NetherWartBlock.AGE);
                    if(age>maxAge) maxAge=age;
                    if(age>=3) mature++;
                }
            }
            int irrigated=0;
            for(int dx=-6;dx<=6;dx++) {
                for(int dz=-6;dz<=6;dz++) {
                    int x=center.getX()+dx, z=center.getZ()+dz;
                    if(!w.isChunkLoaded(new BlockPos(x,center.getY(),z))) continue;
                    for(int dy=-2;dy<=3;dy++) {
                        var q=new BlockPos(x,center.getY()+dy,z);
                        var st=w.getBlockState(q);
                        if((st.isOf(Blocks.FARMLAND) || st.isOf(Blocks.GRASS_BLOCK) || st.isOf(Blocks.DIRT)) &&
                           w.getFluidState(q.up()).isEmpty() && w.getBlockState(q.up()).isReplaceable() && isNearWater(ctx,q)) {
                            irrigated++;
                            break;
                        }
                    }
                }
            }
            return new int[]{seen.size(),mature,maxAge,irrigated};
        }

        /**
         * Scans a real loaded field around center using PastureRules.analyzeField (edge-connected hydrated planted tiles
         * separated from empty farmland, dry crops, and isolated 1-tile outposts). Returns null when unloaded (unknown!).
         */
        static PastureRules.FieldReport fieldReport(SkillContext ctx,BlockPos center,int radius) {
            var w=ctx.c.world;
            if(w==null || center==null || !w.isChunkLoaded(center)) return null;
            int r=Math.min(radius,12);
            int size=r*2+1;
            var grid=new PastureRules.PlotState[size][size];
            for(int gx=0;gx<size;gx++) {
                for(int gz=0;gz<size;gz++) {
                    grid[gx][gz]=PastureRules.PlotState.OTHER;
                    int wx=center.getX()+(gx-r), wz=center.getZ()+(gz-r);
                    if(!w.isChunkLoaded(new BlockPos(wx,center.getY(),wz))) continue;
                    // Scan direct 3D band around center.Y so trees/canopies never hide irrigated riverbank tiles!
                    for(int dy=-3;dy<=4;dy++) {
                        var ground=new BlockPos(wx,center.getY()+dy,wz);
                        var gst=w.getBlockState(ground);
                        var above=ground.up();
                        var ast=w.getBlockState(above);
                        if(gst.isOf(Blocks.FARMLAND)) {
                            if(!ownSoil(ctx,ground) || (ast.getBlock() instanceof CropBlock && !ownCrop(ctx,above))) break;
                            boolean hydrated=(gst.contains(FarmlandBlock.MOISTURE) && gst.get(FarmlandBlock.MOISTURE)>0) || isNearWater(ctx,ground);
                            if(ast.getBlock() instanceof CropBlock crop) {
                                if(hydrated) {
                                    grid[gx][gz]=crop.isMature(ast)?PastureRules.PlotState.MATURE_HYDRATED_CROP:PastureRules.PlotState.HYDRATED_CROP;
                                } else {
                                    grid[gx][gz]=PastureRules.PlotState.DRY_CROP;
                                }
                            } else if(w.isAir(above)) {
                                grid[gx][gz]=PastureRules.PlotState.EMPTY_FARMLAND;
                            }
                            break;
                        }
                        if((gst.isOf(Blocks.GRASS_BLOCK) || gst.isOf(Blocks.DIRT) || gst.isOf(Blocks.DIRT_PATH)) &&
                           !ctx.isRejected(ground) && !ctx.isProtected(ground) &&
                           w.getFluidState(above).isEmpty() && ast.isReplaceable() &&
                           (w.isSkyVisible(above) || w.getLightLevel(LightType.SKY,above)>=9) &&
                           isNearWater(ctx,ground)) {
                            grid[gx][gz]=PastureRules.PlotState.EXPANDABLE;
                            break;
                        }
                    }
                }
            }
            var result=PastureRules.analyzeField(grid);
            if(result.terrainLimited() && expandPlot(ctx,center,primaryPlot(ctx,center))!=null)
                return new PastureRules.FieldReport(result.connectedPlanted(),result.connectedMature(),
                    result.isolatedPlanted(),result.emptyFarmland(),result.dryCrops(),1,false);
            return result;
        }

        private static void registerPlantedFarm(SkillContext ctx,BlockPos farmlandPos,String verb) {
            int[] ps=patchStats(ctx,farmlandPos,12);
            var fr=fieldReport(ctx,farmlandPos,12);
            int connected=fr!=null?fr.connectedPlanted():ps[0];
            int empty=fr!=null?fr.emptyFarmland():0;
            int exp=fr!=null?fr.expandableAdjacent():ps[3];
            if(ctx.playerMemory!=null) ctx.playerMemory.onCropPlanted(ctx.c,farmlandPos,connected,ps[0],ps[1],ps[2],exp,empty);
            // Keep ctx.farm anchored to the persisted main field (never let a stray 1-tile plot overwrite the chosen main field!).
            BlockPos best=ctx.playerMemory!=null?ctx.playerMemory.rememberedFarm(ctx.c):farmlandPos;
            ctx.farm=best!=null?best:farmlandPos;
            ctx.b.memory.setProperty("farm",ctx.farm.toShortString());
            int[] stats=cropStats(ctx,48);
            System.out.println("FARM "+verb+" at "+farmlandPos.toShortString()+" (connected="+connected+", patch="+ps[0]+
                ", total="+stats[0]+", mature="+stats[1]+", empty="+empty+", expandable="+exp+", maxAge="+stats[2]+")");
        }

        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            var w=ctx.c.world;

            if(++staleTicks>600) {
                if(targetPlot!=null) ctx.reject(targetPlot);
                ctx.nav.clear();
                failReason="timeout";
                if(done==0) System.out.println("FARM fail mode="+mode+" reason="+failReason);
                return done>0?Status.SUCCEEDED:Status.FAILED;
            }

            if(pickupTicks>0) {
                pickupTicks++;
                var drops=w.getEntitiesByClass(ItemEntity.class,p.getBoundingBox().expand(4.5),e->e.isAlive());
                if(!drops.isEmpty() && pickupTicks<35) {
                    if(drops.get(0).distanceTo(p)>0.6) Walk.moveToward(ctx.c,drops.get(0).getPos(),false);
                    return Status.RUNNING;
                }
                pickupTicks=0;
                if(done>=maxBatch) { ctx.b.reward(25); return Status.SUCCEEDED; }
            }

            if(ctx.nav.active()) {
                ctx.label("Walking to farm ("+mode+")  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,false)==Walk.Navigator.StepResult.STUCK) {
                    if(targetPlot!=null) ctx.reject(targetPlot);
                    targetPlot=null;
                    if(++replans>8) {
                        failReason="nav_stuck";
                        if(done==0) System.out.println("FARM fail mode="+mode+" reason="+failReason);
                        return done>0?Status.SUCCEEDED:Status.FAILED;
                    }
                }
                return Status.RUNNING;
            }

            if(targetPlot==null) {
                targetPlot=switch(mode) {
                    case "seeds" -> findGrassTarget(ctx);
                    case "till" -> findTillablePlot(ctx);
                    case "plant" -> findEmptyFarmland(ctx);
                    case "grow" -> findImmatureCrop(ctx);
                    case "harvest" -> findMatureCrop(ctx);
                    default -> null;
                };
                if(targetPlot==null) {
                    failReason="no_plot";
                    if(done==0) System.out.println("FARM fail mode="+mode+" reason="+failReason);
                    return done>0?Status.SUCCEEDED:Status.FAILED;
                }
                aimTicks=0;
                Vec3d targetCenter=targetPlot.toCenterPos();
                if(p.getEyePos().distanceTo(targetCenter)>3.8 || p.getBlockPos().equals(targetPlot.up())) {
                    // Prefer same-level riverbank stand (|dy|<=2) so drops are collected right away; fallback to |dy|<=3!
                    boolean planned=ctx.nav.plan(w,p.getBlockPos(),
                        q->!q.equals(targetPlot.up()) && Math.abs(q.getY()-targetPlot.getY())<=2 &&
                           !w.getBlockState(q.down()).isOf(Blocks.FARMLAND) && !(w.getBlockState(q).getBlock() instanceof CropBlock) &&
                           Vec3d.ofBottomCenter(q).add(0,1.62,0).distanceTo(targetCenter)<=3.6,targetPlot,4500,96);
                    if(!planned) {
                        planned=ctx.nav.plan(w,p.getBlockPos(),
                            q->!q.equals(targetPlot.up()) && Math.abs(q.getY()-targetPlot.getY())<=3 &&
                               !w.getBlockState(q.down()).isOf(Blocks.FARMLAND) && !(w.getBlockState(q).getBlock() instanceof CropBlock) &&
                               Vec3d.ofBottomCenter(q).add(0,1.62,0).distanceTo(targetCenter)<=3.8,targetPlot,4500,96);
                    }
                    BlockPos endCell=planned?ctx.nav.route.peekLast():null;
                    boolean reaches=endCell!=null && Math.abs(endCell.getY()-targetPlot.getY())<=3 &&
                        Vec3d.ofBottomCenter(endCell).add(0,1.62,0).distanceTo(targetCenter)<=4.2;
                    if(!planned || !reaches) {
                        System.out.println("FARM "+mode+"_blocked at "+targetPlot.toShortString()+" reason=unreachable_plot (trying adjacent tile)");
                        ctx.nav.clear();
                        ctx.reject(targetPlot); targetPlot=null;
                        if(++replans>8) {
                            failReason="unreachable_plot";
                            if(done==0) System.out.println("FARM fail mode="+mode+" reason="+failReason);
                            return done>0?Status.SUCCEEDED:Status.FAILED;
                        }
                    }
                    return Status.RUNNING;
                }
            }

            if(p.getEyePos().distanceTo(targetPlot.toCenterPos())>4.3) {
                ctx.reject(targetPlot);
                targetPlot=null;
                if(++replans>8) {
                    failReason="out_of_reach";
                    if(done==0) System.out.println("FARM fail mode="+mode+" reason="+failReason);
                    return done>0?Status.SUCCEEDED:Status.FAILED;
                }
                return Status.RUNNING;
            }

            if("seeds".equals(mode)) {
                var st=w.getBlockState(targetPlot);
                if(st.isAir()) { done++; staleTicks=0; targetPlot=null; aimTicks=0; pickupTicks=1; return Status.RUNNING; }
                ctx.label("Gathering seeds ("+done+"/"+maxBatch+")");
                Walk.face(ctx.c,targetPlot.toCenterPos());
                ctx.c.interactionManager.attackBlock(targetPlot,Direction.UP);
                p.swingHand(Hand.MAIN_HAND);
                ctx.waitUntil=ctx.ticks+3;
                if(++aimTicks>10) {
                    ctx.reject(targetPlot); targetPlot=null; aimTicks=0;
                    if(++replans>8) {
                        failReason="occluded_plot";
                        if(done==0) System.out.println("FARM fail mode="+mode+" reason="+failReason);
                        return done>0?Status.SUCCEEDED:Status.FAILED;
                    }
                }
                return Status.RUNNING;
            }

            if("till".equals(mode)) {
                if(w.getBlockState(targetPlot).isOf(Blocks.WATER)) {
                    var dir=bankSupport(ctx,targetPlot);
                    if(dir==null || !bankSupplies(ctx) || aimTicks>=3 || p.isTouchingWater() ||
                       !w.getOtherEntities(null,new Box(targetPlot)).isEmpty()) {
                        ctx.reject(targetPlot);
                        targetPlot=null;
                        aimTicks=0;
                        if(++replans>8) { failReason="blocked_bank"; return done>0?Status.SUCCEEDED:Status.FAILED; }
                        return Status.RUNNING;
                    }
                    if(!p.getMainHandStack().isOf(Items.DIRT)) {
                        if(!ctx.selectMatching(st->st.isOf(Items.DIRT))) return Status.FAILED;
                        ctx.waitUntil=ctx.ticks+2;
                        return Status.RUNNING;
                    }
                    var support=targetPlot.offset(dir);
                    var face=dir.getOpposite();
                    Vec3d hit=support.toCenterPos().offset(face,0.5);
                    Walk.face(ctx.c,hit);
                    ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,new BlockHitResult(hit,face,support,false));
                    p.swingHand(Hand.MAIN_HAND);
                    aimTicks++;
                    ctx.waitUntil=ctx.ticks+6;
                    ctx.label("Extending irrigated bank");
                    System.out.println("FARM bank placement attempt at "+targetPlot.toShortString());
                    return Status.RUNNING; // Require a block update before tilling or crediting any crop.
                }
                if(w.getBlockState(targetPlot).isOf(Blocks.FARMLAND)) {
                    if(targetPlot.equals(hoeAttempt) && w.isAir(targetPlot.up()) && ctx.playerMemory!=null) {
                        ctx.playerMemory.recordTile(ctx.c,targetPlot,"");
                        hoeAttempt=null;
                    }
                    if(!ownSoil(ctx,targetPlot)) return Status.FAILED;
                    if(ctx.farm==null || p.getBlockPos().getSquaredDistance(ctx.farm)>128*128) {
                        ctx.farm=targetPlot;
                        ctx.b.memory.setProperty("farm",targetPlot.toShortString());
                        ctx.b.remember("Started a crop farm by the water at "+targetPlot.toShortString()+".");
                    }
                    // Immediately plant a carried seed onto the freshly tilled farmland (syncing hotbar first so server receives exact slot!).
                    if(w.isAir(targetPlot.up()) && ctx.hasPlantableSeeds() && aimTicks<8) {
                        if(!SkillContext.isCropSeed(p.getMainHandStack())) {
                            ctx.selectMatching(SkillContext::isCropSeed);
                            ctx.waitUntil=ctx.ticks+2;
                            return Status.RUNNING;
                        }
                        Vec3d top=Vec3d.ofCenter(targetPlot).add(0,0.47,0);
                        Walk.face(ctx.c,top);
                        sow(ctx,targetPlot,top);
                        ctx.waitUntil=ctx.ticks+5;
                        aimTicks++;
                        return Status.RUNNING;
                    }
                    if(ownCrop(ctx,targetPlot.up())) {
                        registerPlantedFarm(ctx,targetPlot,"tilled+planted");
                    } else if(ctx.hasPlantableSeeds()) {
                        ctx.reject(targetPlot);
                        targetPlot=null;
                        aimTicks=0;
                        failReason="plant_unconfirmed";
                        if(++replans>8) return done>0?Status.SUCCEEDED:Status.FAILED;
                        return Status.RUNNING;
                    }
                    done++;
                    targetPlot=null;
                    aimTicks=0;
                    return done>=maxBatch?Status.SUCCEEDED:Status.RUNNING;
                }
                if(!ctx.selectMatching(s->s.getItem() instanceof HoeItem)) return Status.FAILED;
                // Clear tall grass above target plot first if present.
                if(!w.isAir(targetPlot.up()) && w.getBlockState(targetPlot.up()).isReplaceable()) {
                    Walk.face(ctx.c,targetPlot.up().toCenterPos());
                    ctx.c.interactionManager.attackBlock(targetPlot.up(),Direction.UP);
                    p.swingHand(Hand.MAIN_HAND);
                    ctx.waitUntil=ctx.ticks+3;
                    if(++aimTicks>8) { ctx.reject(targetPlot); targetPlot=null; aimTicks=0; }
                    return Status.RUNNING;
                }
                ctx.label("Tilling farmland ("+done+"/"+maxBatch+")");
                Vec3d top=Vec3d.ofCenter(targetPlot).add(0,0.5,0);
                Walk.face(ctx.c,top);
                // Direct Direction.UP interactBlock guarantees tilling succeeds even when standing at a shallow angle!
                if(ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,new BlockHitResult(top,Direction.UP,targetPlot,false)).isAccepted()) hoeAttempt=targetPlot;
                p.swingHand(Hand.MAIN_HAND);
                ctx.waitUntil=ctx.ticks+8;
                if(++aimTicks>12) { ctx.reject(targetPlot); targetPlot=null; aimTicks=0; }
                return Status.RUNNING;
            }

            if("plant".equals(mode)) {
                if(ownCrop(ctx,targetPlot.up())) {
                    registerPlantedFarm(ctx,targetPlot,"planted");
                    done++; targetPlot=null; aimTicks=0;
                    return done>=maxBatch?Status.SUCCEEDED:Status.RUNNING;
                }
                if(!SkillContext.isCropSeed(p.getMainHandStack())) {
                    if(!ctx.selectMatching(SkillContext::isCropSeed)) return done>0?Status.SUCCEEDED:Status.FAILED;
                    ctx.waitUntil=ctx.ticks+2;
                    return Status.RUNNING;
                }
                ctx.label("Planting crops ("+done+"/"+maxBatch+")");
                Vec3d top=Vec3d.ofCenter(targetPlot).add(0,0.47,0);
                Walk.face(ctx.c,top);
                // Direct Direction.UP hit on top of FARMLAND (side-face clicks on 15/16-tall farmland do nothing in Minecraft!).
                sow(ctx,targetPlot,top);
                ctx.waitUntil=ctx.ticks+6;
                if(++aimTicks>12) { ctx.reject(targetPlot); targetPlot=null; aimTicks=0; }
                return Status.RUNNING;
            }

            if("grow".equals(mode)) {
                if(!ownCrop(ctx,targetPlot)) return Status.FAILED;
                var st=w.getBlockState(targetPlot);
                if(!(st.getBlock() instanceof CropBlock crop) || crop.isMature(st)) {
                    System.out.println("FARM bonemealed_mature at "+targetPlot.toShortString());
                    done++; targetPlot=null; aimTicks=0;
                    return done>=maxBatch?Status.SUCCEEDED:Status.RUNNING;
                }
                if(!p.getMainHandStack().isOf(Items.BONE_MEAL)) {
                    if(!ctx.select(Items.BONE_MEAL)) return done>0?Status.SUCCEEDED:Status.FAILED;
                    ctx.waitUntil=ctx.ticks+2;
                    return Status.RUNNING;
                }
                ctx.label("Fertilizing crops ("+done+"/"+maxBatch+")");
                Vec3d top=Vec3d.ofCenter(targetPlot);
                Walk.face(ctx.c,top);
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,new BlockHitResult(top,Direction.UP,targetPlot,false));
                p.swingHand(Hand.MAIN_HAND);
                ctx.waitUntil=ctx.ticks+6;
                if(++aimTicks>12) { ctx.reject(targetPlot); targetPlot=null; aimTicks=0; }
                return Status.RUNNING;
            }

            if("harvest".equals(mode)) {
                var st=w.getBlockState(targetPlot);
                if(st.isAir()) {
                    // Replant immediately on the farmland beneath using direct Direction.UP hit!
                    var below=targetPlot.down();
                    if(w.getBlockState(below).isOf(Blocks.FARMLAND) && ctx.selectMatching(SkillContext::isCropSeed)) {
                        Vec3d top=Vec3d.ofCenter(below).add(0,0.47,0);
                        Walk.face(ctx.c,top);
                        sow(ctx,below,top);
                        // Report the replant only after the matching block has appeared.
                        if(ownCrop(ctx,targetPlot)) registerPlantedFarm(ctx,below,"harvested+replanted");
                    } else {
                        System.out.println("FARM harvested at "+targetPlot.toShortString());
                    }
                    done++;
                    targetPlot=null;
                    pickupTicks=1;
                    return Status.RUNNING;
                }
                if(!ownCrop(ctx,targetPlot)) return Status.FAILED;
                // Strict mature-only guard: NEVER break an immature crop!
                boolean isMature=(st.getBlock() instanceof CropBlock crop && crop.isMature(st)) ||
                    (st.isOf(Blocks.NETHER_WART) && st.get(NetherWartBlock.AGE)>=3);
                if(!isMature) {
                    targetPlot=null;
                    return done>0?Status.SUCCEEDED:Status.RUNNING;
                }
                ctx.label("Harvesting crops ("+done+"/"+maxBatch+")");
                Walk.face(ctx.c,targetPlot.toCenterPos());
                // Instant-break mature crops directly via interactionManager.attackBlock (never stalls on END_CLIENT_TICK attackKey timing!).
                ctx.c.interactionManager.attackBlock(targetPlot,Direction.UP);
                p.swingHand(Hand.MAIN_HAND);
                ctx.waitUntil=ctx.ticks+3;
                if(++aimTicks>10) { ctx.reject(targetPlot); targetPlot=null; aimTicks=0; }
                return Status.RUNNING;
            }

            return Status.FAILED;
        }
    }

    // -------------------------------------------------------------------------
    // 3. Universal Animal Husbandry: breed(<animal>) via AnimalEntity.isBreedingItem()
    // -------------------------------------------------------------------------
    static final class BreedSkill implements Skill {
        private final String query;
        private final List<AnimalEntity> pair=new ArrayList<>();
        private int idx, chaseTicks, interactAttempts, prevCount;

        BreedSkill(String animal) {
            this.query=Objects.toString(animal,"").toLowerCase(Locale.ROOT).strip();
        }

        public String id() { return "breed"; }
        public String project() { return "Breed "+query; }
        public boolean worldModifying() { return false; }

        static List<AnimalEntity> findBreedablePair(SkillContext ctx,String species) {
            var p=ctx.c.player;
            var w=ctx.c.world;
            if(p==null || w==null) return List.of();
            var candidates=new ArrayList<AnimalEntity>();
            for(var e:w.getEntities()) {
                if(!(e instanceof AnimalEntity a) || !a.isAlive() || a.isBaby()) continue;
                if(p.squaredDistanceTo(a)>32*32) continue;
                if(ctx.ticks<ctx.bredUntilTick.getOrDefault(a.getId(),0)) continue;
                String name=a.getType().getName().getString().toLowerCase(Locale.ROOT).replace(' ','_');
                if(!species.isEmpty() && !name.equals(species) && !name.contains(species)) continue;
                candidates.add(a);
            }
            if(candidates.size()<2) return List.of();
            candidates.sort(Comparator.comparingDouble(p::distanceTo));
            var sample=candidates.get(0);
            int foodCount=0;
            for(var s:p.getInventory().main) if(!s.isEmpty() && sample.isBreedingItem(s)) foodCount+=s.getCount();
            if(foodCount<2) return List.of();
            return List.of(candidates.get(0),candidates.get(1));
        }

        public boolean canRun(SkillContext ctx) { return findBreedablePair(ctx,query).size()==2; }
        public boolean isSatisfied(SkillContext ctx) { return idx>=2; }

        public void onStart(SkillContext ctx) {
            pair.clear();
            pair.addAll(findBreedablePair(ctx,query));
            idx=0; chaseTicks=0; interactAttempts=0; prevCount=-1;
            ctx.nav.clear();
            ctx.intent(project(),"Breeding "+query+" to grow the herd.");
        }

        public Status tick(SkillContext ctx) {
            if(idx>=pair.size() || pair.size()<2) {
                if(idx>=2) {
                    ctx.b.reward(35);
                    System.out.println("BREED "+query+" at "+ctx.c.player.getBlockPos().toShortString());
                    Journal.say("Farm","Bred "+query+" to expand my herd.");
                    return Status.SUCCEEDED;
                }
                return Status.FAILED;
            }
            var p=ctx.c.player;
            var target=pair.get(idx);
            if(!target.isAlive() || target.isRemoved()) return Status.FAILED;
            if(!ctx.selectMatching(target::isBreedingItem)) return Status.FAILED;

            if(prevCount>=0) {
                int nowCount=p.getMainHandStack().getCount();
                if(nowCount<prevCount) {
                    ctx.bredUntilTick.put(target.getId(),ctx.ticks+6000);
                    idx++; interactAttempts=0; prevCount=-1; chaseTicks=0;
                    return Status.RUNNING;
                }
                if(++interactAttempts>=2) {
                    // Server-side breeding cooldown active; back off 30s so we don't loop!
                    ctx.bredUntilTick.put(target.getId(),ctx.ticks+600);
                    return idx>0?Status.SUCCEEDED:Status.FAILED;
                }
                prevCount=-1;
            }

            if(++chaseTicks>180) return Status.FAILED;
            ctx.label("Breeding "+query+" ("+idx+"/2)");
            Walk.face(ctx.c,target.getEyePos());
            if(p.distanceTo(target)<=3.2) {
                prevCount=p.getMainHandStack().getCount();
                ctx.c.interactionManager.interactEntity(p,target,Hand.MAIN_HAND);
                p.swingHand(Hand.MAIN_HAND);
                ctx.waitUntil=ctx.ticks+10;
                return Status.RUNNING;
            }
            if(!ctx.nav.active() || chaseTicks%12==0)
                ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(target.getBlockPos())<=4,target.getBlockPos(),400,26);
            ctx.nav.follow(ctx.c,false);
            return Status.RUNNING;
        }
    }

    // -------------------------------------------------------------------------
    // 3b. Universal Gate-Safe Livestock Herding: herd(<species>) via AnimalEntity.isBreedingItem()
    //     Verifies a real bounded pen via collision-aware flood fill (PastureRules), lures one tracked adult
    //     through the gate without sprinting, closes from inside, detaches lure, exits & recloses, and verifies inside!
    // -------------------------------------------------------------------------
    static final class HerdSkill implements Skill {
        record VerifiedPen(BlockPos center,BlockPos gatePos,BlockPos insideSpot,BlockPos outsideSpot,
                           Set<Long> interiorColumns,int floorY,int interiorArea) {
            boolean containsFullBox(Box box) {
                if(box==null) return false;
                if(box.minY<floorY-1.5 || box.minY>floorY+2.5) return false;
                int minX=MathHelper.floor(box.minX+0.05), maxX=MathHelper.floor(box.maxX-0.05);
                int minZ=MathHelper.floor(box.minZ+0.05), maxZ=MathHelper.floor(box.maxZ-0.05);
                for(int x=minX;x<=maxX;x++) for(int z=minZ;z<=maxZ;z++) {
                    if(!interiorColumns.contains(columnKey(x,z))) return false;
                }
                return true;
            }
        }

        private enum Stage { APPROACH, LEAD_TO_GATE, ENTER_PEN, CLOSE_AND_DETACH, EXIT_AND_RECLOSE }

        private final String query;
        private VerifiedPen pen;
        private AnimalEntity target;
        private Stage stage=Stage.APPROACH;
        private int totalTicks, waitTicks, navFails;
        private boolean gateOpenedByUs;
        private String failReason="";

        HerdSkill(String species) {
            this.query=Objects.toString(species,"cow").toLowerCase(Locale.ROOT).strip();
        }

        public String id() { return "herd"; }
        public String project() { return "Herd "+query; }
        public boolean worldModifying() { return false; }
        public String failureReason() { return failReason; }

        static long columnKey(int x,int z) { return (((long)x)<<32) | (z & 0xffffffffL); }

        private static boolean isFenceOrWall(BlockState st) {
            return st.getBlock() instanceof FenceBlock || st.getBlock() instanceof WallBlock || st.isIn(BlockTags.FENCES);
        }

        /** Verifies a real bounded pasture enclosure centered around a FenceGateBlock via PastureRules flood-fill. */
        static VerifiedPen verifyPenFromGate(net.minecraft.client.world.ClientWorld w,BlockPos gatePos) {
            if(w==null || gatePos==null || !w.isChunkLoaded(gatePos)) return null;
            if(!(w.getBlockState(gatePos).getBlock() instanceof FenceGateBlock)) return null;
            int floorY=gatePos.getY();
            for(var d:Direction.Type.HORIZONTAL) {
                var seed=gatePos.offset(d);
                if(!w.isChunkLoaded(seed) || !Walk.safe(w,seed)) continue;
                int half=9, size=half*2+1;
                var grid=new PastureRules.Cell[size][size];
                int baseX=seed.getX()-half, baseZ=seed.getZ()-half;
                for(int gx=0;gx<size;gx++) {
                    for(int gz=0;gz<size;gz++) {
                        var q=new BlockPos(baseX+gx,floorY,baseZ+gz);
                        if(!w.isChunkLoaded(q)) { grid[gx][gz]=PastureRules.Cell.BLOCKED; continue; }
                        var st=w.getBlockState(q);
                        var up=w.getBlockState(q.up());
                        var dn=w.getBlockState(q.down());
                        if(st.getBlock() instanceof FenceGateBlock) {
                            grid[gx][gz]=PastureRules.Cell.GATE;
                        } else if(isFenceOrWall(st) || (!st.getCollisionShape(w,q).isEmpty() && !up.getCollisionShape(w,q.up()).isEmpty())) {
                            grid[gx][gz]=PastureRules.Cell.WALL;
                        } else if(!st.getFluidState().isEmpty() || Walk.hazard(st) || Walk.hazard(dn)) {
                            grid[gx][gz]=PastureRules.Cell.BLOCKED;
                        } else if(!st.getCollisionShape(w,q).isEmpty() && up.getCollisionShape(w,q.up()).isEmpty()) {
                            // 1-block raised ledge next to fence lets cows step up and jump over the fence!
                            boolean adjFence=false;
                            for(var fd:Direction.Type.HORIZONTAL) {
                                if(isFenceOrWall(w.getBlockState(q.offset(fd))) || isFenceOrWall(w.getBlockState(q.offset(fd).up()))) {
                                    adjFence=true; break;
                                }
                            }
                            grid[gx][gz]=adjFence?PastureRules.Cell.STEP_OUT:PastureRules.Cell.WALL;
                        } else if(Walk.safe(w,q)) {
                            grid[gx][gz]=PastureRules.Cell.FLOOR;
                        } else {
                            grid[gx][gz]=PastureRules.Cell.BLOCKED;
                        }
                    }
                }
                var enc=PastureRules.verifyEnclosure(grid,half,half);
                if(enc.valid()) {
                    var cols=new HashSet<Long>();
                    long sumX=0, sumZ=0;
                    for(int[] cell:enc.interior()) {
                        int wx=baseX+cell[0], wz=baseZ+cell[1];
                        cols.add(columnKey(wx,wz));
                        sumX+=wx; sumZ+=wz;
                    }
                    BlockPos center=new BlockPos((int)Math.round(sumX/(double)enc.interior().size()),floorY,
                        (int)Math.round(sumZ/(double)enc.interior().size()));
                    BlockPos insideSpot=gatePos.offset(d,2);
                    if(!cols.contains(columnKey(insideSpot.getX(),insideSpot.getZ()))) insideSpot=center;
                    BlockPos outsideSpot=gatePos.offset(d.getOpposite(),2);
                    if(!Walk.safe(w,outsideSpot)) outsideSpot=gatePos.offset(d.getOpposite());
                    return new VerifiedPen(center,gatePos,insideSpot,outsideSpot,cols,floorY,enc.interiorArea());
                }
            }
            return null;
        }

        /** Finds a verified bounded pen owned by this bot's homestead/farm/pasture (never hijacks unrelated player pens far away!). */
        static VerifiedPen scanVerifiedPen(SkillContext ctx) {
            var w=ctx.c.world;
            var p=ctx.c.player;
            if(w==null || p==null) return null;
            var anchors=new ArrayList<BlockPos>();
            if(ctx.playerMemory!=null) {
                var saved=ctx.playerMemory.rememberedStation(ctx.c,"pasture");
                if(saved!=null) anchors.add(saved);
            }
            if(ctx.mindset!=null && ctx.mindset.activeBuild!=null && ctx.mindset.activeBuild.hasAnchor) {
                anchors.add(new BlockPos(ctx.mindset.activeBuild.anchorX,ctx.mindset.activeBuild.anchorY,ctx.mindset.activeBuild.anchorZ));
            }
            var camp=ctx.campAnchor();
            if(camp!=null) anchors.add(camp);
            if(ctx.farm!=null) anchors.add(ctx.farm);
            if(anchors.isEmpty()) return null;

            var origin=p.getBlockPos();
            VerifiedPen best=null;
            double bestDist=Double.POSITIVE_INFINITY;
            for(var anchor:anchors) {
                if(origin.getSquaredDistance(anchor)>96*96 || !w.isChunkLoaded(anchor)) continue;
                for(int dx=-24;dx<=24;dx++) {
                    for(int dz=-24;dz<=24;dz++) {
                        if(dx*dx+dz*dz>24*24) continue;
                        for(int dy=-4;dy<=6;dy++) {
                            var q=anchor.add(dx,dy,dz);
                            if(!w.isChunkLoaded(q)) continue;
                            if(!(w.getBlockState(q).getBlock() instanceof FenceGateBlock)) continue;
                            var cand=verifyPenFromGate(w,q);
                            if(cand!=null) {
                                double d=origin.getSquaredDistance(cand.center);
                                if(d<bestDist) { bestDist=d; best=cand; }
                            }
                        }
                    }
                }
            }
            return best;
        }

        /** Counts [distinctAdultsInside, calvesInside] of a species whose full bounding box is inside pen. */
        static int[] countInsidePen(net.minecraft.client.world.ClientWorld w,VerifiedPen pen,String species) {
            if(w==null || pen==null) return new int[]{0,0};
            var adults=new HashSet<Integer>();
            var babies=new HashSet<Integer>();
            for(var e:w.getEntities()) {
                if(!(e instanceof AnimalEntity a) || !a.isAlive()) continue;
                String name=a.getType().getName().getString().toLowerCase(Locale.ROOT).replace(' ','_');
                if(!species.isEmpty() && !name.equals(species) && !name.contains(species)) continue;
                if(!pen.containsFullBox(a.getBoundingBox())) continue;
                if(a.isBaby()) babies.add(a.getId()); else adults.add(a.getId());
            }
            return new int[]{adults.size(),babies.size()};
        }

        static AnimalEntity findOutsideCandidate(SkillContext ctx,VerifiedPen pen,String species) {
            var p=ctx.c.player;
            var w=ctx.c.world;
            if(p==null || w==null || pen==null) return null;
            AnimalEntity best=null;
            double bestDist=Double.POSITIVE_INFINITY;
            for(var e:w.getEntities()) {
                if(!(e instanceof AnimalEntity a) || !a.isAlive() || a.isBaby() || a.hasCustomName()) continue;
                if(pen.containsFullBox(a.getBoundingBox())) continue;
                String name=a.getType().getName().getString().toLowerCase(Locale.ROOT).replace(' ','_');
                if(!species.isEmpty() && !name.equals(species) && !name.contains(species)) continue;
                if(p.squaredDistanceTo(a)>56*56 || !Skills.HuntSkill.isReachablePrey(ctx.c,a)) continue;
                boolean hasLure=false;
                for(var s:p.getInventory().main) if(!s.isEmpty() && a.isBreedingItem(s)) { hasLure=true; break; }
                if(!hasLure) continue;
                double d=p.squaredDistanceTo(a);
                if(d<bestDist) { bestDist=d; best=a; }
            }
            return best;
        }

        private static boolean setGateOpen(SkillContext ctx,BlockPos gatePos,boolean wantOpen) {
            var w=ctx.c.world;
            var p=ctx.c.player;
            if(w==null || p==null || gatePos==null) return false;
            var st=w.getBlockState(gatePos);
            if(!(st.getBlock() instanceof FenceGateBlock)) return false;
            boolean isOpen=Boolean.TRUE.equals(st.get(FenceGateBlock.OPEN));
            if(isOpen==wantOpen) return true;
            if(p.getEyePos().distanceTo(gatePos.toCenterPos())>4.4) return false;
            Walk.face(ctx.c,gatePos.toCenterPos());
            ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,new BlockHitResult(gatePos.toCenterPos(),Direction.UP,gatePos,false));
            p.swingHand(Hand.MAIN_HAND);
            ctx.waitUntil=ctx.ticks+5;
            return true;
        }

        private static void selectNonBreedingSlot(SkillContext ctx,AnimalEntity animal) {
            var inv=ctx.c.player.getInventory();
            for(int i=0;i<9;i++) {
                var s=inv.getStack(i);
                if(s.isEmpty() || !animal.isBreedingItem(s)) { inv.selectedSlot=i; return; }
            }
        }

        public boolean canRun(SkillContext ctx) {
            var p=scanVerifiedPen(ctx);
            return p!=null && findOutsideCandidate(ctx,p,query)!=null;
        }

        public boolean isSatisfied(SkillContext ctx) { return false; }

        public void onStart(SkillContext ctx) {
            totalTicks=0; waitTicks=0; navFails=0; gateOpenedByUs=false; failReason="";
            stage=Stage.APPROACH;
            pen=scanVerifiedPen(ctx);
            target=pen!=null?findOutsideCandidate(ctx,pen,query):null;
            ctx.nav.clear();
            ctx.intent(project(),"Luring "+query+" into bounded pasture.");
        }

        public void onStop(SkillContext ctx) {
            // Never leave the pasture gate open on combat/dusk interruption!
            if(gateOpenedByUs && pen!=null) {
                setGateOpen(ctx,pen.gatePos,false);
                gateOpenedByUs=false;
            }
        }

        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            var w=ctx.c.world;
            if(pen==null || target==null || !target.isAlive() || target.isRemoved()) {
                failReason="target_lost";
                return Status.FAILED;
            }
            if(++totalTicks>1400) {
                failReason="timeout";
                return Status.FAILED;
            }

            if(stage==Stage.APPROACH) {
                if(!ctx.selectMatching(target::isBreedingItem)) { failReason="no_lure"; return Status.FAILED; }
                double dist=p.distanceTo(target);
                if(dist<=4.0) {
                    Walk.face(ctx.c,target.getEyePos());
                    if(++waitTicks>=10) { stage=Stage.LEAD_TO_GATE; waitTicks=0; ctx.nav.clear(); }
                    return Status.RUNNING;
                }
                ctx.label("Approaching "+query+" ("+Math.round(dist)+"m)");
                if(!ctx.nav.active() || totalTicks%20==0) {
                    ctx.nav.plan(w,p.getBlockPos(),q->q.getSquaredDistance(target.getBlockPos())<=9,target.getBlockPos(),2500,60);
                }
                if(ctx.nav.follow(ctx.c,false)==Walk.Navigator.StepResult.STUCK && ++navFails>4) {
                    failReason="approach_stuck"; return Status.FAILED;
                }
                return Status.RUNNING;
            }

            if(stage==Stage.LEAD_TO_GATE) {
                if(!ctx.selectMatching(target::isBreedingItem)) { failReason="no_lure"; return Status.FAILED; }
                double animalDist=p.distanceTo(target);
                if(animalDist>14.0) { stage=Stage.APPROACH; waitTicks=0; ctx.nav.clear(); return Status.RUNNING; }
                if(animalDist>6.2) {
                    // Pause and face the cow so TemptGoal keeps it trotting right behind us!
                    ctx.label("Waiting for "+query+" ("+Math.round(animalDist)+"m)");
                    Walk.face(ctx.c,target.getEyePos());
                    return Status.RUNNING;
                }
                if(p.getBlockPos().getSquaredDistance(pen.outsideSpot)<=6) {
                    ctx.nav.clear();
                    stage=Stage.ENTER_PEN;
                    waitTicks=0;
                    return Status.RUNNING;
                }
                ctx.label("Leading "+query+" to pasture gate");
                if(!ctx.nav.active() || totalTicks%25==0) {
                    ctx.nav.plan(w,p.getBlockPos(),q->q.getSquaredDistance(pen.outsideSpot)<=4,pen.outsideSpot,3000,64);
                }
                // Walk WITHOUT sprinting so lured cows never lose TemptGoal!
                if(ctx.nav.follow(ctx.c,false)==Walk.Navigator.StepResult.STUCK && ++navFails>5) {
                    failReason="lead_stuck"; return Status.FAILED;
                }
                return Status.RUNNING;
            }

            if(stage==Stage.ENTER_PEN) {
                if(!ctx.selectMatching(target::isBreedingItem)) { failReason="no_lure"; return Status.FAILED; }
                var gSt=w.getBlockState(pen.gatePos);
                if(gSt.getBlock() instanceof FenceGateBlock && !Boolean.TRUE.equals(gSt.get(FenceGateBlock.OPEN))) {
                    if(p.getEyePos().distanceTo(pen.gatePos.toCenterPos())<=4.2) {
                        setGateOpen(ctx,pen.gatePos,true);
                        gateOpenedByUs=true;
                        return Status.RUNNING;
                    }
                    Walk.moveToward(ctx.c,pen.outsideSpot.toCenterPos(),false);
                    return Status.RUNNING;
                }
                if(pen.containsFullBox(target.getBoundingBox())) {
                    stage=Stage.CLOSE_AND_DETACH;
                    waitTicks=0;
                    ctx.nav.clear();
                    return Status.RUNNING;
                }
                ctx.label("Guiding "+query+" through gate");
                if(p.getBlockPos().getSquaredDistance(pen.insideSpot)>4) {
                    Walk.moveToward(ctx.c,pen.insideSpot.toCenterPos(),false);
                } else {
                    Walk.face(ctx.c,target.getEyePos());
                    if(++waitTicks>160) { failReason="cow_refused_gate"; return Status.FAILED; }
                }
                return Status.RUNNING;
            }

            if(stage==Stage.CLOSE_AND_DETACH) {
                ctx.label("Securing "+query+" inside pen");
                var gSt=w.getBlockState(pen.gatePos);
                if(gSt.getBlock() instanceof FenceGateBlock && Boolean.TRUE.equals(gSt.get(FenceGateBlock.OPEN))) {
                    if(p.getEyePos().distanceTo(pen.gatePos.toCenterPos())>4.0) {
                        Walk.moveToward(ctx.c,pen.gatePos.toCenterPos(),false);
                        return Status.RUNNING;
                    }
                    setGateOpen(ctx,pen.gatePos,false);
                    gateOpenedByUs=false;
                    return Status.RUNNING;
                }
                // Switch off breeding item so cow stops crowding the gate!
                selectNonBreedingSlot(ctx,target);
                double cowGateDist=target.getPos().distanceTo(pen.gatePos.toCenterPos());
                if(cowGateDist>=2.0 || ++waitTicks>=40) {
                    stage=Stage.EXIT_AND_RECLOSE;
                    waitTicks=0;
                }
                return Status.RUNNING;
            }

            // EXIT_AND_RECLOSE: open gate briefly, step outside, immediately reclose, and re-verify cow remains inside!
            selectNonBreedingSlot(ctx,target);
            ctx.label("Exiting & reclosing pasture gate");
            boolean playerInside=pen.containsFullBox(p.getBoundingBox());
            if(playerInside) {
                var gSt=w.getBlockState(pen.gatePos);
                if(gSt.getBlock() instanceof FenceGateBlock && !Boolean.TRUE.equals(gSt.get(FenceGateBlock.OPEN))) {
                    if(p.getEyePos().distanceTo(pen.gatePos.toCenterPos())>4.0) {
                        Walk.moveToward(ctx.c,pen.gatePos.toCenterPos(),false);
                        return Status.RUNNING;
                    }
                    setGateOpen(ctx,pen.gatePos,true);
                    gateOpenedByUs=true;
                    return Status.RUNNING;
                }
                Walk.moveToward(ctx.c,pen.outsideSpot.toCenterPos(),false);
                return Status.RUNNING;
            }
            var gSt=w.getBlockState(pen.gatePos);
            if(gSt.getBlock() instanceof FenceGateBlock && Boolean.TRUE.equals(gSt.get(FenceGateBlock.OPEN))) {
                if(p.getEyePos().distanceTo(pen.gatePos.toCenterPos())>4.2) {
                    Walk.moveToward(ctx.c,pen.gatePos.toCenterPos(),false);
                    return Status.RUNNING;
                }
                setGateOpen(ctx,pen.gatePos,false);
                gateOpenedByUs=false;
                return Status.RUNNING;
            }
            // Final verification: tracked cow's full bounding box MUST remain inside after gate reclosed!
            if(pen.containsFullBox(target.getBoundingBox())) {
                int[] counts=countInsidePen(w,pen,query);
                if(ctx.playerMemory!=null) ctx.playerMemory.onPastureVerified(ctx.c,pen.center,counts[0],counts[1],pen.interiorArea);
                ctx.b.reward(35);
                System.out.println("HERD penned "+query+" at "+pen.center.toShortString()+" (adults="+counts[0]+", calves="+counts[1]+", area="+pen.interiorArea+")");
                Journal.say("Farm","Guided a "+query+" safely into my fenced pasture ("+counts[0]+" inside)!");
                return Status.SUCCEEDED;
            }
            failReason="escaped_on_exit";
            return Status.FAILED;
        }
    }

    // -------------------------------------------------------------------------
    // 4. Universal Chest/Barrel Storage: store("deposit" | "withdraw")
    // -------------------------------------------------------------------------
    static final class StoreSkill implements Skill {
        private final String mode;
        private int retries, replans, totalTicks;

        StoreSkill(String mode) {
            this.mode="withdraw".equalsIgnoreCase(mode)?"withdraw":"deposit";
        }

        public String id() { return "store"; }
        public String project() { return "Chest ("+mode+")"; }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) { return ctx.hasLocalChest(); }
        public boolean isSatisfied(SkillContext ctx) { return ctx.chestDone; }

        public void onStart(SkillContext ctx) {
            retries=0; replans=0; totalTicks=0;
            ctx.chestDone=false;
            ctx.pendingChestMode=mode;
            ctx.nav.clear();
            ctx.intent(project(),"Heading to chest to "+mode+" items.");
        }

        public Status tick(SkillContext ctx) {
            if(ctx.chestDone) { ctx.b.reward(15); return Status.SUCCEEDED; }
            if(ctx.pendingChestMode.isEmpty()) return Status.FAILED;
            if(!ctx.hasLocalChest() || ctx.chest==null || ++totalTicks>360) return Status.FAILED;
            var p=ctx.c.player;
            if(ctx.nav.active()) {
                ctx.label("Walking to chest  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK && ++replans>3) {
                    ctx.markStationUnreachable(ctx.chest,1800);
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            if(p.getEyePos().distanceTo(ctx.chest.toCenterPos())>4.0) {
                if(++replans>3 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(ctx.chest)<=6,ctx.chest,3000,64)) {
                    ctx.markStationUnreachable(ctx.chest,1800);
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            ctx.label("Opening chest ("+mode+")");
            Walk.face(ctx.c,ctx.chest.toCenterPos());
            var hit=ctx.eyeRaycast(ctx.chest);
            if(hit!=null && hit.getBlockPos().equals(ctx.chest)) {
                ctx.chestTicks=0;
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                ctx.waitUntil=ctx.ticks+15;
                if(++retries>3) {
                    // Lid likely blocked by solid block above -> reject this chest!
                    ctx.reject(ctx.chest);
                    return Status.FAILED;
                }
            } else if(++retries==8 && p.getEyePos().distanceTo(ctx.chest.toCenterPos())<=3.8) {
                ctx.chestTicks=0;
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,new BlockHitResult(ctx.chest.toCenterPos(),Direction.UP,ctx.chest,false));
                ctx.waitUntil=ctx.ticks+15;
            } else if(retries>36) return Status.FAILED;
            return Status.RUNNING;
        }
    }
}
