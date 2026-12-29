package companion;

/** Last resort for isolated tree canopies. Never relax the general navigator's drop limit. */
final class PerchExit {
    static AStar.Cell choose(AStar.Grid grid,AStar.Cell here,float hp,int failures,boolean leaves) {
        if(!leaves || hp<16 || failures<3) return null;
        AStar.Cell best=null;
        int depth=7;
        for(int i=0;i<4;i++) {
            int dx=AStar.DX[i],dz=AStar.DZ[i];
            int x=here.x()+dx,z=here.z()+dz,y=here.y();
            if(grid.isSafe(x,y+1,z) && grid.isClear(here.x(),y+2,here.z())) return null;
            if(!grid.isClear(x,y+1,z)) continue;
            for(int down=0;down<=6;down++) {
                if(!grid.isClear(x,y-down,z)) break;
                if(!grid.isSafe(x,y-down,z)) continue;
                if(down<=2) return null;
                // Require room to walk past the landing. No jumps, blind drops or one-block holes.
                if(down<depth && grid.isSafe(x+dx,y-down,z+dz)) {
                    best=new AStar.Cell(x,y-down,z);
                    depth=down;
                }
                break;
            }
        }
        return best;
    }
}
