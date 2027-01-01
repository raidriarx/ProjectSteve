package companion;

import java.util.*;

/**
 * Pure, collision-aware bounded pasture/pen verifier (headless-testable without Minecraft runtime!).
 * Verifies an actual closed walkable interior with closed gates, zero border leaks, and zero step-out blocks
 * (12 loose fence blocks alone NEVER verify as a pen!).
 */
final class PastureRules {
    // Each candidate belongs to a single layer. In a tie, keep the component nearest the anchor.
    static <T> Set<T> primaryPlot(Collection<T> nearestFirst,java.util.function.Function<T,List<T>> neighbors) {
        var remaining=new LinkedHashSet<>(nearestFirst);
        Set<T> best=Set.of();
        while(!remaining.isEmpty()) {
            var component=new LinkedHashSet<T>();
            var queue=new ArrayDeque<T>();
            T seed=remaining.iterator().next();
            remaining.remove(seed);
            queue.add(seed);
            while(!queue.isEmpty()) {
                T current=queue.remove();
                component.add(current);
                for(T next:neighbors.apply(current)) if(remaining.remove(next)) queue.add(next);
            }
            if(component.size()>best.size()) best=component;
        }
        return best;
    }

    // Reserve a complete field's worth. Start a new bin only with a plausible batch.
    static boolean canCompost(int seeds,int level) {
        if(level>=7) return true;
        int spare=seeds-FARM_SOFT_TARGET_CROPS;
        return level<=0 ? spare>=20 : spare>0;
    }
    enum Cell { FLOOR, WALL, GATE, STEP_OUT, BLOCKED }

    record Enclosure(boolean valid,String reason,int interiorArea,int gateCount,int fenceCount,
                     List<int[]> interior,List<int[]> gates) {}

    private static final int MAX_AREA=144;
    private static final int MIN_AREA=6;
    private static final int[][] DIRS={{1,0},{-1,0},{0,1},{0,-1}};

    /**
     * Flood-fills walkable interior cells from (startX, startZ) assuming all GATE blocks are closed.
     * Rejects open gaps reaching the scan border, step-out escape blocks adjacent to interior tiles,
     * tiny enclosures (<6 walkable tiles), and pens with no gate or fewer than 4 wall/fence boundary cells.
     */
    static Enclosure verifyEnclosure(Cell[][] grid,int startX,int startZ) {
        if(grid==null || grid.length<3 || grid[0]==null || grid[0].length<3)
            return new Enclosure(false,"invalid_grid",0,0,0,List.of(),List.of());
        int sizeX=grid.length, sizeZ=grid[0].length;
        if(startX<=0 || startZ<=0 || startX>=sizeX-1 || startZ>=sizeZ-1)
            return new Enclosure(false,"start_on_border",0,0,0,List.of(),List.of());
        if(grid[startX][startZ]!=Cell.FLOOR)
            return new Enclosure(false,"not_floor",0,0,0,List.of(),List.of());

        boolean[][] visited=new boolean[sizeX][sizeZ];
        var queue=new ArrayDeque<int[]>();
        var interior=new ArrayList<int[]>();
        var gates=new ArrayList<int[]>();
        var gateSeen=new HashSet<Integer>();
        var wallSeen=new HashSet<Integer>();

        visited[startX][startZ]=true;
        queue.add(new int[]{startX,startZ});

        while(!queue.isEmpty()) {
            int[] cur=queue.poll();
            int x=cur[0], z=cur[1];
            if(x==0 || z==0 || x==sizeX-1 || z==sizeZ-1) {
                return new Enclosure(false,"open_gap",interior.size(),gates.size(),wallSeen.size(),List.of(),List.of());
            }
            interior.add(cur);
            if(interior.size()>MAX_AREA) {
                return new Enclosure(false,"too_large_unbounded",interior.size(),gates.size(),wallSeen.size(),List.of(),List.of());
            }
            for(int[] d:DIRS) {
                int nx=x+d[0], nz=z+d[1];
                if(nx<0 || nz<0 || nx>=sizeX || nz>=sizeZ) {
                    return new Enclosure(false,"open_gap",interior.size(),gates.size(),wallSeen.size(),List.of(),List.of());
                }
                Cell nc=grid[nx][nz];
                if(nc==Cell.STEP_OUT) {
                    return new Enclosure(false,"step_out_escape",interior.size(),gates.size(),wallSeen.size(),List.of(),List.of());
                }
                int key=nx*1024+nz;
                if(nc==Cell.GATE) {
                    if(gateSeen.add(key)) gates.add(new int[]{nx,nz});
                    continue;
                }
                if(nc==Cell.WALL) {
                    wallSeen.add(key);
                    continue;
                }
                if(nc==Cell.BLOCKED) {
                    return new Enclosure(false,"hazard_or_gap",interior.size(),gates.size(),wallSeen.size(),List.of(),List.of());
                }
                if(nc==Cell.FLOOR && !visited[nx][nz]) {
                    visited[nx][nz]=true;
                    queue.add(new int[]{nx,nz});
                }
            }
        }

        if(interior.size()<MIN_AREA)
            return new Enclosure(false,"too_small",interior.size(),gates.size(),wallSeen.size(),List.of(),List.of());
        if(gates.isEmpty())
            return new Enclosure(false,"no_gate",interior.size(),0,wallSeen.size(),List.of(),List.of());
        if(wallSeen.size()<4)
            return new Enclosure(false,"not_fenced",interior.size(),gates.size(),wallSeen.size(),List.of(),List.of());

        return new Enclosure(true,"ok",interior.size(),gates.size(),wallSeen.size(),List.copyOf(interior),List.copyOf(gates));
    }

