package companion;

import java.util.*;
import java.util.function.Predicate;

/** Last resort for isolated tree canopies. Never relax the general navigator's drop limit. */
final class PerchExit {
    record Exit(AStar.Cell edge,AStar.Cell ground) {}
    static Exit find(AStar.Grid grid,AStar.Cell start,float hp,int failures,Predicate<AStar.Cell> leaves,
                     Predicate<AStar.Cell> firm) {
        if(hp<16 || failures<3 || !leaves.test(start)) return null;
        var frontier=new ArrayDeque<AStar.Cell>();
        var seen=new HashSet<AStar.Cell>();
        frontier.add(start);
        seen.add(start);
        Exit best=null;
        int depth=7;
        while(!frontier.isEmpty() && seen.size()<=64) {
            var here=frontier.removeFirst();
            for(int i=0;i<4;i++) {
                int dx=AStar.DX[i],dz=AStar.DZ[i];
                int x=here.x()+dx,z=here.z()+dz,y=here.y();
                if(grid.isSafe(x,y+1,z) && grid.isClear(here.x(),y+2,here.z()) &&
                   !leaves.test(new AStar.Cell(x,y+1,z))) return null;
                if(!grid.isClear(x,y+1,z)) continue;
                for(int down=0;down<=6;down++) {
                    if(!grid.isClear(x,y-down,z)) break;
                    if(!grid.isSafe(x,y-down,z)) continue;
                    var q=new AStar.Cell(x,y-down,z);
                    if(leaves.test(q)) {
                        if(down==0 && seen.add(q)) frontier.addLast(q);
                        break;
                    }
                    if(down<=2) return null;
                    if(down<depth && firm.test(q) && grid.isSafe(x+dx,y-down,z+dz)) {
                        best=new Exit(here,q);
                        depth=down;
                    }
                    break;
                }
            }
        }
        return best;
    }
}
