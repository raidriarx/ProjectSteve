package companion;

import java.util.*;
import java.util.function.Predicate;

/** Pure-Java weighted A* pathfinder over 3D voxel grids (no Minecraft class dependencies). */
final class AStar {
    static final int[] DX={1,-1,0,0};
    static final int[] DZ={0,0,1,-1};
    private static final int[] DY={0,1,-1,-2};

    interface Grid {
        boolean isSafe(int x,int y,int z);
        boolean isClear(int x,int y,int z);
        default boolean canLand(int x,int y,int z) { return true; }
        default boolean allowDrop2() { return true; }
        default double penalty(int x,int y,int z) { return 0.0; }
    }

    record Cell(int x,int y,int z) {
        static Cell parse(String raw) {
            if(raw==null || raw.isBlank()) return null;
            try {
                String[] xyz=raw.split(",");
                if(xyz.length!=3) return null;
                return new Cell(Integer.parseInt(xyz[0].strip()),Integer.parseInt(xyz[1].strip()),Integer.parseInt(xyz[2].strip()));
            } catch(Exception ignored) {
                return null;
            }
        }
        double distTo(Cell o) {
            double dx=x-o.x, dy=y-o.y, dz=z-o.z;
            return Math.sqrt(dx*dx+dy*dy+dz*dz);
        }
    }

    private record Node(Cell cell,double g,double f) implements Comparable<Node> {
        public int compareTo(Node o) { return Double.compare(f,o.f); }
    }

    /**
     * Weighted A* search supporting flat moves, +1 step-ups, -1 step-downs, and safe -2 drops.
     * Returns steps after start up to the goal (or closest progress cell if unreachable within maxNodes).
     */
    /** Seek a walkable stretch of rising tunnel, even with no known surface destination. */
    static List<Cell> uphill(Grid grid,Cell from,Set<Cell> blocked) {
        var route=findPath(grid,from,q->q.y()>=from.y()+6,null,blocked,1600,48);
        // A targetless search may return a distant horizontal fallback. Do not follow it.
        if(route.isEmpty() || route.getLast().y()<from.y()+6) return List.of();
        return route;
    }

    static List<Cell> findPath(Grid grid,Cell start,Predicate<Cell> goalTest,Cell target,
                               Set<Cell> blocked,int maxNodes,int maxRadius) {
        var open=new PriorityQueue<Node>();
        var cameFrom=new HashMap<Cell,Cell>();
        var gScore=new HashMap<Cell,Double>();
        var closed=new HashSet<Cell>();

        double h0=target==null?0.0:start.distTo(target);
        gScore.put(start,0.0);
        open.add(new Node(start,0.0,h0*1.15));

        Cell best=start;
        double bestMetric=target==null?-1.0:h0;
        long maxRadiusSq=(long)maxRadius*maxRadius;

        while(!open.isEmpty() && closed.size()<maxNodes) {
            var cur=open.poll();
            if(!closed.add(cur.cell)) continue;
            if(goalTest!=null && goalTest.test(cur.cell)) { best=cur.cell; break; }

            if(target!=null) {
                double d=cur.cell.distTo(target);
                if(d<bestMetric) { bestMetric=d; best=cur.cell; }
            } else {
                double d=cur.cell.distTo(start);
                if(d>bestMetric) { bestMetric=d; best=cur.cell; }
            }

            for(int dir=0;dir<4;dir++) {
                int nx=cur.cell.x+DX[dir], nz=cur.cell.z+DZ[dir];
                if(maxRadius>0) {
                    long rx=nx-start.x, rz=nz-start.z;
                    if(rx*rx+rz*rz>maxRadiusSq) continue;
                }
                for(int dy:DY) {
                    if(dy==-2 && !grid.allowDrop2()) continue;
                    int ny=cur.cell.y+dy;
                    var next=new Cell(nx,ny,nz);
                    if(closed.contains(next)) break;
                    if(blocked!=null && blocked.contains(next)) continue;
                    if(!grid.isSafe(nx,ny,nz)) continue;
                    if(dy!=0 && !grid.canLand(nx,ny,nz)) continue;
                    if(dy==1 && !grid.isClear(cur.cell.x,cur.cell.y+2,cur.cell.z)) continue;
                    if(dy==-1 && !grid.isClear(nx,cur.cell.y+1,nz)) continue;
                    if(dy==-2 && (!grid.isClear(nx,cur.cell.y+1,nz) || !grid.isClear(nx,cur.cell.y,nz))) continue;

                    double moveCost=switch(dy) {
                        case 0 -> 1.0;
                        case 1 -> 1.5;
                        case -1 -> 1.15;
                        default -> 1.85;
                    };
                    double ng=cur.g+moveCost+grid.penalty(nx,ny,nz);
                    if(ng<gScore.getOrDefault(next,Double.POSITIVE_INFINITY)) {
                        cameFrom.put(next,cur.cell);
                        gScore.put(next,ng);
                        double h=target==null?0.0:next.distTo(target)*1.15;
                        open.add(new Node(next,ng,ng+h));
                    }
                    break;
                }
            }
        }

        var path=new ArrayDeque<Cell>();
        for(var p=best;cameFrom.containsKey(p);p=cameFrom.get(p)) path.addFirst(p);
        return new ArrayList<>(path);
    }

