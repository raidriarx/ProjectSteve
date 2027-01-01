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

    static boolean openablePassage(BlockState st) {
        if(st.getBlock() instanceof FenceGateBlock) return true;
        return st.getBlock() instanceof DoorBlock db && db.getBlockSetType().canOpenByHand();
    }

    static boolean isClosedPassage(BlockState st) {
        if(st.getBlock() instanceof FenceGateBlock) return !st.get(FenceGateBlock.OPEN);
        if(st.getBlock() instanceof DoorBlock db && db.getBlockSetType().canOpenByHand()) return !st.get(DoorBlock.OPEN);
        return false;
    }

    /** True if a block's collision box extends above 1.05m (fences, walls, non-openable tall blocks) — cannot be jumped onto from ground level. */
    static boolean tallObstacle(ClientWorld w,BlockPos pos) {
        if(!w.isChunkLoaded(pos)) return false;
        var st=w.getBlockState(pos);
        if(openablePassage(st)) return false;
        if(st.getBlock() instanceof FenceBlock || st.getBlock() instanceof WallBlock) return true;
        var shape=st.getCollisionShape(w,pos);
        return !shape.isEmpty() && shape.getMax(Direction.Axis.Y)>1.05;
    }

    /** True if a fence/wall at fencePos has an adjacent full block (e.g. hay bale / stair) allowing a legal +0.5m horizontal hop-over. */
    static boolean fenceHopTop(ClientWorld w,BlockPos p) {
        if(!w.isChunkLoaded(p) || !w.getWorldBorder().contains(p)) return false;
        var belowPos=p.down();
        if(!tallObstacle(w,belowPos) || hazard(w.getBlockState(belowPos))) return false;
        boolean hasStep=false;
        for(int i=0;i<4;i++) {
            var nb=belowPos.add(AStar.DX[i],0,AStar.DZ[i]);
            if(!w.isChunkLoaded(nb) || tallObstacle(w,nb)) continue;
            var st=w.getBlockState(nb);
            if(hazard(st)) continue;
            var sh=st.getCollisionShape(w,nb);
            if(!sh.isEmpty() && sh.getMax(Direction.Axis.Y)>=0.85 && sh.getMax(Direction.Axis.Y)<=1.05) { hasStep=true; break; }
        }
        if(!hasStep) return false;
        for(int i=0;i<=1;i++) {
            var q=p.up(i);
            var b=w.getBlockState(q);
            if(hazard(b) || !b.getCollisionShape(w,q).isEmpty()) return false;
        }
        return true;
    }

    /** True if a player can safely stand with feet at p (supports full blocks, slabs, stairs, doors & fence gates; rejects 1.5m fences/walls). */
    static boolean safe(ClientWorld w,BlockPos p) {
        if(!w.isChunkLoaded(p) || !w.getWorldBorder().contains(p)) return false;
        var belowPos=p.down();
        var below=w.getBlockState(belowPos);
        if(hazard(below) || tallObstacle(w,belowPos) || openablePassage(below)) return false;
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
            if(hazard(b)) return false;
            if(!b.getCollisionShape(w,q).isEmpty() && !openablePassage(b)) return false;
        }
        return true;
    }

    static boolean clear(ClientWorld w,BlockPos p) {
        if(!w.isChunkLoaded(p)) return false;
        if(tallObstacle(w,p.down())) return false;
        var b=w.getBlockState(p);
        return !hazard(b) && (b.getCollisionShape(w,p).isEmpty() || openablePassage(b));
    }

    /** True iff a player at `from` can physically step one block in cardinal direction `dir` (exact AStar edge validity). */
    static boolean canStepCardinal(ClientWorld w,BlockPos from,Direction dir) {
        var nb=from.offset(dir);
        if(safe(w,nb)) return true;
        if(clear(w,from.up(2)) && !tallObstacle(w,nb) && safe(w,nb.up())) return true;
        if(clear(w,nb.up()) && safe(w,nb.down())) return true;
        return false;
    }

    /** True iff `from` has at least one physically traversable cardinal step (excluding optional `blocked` column). */
    static boolean hasWalkableExit(ClientWorld w,BlockPos from,BlockPos blocked) {
        for(var d:Direction.Type.HORIZONTAL) {
            var nb=from.offset(d);
            if(blocked!=null && nb.getX()==blocked.getX() && nb.getZ()==blocked.getZ()) continue;
            if(canStepCardinal(w,from,d)) return true;
        }
        return false;
    }

    /**
     * True iff `from` is trapped inside a tiny sealed enclosure (<=8 reachable tiles via exact AStar step/headroom rules)
     * with no open-sky surface exit and no bed inside — catches 1x2/2x2 sealed burrows that fool 1-step hasWalkableExit!
     */
    static boolean isSealedInTinyBurrow(ClientWorld w,BlockPos from) {
        return sealedPocket(w,from,9);
    }

    static boolean sealedPocket(ClientWorld w,BlockPos from,int limit) {
        if(w==null || from==null) return false;
        var enc=AStar.floodEnclosure(worldGrid(w,false),new AStar.Cell(from.getX(),from.getY(),from.getZ()),limit);
        if(!enc.bounded()) return false;
        for(var cell:enc.interior()) {
            var p=new BlockPos(cell.x(),cell.y(),cell.z());
            if(w.isSkyVisible(p) && Skills.EscapeSkill.onOpenSurface(w,p)) return false;
            if(w.getBlockState(p).isIn(BlockTags.BEDS) || w.getBlockState(p.down()).isIn(BlockTags.BEDS)) return false;
            for(var d:Direction.Type.HORIZONTAL) {
                var nb=p.offset(d);
                if(w.isChunkLoaded(nb) && w.getBlockState(nb).isIn(BlockTags.BEDS)) return false;
            }
        }
        return true;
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
                return safe(w,p) || (allowWater && waterSurface(w,p)) || fenceHopTop(w,p);
            }
            public boolean canLand(int x,int y,int z) {
                // Never jump up from ground onto a 1.5m fence/wall or trample farmland!
                // Horizontal (dy==0) step from an adjacent full block (e.g. hay bale) onto a fence top IS allowed when trapped in a pen.
                var belowPos=new BlockPos(x,y-1,z);
                return !w.getBlockState(belowPos).isOf(Blocks.FARMLAND) && !tallObstacle(w,belowPos);
            }
            public boolean isClear(int x,int y,int z) {
                var p=new BlockPos(x,y,z);
                if(clear(w,p)) return true;
                return allowWater && w.isChunkLoaded(p) && w.getBlockState(p).isOf(Blocks.WATER);
            }
            public double penalty(int x,int y,int z) {
                var p=new BlockPos(x,y,z);
                if(allowWater && !safe(w,p) && waterSurface(w,p)) return 4.5;
                if(tallObstacle(w,p.down())) return 16.0; // Last-resort pen escape via hay bale / adjacent full block only!
                double pen=0.0;
                // Strongly discourage casually climbing up onto tree canopies or trampling planted farmland/crops.
                if(w.isChunkLoaded(p.down())) {
                    var below=w.getBlockState(p.down());
                    if(below.isIn(BlockTags.LEAVES)) pen+=6.0;
                    if(below.isOf(Blocks.FARMLAND)) pen+=8.0;
                }
                if(w.isChunkLoaded(p)) {
                    var cur=w.getBlockState(p);
                    if(cur.getBlock() instanceof net.minecraft.block.CropBlock) pen+=8.0;
                    if(cur.getBlock() instanceof FenceGateBlock) pen+=3.0;
                    else if(cur.getBlock() instanceof DoorBlock) pen+=1.5;
                }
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

    /** Strict non-gate, non-fence-hop grid used for generalized bounded enclosure detection (irregular pens & rings). */
    static AStar.Grid strictInteriorGrid(ClientWorld w) {
        return new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) {
                var p=new BlockPos(x,y,z);
                if(!safe(w,p)) return false;
                return !openablePassage(w.getBlockState(p)) && !openablePassage(w.getBlockState(p.up()));
            }
            public boolean canLand(int x,int y,int z) {
                var belowPos=new BlockPos(x,y-1,z);
                return !w.getBlockState(belowPos).isOf(Blocks.FARMLAND) && !tallObstacle(w,belowPos);
            }
            public boolean isClear(int x,int y,int z) {
                var p=new BlockPos(x,y,z);
                if(!w.isChunkLoaded(p) || tallObstacle(w,p.down())) return false;
                var b=w.getBlockState(p);
                return !hazard(b) && b.getCollisionShape(w,p).isEmpty();
            }
        };
    }

    /** True if origin lies inside a bounded irregular enclosure (< maxCells walkable cells) bounded by >=2 fence/wall/gate blocks. */
    static boolean isInsideBoundedEnclosure(ClientWorld w,BlockPos origin,int maxCells) {
        if(w==null || origin==null || !w.isChunkLoaded(origin)) return false;
        BlockPos start=resolveStart(w,origin);
        var enc=AStar.floodEnclosure(strictInteriorGrid(w),new AStar.Cell(start.getX(),start.getY(),start.getZ()),maxCells);
        if(!enc.bounded()) return false;
        int boundaryFences=0;
        var seenBoundary=new HashSet<BlockPos>();
        for(var cell:enc.interior()) {
            var p=new BlockPos(cell.x(),cell.y(),cell.z());
            for(int i=0;i<4;i++) {
                var nb=p.add(AStar.DX[i],0,AStar.DZ[i]);
                if(!seenBoundary.add(nb) || !w.isChunkLoaded(nb)) continue;
                var st=w.getBlockState(nb);
                var up=w.getBlockState(nb.up());
                if(st.getBlock() instanceof FenceBlock || st.getBlock() instanceof FenceGateBlock ||
                   st.getBlock() instanceof WallBlock || st.isIn(BlockTags.FENCES) ||
                   st.getBlock() instanceof DoorBlock ||
                   up.getBlock() instanceof FenceBlock || up.getBlock() instanceof FenceGateBlock) {
                    if(++boundaryFences>=2) return true;
                }
            }
        }
        return false;
    }

    /**
     * Generalized bounded enclosure egress: when trapped inside an irregular fence ring or gated courtyard
     * and weighted A* hits the concave wall toward a distant target, locate a verified exit (door/gate or
     * elevated-block fence hop) with Walk.safe() clearance on BOTH sides and route directly out through it!
     */
    static List<BlockPos> findEnclosureExitPath(ClientWorld w,BlockPos resolved,BlockPos targetHint,Set<AStar.Cell> blockedCells,int maxCells) {
        var startCell=new AStar.Cell(resolved.getX(),resolved.getY(),resolved.getZ());
        var enc=AStar.floodEnclosure(strictInteriorGrid(w),startCell,maxCells);
        if(!enc.bounded()) return List.of();
        BlockPos bestOutside=null;
        double bestScore=Double.POSITIVE_INFINITY;
        for(var cell:enc.interior()) {
            var inside=new BlockPos(cell.x(),cell.y(),cell.z());
            for(int i=0;i<4;i++) {
                var passage=inside.add(AStar.DX[i],0,AStar.DZ[i]);
                if(!w.isChunkLoaded(passage)) continue;
                var st=w.getBlockState(passage);
                boolean isGateOrDoor=openablePassage(st) && safe(w,passage);
                boolean isHop=!isGateOrDoor && fenceHopTop(w,passage);
                if(!isGateOrDoor && !isHop) continue;
                // Verify Walk.safe() clearance on the OUTSIDE of the passage (not back into interior!).
                for(int j=0;j<4;j++) {
                    for(int dy:new int[]{0,-1,1,-2}) {
                        if(isGateOrDoor && dy==-2) continue;
                        var outside=passage.add(AStar.DX[j],dy,AStar.DZ[j]);
                        var outCell=new AStar.Cell(outside.getX(),outside.getY(),outside.getZ());
                        if(enc.interior().contains(outCell) || !safe(w,outside)) continue;
                        if(openablePassage(w.getBlockState(outside))) continue;
                        double score=(isGateOrDoor?0.0:30.0)
                            + Math.sqrt(resolved.getSquaredDistance(passage))
                            + (targetHint!=null?Math.sqrt(outside.getSquaredDistance(targetHint))*0.35:0.0);
                        if(score<bestScore) { bestScore=score; bestOutside=outside; }
                    }
                }
            }
        }
        if(bestOutside==null) return List.of();
        var outGoal=bestOutside;
        var outCell=new AStar.Cell(outGoal.getX(),outGoal.getY(),outGoal.getZ());
        var exitCells=AStar.findPath(worldGrid(w,false),startCell,c->c.equals(outCell),outCell,blockedCells,maxCells+160,32);
        var outPath=new ArrayList<BlockPos>(exitCells.size());
        for(var c:exitCells) outPath.add(new BlockPos(c.x(),c.y(),c.z()));
        return outPath;
    }

    /**
     * If the player's feet straddled into a fence corner, wall, or partial-collision block
     * (e.g. X=cx+0.925, Z=cz+0.925 flooring into the fence post block!), snap start to the
     * nearest Walk.safe() tile on the SAME side of the obstacle so A* never gets trapped with 0 exits!
     */
    static BlockPos resolveStart(ClientWorld w,BlockPos start) {
        if(w.getBlockState(start).isOf(Blocks.FARMLAND)) return start.up();
        if(safe(w,start)) return start;
        var st=w.getBlockState(start);
        if(st.getCollisionShape(w,start).isEmpty() && !tallObstacle(w,start.down())) return start;
        var mc=MinecraftClient.getInstance();
        var p=mc!=null?mc.player:null;
        Vec3d pos=(p!=null && p.getBlockPos().equals(start))?p.getPos():Vec3d.ofBottomCenter(start);
        double ox=pos.x-(start.getX()+0.5);
        double oz=pos.z-(start.getZ()+0.5);
        BlockPos bestSameSide=null, bestAny=null;
        double bestSameSq=Double.POSITIVE_INFINITY, bestAnySq=Double.POSITIVE_INFINITY;
        for(int dx=-1;dx<=1;dx++) {
            for(int dz=-1;dz<=1;dz++) {
                if(dx==0 && dz==0) continue;
                for(int dy:new int[]{0,-1,1,-2}) {
                    var cand=start.add(dx,dy,dz);
                    if(!safe(w,cand)) continue;
                    if(dy<0 && (!clear(w,start.add(dx,1,dz)) || (dy==-2 && !clear(w,start.add(dx,0,dz))))) continue;
                    boolean cardinal=(dx==0 || dz==0);
                    double sq=Vec3d.ofBottomCenter(cand).squaredDistanceTo(pos)-(cardinal?0.20:0.0)+(dy==0?0.0:Math.abs(dy)*0.15);
                    boolean sameSide=(dx==0 || dx*ox>=-0.05) && (dz==0 || dz*oz>=-0.05);
                    if(sameSide && sq<bestSameSq) { bestSameSq=sq; bestSameSide=cand; }
                    if(sq<bestAnySq) { bestAnySq=sq; bestAny=cand; }
                }
            }
        }
        return bestSameSide!=null?bestSameSide:(bestAny!=null?bestAny:start);
    }

    static List<BlockPos> findPath(ClientWorld w,BlockPos start,Predicate<BlockPos> goalTest,
                                   BlockPos target,Set<BlockPos> blocked,int maxNodes,int maxRadius) {
        return findPath(w,start,goalTest,target,blocked,maxNodes,maxRadius,false);
    }

    static List<BlockPos> findPath(ClientWorld w,BlockPos start,Predicate<BlockPos> goalTest,
                                   BlockPos target,Set<BlockPos> blocked,int maxNodes,int maxRadius,boolean allowWater) {
        return findPathWithGrid(worldGrid(w,allowWater),w,start,goalTest,target,blocked,maxNodes,maxRadius);
    }

    static List<BlockPos> findPathWithGrid(AStar.Grid grid,ClientWorld w,BlockPos start,Predicate<BlockPos> goalTest,
                                           BlockPos target,Set<BlockPos> blocked,int maxNodes,int maxRadius) {
        BlockPos resolved=resolveStart(w,start);
        boolean snapped=!resolved.equals(start) && !w.getBlockState(start).isOf(Blocks.FARMLAND);
        Set<AStar.Cell> blockedCells=null;
        if(blocked!=null && !blocked.isEmpty()) {
            blockedCells=new HashSet<>(blocked.size()*2);
            for(var bp:blocked) blockedCells.add(new AStar.Cell(bp.getX(),bp.getY(),bp.getZ()));
        }
        Predicate<AStar.Cell> cellGoal=goalTest==null?null:cell->goalTest.test(new BlockPos(cell.x(),cell.y(),cell.z()));
        AStar.Cell targetCell=target==null?null:new AStar.Cell(target.getX(),target.getY(),target.getZ());
        var startCell=new AStar.Cell(resolved.getX(),resolved.getY(),resolved.getZ());
        var cells=AStar.findPath(grid,startCell,cellGoal,targetCell,blockedCells,maxNodes,maxRadius);
        boolean goalMet=!cells.isEmpty() && cellGoal!=null && cellGoal.test(cells.get(cells.size()-1));
        if(!goalMet && w.getFluidState(resolved).isEmpty()) {
            var egress=findEnclosureExitPath(w,resolved,target,blockedCells,180);
            if(!egress.isEmpty()) {
                var out=new ArrayList<BlockPos>(egress.size()+(snapped?1:0));
                if(snapped) out.add(resolved);
                out.addAll(egress);
                return out;
            }
        }
        var result=new ArrayList<BlockPos>(cells.size()+(snapped?1:0));
        if(snapped) result.add(resolved);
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
        private int tickCount, stuckTicks, waypointTicks, recoverTicks, strafeSign=1, lastGateTick=-20;
        private BlockPos openedGate;

        boolean active() { return !route.isEmpty(); }
        int remaining() { return route.size(); }

        void clear() {
            route.clear();
            stuckTicks=0;
            waypointTicks=0;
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

        boolean climbTunnel(ClientWorld w,BlockPos start) {
            if(!route.isEmpty() || w.isSkyVisible(start)) return false;
            var blocked=new HashSet<AStar.Cell>();
            for(var pos:activeBlocked()) blocked.add(new AStar.Cell(pos.getX(),pos.getY(),pos.getZ()));
            var cells=AStar.uphill(worldGrid(w,false),new AStar.Cell(start.getX(),start.getY(),start.getZ()),blocked);
            for(var q:cells) route.add(new BlockPos(q.x(),q.y(),q.z()));
            return !route.isEmpty();
        }

        boolean planWithGrid(AStar.Grid grid,ClientWorld w,BlockPos start,Predicate<BlockPos> goalTest,BlockPos target,int maxNodes,int maxRadius) {
            clear();
            var path=findPathWithGrid(grid,w,start,goalTest,target,activeBlocked(),maxNodes,maxRadius);
            route.addAll(path);
            return !route.isEmpty();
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
            // Automatically open closed wooden doors & fence gates along the planned path (and re-close fence gates behind us!).
            if(openedGate!=null && tickCount-lastGateTick>=8) {
                double gDist=p.getPos().distanceTo(openedGate.toCenterPos());
                var gSt=c.world.isChunkLoaded(openedGate)?c.world.getBlockState(openedGate):null;
                if(gSt==null || !(gSt.getBlock() instanceof FenceGateBlock) || !gSt.get(FenceGateBlock.OPEN) || gDist>4.2) {
                    openedGate=null;
                } else if(gDist>=1.65 && gDist<=3.6) {
                    face(c,openedGate.toCenterPos());
                    c.interactionManager.interactBlock(p,net.minecraft.util.Hand.MAIN_HAND,
                        new net.minecraft.util.hit.BlockHitResult(openedGate.toCenterPos(),Direction.UP,openedGate,false));
                    p.swingHand(net.minecraft.util.Hand.MAIN_HAND);
                    lastGateTick=tickCount;
                    openedGate=null;
                }
            }
            if(tickCount-lastGateTick>=8) {
                BlockPos gatePos=null;
                BlockPos second=null;
                if(route.size()>1) {
                    var it=route.iterator(); it.next(); second=it.next();
                }
                if(isClosedPassage(c.world.getBlockState(next))) gatePos=next;
                else if(isClosedPassage(c.world.getBlockState(next.up()))) gatePos=next.up();
                else if(second!=null && isClosedPassage(c.world.getBlockState(second))) gatePos=second;
                else if(isClosedPassage(c.world.getBlockState(p.getBlockPos()))) gatePos=p.getBlockPos();
                if(gatePos!=null && p.getEyePos().distanceTo(gatePos.toCenterPos())<=3.4) {
                    face(c,gatePos.toCenterPos());
                    c.interactionManager.interactBlock(p,net.minecraft.util.Hand.MAIN_HAND,
                        new net.minecraft.util.hit.BlockHitResult(gatePos.toCenterPos(),Direction.UP,gatePos,false));
                    p.swingHand(net.minecraft.util.Hand.MAIN_HAND);
                    lastGateTick=tickCount;
                    if(c.world.getBlockState(gatePos).getBlock() instanceof FenceGateBlock) openedGate=gatePos;
                    return StepResult.MOVING;
                }
            }
            // In water: only hold jump when submerged or climbing up to a higher block (avoids pinning head on low cave ceilings).
            if(p.isTouchingWater() && (p.isSubmergedInWater() || p.getY()<next.getY()-0.05 || p.horizontalCollision)) {
                c.options.jumpKey.setPressed(true);
            }

            if(recoverTicks>0 && !p.isTouchingWater() && p.isOnGround() && besideDrop(c.world,p.getBlockPos())) {
                // A blind lateral nudge is unsafe on a shelf. Replan instead.
                recoverTicks=0;
                c.options.sneakKey.setPressed(true);
                markBlocked(next,80);
                clear();
                return StepResult.STUCK;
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
            // Never pop a waypoint early while feet still straddle a fence/wall block, or when rounding an obstacle corner!
            boolean inObstacle=!c.world.getBlockState(p.getBlockPos()).getCollisionShape(c.world,p.getBlockPos()).isEmpty();
            boolean tightCorner=inObstacle || (route.size()>1 && hasAdjacentObstacle(c.world,next));
            double arrivalRadius=inObstacle?0.24:(tightCorner?0.32:0.52);
            if(horiz<arrivalRadius && Math.abs(target.y-p.getY())<1.45) {
                route.removeFirst();
                stuckTicks=0;
                waypointTicks=0;
                lastProgressPos=p.getPos();
                return route.isEmpty()?StepResult.ARRIVED:StepResult.MOVING;
            }

            if(!safe(c.world,next) && !waterSurface(c.world,next) && !fenceHopTop(c.world,next)) {
                markBlocked(next,200);
                clear();
                return StepResult.STUCK;
            }

            // Hard per-waypoint deadline that sideways wall-sliding (recoverTicks) can NEVER reset!
            int maxWaypointTicks=p.isTouchingWater()?75:44;
            if(++waypointTicks>maxWaypointTicks) {
                System.out.println("WALK_STUCK pos="+p.getBlockPos().toShortString()+" next="+next.toShortString()+
                    " yaw="+Math.round(p.getYaw())+" hCol="+p.horizontalCollision+" rem="+route.size()+
                    " nextBlk="+net.minecraft.registry.Registries.BLOCK.getId(c.world.getBlockState(next).getBlock()));
                markBlocked(next,240);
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

    static boolean besideDrop(ClientWorld world,BlockPos feet) {
        for(var dir:Direction.Type.HORIZONTAL) {
            var next=feet.offset(dir);
            if(!world.isChunkLoaded(next)) return true;
            if(!world.getBlockState(next).getCollisionShape(world,next).isEmpty()) continue;
            boolean floor=false;
            for(int depth=1;depth<=3;depth++) {
                var below=next.down(depth);
                if(!world.getBlockState(below).getCollisionShape(world,below).isEmpty()) {
                    floor=true;
                    break;
                }
            }
            if(!floor) return true;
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
                if(p.isOnGround() && !p.isTouchingWater() && besideDrop(c.world,p.getBlockPos())) {
                    sprint=false;
                    c.options.sprintKey.setPressed(false);
                    // Allow a deliberate one/two block descent onto a verified landing.
                    var landing=BlockPos.ofFloored(target);
                    boolean down=delta.y< -0.4 && delta.y>=-2.1 && hLen<1.8 &&
                        (safe(c.world,landing) || waterSurface(c.world,landing));
                    if(!down) c.options.sneakKey.setPressed(true);
                }
                c.options.forwardKey.setPressed(true);
                if(sprint && align>0.82 && delta.y<0.45) c.options.sprintKey.setPressed(true);
                var dest=BlockPos.ofFloored(target);
                boolean cropLanding=c.world.getBlockState(dest.down()).isOf(Blocks.FARMLAND) ||
                    c.world.getBlockState(dest).isOf(Blocks.FARMLAND);
                // Only auto-jump on horizontal collision if stepping up onto a jumpable block (NOT into a 1.5m fence from ground level!).
                // Legal +0.5m hop from an adjacent full block (e.g. hay bale) onto a fence top IS allowed!
                boolean hopFenceOver=tallObstacle(c.world,dest.down()) && p.getY()>=dest.getY()-0.15;
                boolean jumpableStep=delta.y>0.45 || hopFenceOver;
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

    private static boolean ssChecked;
    private static java.lang.reflect.Method ssGetInstance, ssGetCamera, ssSetYRot, ssSetXRot, ssSetLastMovedYRot;

    /**
     * Keeps third-person camera mods (e.g. ShoulderSurfing) synced with bot steering.
     * Without this, ShoulderSurfing.tick() / InputHandler.updateMovementInput() overwrites
     * player.setYaw(camera.getYRot()) back to 0° (due south) on every single tick!
     */
    static void syncExternalCamera(float yaw,float pitch) {
        if(!ssChecked) {
            ssChecked=true;
            try {
                var cls=Class.forName("com.github.exopandora.shouldersurfing.client.ShoulderSurfing");
                ssGetInstance=cls.getMethod("getInstance");
                ssGetCamera=cls.getMethod("getCamera");
                var camCls=Class.forName("com.github.exopandora.shouldersurfing.client.ShoulderSurfingCamera");
                ssSetYRot=camCls.getMethod("setYRot",float.class);
                ssSetXRot=camCls.getMethod("setXRot",float.class);
                ssSetLastMovedYRot=camCls.getMethod("setLastMovedYRot",float.class);
            } catch(Throwable ignored) {}
        }
        if(ssGetInstance==null) return;
        try {
            Object inst=ssGetInstance.invoke(null);
            if(inst==null) return;
            Object cam=ssGetCamera.invoke(inst);
            if(cam==null) return;
            ssSetYRot.invoke(cam,yaw);
            ssSetXRot.invoke(cam,pitch);
            ssSetLastMovedYRot.invoke(cam,yaw);
        } catch(Throwable ignored) {}
    }

    static void face(MinecraftClient c,Vec3d point) {
        var p=c.player;
        var delta=point.subtract(p.getEyePos());
        float yaw=(float)Math.toDegrees(Math.atan2(-delta.x,delta.z));
        float pitch=(float)-Math.toDegrees(Math.atan2(delta.y,delta.horizontalLength()));
        float nextYaw=MathHelper.stepUnwrappedAngleTowards(p.getYaw(),yaw,42);
        float nextPitch=MathHelper.stepTowards(p.getPitch(),pitch,26);
        p.setYaw(nextYaw);
        p.setPitch(nextPitch);
        syncExternalCamera(nextYaw,nextPitch);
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
