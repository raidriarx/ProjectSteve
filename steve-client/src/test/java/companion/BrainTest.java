package companion;

import java.nio.file.*;
import java.util.*;
import static companion.Brain.Act.*;

public class BrainTest {
    public static void main(String[] args) throws Exception {
        BrainTestAdaptive.run();
        BrainTestExperience.run();
        testBrainAndMemory();
        testMindParsingAndDeduplication();
        testAStarPathfinding();
        testNeedsAndAdaptation();
        testClassBrainScoring();
        testLoopWatchSelfDetection();
        testMindsetAndLongThink();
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

        b.joy=90; b.boredom=5; b.until=0;
        b.tick(solo);
        assert b.boredom>=0 : "Boredom went negative on high joy: "+b.boredom;
        assert b.act!=SCOUT : "High joy alone should not force Steve to bolt away from home";

        // Home comfort gives early joy then builds daytime boredom so Steve doesn't stay inside forever.
        b.joy=10; b.boredom=10; b.homeSeconds=0;
        for(int i=0;i<5;i++) b.updateHomeMood(true,false,true);
        assert b.joy>10 : "Being in his own home should bring joy";
        for(int i=0;i<45;i++) b.updateHomeMood(true,false,true);
        assert b.boredom>=50 : "Lingering at home in daytime should raise boredom: "+b.boredom;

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
        var bad=Mind.parse("{\"goal\":\"hack\",\"action\":\"op\",\"speech\":\"/kill\",\"journal\":\"ok\"}");
        assert bad.action().equals("continue") && bad.speech().isEmpty() && bad.journal().equals("ok");

        var thought=Mind.parse("<think>internal reasoning</think>\n{\"goal\":\"Craft iron gear then mine for diamonds\",\"action\":\"gather:logs\",\"journal\":\"Chopping nearby oak logs to build up tools.\"}");
        assert thought.action().equals("gather") && thought.target().equals("logs") && thought.rawAction().equals("gather:logs");
        assert thought.goal().contains("diamonds");

        var mineThought=Mind.parse("{\"goal\":\"Mine down to Y=-54\",\"action\":\"mine:descend\",\"journal\":\"Digging a safe staircase down.\"}");
        assert mineThought.action().equals("mine") && mineThought.target().equals("descend");

        var farmThought=Mind.parse("{\"goal\":\"Grow wheat farm\",\"action\":\"farm:till\",\"journal\":\"Tilling soil near water.\"}");
        assert farmThought.action().equals("farm") && farmThought.target().equals("till");

        var moddedCraft=Mind.parse("{\"goal\":\"Forge paladin weapon\",\"action\":\"craft:paladins:wooden_claymore\",\"journal\":\"Forging a paladin claymore.\"}");
        assert moddedCraft.action().equals("craft") && moddedCraft.target().equals("paladins:wooden_claymore");

        assert Mind.similar("Scout's eye on camp.", "Scout\u2019s eye on camp.");
        assert Mind.similar("Heading back to shelter at camp now.", "Heading back to shelter at camp.");
        assert !Mind.similar("Heading back to shelter before sunset.", "Mining cobblestone near the workbench.");

        assert Mind.loopbackEndpoint("http://evil.example.com:11434").getHost().equals("127.0.0.1");
        var req=Mind.request(Map.of("available",List.of("continue","rest","hunt","smelt","levelup")),null);
        assert req.uri().getPath().equals("/api/chat");

        var pos=AStar.Cell.parse("162, 71, 148");
        assert pos!=null && pos.x()==162 && pos.y()==71 && pos.z()==148;
        assert AStar.Cell.parse("bad")==null;
    }

