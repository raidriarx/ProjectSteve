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

    /** True if a player can safely stand with feet at p (supports full blocks, slabs, and stairs). */
    static boolean safe(ClientWorld w,BlockPos p) {
        if(!w.isChunkLoaded(p) || !w.getWorldBorder().contains(p)) return false;
        var belowPos=p.down();
        var below=w.getBlockState(belowPos);
        if(hazard(below)) return false;
        boolean solidSupport=below.isSideSolidFullSquare(w,belowPos,Direction.UP) ||
            below.getBlock() instanceof SlabBlock ||
            below.getBlock() instanceof StairsBlock ||
            below.isIn(BlockTags.SLABS) || below.isIn(BlockTags.STAIRS);
        if(!solidSupport) {
            var shape=below.getCollisionShape(w,belowPos);
            if(shape.isEmpty() || shape.getMax(Direction.Axis.Y)<0.45) return false;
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
        var b=w.getBlockState(p);
        return !hazard(b) && b.getCollisionShape(w,p).isEmpty();
    }

    static AStar.Grid worldGrid(ClientWorld w) {
        return new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) { return safe(w,new BlockPos(x,y,z)); }
            public boolean isClear(int x,int y,int z) { return clear(w,new BlockPos(x,y,z)); }
            public double penalty(int x,int y,int z) {
                double pen=0.0;
                for(int i=0;i<4;i++) {
                    var adj=new BlockPos(x+AStar.DX[i],y-1,z+AStar.DZ[i]);
                    if(!w.isChunkLoaded(adj)) continue;
                    var st=w.getBlockState(adj);
                    if(hazard(st)) pen+=2.5;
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
        Set<AStar.Cell> blockedCells=null;
        if(blocked!=null && !blocked.isEmpty()) {
            blockedCells=new HashSet<>(blocked.size()*2);
            for(var bp:blocked) blockedCells.add(new AStar.Cell(bp.getX(),bp.getY(),bp.getZ()));
        }
        Predicate<AStar.Cell> cellGoal=goalTest==null?null:cell->goalTest.test(new BlockPos(cell.x(),cell.y(),cell.z()));
        AStar.Cell targetCell=target==null?null:new AStar.Cell(target.getX(),target.getY(),target.getZ());
        var startCell=new AStar.Cell(start.getX(),start.getY(),start.getZ());
        var cells=AStar.findPath(worldGrid(w),startCell,cellGoal,targetCell,blockedCells,maxNodes,maxRadius);
        var result=new ArrayList<BlockPos>(cells.size());
        for(var c:cells) result.add(new BlockPos(c.x(),c.y(),c.z()));
        return result;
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
            var path=findPath(w,start,goalTest,target,activeBlocked(),maxNodes,maxRadius);
            route.addAll(path);
            return !route.isEmpty();
        }

        enum StepResult { MOVING, ARRIVED, STUCK }

        StepResult follow(MinecraftClient c,boolean allowSprint) {
            tickCount++;
            var p=c.player;
            if(p.isTouchingWater()) c.options.jumpKey.setPressed(true);
            if(route.isEmpty()) return StepResult.ARRIVED;

            if(recoverTicks>0) {
                recoverTicks--;
                c.options.forwardKey.setPressed(true);
                if(strafeSign>0) c.options.rightKey.setPressed(true);
                else c.options.leftKey.setPressed(true);
                if(p.isOnGround()) c.options.jumpKey.setPressed(true);
                return StepResult.MOVING;
            }

            var next=route.peek();
            var target=Vec3d.ofBottomCenter(next);
            double horiz=Math.hypot(target.x-p.getX(),target.z-p.getZ());
            if(horiz<0.52 && Math.abs(target.y-p.getY())<1.25) {
                route.removeFirst();
                stuckTicks=0;
                lastProgressPos=p.getPos();
                return route.isEmpty()?StepResult.ARRIVED:StepResult.MOVING;
            }

            if(!safe(c.world,next)) {
                markBlocked(next,200);
                clear();
                return StepResult.STUCK;
            }

            if(lastProgressPos==null) lastProgressPos=p.getPos();
            if(p.getPos().distanceTo(lastProgressPos)>0.22) {
                lastProgressPos=p.getPos();
                stuckTicks=0;
            } else {
                stuckTicks++;
            }

            if(stuckTicks==18) {
                recoverTicks=7;
                strafeSign=-strafeSign;
                return StepResult.MOVING;
            }
            if(stuckTicks>38) {
                markBlocked(next,240);
                clear();
                return StepResult.STUCK;
            }

            moveToward(c,target,allowSprint && route.size()>3 && p.getHungerManager().getFoodLevel()>6);
            return StepResult.MOVING;
        }
    }

    static void moveToward(MinecraftClient c,Vec3d target,boolean sprint) {
        var p=c.player;
        var delta=target.subtract(p.getPos());
        face(c,new Vec3d(target.x,p.getEyeY()-0.08,target.z));
        double hLen=delta.horizontalLength();
        if(hLen>0.08) {
            double align=p.getRotationVec(1).dotProduct(new Vec3d(delta.x/hLen,0,delta.z/hLen));
            if(align>0.72) {
                c.options.forwardKey.setPressed(true);
                if(sprint && align>0.9 && delta.y<0.45) c.options.sprintKey.setPressed(true);
                if(p.isOnGround() && (delta.y>0.45 || p.horizontalCollision)) c.options.jumpKey.setPressed(true);
            }
        }
    }

    static void face(MinecraftClient c,Vec3d point) {
        var p=c.player;
        var delta=point.subtract(p.getEyePos());
        float yaw=(float)Math.toDegrees(Math.atan2(-delta.x,delta.z));
        float pitch=(float)-Math.toDegrees(Math.atan2(delta.y,delta.horizontalLength()));
        p.setYaw(MathHelper.stepUnwrappedAngleTowards(p.getYaw(),yaw,26));
        p.setPitch(MathHelper.stepTowards(p.getPitch(),pitch,20));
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