    /** True when the player's self-chosen project or build title expresses a livestock ranching / cow-farm goal. */
    static boolean isRanchProjectText(String text) {
        if(text==null || text.isBlank()) return false;
        String low=text.toLowerCase(Locale.ROOT);
        return low.contains("cow") || low.contains("ranch") || low.contains("pasture") ||
               low.contains("pen") || low.contains("livestock") || low.contains("herd") || low.contains("barn");
    }

    // -------------------------------------------------------------------------
    // Ownership & Shared-World Safeguards (Codex 20:02)
    // Protects village/player structures, station floors, foreign farms,
    // unknown containers, and penned/named/tamed livestock!
    // -------------------------------------------------------------------------
    // A dry building pad can tolerate a small amount of grading, not a cliff.
    // Fine sampling for outdoor projects. Keep near the chosen site before scouting inland.
    record Offset(int x,int z) { int distanceSquared(){return x*x+z*z;} }
    static final List<Offset> LOCAL_PLOTS=localPlots();
    private static List<Offset> localPlots() {
        var plots=new ArrayList<Offset>();
        for(int x=-18;x<=18;x+=2) for(int z=-18;z<=18;z+=2)
            if(x*x+z*z<=18*18) plots.add(new Offset(x,z));
        plots.sort(Comparator.comparingInt(Offset::distanceSquared));
        return List.copyOf(plots);
    }

    static boolean usableFootprint(int cells,int lowest,int highest,int wet,int grading) {
        return cells>0 && wet==0 && lowest>=-1 && highest<=1 && grading*3<=cells;
    }

    static boolean villageBedAvailable(long time,boolean occupied,boolean villagerNearby,boolean accessible) {
        long t=Math.floorMod(time,24000L);
        return t>=12542 && t<23460 && !occupied && villagerNearby && accessible;
    }

    static boolean isProtectedPrey(boolean hasCustomName,boolean isTameableOrPet,boolean inEnclosedPen) {
        return hasCustomName || isTameableOrPet || inEnclosedPen;
    }

    static boolean isForeignStructureProtected(boolean supportsStation,boolean nearStructureMarker,boolean ownedBuildClear) {
        if(supportsStation) return true;
        return nearStructureMarker && !ownedBuildClear;
    }

    // -------------------------------------------------------------------------
    // Edge-connected hydrated crop field verifier (Codex 17:56 Work Order)
    // Counts edge-connected planted hydrated tiles separately from empty soil,
    // dry crops, and isolated 1-tile outposts. Unloaded always = unknown!
    // -------------------------------------------------------------------------
    static final int FARM_CHECKPOINT_CROPS=8;
    static final int FARM_SOFT_TARGET_CROPS=18;

    // A bank extension must touch planted soil and leave multiple still water
    // neighbors. Never drain an isolated irrigation hole or block a stream.
    static boolean canExtendBank(int plantedSides,int sourceSides,boolean clear,boolean protectedCell) {
        return plantedSides>=1 && sourceSides>=2 && plantedSides+sourceSides<=4 &&
            clear && !protectedCell;
    }

    enum PlotState { OTHER, EMPTY_FARMLAND, DRY_CROP, HYDRATED_CROP, MATURE_HYDRATED_CROP, EXPANDABLE }

    record FieldReport(int connectedPlanted,int connectedMature,int isolatedPlanted,
                       int emptyFarmland,int dryCrops,int expandableAdjacent,boolean terrainLimited) {}

    /** True only when safe to run a bounded 2-4 tile riverside expansion batch during a visit. */
    static boolean safeToExpandFarm(float hp,int food,boolean night,boolean danger) {
        return hp>9f && food>6 && !night && !danger;
    }

    /** Returns true only while local wildlife hasn't been proven depleted yet; releases the 85m farm leash once local valley is hunted out! */
    static boolean shouldStayNearFarm(boolean needFood,int emptyFoodExplores,boolean hasLocalTrail) {
        return needFood && (hasLocalTrail || emptyFoodExplores<2);
    }