    record Enclosure(boolean bounded,Set<Cell> interior) {}

    /**
     * Unweighted BFS over exact walkable connectivity (matching findPath's DY/clearance rules) up to maxCells.
     * Detects arbitrary irregular bounded enclosures (rounded fence rings, courtyards, wall-backed pens) with zero coordinate assumptions.
     */
    static Enclosure floodEnclosure(Grid grid,Cell start,int maxCells) {
        var visited=new LinkedHashSet<Cell>();
        var queue=new ArrayDeque<Cell>();
        visited.add(start);
        queue.add(start);
        while(!queue.isEmpty() && visited.size()<maxCells) {
            var cur=queue.remove();
            for(int i=0;i<4;i++) {
                int nx=cur.x+DX[i], nz=cur.z+DZ[i];
                for(int dy:DY) {
                    if(dy==-2 && !grid.allowDrop2()) continue;
                    int ny=cur.y+dy;
                    var next=new Cell(nx,ny,nz);
                    if(visited.contains(next)) break;
                    if(!grid.isSafe(nx,ny,nz)) continue;
                    if(dy!=0 && !grid.canLand(nx,ny,nz)) continue;
                    if(dy==1 && !grid.isClear(cur.x,cur.y+2,cur.z)) continue;
                    if(dy==-1 && !grid.isClear(nx,cur.y+1,nz)) continue;
                    if(dy==-2 && (!grid.isClear(nx,cur.y+1,nz) || !grid.isClear(nx,cur.y,nz))) continue;
                    visited.add(next);
                    queue.add(next);
                    if(visited.size()>=maxCells) return new Enclosure(false,visited);
                    break;
                }
            }
        }
        return new Enclosure(visited.size()<maxCells,visited);
    }

    /**
     * Exact single-step edge check mirroring findPath/floodEnclosure DY & headroom rules.
     * Returns true iff at least one cardinal neighbor (ignoring optional blockedX/blockedZ) is physically reachable.
     */
    static boolean hasStepExit(Grid grid,Cell from,int blockedX,int blockedZ,boolean ignoreBlocked) {
        for(int i=0;i<4;i++) {
            int nx=from.x+DX[i], nz=from.z+DZ[i];
            if(ignoreBlocked && nx==blockedX && nz==blockedZ) continue;
            for(int dy:DY) {
                if(dy==-2 && !grid.allowDrop2()) continue;
                int ny=from.y+dy;
                if(!grid.isSafe(nx,ny,nz)) continue;
                if(dy!=0 && !grid.canLand(nx,ny,nz)) continue;
                if(dy==1 && !grid.isClear(from.x,from.y+2,from.z)) continue;
                if(dy==-1 && !grid.isClear(nx,from.y+1,nz)) continue;
                if(dy==-2 && (!grid.isClear(nx,from.y+1,nz) || !grid.isClear(nx,from.y,nz))) continue;
                return true;
            }
        }
        return false;
    }
}
