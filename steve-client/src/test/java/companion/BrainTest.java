package companion;

import java.nio.file.*;
import java.util.*;
import static companion.Brain.Act.*;

public class BrainTest {
    public static void main(String[] args) throws Exception {
        testBrainAndMemory();
        testMindParsingAndDeduplication();
        testAStarPathfinding();
        System.out.println("Companion tests passed");
    }

    private static void testBrainAndMemory() throws Exception {
        Path dir=Files.createTempDirectory("steve");
        var path=dir.resolve("journal");
        Brain b=new Brain(path);
        var solo=new Brain.Scene(Double.POSITIVE_INFINITY,false,false,false,false,"",false,false);
        var together=new Brain.Scene(2,false,false,false,false,"",true,false);
        boolean explored=false;
        for(int i=0;i<120;i++) {
            b.tick(solo);
            assert b.act!=VISIT;
            assert b.boredom>=0 : "Boredom went negative: "+b.boredom;
            explored|=b.act==SCOUT;
        }
        assert explored;

        // High joy + low boredom must never drive boredom negative.
        b.joy=90; b.boredom=5; b.until=0;
        b.tick(solo);
        assert b.boredom>=0 : "Boredom went negative on high joy: "+b.boredom;

        b.tick(new Brain.Scene(2,false,false,false,false,"Fox at 5, 72, 3",true,true));
        assert new Brain(path).memory.getProperty("last").contains("Fox");
        b.line="";
        for(int i=0;i<100 && b.inviteUntil==0;i++) b.tick(together);
        assert b.inviteUntil>0;
        b.reply("yes");
        assert new Brain(path).preference(b.invitation)==1;
        b.reply("tag");
        for(int i=0;i<3;i++) b.tick(together);
        assert !b.tagging && b.line.contains("caught");
        b.reply("tag");
        b.tick(new Brain.Scene(2,true,true,false,false,"",true,false));
        assert b.act==EVADE && !b.tagging;
        b.tick(new Brain.Scene(2,false,false,true,true,"",true,false));
        assert b.act==EAT;

        Files.delete(path); Files.delete(dir);
    }

    private static void testMindParsingAndDeduplication() {
        var bad=Mind.parse("{\"action\":\"op\",\"speech\":\"/kill\",\"journal\":\"ok\"}");
        assert bad.action().equals("continue") && bad.speech().isEmpty() && bad.journal().equals("ok");

        var thought=Mind.parse("<think>internal reasoning</think>\n{\"action\":\"camp\",\"speech\":\"\",\"journal\":\"Heading back to camp before dusk.\"}");
        assert thought.action().equals("camp") && thought.journal().equals("Heading back to camp before dusk.");

        assert Mind.similar("Scout's eye on camp.", "Scout\u2019s eye on camp.");
        assert Mind.similar("Heading back to shelter at camp now.", "Heading back to shelter at camp.");
        assert !Mind.similar("Heading back to shelter before sunset.", "Mining cobblestone near the workbench.");

        assert Mind.loopbackEndpoint("http://evil.example.com:11434").getHost().equals("127.0.0.1");
        var req=Mind.request(Map.of("available",List.of("continue","rest")),null);
        assert req.uri().getPath().equals("/api/chat");

        // Coordinate parser edge cases (pure Java, no MC classes required).
        var pos=AStar.Cell.parse("162, 71, 148");
        assert pos!=null && pos.x()==162 && pos.y()==71 && pos.z()==148;
        assert AStar.Cell.parse("bad")==null;
    }

    private static void testAStarPathfinding() {
        // 1. Wall detour: flat plane y=64 with a wall at x=3, z=-2..2.
        AStar.Grid walled=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) {
                if(y!=64) return false;
                return !(x==3 && z>=-2 && z<=2);
            }
            public boolean isClear(int x,int y,int z) {
                return !(x==3 && z>=-2 && z<=2 && y>=64 && y<=66);
            }
        };
        var start=new AStar.Cell(0,64,0);
        var goal=new AStar.Cell(6,64,0);
        var path=AStar.findPath(walled,start,c->c.equals(goal),goal,null,500,20);
        assert !path.isEmpty() && path.get(path.size()-1).equals(goal) : "A* failed to route around wall";
        for(var step:path) assert !(step.x()==3 && step.z()>=-2 && step.z()<=2) : "Path clipped through wall";

        // 2. Safe 2-block drop allowed (Terralith/Tectonic hills), unsafe 3-block cliff rejected.
        AStar.Grid hill=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) {
                if(z!=0) return false;
                if(x<=1) return y==70;
                if(x==2) return y==68; // 2-block drop
                if(x==3) return y==65; // 3-block drop (too steep!)
                return false;
            }
            public boolean isClear(int x,int y,int z) { return y>68 || (x>=3 && y>65); }
        };
        var drop2=AStar.findPath(hill,new AStar.Cell(0,70,0),c->c.equals(new AStar.Cell(2,68,0)),new AStar.Cell(2,68,0),null,200,10);
        assert !drop2.isEmpty() && drop2.get(drop2.size()-1).equals(new AStar.Cell(2,68,0)) : "A* should allow safe 2-block drop";

        var drop3=AStar.findPath(hill,new AStar.Cell(0,70,0),c->c.equals(new AStar.Cell(3,65,0)),new AStar.Cell(3,65,0),null,200,10);
        assert drop3.isEmpty() || !drop3.get(drop3.size()-1).equals(new AStar.Cell(3,65,0)) : "A* must reject 3-block drop";

        // 3. Blocked-cell recovery: blocking the direct corridor forces detour.
        var blocked=Set.of(new AStar.Cell(1,64,0));
        AStar.Grid open=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) { return y==64; }
            public boolean isClear(int x,int y,int z) { return y>=64; }
        };
        var rerouted=AStar.findPath(open,new AStar.Cell(0,64,0),c->c.equals(new AStar.Cell(3,64,0)),new AStar.Cell(3,64,0),blocked,200,10);
        assert !rerouted.isEmpty() && rerouted.get(rerouted.size()-1).equals(new AStar.Cell(3,64,0));
        assert !rerouted.contains(new AStar.Cell(1,64,0)) : "A* entered blocked cell";
    }
}