    /** Unloaded = unknown (NEVER marks farm expansion complete when chunk is unloaded!). */
    static boolean farmTargetMet(boolean loaded,int connectedPlanted,int target) {
        return loaded && connectedPlanted>=target;
    }

    /**
     * Analyzes a scanned field grid via 4-neighbor edge-connected flood-fill:
     * - connectedPlanted / connectedMature: largest 4-neighbor cluster of hydrated planted tiles ONLY.
     * - isolatedPlanted: hydrated planted tiles outside that main connected cluster.
     * - emptyFarmland: tilled unplanted soil (never inflates connectedPlanted!).
     * - dryCrops: unhydrated crops (never counted as thriving connected crops!).
     * - expandableAdjacent: EXPANDABLE tiles touching the main cluster (or any EXPANDABLE tile if cluster empty).
     */
    static FieldReport analyzeField(PlotState[][] grid) {
        if(grid==null || grid.length==0 || grid[0]==null || grid[0].length==0)
            return new FieldReport(0,0,0,0,0,0,false);
        int sx=grid.length, sz=grid[0].length;
        boolean[][] seen=new boolean[sx][sz];
        int totalHydrated=0, emptyFarmland=0, dryCrops=0;
        List<int[]> bestComp=List.of();
        int bestMature=0;

        for(int x=0;x<sx;x++) {
            for(int z=0;z<sz;z++) {
                PlotState ps=grid[x][z];
                if(ps==PlotState.EMPTY_FARMLAND) { emptyFarmland++; continue; }
                if(ps==PlotState.DRY_CROP) { dryCrops++; continue; }
                if(ps!=PlotState.HYDRATED_CROP && ps!=PlotState.MATURE_HYDRATED_CROP) continue;
                totalHydrated++;
                if(seen[x][z]) continue;
                var comp=new ArrayList<int[]>();
                var q=new ArrayDeque<int[]>();
                seen[x][z]=true;
                q.add(new int[]{x,z});
                int compMature=0;
                while(!q.isEmpty()) {
                    int[] cur=q.poll();
                    comp.add(cur);
                    if(grid[cur[0]][cur[1]]==PlotState.MATURE_HYDRATED_CROP) compMature++;
                    for(int[] d:DIRS) {
                        int nx=cur[0]+d[0], nz=cur[1]+d[1];
                        if(nx<0 || nz<0 || nx>=sx || nz>=sz || seen[nx][nz]) continue;
                        PlotState ns=grid[nx][nz];
                        if(ns==PlotState.HYDRATED_CROP || ns==PlotState.MATURE_HYDRATED_CROP) {
                            seen[nx][nz]=true;
                            q.add(new int[]{nx,nz});
                        }
                    }
                }
                if(comp.size()>bestComp.size() || (comp.size()==bestComp.size() && compMature>bestMature)) {
                    bestComp=comp;
                    bestMature=compMature;
                }
            }
        }

        int connected=bestComp.size();
        int isolated=Math.max(0,totalHydrated-connected);
        var expSeen=new HashSet<Integer>();
        if(!bestComp.isEmpty()) {
            // Flood-fill all contiguous EXPANDABLE riverbank tiles reachable from the main crop cluster (plus 2-step bridge across a 1-block rock/ditch)!
            var q=new ArrayDeque<int[]>();
            for(int[] cell:bestComp) {
                for(int dx=-2;dx<=2;dx++) {
                    for(int dz=-2;dz<=2;dz++) {
                        if(Math.abs(dx)+Math.abs(dz)>2) continue;
                        int nx=cell[0]+dx, nz=cell[1]+dz;
                        if(nx>=0 && nz>=0 && nx<sx && nz<sz && grid[nx][nz]==PlotState.EXPANDABLE) {
                            if(expSeen.add(nx*1024+nz)) q.add(new int[]{nx,nz});
                        }
                    }
                }
            }
            while(!q.isEmpty() && expSeen.size()<64) {
                int[] cur=q.poll();
                for(int[] d:DIRS) {
                    int nx=cur[0]+d[0], nz=cur[1]+d[1];
                    if(nx>=0 && nz>=0 && nx<sx && nz<sz && grid[nx][nz]==PlotState.EXPANDABLE) {
                        if(expSeen.add(nx*1024+nz)) q.add(new int[]{nx,nz});
                    }
                }
            }
        } else {
            for(int x=0;x<sx;x++) for(int z=0;z<sz;z++)
                if(grid[x][z]==PlotState.EXPANDABLE) expSeen.add(x*1024+z);
        }
        int expandable=expSeen.size();
        boolean terrainLimited=connected<FARM_SOFT_TARGET_CROPS && expandable==0;
        return new FieldReport(connected,bestMature,isolated,emptyFarmland,dryCrops,expandable,terrainLimited);
    }
}
