package companion;

import java.util.*;

/**
 * Pure, collision-aware bounded pasture/pen verifier (headless-testable without Minecraft runtime!).
 * Verifies an actual closed walkable interior with closed gates, zero border leaks, and zero step-out blocks
 * (12 loose fence blocks alone NEVER verify as a pen!).
 */
final class PastureRules {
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
}
