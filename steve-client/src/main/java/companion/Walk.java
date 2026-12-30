package companion;

import java.util.*;
import java.util.function.Predicate;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.util.math.*;

/**
 * Minecraft terrain adapter over AStar with slab/stair support, 2-block drops,
 * cliff/hazard avoidance, and Navigator stuck recovery. Never digs or places blocks.
 */
final class Walk {

    static boolean hazard(BlockState b) {
        return !b.getFluidState().isEmpty() || b.isIn(BlockTags.FIRE) ||
            b.isOf(Blocks.MAGMA_BLOCK) || b.isOf(Blocks.CACTUS) ||
            b.isOf(Blocks.POWDER_SNOW) || b.isOf(Blocks.SWEET_BERRY_BUSH) ||
            b.isIn(BlockTags.CAMPFIRES) || b.isOf(Blocks.WITHER_ROSE);
    }

    /** True if a block's collision box extends above 1.05m (fences, closed fence gates, walls) — cannot be jumped onto or walked over. */
    static boolean tallObstacle(ClientWorld w,BlockPos pos) {
        if(!w.isChunkLoaded(pos)) return false;
        var st=w.getBlockState(pos);
        if(st.getBlock() instanceof FenceBlock || st.getBlock() instanceof WallBlock) return true;
        if(st.getBlock() instanceof FenceGateBlock && !st.get(FenceGateBlock.OPEN)) return true;
        var shape=st.getCollisionShape(w,pos);
        return !shape.isEmpty() && shape.getMax(Direction.Axis.Y)>1.05;
    }

    /** True if a player can safely stand with feet at p (supports full blocks, slabs, and stairs; rejects 1.5m fences/walls). */
    static boolean safe(ClientWorld w,BlockPos p) {
        if(!w.isChunkLoaded(p) || !w.getWorldBorder().contains(p)) return false;
        var belowPos=p.down();
        var below=w.getBlockState(belowPos);
        if(hazard(below) || tallObstacle(w,belowPos)) return false;
        boolean solidSupport=below.isSideSolidFullSquare(w,belowPos,Direction.UP) ||
            below.getBlock() instanceof SlabBlock ||
            below.getBlock() instanceof StairsBlock ||
            below.isIn(BlockTags.SLABS) || below.isIn(BlockTags.STAIRS);
        if(!solidSupport) {
            var shape=below.getCollisionShape(w,belowPos);
            if(shape.isEmpty() || shape.getMax(Direction.Axis.Y)<0.45 || shape.getMax(Direction.Axis.Y)>1.05) return false;
        }
        for(int i=0;i<=1;i++) {
            var q=p.up(i);
            var b=w.getBlockState(q);
            if(hazard(b) || !b.getCollisionShape(w,q).isEmpty()) return false;
        }
        return true;
    }

    static boolean clear(ClientWorld w,BlockPos p) {
        if(!w.isChunkLoaded(p)) return false;
        if(tallObstacle(w,p.down())) return false;
        var b=w.getBlockState(p);
        return !hazard(b) && b.getCollisionShape(w,p).isEmpty();
    }

    static boolean waterSurface(ClientWorld w,BlockPos p) {
        if(!w.isChunkLoaded(p) || !w.getWorldBorder().contains(p)) return false;
        var cur=w.getBlockState(p);
        var below=w.getBlockState(p.down());
        var above=w.getBlockState(p.up());
        boolean isWater=cur.isOf(Blocks.WATER) || below.isOf(Blocks.WATER);
        return isWater && !cur.isOf(Blocks.LAVA) && !below.isOf(Blocks.LAVA) &&
            cur.getCollisionShape(w,p).isEmpty() && above.getCollisionShape(w,p.up()).isEmpty() &&
            !above.isOf(Blocks.WATER);
    }