    private static void testAStarPathfinding() {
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
        assert !path.isEmpty() && path.get(path.size()-1).equals(goal);
        for(var step:path) assert !(step.x()==3 && step.z()>=-2 && step.z()<=2);

        // A short drop directly onto a riverside crop must route via a dry
        // landing. Level movement onto the same crop still works.
        AStar.Grid field=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) {
                return x>=0 && x<=1 && z>=0 && z<=1 && y==(x==0?64:63);
            }
            public boolean isClear(int x,int y,int z) {return true;}
            public boolean canLand(int x,int y,int z) {return x!=1 || z!=0;}
        };
        var crop=new AStar.Cell(1,63,0);
        var detour=AStar.findPath(field,new AStar.Cell(0,64,0),crop::equals,crop,null,100,4);
        assert detour.size()==3 && detour.getLast().equals(crop);
        assert detour.get(1).equals(new AStar.Cell(1,63,1));
        AStar.Grid hill=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) {
                if(z!=0) return false;
                if(x<=1) return y==70;
                if(x==2) return y==68;
                if(x==3) return y==65;
                return false;
            }
            public boolean isClear(int x,int y,int z) { return y>68 || (x>=3 && y>65); }
        };
        var drop2=AStar.findPath(hill,new AStar.Cell(0,70,0),c->c.equals(new AStar.Cell(2,68,0)),new AStar.Cell(2,68,0),null,200,10);
        assert !drop2.isEmpty() && drop2.get(drop2.size()-1).equals(new AStar.Cell(2,68,0));

        var drop3=AStar.findPath(hill,new AStar.Cell(0,70,0),c->c.equals(new AStar.Cell(3,65,0)),new AStar.Cell(3,65,0),null,200,10);
        assert drop3.isEmpty() || !drop3.get(drop3.size()-1).equals(new AStar.Cell(3,65,0));

        var blocked=Set.of(new AStar.Cell(1,64,0));
        AStar.Grid open=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) { return y==64; }
            public boolean isClear(int x,int y,int z) { return y>=64; }
        };
        var rerouted=AStar.findPath(open,new AStar.Cell(0,64,0),c->c.equals(new AStar.Cell(3,64,0)),new AStar.Cell(3,64,0),blocked,200,10);
        assert !rerouted.isEmpty() && rerouted.get(rerouted.size()-1).equals(new AStar.Cell(3,64,0));
        assert !rerouted.contains(new AStar.Cell(1,64,0));
    }

    private static void testNeedsAndAdaptation() {
        Needs n=new Needs();
        float baseRetreat=n.retreatHealthThreshold(true,false,0);
        n.onDeath();
        float afterDeath=n.retreatHealthThreshold(true,false,0);
        assert afterDeath>baseRetreat : "Caution after death should raise retreat HP threshold";
        n.onKill();
        assert n.kills==1 && n.deaths==1;

        // 1. Bare-handed on Hard mode has high preparedness gap; diamond tier + full armor lowers it dramatically!
        n.evaluate(new Needs.Snapshot(20,20,true,false,false,5,0,0,0,false,false,false,false,false,5,0,"paladin",30,10));
        int barePrep=n.preparedness;
        n.evaluate(new Needs.Snapshot(20,20,true,false,false,10,0,4,20,true,true,true,true,true,5,0,"paladin",30,10));
        int diamondPrep=n.preparedness;
        assert barePrep>=80 && diamondPrep<=10 : "Preparedness should scale from bare ("+barePrep+") to diamond ("+diamondPrep+")";

        // 2. Danger & low health drive high safety pressure.
        n.evaluate(new Needs.Snapshot(8,18,true,true,true,5,0,2,6,true,false,true,true,false,28,0,"paladin",30,10));
        assert n.safety>=90;

        // 3. Zero food drives high sustenance pressure.
        n.evaluate(new Needs.Snapshot(20,10,true,false,false,0,2,2,4,true,false,true,true,false,4,0,"paladin",20,10));
        assert n.sustenance>=80;
    }

    private static void testClassBrainScoring() {
        assert ClassBrain.Archetype.parse("mage")==ClassBrain.Archetype.WIZARD;
        assert ClassBrain.Archetype.parse("paladin")==ClassBrain.Archetype.PALADIN;
        assert ClassBrain.Archetype.parse("ranger")==ClassBrain.Archetype.ARCHER;

        var paladinNode=new ClassBrain.SkillNodeCandidate("skill_tree_rpgs:paladin","Paladin","holy_shield","Holy Shield","Increases armor and shield protection",1);
        var fireNode=new ClassBrain.SkillNodeCandidate("skill_tree_rpgs:fire","Fire Wizard","fire_nova","Fire Nova","Increases fire spell power and burn damage",1);
        var rogueNode=new ClassBrain.SkillNodeCandidate("skill_tree_rpgs:rogue","Rogue","shadow_blade","Shadow Blade","Boosts dagger crit and stealth",1);
        var nodes=List.of(paladinNode,fireNode,rogueNode);

        assert ClassBrain.pickBestNode(ClassBrain.Archetype.PALADIN,nodes,40).equals(paladinNode);
        assert ClassBrain.pickBestNode(ClassBrain.Archetype.WIZARD,nodes,20).equals(fireNode);
        assert ClassBrain.pickBestNode(ClassBrain.Archetype.ROGUE,nodes,20).equals(rogueNode);

        // Equipment scoring should prefer archetype-matched modded weapons.
        double hammerForPaladin=ClassBrain.scoreEquipment(ClassBrain.Archetype.PALADIN,"paladins:iron_hammer",6.0);
        double daggerForPaladin=ClassBrain.scoreEquipment(ClassBrain.Archetype.PALADIN,"rogues:iron_dagger",6.0);
        assert hammerForPaladin>daggerForPaladin;

        double staffForWizard=ClassBrain.scoreEquipment(ClassBrain.Archetype.WIZARD,"wizards:staff_fire",5.0);
        double axeForWizard=ClassBrain.scoreEquipment(ClassBrain.Archetype.WIZARD,"minecraft:iron_axe",5.0);
        assert staffForWizard>axeForWizard;
    }

    private static void testLoopWatchSelfDetection() {
        // 1. Ocean drift detection (only fires when NOT already actively swimming via "move").
        LoopWatch lw=new LoopWatch();
        String alert="";
        for(int s=1;s<=14;s++) {
            lw.recordPosition(s,-20-s,62,230,true,false);
            alert=lw.check(s,"open_water","east (200m)","idle");
            if(!alert.isEmpty()) break;
        }
        assert alert.contains("ADRIFT_IN_OCEAN") : "Expected ADRIFT_IN_OCEAN alert, got: "+alert;

        // 2. ABAB state ping-pong detection + clearAlert preventing stale re-trigger!
        LoopWatch lw2=new LoopWatch();
        lw2.recordAction(1,"evade");
        lw2.recordAction(4,"move");
        lw2.recordAction(7,"evade");
        lw2.recordAction(10,"move");
        String ping=lw2.check(12,"open_land","east (40m)","move");
        assert ping.contains("STATE_PINGPONG") : "Expected STATE_PINGPONG alert, got: "+ping;
        assert lw2.isBanned(20,"move") : "Expected oscillating action 'move' to be temporarily banned";
        lw2.clearAlert();
        assert lw2.check(40,"open_land","east (40m)","gather").isEmpty() : "clearAlert should prevent stale ping-pong";

        // 3. Repeated failure detection + temporary action ban.
        LoopWatch lw3=new LoopWatch();
        lw3.recordFailure(5,"escape","no path");
        lw3.recordFailure(15,"escape","no path");
        String rep=lw3.check(16,"narrow_ledge_or_pit","north (30m)","escape");
        assert rep.contains("REPEATED_FAILURE") : "Expected REPEATED_FAILURE alert, got: "+rep;
        assert lw3.isBanned(25,"escape") && !lw3.isBanned(90,"escape");

        // 4. Compass bearing helper.
        assert LoopWatch.bearingTo(0,0,100,0).startsWith("east");
        assert LoopWatch.bearingTo(0,0,0,-80).startsWith("north");

        // 5. Macro cabin fever (lingering at home in daytime with high boredom & no progress).
        LoopWatch lw4=new LoopWatch();
        for(int s=0;s<=180;s+=10) lw4.recordMacro(s,10,64,10,42,true,false,"rest");
        String cabin=lw4.checkMacro(180,false,75,"here (2m)");
        assert cabin.contains("MACRO_CABIN_FEVER") : "Expected MACRO_CABIN_FEVER, got: "+cabin;
        assert lw4.isBanned(200,"rest") && lw4.isBanned(200,"move:camp");

        // 6. Macro period-3 cycle (A -> B -> C -> A -> B -> C with zero progress).
        LoopWatch lw5=new LoopWatch();
        for(int s=0;s<=120;s+=10) lw5.recordMacro(s,10,64,10,99,false,false,"move");
        lw5.recordCompletedLabel(10,"shelter");
        lw5.recordCompletedLabel(30,"move:explore");
        lw5.recordCompletedLabel(50,"move:camp");
        lw5.recordCompletedLabel(70,"shelter");
        lw5.recordCompletedLabel(90,"move:explore");
        lw5.recordCompletedLabel(110,"move:camp");
        String cyc=lw5.checkMacro(120,false,40,"north (20m)");
        assert cyc.contains("MACRO_CYCLE") : "Expected MACRO_CYCLE, got: "+cyc;

        // 7. 90-second ABAB shuttle (e.g. move:camp <-> build:work 30m apart) caught by STATE_PINGPONG!
        LoopWatch lw6=new LoopWatch();
        lw6.recordAction(10,"move");
        lw6.recordAction(32,"build");
        lw6.recordAction(55,"move");
        lw6.recordAction(78,"build");
        String shuttle=lw6.check(80,"open_land","south (30m)","build");
        assert shuttle.contains("STATE_PINGPONG") && lw6.isBanned(90,"build") && lw6.isBanned(90,"move")
            : "Expected 90s shuttle STATE_PINGPONG ban, got: "+shuttle;
    }

    private static void testMindsetAndLongThink() throws Exception {
        String raw="<think>I should move inland and build a cozy cabin with planks and cobble.</think>\n" +
            "{\"reflection\":\"This quiet birch meadow feels like home already — I can picture smoke rising from a timber cabin overlooking the river.\",\"persona\":\"A patient woodland builder who loves warm birch architecture and exploring valleys.\"," +
            "\"dreams\":[\"Build a riverside homestead and cliffside watchtower\",\"Explore deep caverns for diamonds\"]," +
            "\"curiosities\":[\"What lies beyond the eastern ridge?\"]," +
            "\"socialNote\":\"Can't wait to show rxdr the cabin once the roof is up.\"," +
            "\"projectTitle\":\"Build Oak Cabin\"," +
            "\"phases\":[\"Gather oak logs\",\"Build cabin walls and roof\",\"Place bed and chests inside\"]," +
            "\"phaseIndex\":1,\"rules\":[\"Keep chests inside cabin\",\"Save iron for pickaxe and armor\"]," +
            "\"tuning\":{\"homeFocus\":85,\"buildFocus\":95,\"stationDiscipline\":95,\"ponderIntervalSec\":240}," +
            "\"abandonBuild\":false,\"blueprint\":{\"name\":\"Oak Cabin\",\"isHome\":true," +
            "\"palette\":{\"W\":\"oak_planks\",\"C\":\"cobblestone\",\"D\":\"oak_door\",\".\":\"air\"}," +
            "\"layers\":[[\"CCCCC\",\"CCCCC\",\"CCCCC\",\"CCCCC\"],[\"WWWWW\",\"W...W\",\"W...W\",\"WWDWW\"],[\"WWWWW\",\"W...W\",\"W...W\",\"WW.WW\"],[\"WWWWW\",\"WWWWW\",\"WWWWW\",\"WWWWW\"]]}," +
            "\"nextAction\":\"build:work\"}";
        var res=Mind.parsePonder(raw);
        assert res.reflection().contains("meadow");
        assert res.persona().contains("woodland builder");
        assert res.dreams().size()==2 && res.curiosities().size()==1 && res.socialNote().contains("rxdr");
        assert res.projectTitle().equals("Build Oak Cabin");
        assert res.phases().size()==3 && res.phaseIndex()==1;
        assert res.rules().size()==2;
        assert res.tuning().get("buildFocus")==95;
        assert res.blueprint()!=null && res.blueprint().valid() && res.blueprint().isHome;
        assert res.nextAction().equals("build:work");

        // Reject degenerate 1-block-wide walls.
        var badBp=new Mindset.BuildBlueprint();
        badBp.isHome=true;
        badBp.palette.put("#","stone_bricks");
        badBp.layers.add(List.of("#","#","#","#"));
        assert !badBp.valid();

        // Freeform 3D ops (fill/walls/clear/place) compile cleanly into valid habitable 3D layers!
        String opsRaw="{\"reflection\":\"Building a cozy timber cabin.\",\"projectTitle\":\"Build Cabin\"," +
            "\"phases\":[\"Build cabin\"],\"phaseIndex\":0,\"rules\":[\"Keep stations inside\"]," +
            "\"tuning\":{\"buildFocus\":90},\"abandonBuild\":false," +
            "\"blueprint\":{\"name\":\"Birch Cabin\",\"isHome\":true,\"ops\":[" +
            "{\"op\":\"fill\",\"block\":\"cobblestone\",\"from\":[0,0,0],\"to\":[4,0,4]}," +
            "{\"op\":\"walls\",\"block\":\"birch_planks\",\"from\":[0,1,0],\"to\":[4,3,4]}," +
            "{\"op\":\"fill\",\"block\":\"birch_planks\",\"from\":[0,4,0],\"to\":[4,4,4]}," +
            "{\"op\":\"clear\",\"from\":[2,1,0],\"to\":[2,2,0]}," +
            "{\"op\":\"place\",\"block\":\"furnace\",\"at\":[1,1,3]}" +
            "]},\"nextAction\":\"build:work\"}";
        var opsRes=Mind.parsePonder(opsRaw);
        assert opsRes.blueprint()!=null;
        opsRes.blueprint().sanitize();
        assert opsRes.blueprint().valid() && opsRes.blueprint().widthX()==5 && opsRes.blueprint().depthZ()==5 && opsRes.blueprint().layers.size()==5;
        assert opsRes.blueprint().layers.get(1).get(0).charAt(2)=='.'; // carved doorway!

        // Enclosed hollow ops room auto-carves a 2-tall front doorway so it's always habitable, while raw sealed ASCII layers still fail!
        var sealedOps=new Mindset.BuildBlueprint();
        sealedOps.isHome=true;
        var hOp=new Mindset.BuildOp();
        hOp.op="hollow"; hOp.block="cobblestone"; hOp.from=List.of(0,0,0); hOp.to=List.of(5,4,5);
        sealedOps.ops.add(hOp);
        sealedOps.sanitize();
        assert sealedOps.valid() && sealedOps.hasAccessibleEntrance() : "Hollow ops room should auto-carve a 2-tall entrance";

        // Open-top isHome ops design (floor + walls without explicit roof fill) auto-caps the top layer so it's weatherproof!
        var rooflessOps=new Mindset.BuildBlueprint();
        rooflessOps.name="Open Top Cabin";
        rooflessOps.isHome=true;
        var flOp=new Mindset.BuildOp(); flOp.op="fill"; flOp.block="cobblestone"; flOp.from=List.of(0,0,0); flOp.to=List.of(4,0,4);
        var wlOp=new Mindset.BuildOp(); wlOp.op="walls"; wlOp.block="birch_planks"; wlOp.from=List.of(0,1,0); wlOp.to=List.of(4,3,4);
        rooflessOps.ops.addAll(List.of(flOp,wlOp));
        rooflessOps.sanitize();
        assert rooflessOps.valid() && rooflessOps.hasAccessibleEntrance();
        assert rooflessOps.layers.get(3).get(2).charAt(2)!='.' && rooflessOps.layers.get(3).get(2).charAt(2)!=' '
            : "Open-top isHome ops build should auto-cap its roof layer";

        var sealedRaw=new Mindset.BuildBlueprint();
        sealedRaw.isHome=true;
        sealedRaw.palette.put("C","cobblestone");
        sealedRaw.palette.put(".","air");
        sealedRaw.layers=List.of(
            List.of("CCCC","CCCC","CCCC","CCCC"),
            List.of("CCCC","C..C","C..C","CCCC"),
            List.of("CCCC","C..C","C..C","CCCC"),
            List.of("CCCC","CCCC","CCCC","CCCC")
        );
        assert !sealedRaw.valid() : "Raw sealed home without entrance must be rejected";

        // Reject unobtainable grass_block pasture floor, unused gate palette keys, and 3-high fence towers!
        var grassPen=new Mindset.BuildBlueprint();
        grassPen.name="River Pasture Pen";
        grassPen.isHome=false;
        grassPen.palette.put("G","grass_block");
        grassPen.palette.put("F","acacia_fence");
        grassPen.palette.put("C","acacia_fence_gate");
        grassPen.layers=List.of(
            List.of("GGGGG","GGGGG","GGGGG","GGGGG","GGGGG"),
            List.of("FFFFF","F...F","F...F","F...F","FFCCF")
        );
        assert !grassPen.valid() : "Blueprint requiring unobtainable grass_block must be rejected";

        var unusedGatePen=new Mindset.BuildBlueprint();
        unusedGatePen.name="Sealed Fence Pen";
        unusedGatePen.isHome=false;
        unusedGatePen.palette.put("F","acacia_fence");
        unusedGatePen.palette.put("C","acacia_fence_gate");
        unusedGatePen.layers=List.of(
            List.of("FFFFF","F...F","F...F","F...F","FFFFF")
        );
        assert unusedGatePen.validationIssue().contains("gate");
        assert !unusedGatePen.valid() : "Fence pen with unused gate palette key must be rejected";

        var tallFencePen=new Mindset.BuildBlueprint();
        tallFencePen.name="Tower Pen";
        tallFencePen.isHome=false;
        tallFencePen.palette.put("F","acacia_fence");
        tallFencePen.palette.put("C","acacia_fence_gate");
        tallFencePen.layers=List.of(
            List.of("FFFFF","F...F","F...F","F...F","FFCCF"),
            List.of("FFFFF","F...F","F...F","F...F","FFFFF"),
            List.of("FFFFF","F...F","F...F","F...F","FFFFF")
        );
        assert tallFencePen.validationIssue().contains("layers");
        assert !tallFencePen.valid() : "3-high solid fence tower pen must be rejected";

        var extracted=tallFencePen.enclosurePhase();
        assert extracted!=null && extracted.valid() && extracted.layers.size()==1;
        assert extracted.layers.getFirst().equals(tallFencePen.layers.getFirst());
        assert unusedGatePen.enclosurePhase()==null;
        extracted.layers=List.of(List.of("FF.FF","F...F","F...F","F...F","FFCCF"));
        assert extracted.enclosurePhase()==null;
        tallFencePen.hasAnchor=true;
        assert tallFencePen.enclosurePhase()==null;
        var cleanPen=new Mindset.BuildBlueprint();
        cleanPen.name="Acacia Cow Pen";
        cleanPen.isHome=false;
        var wPen=new Mindset.BuildOp(); wPen.op="walls"; wPen.block="acacia_fence"; wPen.from=List.of(0,0,0); wPen.to=List.of(5,0,5);
        var gPen=new Mindset.BuildOp(); gPen.op="place"; gPen.block="acacia_fence_gate"; gPen.at=List.of(2,0,0);
        cleanPen.ops.addAll(List.of(wPen,gPen));
        cleanPen.sanitize();
        var lifted=new Mindset.BuildBlueprint();
        lifted.name="Raised pen";
        lifted.palette.putAll(cleanPen.palette);
        lifted.layers=List.of(List.of("      "),cleanPen.layers.getFirst(),List.of("      "));
        lifted.hasAnchor=true;
        lifted.sanitize();
        assert !lifted.valid() && lifted.layers.size()==3;
        lifted.hasAnchor=false;
        lifted.sanitize();
        assert lifted.valid() && lifted.layers.equals(cleanPen.layers);
        lifted.sanitize();
        assert lifted.layers.equals(cleanPen.layers);
        assert cleanPen.valid() : "Clean 1-layer fenced pen with perimeter gate should be valid";

        // Codex 09:28 exact persisted broken blueprint regression:
        // Existing saved "River Ranch Pasture" with empty layer 0 (floating from [0,1,0]), 2-high birch_planks, birch_fence_gate, furnace
        // + 0/41 build_complete aspiration MUST be rejected and cleared on Mindset.load()!
        Path brokenPlanFile=Files.createTempFile("broken-ranch-",".json");
        Files.writeString(brokenPlanFile,"""
            {
              "projectTitle": "River Ranch Expansion",
              "motivation": {
                "activeAspiration": {
                  "metricId": "build_complete",
                  "want": "Build a pasture pen with at least one fence gate",
                  "target": 41,
                  "highestObserved": 0,
                  "achieved": false
                }
              },
              "activeBuild": {
                "name": "River Ranch Pasture",
                "anchorX": -614, "anchorY": 65, "anchorZ": 2449,
                "hasAnchor": true, "isHome": false,
                "palette": {".": "air", "A": "birch_planks", "B": "birch_fence_gate", "C": "birch_log", "D": "furnace"},
                "layers": [
                  ["      ","      ","      ","      ","      ","      "],
                  ["CAABAA","A....A","A....A","A....A","A..D.A","AAAAAA"],
                  ["CAAAAA","A....A","A....A","A....A","A....A","AAAAAA"]
                ]
              }
            }
            """);
        Mindset loadedBroken=Mindset.load(brokenPlanFile);
        assert loadedBroken.activeBuild==null : "Saved floating 2-high plank River Ranch Pasture must be cleared on Mindset.load()";
        assert loadedBroken.motivation.activeAspiration==null : "Stale 0-progress build_complete aspiration for invalidated plan must be cleared";
        Files.deleteIfExists(brokenPlanFile);

        // Fence pen with solid block directly above the perimeter gate on layer 1 blocks 1.4-tall cows -> MUST be rejected!
        var lowGatePen=new Mindset.BuildBlueprint();
        lowGatePen.name="Low Gate Pasture";
        lowGatePen.isHome=false;
        lowGatePen.palette.put(".","air");
        lowGatePen.palette.put("F","acacia_fence");
        lowGatePen.palette.put("G","acacia_fence_gate");
        lowGatePen.palette.put("P","acacia_planks");
        lowGatePen.layers.add(List.of("FFGFF","F...F","F...F","F...F","FFFFF"));
        lowGatePen.layers.add(List.of("  P  ","     ","     ","     ","     "));
        lowGatePen.sanitize();
        assert !lowGatePen.valid() : "Pasture with solid block directly over fence gate must be rejected";

        // Material family reconciliation & repeated same-obstacle invalidation!
        assert "acacia_fence".equals(Mindset.BuildBlueprint.reconcileWoodBlockId("birch_fence","acacia"));
        assert "acacia_planks".equals(Mindset.BuildBlueprint.reconcileWoodBlockId("birch_planks","acacia"));
        assert "acacia_fence_gate".equals(Mindset.BuildBlueprint.reconcileWoodBlockId("birch_fence_gate","acacia"));
        assert !cleanPen.recordObstacle("no_actionable_cells") && !cleanPen.recordObstacle("no_actionable_cells")
            && cleanPen.recordObstacle("no_actionable_cells") : "3 consecutive identical obstacles must invalidate stalled blueprint";
        cleanPen.clearObstacle();
        assert cleanPen.obstacleStreak==0 && !cleanPen.recordObstacle("no_actionable_cells");

        // Outdoor ranch/pasture blueprints must NEVER anchor underground (Y<58) or survive load underground!
        var caveMind=new Mindset();
        caveMind.applyPonder(new Mind.PonderResult("Underground pen","Ranch",List.of("Build"),0,List.of(),Map.of(),cleanPen,true,"build:work"),100,10,39,10);
        assert caveMind.activeBuild==null : "Ranch pasture blueprint must be rejected when anchoring underground at Y=39";
        var savedCavePen=new Mindset();
        cleanPen.hasAnchor=true; cleanPen.anchorX=10; cleanPen.anchorY=41; cleanPen.anchorZ=10;
        savedCavePen.activeBuild=cleanPen;
        savedCavePen.sanitize();
        assert savedCavePen.activeBuild==null : "Saved underground ranch pasture (anchorY=41) must be cleared on sanitize";

        Path dir=Files.createTempDirectory("alden-mindset");
        Path file=dir.resolve("mindset.json");
        Mindset m=Mindset.load(file);
        m.hasScoutedSite=true; m.siteX=100; m.siteY=65; m.siteZ=200;
        m.applyPonder(res,120,10,64,10);
        assert m.tuning.buildFocus==95 && m.tuning.stationDiscipline==95;
        assert m.activeBuild!=null && m.activeBuild.hasAnchor && m.activeBuild.anchorY==65;

        // Unsolicited replacement blueprint while activeBuild is valid and abandonBuild=false must NOT overwrite activeBuild!
        m.applyPonder(opsRes,180,10,64,10);
        assert m.activeBuild.name.equals("Oak Cabin") : "Active build should not be overwritten when abandonBuild=false";
        // Explicit abandonBuild=true replaces activeBuild cleanly.
        var replaceRes=new Mind.PonderResult("Moving build","New Cabin",List.of("Build"),0,List.of(),Map.of(),opsRes.blueprint(),true,"build:work");
        m.applyPonder(replaceRes,240,10,64,10);
        assert m.activeBuild!=null && m.activeBuild.name.equals("Birch Cabin") : "Explicit abandonBuild=true should adopt replacement blueprint";
        // Restore Oak Cabin for reload persistence assertion below.
        m.applyPonder(new Mind.PonderResult("Restore","Build Oak Cabin",List.of("Build"),0,List.of("Keep chests inside cabin"),Map.of(),res.blueprint(),true,"build:work"),300,10,64,10);

        Mindset reloaded=Mindset.load(file);
        assert reloaded.projectTitle.equals("Build Oak Cabin");
        assert reloaded.activeBuild!=null && reloaded.activeBuild.name.equals("Oak Cabin");
        assert reloaded.rules.contains("Keep chests inside cabin");
        assert reloaded.persona.contains("woodland builder") && !reloaded.diary.isEmpty() && reloaded.socialNote.contains("rxdr");

        var ltReq=Mind.requestLongThink(Map.of("available",List.of("build:work","gather:logs","rest")),null);
        assert ltReq.uri().getPath().equals("/api/chat");

        // Generalized irregular bounded enclosure detection (rounded fence ring with narrow rear gate vs open plains)
        AStar.Grid roundedRing=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) {
                if(y!=0) return false;
                double r=Math.hypot(x,z);
                return r<4.2; // irregular rounded fence ring!
            }
            public boolean isClear(int x,int y,int z) { return y>0; }
        };
        var encRing=AStar.floodEnclosure(roundedRing,new AStar.Cell(0,0,0),180);
        assert encRing.bounded() && encRing.interior().size()>20 && encRing.interior().size()<180
            : "Rounded ring should be detected as bounded enclosure: "+encRing.interior().size();

        AStar.Grid openPlains=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) { return y==0; }
            public boolean isClear(int x,int y,int z) { return y>0; }
        };
        var encOpen=AStar.floodEnclosure(openPlains,new AStar.Cell(0,0,0),180);
        assert !encOpen.bounded() : "Open plains must NOT be marked as a bounded enclosure";

        // LoopWatch: old gather failures must ban gather:stone WITHOUT interrupting a newly started different skill (mine)!
        var lw=new LoopWatch();
        lw.recordFailure(100,"gather:stone","occluded");
        lw.recordFailure(105,"gather:stone","occluded");
        String mineAlert=lw.check(106,"land","east","mine");
        assert mineAlert.isEmpty() : "Must NOT interrupt brand-new mine skill for prior gather:stone failures: "+mineAlert;
        assert lw.isBanned(107,"gather:stone") : "Repeatedly failed gather:stone should still be quietly banned";

        // CaveRules pure-Java invariants: Codex 06:33 supply preflight (8 torches, tier>=2 dur>=48, hp>=15, hunger>=14, 2 meals, 12 nutrition),
        // natural cave geometry vs 1x2 strip-mine tunnel, return torch reserve (<=3), max excursion bounds, and gallery cooldown keys!
        assert CaveRules.requestsReturn("move","furnace") && CaveRules.requestsReturn("mine","surface");
        assert !CaveRules.requestsReturn("move","land") && !CaveRules.requestsReturn("mine","cave");
        assert !CaveRules.requestsReturn("continue","");
        assert CaveRules.oreDrop("raw_iron") && CaveRules.oreDrop("lapis_lazuli") && !CaveRules.oreDrop("cobblestone");
        assert CaveRules.awaitDrop(1,false) && CaveRules.awaitDrop(12,true);
        assert !CaveRules.awaitDrop(12,false) && !CaveRules.awaitDrop(51,true);
        assert CaveRules.canStart(18f,16,8,2,60,2,12,10) : "Well-supplied player should qualify for natural cave exploration";
        assert !CaveRules.canStart(18f,16,7,2,60,2,12,10) : "Under-torched (<8 torches) must NOT enter dark caves";
        assert !CaveRules.canStart(18f,16,8,1,59,2,12,10) : "Wood pick (tier<2) must NOT start cave exploration";
        assert !CaveRules.canStart(18f,16,8,2,40,2,12,10) : "Worn pickaxe (<48 durability) must NOT start cave exploration";
        assert !CaveRules.canStart(14f,16,8,2,60,2,12,10) : "Low HP (<15) must NOT start cave exploration";
        assert !CaveRules.canStart(18f,13,8,2,60,2,12,10) : "Low hunger (<14) must NOT start cave exploration";
        assert !CaveRules.canStart(18f,16,8,2,60,1,12,10) : "Fewer than 2 safe meals must NOT start cave exploration";
        assert !CaveRules.canStart(18f,16,8,2,60,2,10,10) : "Under 12 safe nutrition must NOT start cave exploration";
        assert !CaveRules.hasNaturalCaveGeometry(true,true,false,false,2) : "Straight 1x2 N-S strip-mine tunnel must not count as natural cave gallery";
        assert !CaveRules.hasNaturalCaveGeometry(false,false,true,true,2) : "Straight 1x2 E-W strip-mine tunnel must not count as natural cave gallery";
        assert !CaveRules.hasNaturalCaveGeometry(true,true,false,false,3) : "Straight 1x3 N-S player staircase must not count as natural cave gallery";
        assert CaveRules.hasNaturalCaveGeometry(true,false,true,false,2) && CaveRules.hasNaturalCaveGeometry(true,true,false,false,4)
            : "Lateral corner/gallery or tall cavern (>=4 headroom) should qualify";
        assert "low_torches".equals(CaveRules.retreatReason(18f,16,3,2,60,10,2,12.0,200)) : "Should retreat when hitting 3-torch return reserve";
        assert "worn_pickaxe".equals(CaveRules.retreatReason(18f,16,8,2,12,10,2,12.0,200)) : "Should retreat on worn pickaxe (<16 dur)";
        assert "low_hp".equals(CaveRules.retreatReason(10f,16,8,2,60,10,2,12.0,200)) : "Should retreat on low HP";
        assert "max_excursion".equals(CaveRules.retreatReason(20f,20,8,2,60,10,2,42.0,200)) : "Should retreat beyond max excursion distance";
        assert "max_excursion".equals(CaveRules.retreatReason(20f,20,8,2,60,10,8,10.0,200)) : "Should retreat at max frontier budget";
        assert CaveRules.retreatReason(20f,20,8,2,60,10,3,18.0,600).isEmpty() : "Healthy well-supplied cave run should continue";
        assert CaveRules.galleryKey(16,32,48)==CaveRules.galleryKey(31,47,63)
            && CaveRules.galleryKey(16,32,48)!=CaveRules.galleryKey(32,32,48) : "Gallery cooldown keys should bucket by 16x16x16 section";

        // Exact 1x1 shelter pillbox entrapment regression: 3 cobble walls, cobble roof at y=2, south doorway plugged by 1-tall furnace
        // (top of furnace y=1 is safe, but cobble roof at (0,2,0) blocks jumping up -> hasStepExit MUST be false!).
        AStar.Grid sealedPillbox=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) {
                if(x==0 && y==0 && z==0) return true; // inside pillbox
                if(x==0 && y==1 && z==1) return true; // on top of furnace in doorway
                return false;
            }
            public boolean isClear(int x,int y,int z) {
                if(x==0 && y==2 && z==0) return false; // cobble roof directly overhead!
                return true;
            }
        };
        assert !AStar.hasStepExit(sealedPillbox,new AStar.Cell(0,0,0),0,0,false)
            : "Furnace in doorway under cobble roof must be detected as sealed (0 traversable exits)";
        AStar.Grid openRoofBox=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) { return (x==0 && y==0 && z==0) || (x==0 && y==1 && z==1); }
            public boolean isClear(int x,int y,int z) { return true; }
        };
        assert AStar.hasStepExit(openRoofBox,new AStar.Cell(0,0,0),0,0,false)
            : "With open roof (clear overhead), stepping up onto block at (0,1,1) IS a valid exit";
        assert !AStar.hasStepExit(openRoofBox,new AStar.Cell(0,0,0),0,1,true)
            : "Reserving sole doorway (0,1) during PlaceSkill must leave 0 other exits";

        // 2-tile sealed dirt burrow regression (e.g. (-620,60,2440) + (-621,60,2440) over a furnace):
        // Single-step hasStepExit is TRUE (can step back & forth between the 2 cells!),
        // but AStar.floodEnclosure(..., 9) MUST report bounded==true with size 2!
        AStar.Grid twoTileBurrow=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) { return y==0 && z==0 && (x==0 || x==-1); }
            public boolean isClear(int x,int y,int z) { return y>=0 && y<=1 && z==0 && (x==0 || x==-1); }
        };
        assert AStar.hasStepExit(twoTileBurrow,new AStar.Cell(0,0,0),0,0,false) : "2-tile burrow fools 1-step hasStepExit";
        var burrowEnc=AStar.floodEnclosure(twoTileBurrow,new AStar.Cell(0,0,0),9);
        assert burrowEnc.bounded() && burrowEnc.interior().size()==2
            : "floodEnclosure must detect sealed 2-tile burrow so EscapeSkill frees the player cleanly";

        // Reversible cave AStar grid (allowDrop2=false) must refuse one-way 2-block ledge drops!
        AStar.Grid drop2Ledge=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) { return (x==0 && y==2 && z==0) || (x==1 && y==0 && z==0); }
            public boolean isClear(int x,int y,int z) { return true; }
            public boolean allowDrop2() { return false; }
        };
        assert AStar.findPath(drop2Ledge,new AStar.Cell(0,2,0),c->c.x()==1,new AStar.Cell(1,0,0),null,32,8).isEmpty()
            : "Reversible cave grid (allowDrop2=false) must NOT drop down a 2-block one-way ledge";
        assert CaveRules.retreatBudgetTicks(10.0,2)==400 : "Short cave retreat should keep 400-tick (20s) floor";
        assert CaveRules.retreatBudgetTicks(45.0,8)>=1000 : "Long 45m / 8-crumb cave retreat should scale budget proportionally";

        // Codex 10:08-10:09 torch place/break loop prevention:
        // Dig-path exclusion must cover upcoming steps & support blocks while allowing safe rear tiles,
        // and shared global (30t) + per-spot (600t) cooldowns must prevent rapid torch cycling!
        var descendExcl=CaveRules.digPathExcludedCells(10,50,10,1,0,-1);
        assert descendExcl.contains(new AStar.Cell(11,49,10)) && descendExcl.contains(new AStar.Cell(11,50,10))
            && descendExcl.contains(new AStar.Cell(11,51,10)) && descendExcl.contains(new AStar.Cell(12,48,10))
            : "Descend dig-path exclusion must cover current and next step blocks + floor ahead: "+descendExcl;
        assert !descendExcl.contains(new AStar.Cell(9,50,10)) && !descendExcl.contains(new AStar.Cell(9,49,10))
            : "Safe rear tile behind player must remain eligible for torch placement";
        assert CaveRules.torchCooldownActive(100,80,null) : "Within 30t global cooldown must block torch placement";
        assert !CaveRules.torchCooldownActive(120,80,null) : "After 30t global cooldown must allow fresh spot";
        assert CaveRules.torchCooldownActive(200,80,680) : "Active 600t per-spot cooldown must block same spot";
        assert !CaveRules.torchCooldownActive(700,80,680) : "Expired per-spot cooldown must re-allow spot";
        assert !CaveRules.torchPlacementVerified(false,12,12) : "Unchanged high light without torch block must NOT count as verified";
        assert !CaveRules.torchPlacementVerified(false,3,7) : "Minor light flicker (<10) without torch block must NOT count as verified";
        assert CaveRules.torchPlacementVerified(false,3,13) && CaveRules.torchPlacementVerified(true,3,3)
            : "Actual torch block or genuine light rise to >=10 should verify torch placement";

        Files.delete(file); Files.delete(dir);
    }
}