    static AStar.Grid worldGrid(ClientWorld w,boolean allowWater) {
        return new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) {
                var p=new BlockPos(x,y,z);
                return safe(w,p) || (allowWater && waterSurface(w,p));
            }
            public boolean canLand(int x,int y,int z) {
                // A costly landing is still chosen when no detour exists. Walk over
                // crops on the level only, never plan a drop or jump onto them.
                return !w.getBlockState(new BlockPos(x,y-1,z)).isOf(Blocks.FARMLAND);
            }
            public boolean isClear(int x,int y,int z) {
                var p=new BlockPos(x,y,z);
                if(clear(w,p)) return true;
                return allowWater && w.isChunkLoaded(p) && w.getBlockState(p).isOf(Blocks.WATER);
            }
            public double penalty(int x,int y,int z) {
                var p=new BlockPos(x,y,z);
                if(allowWater && !safe(w,p) && waterSurface(w,p)) return 4.5;
                double pen=0.0;
                // Strongly discourage casually climbing up onto tree canopies or trampling planted farmland/crops.
                if(w.isChunkLoaded(p.down())) {
                    var below=w.getBlockState(p.down());
                    if(below.isIn(BlockTags.LEAVES)) pen+=6.0;
                    if(below.isOf(Blocks.FARMLAND)) pen+=8.0;
                }
                if(w.isChunkLoaded(p) && w.getBlockState(p).getBlock() instanceof net.minecraft.block.CropBlock) pen+=8.0;
                for(int i=0;i<4;i++) {
                    var adj=new BlockPos(x+AStar.DX[i],y-1,z+AStar.DZ[i]);
                    if(!w.isChunkLoaded(adj)) continue;
                    var st=w.getBlockState(adj);
                    if(hazard(st)) pen+=2.5;
                    else if(tallObstacle(w,adj) || tallObstacle(w,adj.up())) pen+=1.5; // Prefer open center of paths over scraping along fences/walls.
                    else if(st.getCollisionShape(w,adj).isEmpty() &&
                        w.getBlockState(adj.down()).getCollisionShape(w,adj.down()).isEmpty() &&
                        w.getBlockState(adj.down(2)).getCollisionShape(w,adj.down(2)).isEmpty()) {
                        pen+=1.2; // Softly steer away from steep 3+ block cliff edges on Terralith/Tectonic terrain.
                    }
                }
                return pen;
            }
        };
    }

    static List<BlockPos> findPath(ClientWorld w,BlockPos start,Predicate<BlockPos> goalTest,
                                   BlockPos target,Set<BlockPos> blocked,int maxNodes,int maxRadius) {
        return findPath(w,start,goalTest,target,blocked,maxNodes,maxRadius,false);
    }

    static List<BlockPos> findPath(ClientWorld w,BlockPos start,Predicate<BlockPos> goalTest,
                                   BlockPos target,Set<BlockPos> blocked,int maxNodes,int maxRadius,boolean allowWater) {
        // Farmland is 15/16 high. A standing player's floored Y can be the
        // soil block itself. A* cells refer to the open block above the soil.
        if(w.getBlockState(start).isOf(Blocks.FARMLAND)) start=start.up();
        Set<AStar.Cell> blockedCells=null;
        if(blocked!=null && !blocked.isEmpty()) {
            blockedCells=new HashSet<>(blocked.size()*2);
            for(var bp:blocked) blockedCells.add(new AStar.Cell(bp.getX(),bp.getY(),bp.getZ()));
        }
        Predicate<AStar.Cell> cellGoal=goalTest==null?null:cell->goalTest.test(new BlockPos(cell.x(),cell.y(),cell.z()));
        AStar.Cell targetCell=target==null?null:new AStar.Cell(target.getX(),target.getY(),target.getZ());
        var startCell=new AStar.Cell(start.getX(),start.getY(),start.getZ());
        var cells=AStar.findPath(worldGrid(w,allowWater),startCell,cellGoal,targetCell,blockedCells,maxNodes,maxRadius);
        var result=new ArrayList<BlockPos>(cells.size());
        for(var c:cells) result.add(new BlockPos(c.x(),c.y(),c.z()));
        return result;
    }

    /** BFS through water/air to find the nearest dry Walk.safe() shore block when knocked into water. */
    static BlockPos findShore(ClientWorld w,BlockPos start,int maxRadius) {
        var queue=new ArrayDeque<BlockPos>();
        var seen=new HashSet<BlockPos>();
        queue.add(start);
        seen.add(start);
        int rSq=maxRadius*maxRadius;
        while(!queue.isEmpty() && seen.size()<500) {
            var cur=queue.remove();
            if(safe(w,cur)) return cur;
            for(int i=0;i<4;i++) {
                int nx=cur.getX()+AStar.DX[i], nz=cur.getZ()+AStar.DZ[i];
                int dx=nx-start.getX(), dz=nz-start.getZ();
                if(dx*dx+dz*dz>rSq) continue;
                for(int dy:new int[]{0,1,-1}) {
                    var next=new BlockPos(nx,cur.getY()+dy,nz);
                    if(!seen.add(next) || !w.isChunkLoaded(next)) continue;
                    var st=w.getBlockState(next);
                    if(safe(w,next)) return next;
                    if(!st.getFluidState().isEmpty() || st.getCollisionShape(w,next).isEmpty()) {
                        queue.add(next);
                    }
                }
            }
        }
        return null;
    }

    static BlockPos step(ClientWorld w,BlockPos start,Vec3d goal) {
        var target=BlockPos.ofFloored(goal);
        var path=findPath(w,start,p->p.getSquaredDistance(target)<=2,target,null,360,24);
        return path.isEmpty()?null:path.get(0);
    }

    /** Reusable route follower with automatic stuck detection, micro-unstuck, and temporary blocklist. */
    static final class Navigator {
        final Deque<BlockPos> route=new ArrayDeque<>();
        final Map<BlockPos,Integer> blockedUntil=new HashMap<>();
        private Vec3d lastProgressPos;
        private int tickCount, stuckTicks, recoverTicks, strafeSign=1;

        boolean active() { return !route.isEmpty(); }
        int remaining() { return route.size(); }

        void clear() {
            route.clear();
            stuckTicks=0;
            recoverTicks=0;
            lastProgressPos=null;
        }

        void clearBlocked() { blockedUntil.clear(); }

        Set<BlockPos> activeBlocked() {
            blockedUntil.entrySet().removeIf(e->e.getValue()<=tickCount);
            return blockedUntil.keySet();
        }

        void markBlocked(BlockPos pos,int durationTicks) {
            if(blockedUntil.size()>128) blockedUntil.clear();
            blockedUntil.put(pos,tickCount+durationTicks);
        }

        boolean plan(ClientWorld w,BlockPos start,Predicate<BlockPos> goalTest,BlockPos target,int maxNodes,int maxRadius) {
            clear();
            boolean inWater=!w.getFluidState(start).isEmpty() ||
                (!w.getBlockState(start).isOf(Blocks.FARMLAND) && !w.getFluidState(start.down()).isEmpty());
            var path=findPath(w,start,goalTest,target,activeBlocked(),maxNodes,maxRadius,inWater);
            boolean trapped=!inWater && (path.isEmpty() ||
                (target!=null && path.size()<6 && path.get(path.size()-1).getSquaredDistance(target)>64) ||
                (target==null && path.size()<5));
            if(trapped) {
                var swimPath=findPath(w,start,goalTest,target,activeBlocked(),maxNodes,maxRadius,true);
                if(swimPath.size()>path.size()) path=swimPath;
            }
            if(path.isEmpty() && inWater) {
                // Prefer swimming to an open-sky shore rather than a dead-end cave ledge!
                var skyPath=findPath(w,start,p->safe(w,p) && w.isSkyVisible(p),null,activeBlocked(),3000,40,true);
                if(!skyPath.isEmpty()) path=skyPath;
                else {
                    var shore=findShore(w,start,14);
                    if(shore!=null) { route.add(shore); return true; }
                }
            }
            route.addAll(path);
            return !route.isEmpty();
        }

        enum StepResult { MOVING, ARRIVED, STUCK }

        StepResult follow(MinecraftClient c,boolean allowSprint) {
            tickCount++;
            var p=c.player;
            if(route.isEmpty()) {
                if(p.isTouchingWater() && p.isSubmergedInWater()) c.options.jumpKey.setPressed(true);
                return StepResult.ARRIVED;
            }

            var next=route.peek();
            // In water: only hold jump when submerged or climbing up to a higher block (avoids pinning head on low cave ceilings).
            if(p.isTouchingWater() && (p.isSubmergedInWater() || p.getY()<next.getY()-0.05 || p.horizontalCollision)) {
                c.options.jumpKey.setPressed(true);
            }

            if(recoverTicks>0) {
                recoverTicks--;
                // Never bunny-hop left/right in water; on land gently nudge toward open waypoint center without jumping into fences.
                if(p.isTouchingWater()) {
                    recoverTicks=0;
                } else {
                    var targetCenter=Vec3d.ofBottomCenter(next);
                    face(c,new Vec3d(targetCenter.x,p.getEyeY()-0.08,targetCenter.z));
                    c.options.forwardKey.setPressed(true);
                    if(strafeSign>0) c.options.rightKey.setPressed(true);
                    else c.options.leftKey.setPressed(true);
                    if(p.isOnGround() && (targetCenter.y-p.getY())>0.45 &&
                       !c.world.getBlockState(p.getBlockPos()).isOf(Blocks.FARMLAND) &&
                       !c.world.getBlockState(next.down()).isOf(Blocks.FARMLAND)) {
                        c.options.jumpKey.setPressed(true);
                    }
                    return StepResult.MOVING;
                }
            }

            var target=Vec3d.ofBottomCenter(next);
            double horiz=Math.hypot(target.x-p.getX(),target.z-p.getZ());
            // Tighten arrival radius near fences/walls/corners so we reach tile center before turning instead of clipping fence posts!
            boolean tightCorner=route.size()>1 && hasAdjacentObstacle(c.world,next);
            double arrivalRadius=tightCorner?0.34:0.55;
            if(horiz<arrivalRadius && Math.abs(target.y-p.getY())<1.45) {
                route.removeFirst();
                stuckTicks=0;
                lastProgressPos=p.getPos();
                return route.isEmpty()?StepResult.ARRIVED:StepResult.MOVING;
            }

            if(!safe(c.world,next) && !waterSurface(c.world,next)) {
                markBlocked(next,200);
                clear();
                return StepResult.STUCK;
            }

            if(lastProgressPos==null) lastProgressPos=p.getPos();
            double hProgress=Math.hypot(p.getX()-lastProgressPos.x,p.getZ()-lastProgressPos.z);
            int yDelta=Math.abs(p.getBlockY()-(int)Math.floor(lastProgressPos.y));
            if(hProgress>0.30 || (yDelta>=1 && p.isOnGround() && !p.isTouchingWater())) {
                lastProgressPos=p.getPos();
                stuckTicks=0;
            } else {
                stuckTicks++;
            }

            if(!p.isTouchingWater() && stuckTicks==14) {
                recoverTicks=5;
                strafeSign=-strafeSign;
                return StepResult.MOVING;
            }
            if(stuckTicks>(p.isTouchingWater()?42:26)) {
                markBlocked(next,240);
                clear();
                return StepResult.STUCK;
            }

            boolean onFarmland=c.world.getBlockState(p.getBlockPos()).isOf(Blocks.FARMLAND) ||
                c.world.getBlockState(next.down()).isOf(Blocks.FARMLAND) ||
                c.world.getBlockState(p.getBlockPos().down()).isOf(Blocks.FARMLAND);
            moveToward(c,target,allowSprint && !onFarmland && route.size()>3 && p.getHungerManager().getFoodLevel()>6);
            return StepResult.MOVING;
        }
    }

    static boolean hasAdjacentObstacle(ClientWorld w,BlockPos p) {
        for(int i=0;i<4;i++) {
            var adj=p.add(AStar.DX[i],0,AStar.DZ[i]);
            if(!w.isChunkLoaded(adj)) continue;
            if(tallObstacle(w,adj) || !w.getBlockState(adj).getCollisionShape(w,adj).isEmpty()) return true;
        }
        return false;
    }

    static void moveToward(MinecraftClient c,Vec3d target,boolean sprint) {
        var p=c.player;
        var delta=target.subtract(p.getPos());
        face(c,new Vec3d(target.x,p.getEyeY()-0.08,target.z));
        double hLen=delta.horizontalLength();
        if(hLen>0.08) {
            // Pure 2D horizontal yaw alignment (independent of pitch so looking up/down never drops forwardKey!).
            double rad=Math.toRadians(p.getYaw());
            double align=(-Math.sin(rad)*(delta.x/hLen))+(Math.cos(rad)*(delta.z/hLen));
            if(align>0.50) {
                c.options.forwardKey.setPressed(true);
                if(sprint && align>0.82 && delta.y<0.45) c.options.sprintKey.setPressed(true);
                var dest=BlockPos.ofFloored(target);
                boolean cropLanding=c.world.getBlockState(dest.down()).isOf(Blocks.FARMLAND) ||
                    c.world.getBlockState(dest).isOf(Blocks.FARMLAND);
                // Only auto-jump on horizontal collision if stepping up onto a jumpable block (NOT into a 1.5m fence or 2-block wall!).
                boolean jumpableStep=delta.y>0.45;
                if(!jumpableStep && !p.isTouchingWater() && p.horizontalCollision) {
                    var ahead=BlockPos.ofFloored(p.getX()+(delta.x/hLen)*0.8,p.getY(),p.getZ()+(delta.z/hLen)*0.8);
                    jumpableStep=!tallObstacle(c.world,ahead) && !c.world.getBlockState(ahead).getCollisionShape(c.world,ahead).isEmpty()
                        && clear(c.world,ahead.up()) && clear(c.world,ahead.up(2));
                }
                if(!cropLanding && p.isOnGround() && jumpableStep)
                    c.options.jumpKey.setPressed(true);
            }
        }
    }

    static void face(MinecraftClient c,Vec3d point) {
        var p=c.player;
        var delta=point.subtract(p.getEyePos());
        float yaw=(float)Math.toDegrees(Math.atan2(-delta.x,delta.z));
        float pitch=(float)-Math.toDegrees(Math.atan2(delta.y,delta.horizontalLength()));
        p.setYaw(MathHelper.stepUnwrappedAngleTowards(p.getYaw(),yaw,42));
        p.setPitch(MathHelper.stepTowards(p.getPitch(),pitch,26));
    }

    static void release(MinecraftClient c) {
        c.options.forwardKey.setPressed(false);
        c.options.backKey.setPressed(false);
        c.options.leftKey.setPressed(false);
        c.options.rightKey.setPressed(false);
        c.options.jumpKey.setPressed(false);
        c.options.sprintKey.setPressed(false);
        c.options.sneakKey.setPressed(false);
        c.options.useKey.setPressed(false);
    }
}
