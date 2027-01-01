package companion;

import java.nio.file.*;
import java.util.*;

final class BrainTestExperience {
    static void testRecipes() {
        var graph=new RecipePriorities();
        var alloy=List.of("mod:alloy");
        var sticks=List.of("stick");
        var handle=List.of("stick","mod:stick");
        graph.add(new RecipePriorities.Recipe("mod:pick",List.of(alloy,alloy,alloy,sticks,handle),3,0,true));
        graph.add(new RecipePriorities.Recipe("mod:window",List.of(List.of("mod:glass")),0,0,false));
        graph.add(new RecipePriorities.Recipe("mod:glass",List.of(List.of("mod:window")),0,0,false));
        graph.smeltInputs.put("mod:alloy",List.of("mod:raw"));
        graph.smeltInputs.put("mod:cobalt_ingot",List.of("mod:cobalt_ore","mod:raw_cobalt"));
        var missing=graph.smeltingGoal("Smelt cobalt ingots using coal",Map.of("coal",16),
            List.of("gather:cobalt_ore","smelt:birch_log"));
        assert missing.output().equals("mod:cobalt_ingot") && missing.inputsHeld()==0;
        assert missing.option().equals("gather:cobalt_ore");
        var ready=graph.smeltingGoal("Smelt cobalt",Map.of("mod:raw_cobalt",3,"mod:cobalt_ingot",1),
            List.of("smelt:mod:raw_cobalt"));
        assert ready.inputsHeld()==3 && ready.held()==1 && ready.option().equals("smelt:mod:raw_cobalt");
        assert graph.smeltingGoal("visit friend",Map.of(),List.of())==null;
        for(String input:List.of("iron_ore","deepslate_iron_ore","raw_iron","raw_iron"))
            graph.addSmeltInput("iron_ingot",input,false);
        graph.addSmeltInput("iron_nugget","iron_knife",true);
        assert graph.smeltInputs.get("iron_ingot").size()==3;
        assert graph.next("iron_nugget",Map.of("iron_knife",1,"raw_copper",24),List.of("move:furnace"))==null;
        assert "move:furnace".equals(graph.next("iron_ingot",Map.of("raw_iron",1),List.of("move:furnace")));
        var iron=graph.smeltingGoal("Smelt iron ingots using stone pickaxe",Map.of("stone_pickaxe",1,"coal",8),List.of());
        assert iron.inputsHeld()==0 && iron.option()==null;
        var bag=Map.of("mod:alloy",2,"stick",1,"mod:stick",1);
        var actions=List.of("smelt:mod:raw","move:camp");
        var plan=graph.nearestUpgrade(2,bag,Set.of(),actions);
        assert plan.output().equals("mod:pick") && plan.table();
        assert plan.missing()==1 && plan.held()==4;
        assert plan.deficits().equals(Map.of("mod:alloy",1));
        assert graph.next("mod:pick",bag,actions).equals("smelt:mod:raw");
        assert graph.next("mod:window",bag,actions)==null;
        assert graph.next("mod:window",bag,List.of("craft:mod:glass")).equals("craft:mod:glass");
        assert graph.nearestUpgrade(3,bag,Set.of(),actions)==null;
        assert graph.nearestUpgrade(2,bag,Set.of("mod:pick"),actions)==null;
        assert graph.nearestUpgrade(1,Map.of("stick",3),Set.of(),List.of("move:camp"))==null;
        var ingot=List.of("iron_ingot");
        graph.add(new RecipePriorities.Recipe("iron_pickaxe",List.of(ingot,ingot,ingot,sticks,sticks),3,0,true));
        assert RecipePriorities.matchesSmeltInput("raw_iron","minecraft","raw_iron");
        assert !RecipePriorities.matchesSmeltInput("raw_iron","minecraft","raw_iron_block");
        assert !RecipePriorities.matchesSmeltInput("raw_iron","minecraft","chicken");
        assert !RecipePriorities.matchesSmeltInput("mod:ore","other","ore");
        var gateNeeds=new LinkedHashMap<String,Integer>();
        gateNeeds.put("oak_gate",2);
        gateNeeds.put("acacia_gate",1);
        var gateStock=Map.of("acacia_gate",1,"oak_gate",1,"oak_fence",5);
        var gateShortage=RecipePriorities.buildDeficits(gateNeeds,gateStock,
            (want,have)->want.endsWith("_gate") && have.endsWith("_gate"));
        assert gateShortage.equals(Map.of("oak_gate",1)) : "Do not reuse a gate across two palette entries";
        assert RecipePriorities.buildDeficits(Map.of("oak_gate",2),gateStock,
            (want,have)->have.endsWith("_gate")).isEmpty();
        var matrix=new RecipePriorities();
        var commonWool=List.of("white_wool");
        var pearl=List.of("ender_pearl");
        var cobble=List.of("cobblestone");
        matrix.stone.add("cobblestone");
        matrix.add(new RecipePriorities.Recipe("mod:robe_feet",List.of(commonWool,commonWool,pearl,pearl),0,2,true));
        matrix.add(new RecipePriorities.Recipe("stone_pickaxe",List.of(cobble,cobble,cobble,sticks,sticks),2,0,true));
        var starterBag=Map.of("white_wool",1,"stick",2);
        assert matrix.nearestUpgrade(1,starterBag,Set.of(),List.of())==null;
        for(String route:List.of("gather:stone","mine:stone")){
            var pick=matrix.nearestUpgrade(1,starterBag,Set.of(),List.of(route));
            assert pick.output().equals("stone_pickaxe") && !pick.reserved().containsKey("white_wool");
            assert route.equals(matrix.next(pick.output(),starterBag,List.of(route)));
        }
        assert matrix.nearestUpgrade(1,Map.of("white_wool",2,"ender_pearl",2),Set.of(),
            List.of("craft:mod:robe_feet","mine:stone")).output().equals("mod:robe_feet");
        var tools=Map.of("stick",2);
        var ore=List.of("gather:iron_ore","gather:stone");
        assert graph.nearestUpgrade(2,tools,Set.of(),ore).output().equals("iron_pickaxe");
        assert graph.next("iron_pickaxe",tools,ore).equals("gather:iron_ore");
        assert graph.next("iron_pickaxe",Map.of("raw_iron",3,"stick",2),
            List.of("place:furnace","gather:iron_ore")).equals("place:furnace");
        assert graph.next("iron_pickaxe",Map.of("raw_iron",3,"stick",2),
            List.of("smelt:raw_iron","place:furnace")).equals("smelt:raw_iron");
        graph.smeltInputs.put("mod:alloy",List.of("mod:raw","mod:alloy_ore"));
        assert graph.next("mod:pick",tools,List.of("gather:alloy_ore")).equals("gather:alloy_ore");
        assert graph.nearestUpgrade(2,tools,Set.of(),List.of("gather:stone"))==null;
        for(int y:List.of(74,35,24,4)) for(int meals:List.of(0,3)) {
            var pos=new ExperienceBook.Point("minecraft:overworld",30,y,-34);
            var state=new ProjectAdvisor.Situation(pos,21,18,17,meals,2,0,true,false,0,0,false,false);
            var moves=new ArrayList<>(List.of("build:work","mine:descend","mine:branch","mine:surface"));
            var search=new ProjectAdvisor(new ExperienceBook(),state,moves);
            search.mining(graph,Map.of("torch",8,"stick",2),100,y<74);
            var advice=search.plan("rxdr",false);
            if(meals==0) assert advice.get("mining").toString().contains("meals");
            else assert moves.getFirst().equals(y>24?"mine:descend":y>=10?"mine:branch":"mine:surface");
            var loaded=new ProjectAdvisor(new ExperienceBook(),state,moves);
            loaded.mining(graph,Map.of("raw_iron",2,"iron_ingot",1),100,true);
            assert loaded.plan("rxdr",false).get("mining").toString().contains("Enough");
            assert moves.getFirst().equals("mine:surface");
        }
        System.out.println("Recipe dependencies and resource allocation passed");
    }

    static void testSurvival() {
        var graph=new RecipePriorities();
        var planks=List.of("oak_planks","pack:planks");
        for(String color:List.of("white","brown")) {
            String wool=color+"_wool",bed=color+"_bed";
            graph.wool.add(wool); graph.beds.add(bed);
            var accepted=List.of(wool);
            graph.add(new RecipePriorities.Recipe(bed,List.of(accepted,accepted,accepted,planks,planks,planks),0,0,true));
        }
        graph.add(new RecipePriorities.Recipe("white_bed",List.of(List.of("brown_bed"),List.of("white_dye")),0,0,false));
        graph.meals.put("pack:stew",8);
        graph.smeltInputs.put("pack:stew",List.of("pack:raw"));
        var bag=Map.of("white_wool",1,"brown_wool",2,"pack:planks",3,"pack:raw",1);
        var bed=graph.bed(bag);
        assert bed.result().equals("brown_bed") && bed.woolHeld()==2 && bed.woolRequired()==3 && bed.missingOther()==0;
        var options=new ArrayList<>(List.of("hunt:wolf","hunt:sheep","mine:descend","smelt:pack:raw","craft:shield"));
        var s=new ProjectAdvisor.Situation(new ExperienceBook.Point("overworld",0,0,0),0,17,12,0,2,0,false,false,70,60,false,false);
        var advisor=new ProjectAdvisor(new ExperienceBook(),s,options);
        advisor.wornPick("stone_pickaxe",16,131,2);
        advisor.survival(graph,bag,false);
        var report=advisor.plan("rxdr",false);
        assert report.get("wornPick").toString().contains("16/131");
        assert options.getFirst().equals("smelt:pack:raw") && options.get(1).equals("hunt:sheep");
        assert !report.get("options").toString().contains("wolf");
        assert report.get("bedRoute").toString().contains("2/3");
        assert graph.meal(Map.of(),options)==null;
        for(boolean night:List.of(false,true)) {
            var hungry=new ProjectAdvisor.Situation(s.here(),17,15,6,0,2,0,true,night,0,0,false,false);
            var choices=new ArrayList<>(List.of("build:work","continue","move:camp","move:explore","mine:descend"));
            choices.addAll(List.of("gather:logs","gather:stone","craft:shield"));
            var rescue=new ProjectAdvisor(new ExperienceBook(),hungry,choices);
            rescue.survival(graph,Map.of(),false);
            rescue.reconcileGoal(Map.of("active","build"));
            rescue.plan("rxdr",false);
            assert choices.contains("continue")==night && choices.contains("build:work")==night;
            assert choices.getFirst().equals(night?"move:camp":"move:explore");
            if(!night) assert choices.equals(List.of("move:explore"));
            var cooking=new ArrayList<>(List.of("move:land","smelt:pack:raw","gather:logs","continue"));
            var cook=new ProjectAdvisor(new ExperienceBook(),hungry,cooking);
            cook.survival(graph,bag,false);
            cook.reconcileGoal(Map.of("active","smelt"));
            assert cooking.equals(List.of("move:land","smelt:pack:raw","continue"));
            choices.add("hunt:cow");
            rescue=new ProjectAdvisor(new ExperienceBook(),hungry,choices);
            rescue.survival(graph,Map.of(),false);
            rescue.plan("rxdr",false);
            assert choices.getFirst().equals("hunt:cow");
        }
        graph.logs.add("birch_log");
        graph.boards.add(new RecipePriorities.Conversion("birch_log","birch_planks",4));
        graph.boards.add(new RecipePriorities.Conversion("pack:wood","pack:boards",3));
        var supply=Map.of("birch_log",22,"birch_planks",63,"pack:wood",4);
        var fed=new ProjectAdvisor.Situation(s.here(),19,18,17,2,2,0,true,false,0,0,false,false);
        for(int shortage:List.of(7,88,89)) {
            var choices=new ArrayList<>(List.of("gather:logs","craft:birch_planks"));
            var builder=new ProjectAdvisor(new ExperienceBook(),fed,choices);
            builder.boardSupply(graph,supply,Map.of("birch_planks",shortage));
            assert builder.plan("rxdr",false).containsKey("convertInBag");
            assert choices.getFirst().equals("craft:birch_planks");
            assert choices.contains("gather:logs")==(shortage>88);
        }
        assert graph.boardsFor("pack:boards",7,supply,List.of("craft:pack:boards")).produced()==9;
        assert graph.boardsFor("birch_planks",7,supply,List.of("craft:oak_planks"))==null;
        var repeat=new ArrayList<>(List.of("craft:furnace","move:explore","continue"));
        var station=new ProjectAdvisor(new ExperienceBook(),s,repeat);
        station.reuse("furnace",new ExperienceBook.Point("overworld",3,2,3));
        station.reuse("furnace",new ExperienceBook.Point("overworld",3,-15,3));
        station.deferDuplicates(false,false);
        assert repeat.contains("craft:furnace");
        station.reuse("furnace",new ExperienceBook.Point("overworld",10,1,3));
        station.deferDuplicates(true,false);
        station.deferDuplicates(false,true);
        assert repeat.contains("craft:furnace");
        station.deferDuplicates(false,false);
        assert repeat.equals(List.of("move:explore","continue"));
        advisor=new ProjectAdvisor(new ExperienceBook(),s,options);
        advisor.wornPick("stone_pickaxe",110,131,2);
        advisor.survival(graph,bag,true);
        assert !advisor.plan("rxdr",false).containsKey("wornPick");
        assert !advisor.plan("rxdr",false).containsKey("bedRoute");
        System.out.println("Cooking, hunting, wool variants and bed priorities passed");
    }
    static void testPerchExit() {
        var start=new AStar.Cell(31,80,-21);
        class Forest implements AStar.Grid {
            int floor=74;
            boolean lava,wall;
            public boolean isClear(int x,int y,int z) {
                if(x>31 || z>-21) return false;
                if(wall && y==77) return false;
                return y>=floor;
            }
            public boolean isSafe(int x,int y,int z) { return !lava && isClear(x,y,z) && y==floor; }
        }
        var map=new Forest();
        assert PerchExit.find(map,start,20,4,start::equals,q->true).ground().y()==74;
        assert PerchExit.find(map,start,20,4,q->false,q->true)==null;
        assert PerchExit.find(map,start,15,4,start::equals,q->true)==null;
        assert PerchExit.find(map,start,20,1,start::equals,q->true)==null;
        map.lava=true; assert PerchExit.find(map,start,20,4,start::equals,q->true)==null;
        map.lava=false; map.wall=true; assert PerchExit.find(map,start,20,4,start::equals,q->true)==null;
        map.wall=false; map.floor=73; assert PerchExit.find(map,start,20,4,start::equals,q->true)==null;
        map.floor=78; assert PerchExit.find(map,start,20,4,start::equals,q->true)==null;
        var island=new AStar.Grid() {
            public boolean isClear(int x,int y,int z) {return y>=(Math.abs(x)<=2 && Math.abs(z)<=2?78:74);}
            public boolean isSafe(int x,int y,int z) {return isClear(x,y,z) && !isClear(x,y-1,z);}
        };
        var route=PerchExit.find(island,new AStar.Cell(0,78,0),20,4,q->q.y()==78,q->true);
        assert route.ground().y()==74 && route.edge().y()==78;
        assert Math.abs(route.edge().x())+Math.abs(route.edge().z())==2;
        assert PerchExit.find(island,new AStar.Cell(0,78,0),20,4,q->q.y()==78,q->false)==null;
        System.out.println("Canopy escape scenarios passed");
    }
    static void run() throws Exception {
        testPerchExit();
        testSurvival();
        testRecipes();
        {
            var props=new java.util.Properties();
            assert RecipePriorities.excessSeedStack(0,381,64,64);
            assert RecipePriorities.excessSeedStack(0,71,7,64);
            assert !RecipePriorities.excessSeedStack(0,71,64,64);
            assert !RecipePriorities.excessSeedStack(0,64,1,64);
            assert RecipePriorities.excessSeedStack(1,192,64,64);
            assert !RecipePriorities.excessSeedStack(1,191,64,64);
            assert !RecipePriorities.excessSeedStack(2,381,64,64);
            var tunnel=new AStar.Grid() {
                public boolean isSafe(int x,int y,int z) { return z==0 && x>=0 && x<=13 && y==x-50; }
                public boolean isClear(int x,int y,int z) { return z==0 && y>=x-50; }
            };
            var shelf=new AStar.Grid() {
                public boolean isSafe(int x,int y,int z) { return y==81 && z==0 && x>=0 && x<2; }
                public boolean isClear(int x,int y,int z) { return y>=81; }
            };
            assert AStar.floodEnclosure(shelf,new AStar.Cell(0,81,0),9).bounded();
            assert !AStar.floodEnclosure(tunnel,new AStar.Cell(0,-50,0),9).bounded();
            assert AStar.floodEnclosure(tunnel,new AStar.Cell(0,-50,0),65).bounded();
            var bottom=new AStar.Cell(0,-50,0);
            var leg=AStar.uphill(tunnel,bottom,Set.of());
            assert leg.getLast().y()==-44;
            assert AStar.uphill(tunnel,leg.getLast(),Set.of()).getLast().y()==-38;
            assert AStar.uphill(tunnel,bottom,Set.of(new AStar.Cell(3,-47,0))).isEmpty();
            FurnaceBatches.failedRoute(props,"cliff",100);
            FurnaceBatches.failedRoute(props,"cliff",102);
            assert !FurnaceBatches.seekAlternative(props,"cliff",105);
            assert FurnaceBatches.retryAt(props,"cliff")==1900;
            FurnaceBatches.failedRoute(props,"cliff",2000);
            assert FurnaceBatches.seekAlternative(props,"cliff",2100);
            assert !FurnaceBatches.seekAlternative(props,"other",2100);
            assert !FurnaceBatches.seekAlternative(props,"cliff",8000);
            FurnaceBatches.failedRoute(props,"cliff",34000);
            assert !FurnaceBatches.seekAlternative(props,"cliff",34001);
            var batches=new FurnaceBatches();
            batches.observed(props,"overworld.A",100);
            batches.defer(props,"overworld.A",700);
            assert batches.ready(props,"overworld.A")==700;
            assert batches.ready(props,"overworld.B")==0;
            assert batches.ready(props,"nether.A")==0;
            batches.observed(props,"overworld.B",250);
            batches.observed(props,"placed.mod:world.batch.-12, 63, 28",100);
            batches.observed(props,"placed.mod:other.batch.24, 63, 28",100);
            props.setProperty("placed.mod:world.batch.unknown","pending");
            props.setProperty("placed.mod:world.furnace","0, 70, 0");
            assert FurnaceBatches.pendingPositions(props,"placed.mod:world.batch").equals(List.of("-12, 63, 28"));
            var reconnected=new FurnaceBatches();
            reconnected.observed(props,"placed.mod:world.batch.-12, 63, 28",0);
            assert FurnaceBatches.pendingPositions(props,"placed.mod:world.batch").isEmpty();
            assert reconnected.ready(props,"overworld.A")==1;
            reconnected.observed(props,"overworld.A",0);
            assert reconnected.ready(props,"overworld.A")==0 && reconnected.ready(props,"overworld.B")==1;
        }
        var travel=new ExperienceBook();
        var origin=new ExperienceBook.Point("overworld",42,83,-30);
        var standing=new ActionHistory.Snapshot(origin,Map.of("wheat_seeds",3),20,20);
        for(int i=0;i<6;i++) {
            travel.history.begin("move:camp",standing);
            travel.history.finish("move:camp",standing,true,16);
        }
        var actions=new ArrayList<>(List.of("move:camp","farm:till","farm:seeds","ponder"));
        var situation=new ProjectAdvisor.Situation(origin,16,20,20,0,2,0,false,false,70,30,false,false);
        var work=new ExperienceBook();
        work.lessons.add(new ExperienceBook.Lesson(origin.cell(),"build:work",-3,16));
        int[] matching={113,119,119,117,119};
        for(int i=0;i<matching.length;i++) {
            var next=new ProjectAdvisor(work,situation,new ArrayList<>(List.of("build:work","continue")));
            Map<String,Object> view=Map.of("mindset",Map.of("activeBuild",
                Map.of("name","Platform","anchor","28,73,-35","progress",matching[i]+"/378 (31%)")));
            next.observeBuild(view,42);
            var result=next.plan("rxdr",false);
            assert result.containsKey("blueprint")==(i==1);
            assert result.toString().contains("build:work failed repeatedly")==(i!=1);
        }
        var review=new ProjectAdvisor(travel,situation,actions);
        review.projectReview("Store wheat seeds in chest at home base","",3,false);
        var prompt=new LinkedHashMap<String,Object>();
        travel.phase="Store wheat seeds in chest";
        prompt.put("mindset",Map.of("rules",List.of("Store all seeds in chest immediately","Never store seeds"),
            "phases",List.of(travel.phase,"Retrieve seeds from chest","Mine iron"),"projectTitle","Wheat Farm & Seed Storage"));
        prompt.put("goal",Map.of("text","Store wheat seeds"));
        review.reconcileGoal(prompt);
        assert prompt.toString().contains("stale=true");
        assert !prompt.toString().contains("Store") && !prompt.toString().contains("Seed Storage");
        assert prompt.toString().contains("Never store seeds") && prompt.toString().contains("Retrieve seeds");
        assert !review.plan("rxdr",true).containsKey("resume");
        prompt.put("goal",Map.of("text","Plant seeds"));
        review.reconcileGoal(prompt);
        assert prompt.toString().contains("Plant seeds");
        var advised=review.plan("rxdr",false);
        assert actions.getFirst().equals("farm:till") && !actions.contains("move:camp");
        assert advised.containsKey("blockedObjective");
        assert !travel.history.stalledTravel("move:camp","nether",16);
        travel.history.begin("move:explore",standing);
        travel.history.finish("move:explore",new ActionHistory.Snapshot(new ExperienceBook.Point("overworld",6,71,-30),
            standing.bag(),20,19),true,16);
        assert !travel.history.stalledTravel("move:camp","overworld",16);
        System.out.println("Camp retry and planting priorities passed");
        var stations=new ExperienceBook();
        var above=new ExperienceBook.Point("surface",22,74,-18);
        var below=new ExperienceBook.Point("surface",53,61,-51);
        var here=new ExperienceBook.Point("surface",34,77,-38);
        stations.see("table",above,0,null);
        stations.see("table",below,1,null);
        assert stations.selectTable(here,below,64,t->true).equals(above);
        assert stations.selectTable(here,above,64,t->!t.equals(above)).equals(below);
        assert stations.selectTable(below,above,64,t->true).equals(below);
        assert stations.selectTable(here,null,8,t->true)==null;
        assert stations.selectTable(here,null,64,t->false)==null;
        var leaves=new ExperienceBook.Point("surface",32,81,-21);
        var site=new ExperienceBook.Point("surface",33,80,-30);
        stations.see("table",leaves,3,null);
        assert stations.updateCamp(here,site).equals(leaves);
        stations.unstable.add(leaves);
        assert stations.updateCamp(here,site).equals(above);
        assert stations.nearby(here).stream().noneMatch(l->l.at().equals(leaves));
        assert stations.selectTable(here,leaves,64,t->true).equals(above);
        stations.unstable.clear();
        assert stations.nearby(here).stream().anyMatch(l->l.at().equals(leaves));
        var progress=new ProjectProgress();
        progress.construction("Lodge","24,74,-15",0,27);
        for(int i=0;i<8;i++) progress.finished(i%2==0?"craft:stick":"gather:logs");
        assert progress.repetitive().size()==2;
        progress.construction("Lodge","24,74,-15",3,27);
        assert progress.repetitive().isEmpty() && progress.attempts==0;
        progress.finished("build:work");
        progress.construction("Lodge","24,74,-15",3,27);
        assert progress.attempts==1;
        assert progress.construction("Lodge","24,74,-15",23,378)==0;
        assert progress.attempts==1;
        assert progress.construction("Lodge","24,74,-15",27,27)==24;
        assert progress.achievements.isEmpty();
        var metals=Map.of("raw_copper",32,"copper_ingot",32,"lapis_lazuli",64,"diamond",1);
        assert ProjectProgress.oreReserveMet("copper_ore",metals,1);
        assert !ProjectProgress.oreReserveMet("copper_ore",metals,7);
        assert ProjectProgress.oreReserveMet("lapis_ore",metals,0);
        assert !ProjectProgress.oreReserveMet("diamond_ore",metals,0);
        assert !ProjectProgress.oreReserveMet("iron_ore",metals,0);
        assert ProjectProgress.oreReserveMet("tin_ore",Map.of("tin_ingot",128),7);
        progress.confirm("Lodge","24,74,-15",26,27,true,true);
        progress.confirm("Lodge","24,74,-15",27,27,true,false);
        progress.confirm("Lodge","24,74,-15",0,0,true,true);
        assert progress.verifiedBuilds.isEmpty();
        progress.confirm("Lodge","24,74,-15",27,27,true,true);
        assert progress.achievements.getFirst().startsWith("finished Lodge");
        assert progress.verifiedBuilds.get("Lodge").equals("24,74,-15");
        var palette=ProjectProgress.palette(Map.of("pack:log",4,"stone",9),Map.of("pack:log","3 pack:plank"));
        assert palette.get("blocksCarried").equals(Map.of("pack:log",4,"stone",9));
        assert palette.get("conversionPerLog").equals(Map.of("pack:log","3 pack:plank"));
        Path file=Files.createTempDirectory("experience-test").resolve("memory.json");
        try {
            var home=new ExperienceBook.Point("overworld",5,64,-8);
            var far=new ExperienceBook.Point("overworld",100,64,-8);
            var nether=new ExperienceBook.Point("nether",5,64,-8);
            {
                var memory=new ExperienceBook();
                memory.see("home",home,1,null);
                memory.see("table",far,2,null);
                memory.bases.observe(memory,home,1);
                memory.bases.leave(home,"iron armor");
                memory.see("farm",far,4,Map.of("crops",12));
                memory.bases.observe(memory,far,4);
                memory.places.clear();
                memory.save(file);
                var saved=ExperienceBook.load(file).bases;
                assert saved.sites.size()==2 && saved.returns(far,5,memory).equals(List.of("move:base_1"));
                assert saved.resolve("base_1",far).at.equals(home) && saved.resolve("base_1",nether)==null;
                assert saved.departure.equals(home) && saved.purpose.equals("iron armor");
                saved.observe(memory,home,6);
                assert saved.departure==null && saved.sites.getFirst().daysHere==2;
                assert saved.lastTrip.farthest()==95 && saved.lastTrip.project().equals("iron armor");
                saved.leave(home,"explore");
                saved.arrived(home,"move:base_2",6);
                assert saved.departure!=null;
                saved.arrived(far,"move:base_2",7);
                assert saved.departure==null && saved.lastTrip.end().equals(far);
                assert saved.lastTrip.farthest()==95;
                saved.leave(home,"scout east");
                saved.finish(new ExperienceBook.Point("overworld",405,64,-8),"interrupted by death",8);
                assert saved.adjustedRange(home,9,900)==300 && saved.adjustedRange(home,9,0)==0;
                assert saved.adjustedRange(far,9,900)==900 && saved.adjustedRange(home,11,900)==900;
                saved.leave(home,"shorter outing");
                saved.observe(memory,new ExperienceBook.Point("overworld",265,64,-8),9);
                saved.observe(memory,home,9);
                assert saved.adjustedRange(home,9,900)==900;
                saved.leave(home,"quick errand");
                saved.arrived(far,"move:base_2",10);
                var archive=ExperienceBook.load(file);
                archive.bases.sites.clear();
                archive.bases.sites.addAll(saved.sites);
                archive.save(file);
                var diary=ExperienceBook.load(file).bases;
                String memories=diary.recall(memory,home,11,List.of(),true).getFirst();
                assert memories.contains("scout east") && memories.contains("interrupted by death");
                assert memories.contains("shorter outing") && !memories.contains("quick errand");
                assert !diary.recall(memory,home,11,List.of(),false).getFirst().contains("scout east");
                assert !diary.recall(memory,far,11,List.of(),true).getFirst().contains("scout east");
                memory.death(far,7);
                assert memory.bases.departure==null && memory.bases.sites.size()==2;
                assert memory.bases.lastTrip.outcome().contains("death");
                assert ProjectProgress.approachOf("move:range").equals("explore");
                assert ProjectProgress.approachOf("move:base_2").equals("base_return");
                assert BaseDiary.range(36,9000,20,20)==720 && BaseDiary.range(36,1000,20,20)==0;
                assert BaseDiary.range(5,9000,20,20)==0 && BaseDiary.range(36,9000,10,20)==0;
            }
            Files.writeString(file,"""
                {"peakTier":2,"lessons":[
                  {"cell":"minecraft:overworld/1/1/-2","action":"craft:stone_pickaxe","balance":-1,"day":0},
                  {"cell":"minecraft:overworld/0/2/-1","action":"craft:stone_pickaxe","balance":1,"day":0},
                  {"cell":"minecraft:overworld/0/2/-1","action":"craft:iron_pickaxe","balance":-1,"day":0}]}
                """);
            var book=ExperienceBook.load(file);
            assert book.crafts.containsKey("stone_pickaxe") && !book.crafts.containsKey("iron_pickaxe");
            book.result(home,"craft:stone_pickaxe",false,25);
            book.result(home,"craft:mod:hammer",true,25);
            for(int n=0;n<150;n++) book.result(far,"mine:"+n,true,26);
            var top=new ActionHistory.Snapshot(home,Map.of("cobblestone",10),20,20);
            var bottom=new ActionHistory.Snapshot(new ExperienceBook.Point("overworld",5,52,-8),Map.of("cobblestone",22),18,18);
            book.history.begin("mine:descend",top);
            book.history.finish("mine:descend",bottom,true,26);
            book.history.begin("build:work",bottom);
            book.history.interrupt();
            book.history.finish("build:work",top,true,26);
            var sheep=new ExperienceBook.Point(home.dimension(),home.x()+32,home.y(),home.z());
            var west=new ExperienceBook.Point(home.dimension(),home.x()-26,home.y(),home.z());
            var east=new ExperienceBook.Point(home.dimension(),home.x()+26,home.y(),home.z());
            book.surveyed(west,110);
            book.observeGame(home,120,List.of(new ExperienceBook.Sighting("sheep",sheep,120)));
            book.save(file);
            book=ExperienceBook.load(file);
            assert book.nextSurvey(home,List.of(west,east),121,26).equals(east);
            assert book.nextSurvey(home,List.of(west,east),6200,26).equals(west);
            assert book.nextSurvey(home,List.of(),121,26)==null;
            book.recordSurvey(east,130,false);
            assert book.coverage(home,135).contains("west=26") && !book.coverage(home,135).contains("east");
            assert book.coverage(home,6600).isEmpty();
            var scout=new ExperienceBook();
            scout.camps.put(home.dimension(),home);
            var outer=new ExperienceBook.Point(home.dimension(),home.x()+120,home.y(),home.z());
            var middle=new ExperienceBook.Point(home.dimension(),home.x()+64,home.y(),home.z());
            scout.surveyed(east,130);
            assert scout.nextSurvey(middle,List.of(east,outer),140,26).equals(outer);
            assert book.foodTrail(home,121,26).at().equals(sheep);
            assert book.foodTrail(home,6121,26)==null && book.foodTrail(home,100,26)==null;
            assert book.foodTrail(new ExperienceBook.Point("other",5,64,-8),121,26)==null;
            book.observeGame(sheep,140,List.of());
            assert book.foodTrail(home,141,26)==null;
            var effects=book.history.recall("overworld",List.of(),true);
            assert effects.size()==1 && effects.get("mine:descend").contains("Y 64 to 52");
            assert effects.get("mine:descend").contains("+12 cobblestone");
            assert book.history.recall("nether",List.of(),true).isEmpty();
            assert book.history.recall("overworld",List.of("build:work"),false).isEmpty();
            assert ActionHistory.meanings(List.of("mine:descend")).size()==1;
            var history=new LinkedHashMap<String,Object>();
            book.recall(history,Map.of("wooden_pickaxe",1),List.of(),"my first stone pickaxe",false);
            assert history.get("history").toString().contains("replacement");
            assert history.get("craftedBefore").toString().contains("mod:hammer");
            assert !history.get("craftedBefore").toString().contains("iron_pickaxe");
            history.clear();
            book.result(home,"craft:furnace",true,26);
            book.result(home,"craft:wooden_pickaxe",true,26);
            history.put("gear",Map.of("candidate","stone_pickaxe"));
            history.put("previousBest",Map.of("pickTier",2));
            book.recall(history,Map.of(),List.of("craft:wooden_pickaxe"),"smelt coal to fuel furnace",false);
            assert history.get("history").toString().contains("stone_pickaxe");
            assert !history.get("history").toString().contains("furnace");
            assert !history.get("history").toString().contains("wooden_pickaxe");
            history.clear();
            book.recall(history,Map.of("stone_pickaxe",1),List.of("craft:stone_pickaxe"),"stone pickaxe",true);
            assert !history.containsKey("history");
            var context=new LinkedHashMap<String,Object>();
            context.put("avoidRepeating",List.of("I lack a table"));
            context.put("mindset",Map.of("recentDiary",List.of("I bred a calf"),"lastReflection","I lack a table","phase","build","completedBuilds",List.of("Ghost house")));
            context.put("recentMemories",List.of("Finished building Old house!"));
            book.see("table",home,26,null);
            book.ground(context,history,home,Map.of("stone_pickaxe",1),List.of("stone_pickaxe"),List.of("stone_axe"));
            assert !context.toString().contains("I bred a calf") && context.toString().contains("phase=build");
            assert history.get("observedNow").toString().contains("stone_pickaxe");
            assert history.get("observedNow").toString().contains("table=5,64,-8");
            assert !context.toString().contains("Ghost house") && context.toString().contains("verify on site");
            assert !context.toString().contains("I lack a table") && context.toString().contains("build");
            book=new ExperienceBook();
            assert book.crafts.isEmpty();
            System.out.println("Craft history migration and replacement recall passed");
            book.see("chest",home,3,Map.of("pack:marble",12));
            book.see("chest",home,4,null);
            book.see("furnace",far,3,null);
            book.see("table",nether,3,null);
            book.track("Workshop","Finish marble floor",3);
            var socialFacts=new LinkedHashMap<String,Object>();
            book.socialRecall(socialFacts,"rxdr",false,true);
            assert socialFacts.containsKey("socialHistory");
            book.social("rxdr","chat",3);
            for(int i=0;i<4;i++) book.encounter("rxdr","I saw rxdr nearby",3,home,"birch_forest");
            book.encounter("rxdr","I played tag with rxdr",3,home,"birch_forest");
            book.social("rxdr","game",3);
            book.result(home,"mine:descend",false,3);
            book.result(home,"mine:descend",false,3);
            book.death(home,3);
            book.death(home,3);
            book.peakTier=3;
            book.save(file);
            book=ExperienceBook.load(file);
            socialFacts.clear();
            book.socialRecall(socialFacts,"rxdr",false,true);
            assert book.encounters.size()==2 && socialFacts.toString().contains("played tag");
            assert socialFacts.get("friendVisibleWithin12").equals(false);
            assert !socialFacts.containsKey("socialHistory");
            assert book.nearby(home).size()==2;
            assert book.nearby(home).getFirst().contents().get("pack:marble")==12;
            assert book.nearby(nether).size()==1;
            assert book.experience(home,"mine:descend",3)==-2;
            assert book.experience(home,"mine:descend",7)==0;
            assert book.experience(far,"mine:descend",3)==0;
            assert book.danger(home,3).orElseThrow().deaths()==2;
            assert book.danger(nether,3).isEmpty() && book.danger(home,12).isEmpty();
            var s=new ProjectAdvisor.Situation(home,4,20,19,4,2,0,true,false,85,90,false,true);
            var choices=List.of("mine:descend","store:withdraw","craft:shield","craft:pack:pick","invite");
            var available=new ArrayList<>(choices);
            var advisor=new ProjectAdvisor(book,s,available);
            advisor.upgrade(new RecipePriorities.Need("pack:pick",3,0,5,0,
                Map.of("pack:steel",3,"stick",2),Map.of(),true),"craft:pack:pick");
            advisor.gear("craft:shield",0,0,true);
            advisor.gear("craft:pack:pick",3,0,false);
            advisor.reserve("pack:steel",2,3,"pack:pick");
            advisor.material("pack:marble",8,null);
            advisor.material("missing",4,"craft:impossible");
            var report=advisor.plan("rxdr",true);
            assert new HashSet<>(available).equals(new HashSet<>(choices));
            assert available.getFirst().equals("craft:pack:pick") && available.get(1).equals("store:withdraw");
            assert available.getLast().equals("mine:descend");
            assert report.get("gear").toString().contains("no smelting required");
            assert report.get("gear").toString().contains("pack:steel=3");
            assert report.get("resume").equals("Finish marble floor");
            assert report.get("checkStorage").toString().contains("pack:marble");
            assert report.get("reserve").toString().startsWith("2/3");
            assert report.get("rxdr").toString().contains("games=1");
            assert !report.get("options").toString().contains("invite");
            book.see("table",home,4,null);
            assert book.updateCamp(home,null).equals(home);
            book.see("table",far,4,null);
            assert book.updateCamp(far,null).equals(home);
            assert book.updateCamp(nether,null).equals(nether);
            book.save(file);
            book=ExperienceBook.load(file);
            assert book.updateCamp(far,null).equals(home);
            var reuse=new ArrayList<>(List.of("place:crafting_table","move:camp"));
            var plan=new ProjectAdvisor(book,s,reuse);
            plan.reuse("crafting_table",home);
            plan.plan("rxdr",false);
            assert reuse.getFirst().equals("move:camp");
            assert book.updateCamp(far,far).equals(far);
            book.places.removeIf(l->l.at().equals(far));
            assert book.updateCamp(far,null).equals(home);
            book.result(home,"mine:descend",true,4);
            assert book.experience(home,"mine:descend",4)>0;
            book.see("chest",home,4,Map.of());
            assert book.nearby(home).getFirst().contents().isEmpty();
            var hurt=new ProjectAdvisor.Situation(home,4,5,5,0,2,0,false,true,99,99,false,false);
            available=new ArrayList<>(List.of("move:death_loot","interact:bed","invite","move:land","build:work"));
            report=new ProjectAdvisor(book,hurt,available).plan("rxdr",false);
            assert available.getFirst().equals("move:land");
            assert !report.get("options").toString().contains("invite");
            for(int i=0;i<6;i++) {
                book.result(home,"gather:logs",false,4);
                book.result(home,"place:furnace",false,4);
            }
            var blocked=new ArrayList<>(List.of("place:furnace","gather:logs","move:explore","mine:surface"));
            var normal=new ProjectAdvisor.Situation(home,4,20,20,2,2,0,false,false,90,10,false,false);
            new ProjectAdvisor(book,normal,blocked).plan("rxdr",false);
            assert blocked.contains("mine:surface") && blocked.contains("move:explore") && blocked.size()==2;
            for(int i=0;i<150;i++) book.result(home,"gather:pack:"+i,false,5);
            assert book.lessons.size()==128;
            testClosedLoopObjectivesAndStrategySwitch();
            System.out.println("World memory, risk, social and project tests passed");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(file.getParent());
        }
    }

    private static void testClosedLoopObjectivesAndStrategySwitch() throws Exception {
        Path file=Files.createTempDirectory("steve-loop").resolve("exp.json");
        try {
            var book=new ExperienceBook();
            var here=new ExperienceBook.Point("minecraft:overworld",33,73,-30);

            // 1. Respawn false-positive guard: dying at food=4 and respawning at food=20 with 0 safe nutrition MUST NOT complete food_recovery!
            book.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12",0,12,book.totalDeaths,22,
                List.of("hunt","farm","explore"));
            book.history.begin("hunt:sheep",new ActionHistory.Snapshot(here,Map.of(),6,4));
            book.death(here,22);
            book.history.finish("hunt:sheep",new ActionHistory.Snapshot(here,Map.of(),20,20),false,22,"");
            book.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12",0,12,book.totalDeaths,22,
                List.of("hunt","farm","explore"));
            assert book.progress.activeObjective!=null && "food_recovery".equals(book.progress.activeObjective.id)
                : "Respawn must not falsely complete food_recovery";
            assert "interrupted_by_death".equals(book.progress.activeObjective.lastFailureReason);
            var hist=book.history.recall("minecraft:overworld",List.of("hunt:sheep"),true);
            assert hist.isEmpty() || !hist.getOrDefault("hunt:sheep","").contains("food 4 to 20")
                : "Death respawn must not log fake food gain";

            // 2. Interrupted & resumed project persists across Ponder / combat / JSON save & reload!
            book.progress.recordObjectiveAttempt("hunt:sheep",true,6,"",book.totalDeaths,22,List.of("hunt","farm","explore"));
            assert book.progress.activeObjective!=null && book.progress.activeObjective.lastVerifiedMetric==6;
            // Combat/ponder interruption does not wipe objective progress.
            book.progress.recordObjectiveAttempt("ponder",true,6,"",book.totalDeaths,22,List.of("hunt","farm","explore"));
            book.save(file);
            book=ExperienceBook.load(file);
            assert book.progress.activeObjective!=null && book.progress.activeObjective.lastVerifiedMetric==6
                && "food_recovery".equals(book.progress.activeObjective.id) : "Active objective must persist across reload";

            // 3. Strategy switch on repeated food failure: hunt:sheep fails twice ("unreachable") -> switches to explore & demotes hunt!
            book.progress.recordObjectiveAttempt("hunt:sheep",false,6,"unreachable",book.totalDeaths,22,List.of("hunt","explore"));
            book.progress.recordObjectiveAttempt("hunt:sheep",false,6,"unreachable",book.totalDeaths,22,List.of("hunt","explore"));
            assert book.progress.activeObjective.failedApproaches.contains("hunt");
            assert "explore".equals(book.progress.activeObjective.approach)
                : "Expected strategy switch from hunt to explore, got "+book.progress.activeObjective.approach;
            assert "unreachable".equals(book.progress.activeObjective.lastFailureReason);
            var foodAvail=new ArrayList<>(List.of("hunt:sheep","move:explore","move:land"));
            var hungrySit=new ProjectAdvisor.Situation(here,22,20,10,0,2,0,true,false,10,0,false,false);
            var adv=new ProjectAdvisor(book,hungrySit,foodAvail);
            adv.applyObjective();
            var rep=adv.plan("rxdr",false);
            assert rep.containsKey("activeObjective");
            assert foodAvail.indexOf("move:explore")<foodAvail.indexOf("hunt:sheep")
                : "Switched strategy explore should outrank failed hunt: "+foodAvail;
            // Safety override (move:land) still stays #1!
            assert foodAvail.getFirst().equals("move:land") : "Safety override move:land must remain top priority";

            // 4. Eat -> refill from new baseline (Codex 02:47 review!): eating 6 nutrition lowers reserve 6->0 and raises hunger 12->18.
            // Reacquiring 6 nutrition afterward must count as real replenishment (NOT fail against old high-water mark!),
            // raw inputs must never complete the >=12 safe reserve, and meal evidence persists across reconnect & resets on death!
            book.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12",6,12,0,12,book.totalDeaths,22,
                List.of("smelt","hunt","explore"));
            // Raw inputs gathered (4 raw mutton) do NOT complete safe reserve!
            book.progress.recordObjectiveAttempt("hunt:sheep",true,6,4,12,"",book.totalDeaths,22,List.of("smelt","hunt","explore"));
            assert book.progress.activeObjective!=null && book.progress.activeObjective.approachFailures==0
                : "Raw food pickup should clear hunt failures without falsely completing reserve";
            // Eat the 6-nutrition meal: reserve 6->0, hunger 12->18 (zero deaths!).
            book.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12",0,12,4,18,book.totalDeaths,22,
                List.of("smelt","hunt","explore"));
            assert book.progress.activeObjective!=null && book.progress.activeObjective.consumedMeals==1
                && book.progress.activeObjective.lastVerifiedMetric==0 : "Confirmed meal consumption should increment consumedMeals and reset replenishment baseline";
            // Reconnect persistence of consumedMeals!
            book.save(file);
            book=ExperienceBook.load(file);
            assert book.progress.activeObjective!=null && book.progress.activeObjective.consumedMeals==1
                : "consumedMeals evidence must persist across reconnect until >=12 reserve achieved";
            // Reacquiring 6 safe nutrition from new baseline (0->6) is rewarded as progress!
            book.progress.recordObjectiveAttempt("smelt:mutton",true,6,3,18,"",book.totalDeaths,22,List.of("smelt","hunt","explore"));
            assert book.progress.activeObjective!=null && book.progress.activeObjective.lastVerifiedMetric==6
                && book.progress.activeObjective.approachFailures==0 : "Replenishing 0->6 after eating must be rewarded as progress";
            // Intervening death resets consumedMeals!
            book.death(here,22);
            book.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12",6,12,3,20,book.totalDeaths,22,
                List.of("smelt","hunt","explore"));
            assert book.progress.activeObjective!=null && book.progress.activeObjective.consumedMeals==0
                : "Intervening death must reset consumedMeals evidence";
            // Verified completion clears objective and records milestone.
            book.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12",12,12,0,20,book.totalDeaths,22,
                List.of("hunt","explore"));
            assert book.progress.activeObjective==null : "Verified edibleNutrition>=12 should complete food_recovery";
            assert book.progress.achievements.stream().anyMatch(a->a.contains("Secure safe food reserve"));

            // 5. Reuse the exact same closed-loop mechanism on a non-food goal (iron_pickaxe upgrade)!
            book.progress.syncObjective("upgrade:iron_pickaxe","Upgrade to iron_pickaxe","iron_pickaxe crafted",2,5,book.totalDeaths,22,
                List.of("mine_ore","mine_descend"));
            assert "mine_ore".equals(book.progress.activeObjective.approach);
            book.progress.recordObjectiveAttempt("gather:iron_ore",false,2,"unreachable",book.totalDeaths,22,
                List.of("mine_ore","mine_descend"));
            book.progress.recordObjectiveAttempt("gather:iron_ore",false,2,"unreachable",book.totalDeaths,22,
                List.of("mine_ore","mine_descend"));
            assert "mine_descend".equals(book.progress.activeObjective.approach)
                : "Non-food upgrade goal should switch from mine_ore to mine_descend";
            var gearAvail=new ArrayList<>(List.of("gather:iron_ore","mine:descend","build:work"));
            var fedSit=new ProjectAdvisor.Situation(here,22,20,20,4,2,0,true,false,10,0,false,false);
            var gearAdv=new ProjectAdvisor(book,fedSit,gearAvail);
            gearAdv.applyObjective();
            gearAdv.plan("rxdr",false);
            assert gearAvail.indexOf("mine:descend")<gearAvail.indexOf("gather:iron_ore")
                : "Switched non-food strategy mine:descend should outrank failed gather:iron_ore: "+gearAvail;

            // 6. Prerequisite dependency chain consistency (Codex 03:38 review!):
            // When 4 raw mutton can close the >=12 gap, activeObjective.nextStep + approach agree on craft:furnace (not hunt!),
            // hunting is paused, and completing craft:furnace advances the prerequisite chain without falsely completing reserve!
            book.progress.activeObjective=null;
            var cookPrereqs=List.of("craft:furnace","place:furnace","smelt:mutton","smelt:collect");
            book.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12",8,12,4,16,book.totalDeaths,26,
                List.of("craft","hunt","explore"),"craft:furnace",cookPrereqs);
            assert "craft".equals(book.progress.activeObjective.approach) && "craft:furnace".equals(book.progress.activeObjective.nextAction);
            var cookAvail=new ArrayList<>(List.of("hunt:sheep","craft:furnace","move:explore"));
            var cookAdv=new ProjectAdvisor(book,new ProjectAdvisor.Situation(here,26,20,16,1,2,0,false,false,10,0,false,false),cookAvail);
            cookAdv.applyObjective();
            var cookRep=cookAdv.plan("rxdr",false);
            assert cookAvail.getFirst().equals("craft:furnace") : "Prerequisite craft:furnace must outrank hunt when raw food closes gap: "+cookAvail;
            assert cookRep.get("activeObjective").toString().contains("nextStep=craft:furnace");
            book.progress.recordObjectiveAttempt("craft:furnace",true,8,4,16,"",book.totalDeaths,26,List.of("craft","hunt","explore"));
            assert book.progress.activeObjective!=null && book.progress.activeObjective.approachFailures==0
                && book.progress.activeObjective.lastOutcome.contains("prerequisite");

            // 7. Same prerequisite dependency chain on bed_setup (3/3 wool -> craft:white_bed pauses hunt:sheep!).
            book.progress.activeObjective=null;
            var bedPrereqs=List.of("craft:white_bed","place:white_bed");
            book.progress.syncObjective("bed_setup","Craft and place a bed","bed placed at home",3,4,0,20,book.totalDeaths,27,
                List.of("craft","explore"),"craft:white_bed",bedPrereqs);
            var bedAvail=new ArrayList<>(List.of("hunt:sheep","craft:white_bed","move:explore"));
            var bedAdv=new ProjectAdvisor(book,new ProjectAdvisor.Situation(here,27,20,20,3,2,0,false,false,10,0,false,false),bedAvail);
            bedAdv.applyObjective();
            bedAdv.plan("rxdr",false);
            assert bedAvail.getFirst().equals("craft:white_bed") : "Bed prerequisite craft:white_bed must outrank hunt:sheep: "+bedAvail;
            // 8. Promote immediately from "explore" fallback when a direct actionable approach (hunt/farm/smelt) becomes viable!
            book.progress.activeObjective=null;
            book.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12",0,12,0,10,book.totalDeaths,30,
                List.of("explore"),"",List.of());
            assert "explore".equals(book.progress.activeObjective.approach);
            book.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12",0,12,0,10,book.totalDeaths,30,
                List.of("hunt","explore"),"",List.of());
            assert "hunt".equals(book.progress.activeObjective.approach)
                : "Direct hunt approach should immediately preempt explore fallback when prey appears";
            // 9. World-verified farm_setup objective promotes farm:till/farm:plant and completes at >=3 live crops!
            book.progress.activeObjective=null;
            book.progress.syncObjective("farm_setup","Plant a renewable crop plot","crops>=3 planted near water",
                0,3,0,18,book.totalDeaths,31,List.of("farm"),"farm:till",List.of("farm:till"));
            var farmAvail=new ArrayList<>(List.of("gather:logs","farm:till","move:explore"));
            var farmAdv=new ProjectAdvisor(book,new ProjectAdvisor.Situation(here,31,20,18,3,2,0,true,false,10,0,false,false),farmAvail);
            farmAdv.applyObjective();
            farmAdv.plan("rxdr",false);
            assert farmAvail.getFirst().equals("farm:till") : "farm_setup should prioritize farm:till: "+farmAvail;
            book.progress.syncObjective("farm_setup","Plant a renewable crop plot","crops>=3 planted near water",
                3,3,0,18,book.totalDeaths,31,List.of(),"",List.of());
            assert book.progress.activeObjective==null && book.progress.achievements.stream().anyMatch(m->m.contains("Plant a renewable crop plot"));
            // 10. Non-ore upgrade deficits (leather) must NOT request mining, while ore/smeltable metals DO!
            var oreIdx=new RecipePriorities();
            oreIdx.smeltInputs.put("mod:cobalt_ingot",List.of("mod:raw_cobalt"));
            assert !oreIdx.requiresMining(Map.of("leather",1))
                : "Leather boots deficit must not trigger mine:descend";
            assert oreIdx.requiresMining(Map.of("iron_ingot",3))
                : "Iron ingot deficit must trigger mining route";
            assert oreIdx.requiresMining(Map.of("mod:cobalt_ingot",2))
                : "Modded smeltable metal deficit must trigger mining route";

            // 11. Codex 05:19 regression: 4 leather with 0 leather_boots MUST NOT complete upgrade:leather_boots!
            // Unrelated verbs (smelt:oak_log, craft:birch_planks) are skipped (no false credit or penalty),
            // exact nextAction persists across save/load, and completion only fires when leather_boots is observed!
            book.progress.activeObjective=null;
            book.progress.syncObjective("upgrade:leather_boots","Upgrade to leather_boots","leather_boots crafted",
                4,4,0,20,book.totalDeaths,32,List.of("craft"),"craft:leather_boots",List.of("craft:leather_boots"),
                "craft:leather_boots",false);
            assert book.progress.activeObjective!=null && "upgrade:leather_boots".equals(book.progress.activeObjective.id)
                : "Holding 4 leather with 0 boots must NOT complete leather_boots upgrade";
            assert "craft:leather_boots".equals(book.progress.activeObjective.nextAction);
            // Unrelated successful actions must NOT advance or fail leather_boots!
            book.progress.recordObjectiveAttempt("smelt:oak_log",true,4,0,20,"",book.totalDeaths,32,List.of("craft"),false);
            book.progress.recordObjectiveAttempt("craft:birch_planks",true,4,0,20,"",book.totalDeaths,32,List.of("craft"),false);
            assert book.progress.activeObjective!=null && book.progress.activeObjective.approachFailures==0
                && !book.progress.activeObjective.lastOutcome.contains("oak_log")
                && !book.progress.activeObjective.lastOutcome.contains("birch_planks")
                : "Unrelated smelt/craft verbs must be ignored for upgrade:leather_boots: "+book.progress.activeObjective.lastOutcome;
            // Persist & reload: exact nextAction & targetAction survive reconnect!
            book.save(file);
            var reloadedBoots=ExperienceBook.load(file);
            assert reloadedBoots.progress.activeObjective!=null
                && "craft:leather_boots".equals(reloadedBoots.progress.activeObjective.nextAction)
                && "craft:leather_boots".equals(reloadedBoots.progress.activeObjective.targetAction);
            // Now boots actually crafted & equipped -> completes!
            reloadedBoots.progress.syncObjective("upgrade:leather_boots","Upgrade to leather_boots","leather_boots crafted",
                4,4,0,20,reloadedBoots.totalDeaths,32,List.of("craft"),"craft:leather_boots",List.of("craft:leather_boots"),
                "craft:leather_boots",true);
            assert reloadedBoots.progress.activeObjective==null
                && reloadedBoots.progress.achievements.stream().anyMatch(m->m.contains("Upgrade to leather_boots"));

            // 12. Same regression for 3 iron_ingot + 2 stick with 0 iron_pickaxe!
            reloadedBoots.progress.syncObjective("upgrade:iron_pickaxe","Upgrade to iron_pickaxe","iron_pickaxe crafted",
                5,5,0,20,reloadedBoots.totalDeaths,33,List.of("craft"),"craft:iron_pickaxe",List.of("craft:iron_pickaxe"),
                "craft:iron_pickaxe",false);
            assert reloadedBoots.progress.activeObjective!=null && "upgrade:iron_pickaxe".equals(reloadedBoots.progress.activeObjective.id)
                : "Holding 3 iron + 2 sticks with 0 iron_pickaxe must NOT complete iron_pickaxe upgrade";
            reloadedBoots.progress.recordObjectiveAttempt("craft:iron_pickaxe",true,5,0,20,"",reloadedBoots.totalDeaths,33,List.of("craft"),true);
            assert reloadedBoots.progress.activeObjective==null
                && reloadedBoots.progress.achievements.stream().anyMatch(m->m.contains("Upgrade to iron_pickaxe"));

            // 13. Codex 06:09 iron expedition continuity: sustained safe depth gain credits expedition without false completion,
            // while stalled no-depth mine:descend at shoreline Y=62 penalizes & switches, and iron ingots reserve for pick over shield!
            reloadedBoots.progress.syncObjective("upgrade:iron_pickaxe","Upgrade to iron_pickaxe","iron_pickaxe crafted",
                2,5,0,20,reloadedBoots.totalDeaths,34,List.of("mine_descend","explore"),"mine:descend",List.of("mine:descend"),
                "craft:iron_pickaxe",false);
            reloadedBoots.progress.recordObjectiveAttempt("mine:descend",true,2,0,20,"",reloadedBoots.totalDeaths,34,
                List.of("mine_descend","explore"),false,52);
            assert reloadedBoots.progress.activeObjective!=null
                && reloadedBoots.progress.activeObjective.approachFailures==0
                && reloadedBoots.progress.activeObjective.bestDepthY==52
                : "Safe descent to Y=52 must count as expedition progress without completing iron_pickaxe";
            reloadedBoots.progress.recordObjectiveAttempt("mine:descend",true,2,0,20,"",reloadedBoots.totalDeaths,34,
                List.of("mine_descend","explore"),false,36);
            assert reloadedBoots.progress.activeObjective!=null
                && reloadedBoots.progress.activeObjective.approachFailures==0
                && reloadedBoots.progress.activeObjective.bestDepthY==36;
            // Stalled shoreline retries at Y=62 (no depth gain!) must trigger failure & switch to explore!
            reloadedBoots.progress.recordObjectiveAttempt("mine:descend",false,2,0,20,"near_water",reloadedBoots.totalDeaths,34,
                List.of("mine_descend","explore"),false,62);
            reloadedBoots.progress.recordObjectiveAttempt("mine:descend",false,2,0,20,"near_water",reloadedBoots.totalDeaths,34,
                List.of("mine_descend","explore"),false,62);
            assert "explore".equals(reloadedBoots.progress.activeObjective.approach)
                : "Repeated shoreline near_water failures must switch away from mine_descend";
            // Reserve iron ingots for iron_pickaxe over shield at stone tier!
            var pickIdx=new RecipePriorities();
            pickIdx.smeltInputs.put("iron_ingot",List.of("raw_iron"));
            pickIdx.add(new RecipePriorities.Recipe("iron_pickaxe",List.of(List.of("iron_ingot"),List.of("iron_ingot"),
                List.of("iron_ingot"),List.of("stick"),List.of("stick")),3,0,true));
            var shieldAvail=new ArrayList<>(List.of("craft:shield","mine:descend"));
            var shieldSit=new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",0,68,0),34,20,20,2,2,0,false,false,10,0,false,false);
            var shieldAdv=new ProjectAdvisor(new ExperienceBook(),shieldSit,shieldAvail);
            shieldAdv.mining(pickIdx,Map.of("iron_ingot",2,"stick",2,"torch",8),100,false);
            var shieldRep=shieldAdv.plan("rxdr",false);
            assert shieldAvail.getFirst().equals("mine:descend") && shieldRep.toString().contains("iron_pickaxe")
                : "With 2 iron ingots at stone tier, mine:descend must outrank craft:shield: "+shieldAvail;

            // 14. Codex 06:59 snapshot: bind hunt producer strictly to desired drop (cow for leather, NEVER pig!),
            // learn observed modded drops, and rescore to iron_pickaxe (mine:descend) when no leather producer is reachable!
            pickIdx.add(new RecipePriorities.Recipe("leather_boots",List.of(List.of("leather"),List.of("leather"),
                List.of("leather"),List.of("leather")),0,1,true));
            var snapBag=Map.of("leather",2,"stick",2,"torch",8);
            var snapAllowed=new ArrayList<>(List.of("hunt:pig","mine:descend","move:explore"));
            assert pickIdx.matchingHunts(List.of("leather"),List.of("hunt:pig","hunt:chicken","hunt:cow"),Map.of())
                .equals(List.of("hunt:cow")) : "Only cow drops leather, never pig or chicken";
            assert pickIdx.matchingHunts(List.of("white_wool"),List.of("hunt:pig","hunt:sheep"),Map.of())
                .equals(List.of("hunt:sheep")) : "Only sheep drops wool, never pig";
            // Observed modded drop learning persists & binds automatically:
            var modBook=new ExperienceBook();
            modBook.recordMobDrop("mod:frost_elk","mod:frost_hide");
            assert pickIdx.matchingHunts(List.of("mod:frost_hide"),List.of("hunt:pig","hunt:mod:frost_elk"),modBook.mobDrops)
                .equals(List.of("hunt:mod:frost_elk"));
            // On exact 06:59 snapshot (2 leather, only hunt:pig + mine:descend available -> no cow!), nearestTierUpgrade surfaces iron_pickaxe!
            var leatherGoal=pickIdx.nearestUpgrade(2,snapBag,Set.of(),snapAllowed);
            var tierFallback=pickIdx.nearestTierUpgrade(2,snapBag,Set.of(),snapAllowed);
            assert leatherGoal!=null && "leather_boots".equals(leatherGoal.output());
            assert tierFallback!=null && "iron_pickaxe".equals(tierFallback.output())
                : "nearestTierUpgrade must surface iron_pickaxe even with 0 ingots held";
            assert pickIdx.matchingHunts(leatherGoal.deficits().keySet(),snapAllowed,Map.of()).isEmpty()
                : "hunt:pig must NOT satisfy leather deficit";
            // And when leather_boots IS active with prereqs=["hunt:cow"], hunt:pig is neither relevant nor boosted!
            modBook.progress.syncObjective("upgrade:leather_boots","Upgrade to leather_boots","leather_boots crafted",
                2,4,0,20,0,38,List.of("hunt","explore"),"hunt:cow",List.of("hunt:cow"),"craft:leather_boots",false);
            assert !ProjectProgress.isRelevantAction(modBook.progress.activeObjective,"hunt:pig",List.of("hunt","explore"))
                : "hunt:pig must be rejected as irrelevant for upgrade:leather_boots";
            var pigCheckAvail=new ArrayList<>(List.of("hunt:pig","mine:descend","move:explore"));
            var pigCheckAdv=new ProjectAdvisor(modBook,new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",0,81,0),
                38,20,18,2,2,0,true,false,10,0,false,false),pigCheckAvail);
            pigCheckAdv.mining(pickIdx,snapBag,100,false);
            pigCheckAdv.applyObjective();
            pigCheckAdv.plan("rxdr",false);
            assert pigCheckAvail.getFirst().equals("mine:descend")
                : "On 06:59 snapshot with only hunt:pig and Y=81 + 8 torches, mine:descend must outrank hunt:pig: "+pigCheckAvail;

            // 15. Codex 07:50 Y=43 no-pickaxe regression: generalize exact-prerequisite filtering across ALL verbs!
            // For Upgrade to stone_pickaxe (approach=craft, nextStep=craft:stone_pickaxe), craft:wooden_pickaxe & craft:furnace
            // MUST NOT be boosted as active strategy (craft), while craft:stone_pickaxe ranks #1!
            var y43Book=new ExperienceBook();
            y43Book.progress.syncObjective("upgrade:stone_pickaxe","Upgrade to stone_pickaxe","stone_pickaxe crafted",
                5,5,0,20,0,41,List.of("craft"),"craft:stone_pickaxe",List.of("craft:stone_pickaxe"),
                "craft:stone_pickaxe",false);
            var y43Avail=new ArrayList<>(List.of("craft:wooden_pickaxe","craft:furnace","craft:stone_pickaxe","mine:surface"));
            var y43Adv=new ProjectAdvisor(y43Book,new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",55,43,-254),
                41,20,18,2,0,0,true,false,10,0,false,false),y43Avail);
            y43Adv.applyObjective();
            var y43Rep=y43Adv.plan("rxdr",false);
            assert y43Avail.getFirst().equals("craft:stone_pickaxe")
                : "Y=43 recovery must rank craft:stone_pickaxe #1 over wooden_pickaxe/furnace: "+y43Avail;
            assert !String.valueOf(y43Rep.get("options")).contains("craft:wooden_pickaxe")
                && !String.valueOf(y43Rep.get("options")).contains("craft:furnace")
                : "Unrelated craft verbs must NOT be recommended for Upgrade to stone_pickaxe: "+y43Rep.get("options");

            // 16. Codex 08:40 post-respawn alignment: meals=0 & hunger=20 must NOT run build gather:logs / craft:birch_planks!
            // Unrelated build work is temporarily deferred while safety, cooking prerequisites, social & explore failover survive!
            var respawnBook=new ExperienceBook();
            respawnBook.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12 without intervening death",
                0,12,0,20,40,44,List.of("hunt","explore"),"",List.of());
            var respawnAvail=new ArrayList<>(List.of("gather:logs","craft:birch_planks","build:work","hunt:cow","move:explore","interact:bed","visit"));
            var respawnSit=new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",160,64,-318),
                44,20,20,0,2,0,true,false,10,0,false,false);
            var respawnAdv=new ProjectAdvisor(respawnBook,respawnSit,respawnAvail);
            respawnAdv.material("birch_planks",2,"gather:logs");
            respawnAdv.applyObjective();
            respawnAdv.plan("rxdr",false);
            assert respawnAvail.getFirst().equals("hunt:cow") : "Post-respawn with 0 meals must prioritize hunt:cow: "+respawnAvail;
            assert !respawnAvail.contains("gather:logs") && !respawnAvail.contains("craft:birch_planks") && !respawnAvail.contains("build:work")
                : "Unrelated build work must be deferred while food_recovery has 0 meals: "+respawnAvail;
            assert respawnAvail.contains("interact:bed") && respawnAvail.contains("move:explore") && respawnAvail.contains("visit")
                : "Safety, explore failover, and social must be preserved: "+respawnAvail;
            // Exploring >=20m to a new area clears banned "hunt" so wildlife in new biomes is huntable immediately!
            respawnBook.progress.activeObjective.failedApproaches.add("hunt");
            respawnBook.progress.recordObjectiveAttempt("move:explore",true,0,0,20,"",40,44,List.of("hunt","explore"),false,64,42);
            assert !respawnBook.progress.activeObjective.failedApproaches.contains("hunt")
                && "hunt".equals(respawnBook.progress.activeObjective.approach)
                : "Exploring >=20m must unban hunt for fresh area";

            // 17. Codex 09:31 sustainable home farm: farm landmark survives 100 station insertions & reload,
            // and farm:grow / craft:bone_meal / craft:bread survive food_recovery with meals=0!
            var farmBook=new ExperienceBook();
            var farmPt=new ExperienceBook.Point("minecraft:overworld",28,62,-10);
            farmBook.see("farm",farmPt,49,null);
            for(int i=0;i<110;i++) farmBook.see("table",new ExperienceBook.Point("minecraft:overworld",i*5,70,0),49,null);
            farmBook.save(file);
            var reloadedFarm=ExperienceBook.load(file);
            assert reloadedFarm.places.stream().anyMatch(l->"farm".equals(l.type()) && l.at().equals(farmPt))
                : "Planted farm landmark must persist across 110 station inserts and reload";
            reloadedFarm.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12",
                0,12,0,12,42,49,List.of("farm","hunt","explore"),"farm:grow",List.of("farm:grow","craft:bone_meal","farm:harvest","craft:bread"));
            var growAvail=new ArrayList<>(List.of("gather:logs","craft:bone_meal","farm:grow","craft:bread","move:explore"));
            var growAdv=new ProjectAdvisor(reloadedFarm,new ProjectAdvisor.Situation(farmPt,49,20,12,0,2,0,true,false,10,0,false,false),growAvail);
            growAdv.farmStatus(4,0,3,"28, 62, -10",5);
            growAdv.applyObjective();
            var growRep=growAdv.plan("rxdr",false);
            assert growAvail.getFirst().equals("farm:grow") && growAvail.contains("craft:bone_meal") && growAvail.contains("craft:bread")
                && !growAvail.contains("gather:logs") && growRep.containsKey("farmStatus")
                : "farm:grow / craft:bone_meal / craft:bread must survive food_recovery and report farmStatus: "+growAvail;

            // 18. Codex 10:21 complete farm cycle: move:farm maps to "farm", survives food_recovery at meals=0,
            // and farmStatus distinguishes unloaded/unknown from verified empty!
            assert "farm".equals(ProjectProgress.approachOf("move:farm"));
            var moveFarmAvail=new ArrayList<>(List.of("gather:logs","move:farm","move:explore"));
            reloadedFarm.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12",
                0,12,0,14,43,52,List.of("farm","explore"),"",List.of());
            var mfAdv=new ProjectAdvisor(reloadedFarm,new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",40,72,-71),
                52,20,14,0,2,1,true,false,10,0,false,false),moveFarmAvail);
            mfAdv.farmStatus(0,0,0,"-155, 62, -90",195,false);
            mfAdv.applyObjective();
            var mfRep=mfAdv.plan("rxdr",false);
            assert moveFarmAvail.getFirst().equals("move:farm") && !moveFarmAvail.contains("gather:logs")
                && String.valueOf(mfRep.get("farmStatus")).contains("unloaded/unknown")
                : "Unloaded farm must surface move:farm cleanly during food_recovery: "+moveFarmAvail+" rep="+mfRep.get("farmStatus");

            // 19. Codex 10:35 + rxdr context continuity: dusk interruption to distant remembered bed (204m > 85m!),
            // suppress stone/fence detours at night, persist shared commitment + pause/resume across restart,
            // and resume + revalidate stale "before nightfall" goal at dawn!
            var duskBook=new ExperienceBook();
            var farPos=new ExperienceBook.Point("minecraft:overworld",172,83,-160);
            var bedPos=new ExperienceBook.Point("minecraft:overworld",22,74,-22);
            duskBook.see("bed",bedPos,52,null);
            // Before sunset (daytime): project proceeds normally without dusk interruption
            var dayAvail=new ArrayList<>(List.of("build:work","gather:stone","move:explore"));
            var dayAdv=new ProjectAdvisor(duskBook,new ProjectAdvisor.Situation(farPos,53,20,18,2,2,1,true,false,10,0,false,false),dayAvail);
            dayAdv.duskSafety(true,"22, 74, -22",204);
            dayAdv.syncCommitment("day","Fenced Wheat Garden Base");
            var dayRep=dayAdv.plan("rxdr",false);
            assert dayAvail.contains("build:work") && dayAvail.contains("gather:stone")
                && String.valueOf(dayRep.get("commitment")).contains("Fenced Wheat Garden Base");
            // At sunset/night (204m from bed, beyond 85m local range!): move:bed ranks #1, stone/build suppressed, commitment pauses project!
            var nightAvail=new ArrayList<>(List.of("gather:stone","build:work","move:bed","move:explore"));
            var nightAdv=new ProjectAdvisor(duskBook,new ProjectAdvisor.Situation(farPos,53,20,18,2,2,1,true,true,10,0,false,false),nightAvail);
            nightAdv.duskSafety(true,"22, 74, -22",204);
            nightAdv.syncCommitment("night","Fenced Wheat Garden Base");
            var nightRep=nightAdv.plan("rxdr",false);
            assert nightAvail.getFirst().equals("move:bed")
                && !nightAvail.contains("gather:stone") && !nightAvail.contains("build:work")
                : "At night 204m from bed, move:bed must rank #1 and suppress stone/build: "+nightAvail;
            assert duskBook.progress.commitment!=null
                && "Fenced Wheat Garden Base".equals(duskBook.progress.commitment.pausedProject)
                && "dusk_safety".equals(duskBook.progress.commitment.pauseReason)
                && "dawn_or_slept".equals(duskBook.progress.commitment.resumeCondition);
            // Save & reload across restart -> saved commitment + pause reason + resume trigger survive!
            duskBook.recordEpisodeSummary(53,"night","minecraft:overworld","172,83,-160",
                "Paused Fenced Wheat Garden Base (dusk_safety); observed move:bed -> returning home",List.of("night","dusk_safety","bed"));
            duskBook.save(file);
            var reloadedDusk=ExperienceBook.load(file);
            assert reloadedDusk.progress.commitment!=null
                && "Fenced Wheat Garden Base".equals(reloadedDusk.progress.commitment.pausedProject)
                && "dusk_safety".equals(reloadedDusk.progress.commitment.pauseReason)
                && "dawn_or_slept".equals(reloadedDusk.progress.commitment.resumeCondition);
            // At dawn: pause clears, paused project resumes, and stale "before nightfall" goal is revalidated!
            var dawnCtx=new LinkedHashMap<String,Object>();
            dawnCtx.put("goal",Map.of("text","Secure farm site before nightfall"));
            var dawnAvail=new ArrayList<>(List.of("build:work","gather:stone","move:explore"));
            var dawnAdv=new ProjectAdvisor(reloadedDusk,new ProjectAdvisor.Situation(bedPos,54,20,18,2,2,1,true,false,10,0,false,false),dawnAvail);
            dawnAdv.duskSafety(true,"22, 74, -22",0);
            dawnAdv.reconcileGoal(dawnCtx);
            dawnAdv.syncCommitment("day","Fenced Wheat Garden Base");
            var dawnRep=dawnAdv.plan("rxdr",false);
            assert "".equals(reloadedDusk.progress.commitment.pauseReason)
                && "Fenced Wheat Garden Base".equals(reloadedDusk.progress.commitment.resumedProject)
                && !String.valueOf(dawnCtx.get("goal")).toLowerCase(Locale.ROOT).contains("before nightfall")
                && String.valueOf(dawnRep.get("commitment")).contains("resumedProject=Fenced Wheat Garden Base")
                : "At dawn, dusk pause must resume Fenced Wheat Garden Base and revalidate stale nightfall goal";

            // 20. Bounded rolling episode summaries (<=12), relevance recall, and conflicting stale summary loses to live state!
            for(int i=0;i<16;i++) {
                reloadedDusk.recordEpisodeSummary(40+i,"day","minecraft:overworld","0,70,0",
                    "Day "+(40+i)+" observed mining iron and tending farm plot #"+i,List.of("day","iron","farm"));
            }
            reloadedDusk.recordEpisodeSummary(50,"night","minecraft:overworld","0,70,0",
                "Had 0 food and no bed; starving near river",List.of("food","bed","night"));
            assert reloadedDusk.episodeSummaries.size()==12 : "Rolling summaries must stay strictly bounded <= 12";
            reloadedDusk.save(file);
            var reloadedNotes=ExperienceBook.load(file);
            assert reloadedNotes.episodeSummaries.size()==12;
            var fastNotes=reloadedNotes.recallEpisodes("minecraft:overworld","day","Iron Mine","Upgrade to iron_pickaxe","",List.of("mine:descend"),false);
            var ponderNotes=reloadedNotes.recallEpisodes("minecraft:overworld","day","Iron Mine","Upgrade to iron_pickaxe","",List.of("mine:descend"),true);
            assert fastNotes.size()==2 && ponderNotes.size()==4 : "Fast recalls <=2, Ponder recalls <=4";
            // Conflicting stale summary ("0 food and no bed") MUST lose to live state (3 meals, known bed, iron upgrade)!
            var liveAvail=new ArrayList<>(List.of("mine:descend","move:explore"));
            reloadedNotes.progress.syncObjective("upgrade:iron_pickaxe","Upgrade to iron_pickaxe","iron_pickaxe crafted",
                3,5,0,20,0,54,List.of("mine_descend"),"mine:descend",List.of("mine:descend"),"craft:iron_pickaxe",false);
            var liveAdv=new ProjectAdvisor(reloadedNotes,new ProjectAdvisor.Situation(bedPos,54,20,20,3,2,1,true,false,10,0,false,false),liveAvail);
            liveAdv.syncCommitment("day","Iron Mine");
            var liveRep=liveAdv.plan("rxdr",false);
            assert "Upgrade to iron_pickaxe".equals(reloadedNotes.progress.commitment.objective)
                && "mine:descend".equals(reloadedNotes.progress.commitment.nextAction)
                && "".equals(reloadedNotes.progress.commitment.pauseReason)
                && liveRep.get("commitment").toString().contains("mine:descend")
                : "Conflicting stale summary must never override live commitment";

            // 21. Codex 11:11 nested pauses & resume-once invariant + move:farm mid-journey travel progress:
            // Sequence: night bed temporarily unavailable -> food 0 -> 1 snack (<12) -> restart -> dawn (<12) -> replenish (>=12) -> resume ONCE!
            var nestedBook=new ExperienceBook();
            var sitePt=new ExperienceBook.Point("minecraft:overworld",120,70,-90);
            // Step 1: Night with bed temporarily unavailable (only build:work, gather:stone, rest) -> paused dusk_safety, never advertise build:work!
            var n1Avail=new ArrayList<>(List.of("build:work","gather:stone","rest"));
            var n1Adv=new ProjectAdvisor(nestedBook,new ProjectAdvisor.Situation(sitePt,56,20,18,2,2,1,true,true,10,0,false,false),n1Avail);
            n1Adv.duskSafety(false,"",-1);
            n1Adv.syncCommitment("night","Fenced Wheat Garden Base");
            var n1Rep=n1Adv.plan("rxdr",false);
            assert "Fenced Wheat Garden Base".equals(nestedBook.progress.commitment.pausedProject)
                && "dusk_safety".equals(nestedBook.progress.commitment.pauseReason)
                && "".equals(nestedBook.progress.commitment.resumedProject)
                && !nestedBook.progress.commitment.nextAction.startsWith("build:")
                && !n1Avail.contains("build:work")
                : "Night pause must suppress build:work even when bed temporarily unavailable: "+n1Rep.get("commitment")+" avail="+n1Avail;
            // Step 2: Still night + food drops to 0 -> nested pause dusk_safety+food_recovery, move:bed survives food_recovery!
            nestedBook.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12 without intervening death",
                0,12,0,10,0,56,List.of("farm","hunt","explore"),"",List.of());
            var n2Avail=new ArrayList<>(List.of("build:work","move:bed","move:farm","move:explore"));
            var n2Adv=new ProjectAdvisor(nestedBook,new ProjectAdvisor.Situation(sitePt,56,20,10,0,2,1,true,true,10,0,false,false),n2Avail);
            n2Adv.duskSafety(true,"22, 74, -22",120);
            n2Adv.applyObjective();
            n2Adv.syncCommitment("night","Fenced Wheat Garden Base");
            n2Adv.plan("rxdr",false);
            assert n2Avail.contains("move:bed") && !n2Avail.contains("build:work")
                && "dusk_safety+food_recovery".equals(nestedBook.progress.commitment.pauseReason)
                && "dawn_or_slept && edibleNutrition>=12".equals(nestedBook.progress.commitment.resumeCondition)
                && "".equals(nestedBook.progress.commitment.resumedProject)
                && !"build:work".equals(nestedBook.progress.commitment.nextAction)
                : "Nested night+food pause must preserve move:bed, suppress build:work, and clear resumedProject: "+n2Avail;
            // Step 3: Still night, obtains 1 small snack (meals=1, edibleNutrition=4 < 12) -> STILL nested pause (no early food clear)!
            nestedBook.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12 without intervening death",
                4,12,0,14,0,56,List.of("farm","hunt","explore"),"",List.of());
            var n3Avail=new ArrayList<>(List.of("build:work","move:farm","move:explore","rest"));
            var n3Adv=new ProjectAdvisor(nestedBook,new ProjectAdvisor.Situation(sitePt,56,20,14,1,2,1,true,true,10,0,false,false),n3Avail);
            n3Adv.duskSafety(false,"",-1);
            n3Adv.applyObjective();
            n3Adv.syncCommitment("night","Fenced Wheat Garden Base");
            n3Adv.plan("rxdr",false);
            assert "dusk_safety+food_recovery".equals(nestedBook.progress.commitment.pauseReason)
                && "".equals(nestedBook.progress.commitment.resumedProject)
                && !n3Avail.contains("build:work")
                : "1 snack (<12) at night must keep BOTH dusk_safety and food_recovery active and suppress build:work";
            // Persist across restart before dawn!
            nestedBook.save(file);
            var reloadedNested=ExperienceBook.load(file);
            assert "dusk_safety+food_recovery".equals(reloadedNested.progress.commitment.pauseReason)
                && "Fenced Wheat Garden Base".equals(reloadedNested.progress.commitment.pausedProject)
                && "".equals(reloadedNested.progress.commitment.resumedProject);
            // Step 4: Dawn arrives, STILL carrying only 1 snack (edibleNutrition=4 < 12) -> dusk clears, food_recovery STILL pauses build!
            var n4Avail=new ArrayList<>(List.of("build:work","move:farm","hunt:cow","move:explore"));
            var n4Adv=new ProjectAdvisor(reloadedNested,new ProjectAdvisor.Situation(sitePt,57,20,14,1,2,1,true,false,10,0,false,false),n4Avail);
            n4Adv.duskSafety(true,"22, 74, -22",120);
            n4Adv.applyObjective();
            n4Adv.syncCommitment("day","Fenced Wheat Garden Base");
            var n4Rep=n4Adv.plan("rxdr",false);
            assert "food_recovery".equals(reloadedNested.progress.commitment.pauseReason)
                && "edibleNutrition>=12".equals(reloadedNested.progress.commitment.resumeCondition)
                && "Fenced Wheat Garden Base".equals(reloadedNested.progress.commitment.pausedProject)
                && "".equals(reloadedNested.progress.commitment.resumedProject)
                && !n4Avail.contains("build:work")
                && !reloadedNested.progress.commitment.nextAction.startsWith("build:")
                : "At dawn with edibleNutrition=4 (<12), build must stay paused without resumedProject: "+n4Rep.get("commitment");
            // Step 5: move:farm closes distance mid-journey (195m -> 150m -> 105m) without falsely banning "farm"!
            reloadedNested.progress.recordObjectiveAttempt("move:farm",true,4,0,14,"",0,57,List.of("farm","hunt","explore"),false,64,45,150);
            reloadedNested.progress.recordObjectiveAttempt("move:farm",true,4,0,14,"",0,57,List.of("farm","hunt","explore"),false,64,45,105);
            assert !reloadedNested.progress.activeObjective.failedApproaches.contains("farm")
                && reloadedNested.progress.activeObjective.approachFailures==0
                : "Closing distance via move:farm must NOT ban farm mid-journey";
            // Step 6: Replenish food to >=12 -> food_recovery completes -> ALL blockers cleared -> resume ONCE!
            reloadedNested.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12 without intervening death",
                14,12,0,20,0,57,List.of(),"",List.of());
            assert reloadedNested.progress.activeObjective==null : "food_recovery must complete at edibleNutrition=14";
            var n5Avail=new ArrayList<>(List.of("build:work","move:explore"));
            var n5Adv=new ProjectAdvisor(reloadedNested,new ProjectAdvisor.Situation(sitePt,57,20,20,3,2,1,true,false,10,0,false,false),n5Avail);
            n5Adv.duskSafety(true,"22, 74, -22",120);
            n5Adv.syncCommitment("day","Fenced Wheat Garden Base");
            var n5Rep=n5Adv.plan("rxdr",false);
            assert "".equals(reloadedNested.progress.commitment.pausedProject)
                && "".equals(reloadedNested.progress.commitment.pauseReason)
                && "Fenced Wheat Garden Base".equals(reloadedNested.progress.commitment.resumedProject)
                && n5Avail.contains("build:work")
                && String.valueOf(n5Rep.get("commitment")).contains("resumedProject=Fenced Wheat Garden Base")
                : "Once both dawn and edibleNutrition>=12 are met, project must resume cleanly: "+n5Rep.get("commitment");
            // Step 7: Next daytime turn -> one-shot resume marker clears (resumes ONCE, never lingers into future turns!)
            var n6Avail=new ArrayList<>(List.of("build:work","move:explore"));
            var n6Adv=new ProjectAdvisor(reloadedNested,new ProjectAdvisor.Situation(sitePt,57,20,20,3,2,1,true,false,10,0,false,false),n6Avail);
            n6Adv.syncCommitment("day","Fenced Wheat Garden Base");
            n6Adv.plan("rxdr",false);
            assert "".equals(reloadedNested.progress.commitment.resumedProject)
                : "resumedProject must trigger ONCE and clear on subsequent normal turns";

            // 22. Codex 12:02 cooking-over-raw auto-eat policy + remembered furnace reuse (zero station spam) + reserve recovery:
            assert !RecipePriorities.shouldAutoEatRaw(14,20f,false,false,true) : "Must save raw meat to cook at hunger 14 when cook path exists";
            assert !RecipePriorities.shouldAutoEatRaw(10,18f,false,false,true) : "Must save raw meat to cook at hunger 10 when healthy & safe";
            assert RecipePriorities.shouldAutoEatRaw(6,20f,false,false,true) : "Emergency critical hunger <=6 allows raw consumption";
            assert RecipePriorities.shouldAutoEatRaw(14,9f,false,false,true) : "Emergency low HP <=10 allows raw consumption for regen";
            assert RecipePriorities.shouldAutoEatRaw(9,16f,true,false,true) : "Emergency active combat + hunger <=10 allows raw consumption";
            assert RecipePriorities.shouldAutoEatRaw(11,20f,false,false,false) : "No cook path available allows raw eating when hungry";
            assert !RecipePriorities.shouldAutoEatRaw(5,8f,true,true,true) : "Never eat raw when ready-to-eat cooked food is available";
            // Carrying 3 raw mutton (rawFood=3, safeNutrition=0) with remembered furnace -> move:furnace ranks #1 (no furnace spam!),
            // then smelt -> collect -> edibleNutrition=18>=12 completes food_recovery & resumes paused project!
            assert "smelt".equals(ProjectProgress.approachOf("move:furnace"));
            var cookBook=new ExperienceBook();
            cookBook.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12 without intervening death",
                0,12,3,13,0,58,List.of("smelt","hunt","explore"),"move:furnace",List.of("move:furnace"));
            var furnAvail=new ArrayList<>(List.of("build:work","craft:furnace","hunt:sheep","move:furnace","move:explore"));
            var furnAdv=new ProjectAdvisor(cookBook,new ProjectAdvisor.Situation(sitePt,58,20,13,0,2,1,true,false,10,0,false,false),furnAvail);
            furnAdv.applyObjective();
            furnAdv.syncCommitment("day","Fenced Wheat Garden Base");
            furnAdv.plan("rxdr",false);
            assert furnAvail.getFirst().equals("move:furnace") && !furnAvail.contains("craft:furnace") && !furnAvail.contains("build:work")
                : "Raw food + remembered furnace must route to move:furnace with zero furnace spam: "+furnAvail;
            // Multi-leg move:furnace travel does not falsely ban smelt mid-trip
            cookBook.progress.recordObjectiveAttempt("move:furnace",true,0,3,13,"",0,58,List.of("smelt","hunt","explore"),false,68,45);
            assert !cookBook.progress.activeObjective.failedApproaches.contains("smelt");
            // Smelt + collect produces 3 cooked mutton (18 nutrition >= 12) -> completes food_recovery & resumes paused garden!
            cookBook.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12 without intervening death",
                18,12,0,18,0,58,List.of(),"",List.of());
            assert cookBook.progress.activeObjective==null : "Cooked reserve >= 12 must complete food_recovery";
            var postCookAvail=new ArrayList<>(List.of("build:work","move:explore"));
            var postCookAdv=new ProjectAdvisor(cookBook,new ProjectAdvisor.Situation(sitePt,58,20,18,3,2,1,true,false,10,0,false,false),postCookAvail);
            postCookAdv.syncCommitment("day","Fenced Wheat Garden Base");
            postCookAdv.plan("rxdr",false);
            assert "Fenced Wheat Garden Base".equals(cookBook.progress.commitment.resumedProject)
                && postCookAvail.contains("build:work")
                : "Restored cooked reserve must cleanly release pause and resume Fenced Wheat Garden Base";
            // Verify farm:seeds is NOT boosted over move:farm during food_recovery!
            var seedsCheckBook=new ExperienceBook();
            seedsCheckBook.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12 without intervening death",
                8,12,0,20,0,62,List.of("farm","explore"),"",List.of());
            var seedsAvail=new ArrayList<>(List.of("farm:seeds","move:farm","move:explore"));
            var seedsAdv=new ProjectAdvisor(seedsCheckBook,new ProjectAdvisor.Situation(sitePt,62,20,20,1,2,1,true,false,10,0,false,false),seedsAvail);
            seedsAdv.applyObjective();
            seedsAdv.plan("rxdr",false);
            assert seedsAvail.getFirst().equals("move:farm")
                : "During food_recovery (approach=farm), move:farm must outrank farm:seeds: "+seedsAvail;

            // 23. Codex 12:53 farm consolidation ranking: larger/older patch (-192,60,-78: 3 crops age 5) MUST beat
            // closer stray 1-tile patch (-139,62,-201: 1 crop age 0), nearby tiles within 16m merge cleanly, and mature wins #1!
            var consolBook=new ExperienceBook();
            var stray1=new ExperienceBook.Point("minecraft:overworld",-139,62,-201);
            var patch3=new ExperienceBook.Point("minecraft:overworld",-192,60,-78);
            var patch2=new ExperienceBook.Point("minecraft:overworld",-155,62,-90);
            var campRef=new ExperienceBook.Point("minecraft:overworld",-162,63,-85);
            consolBook.see("farm",patch3,64,Map.of("crops",3,"mature",0,"maxAge",5,"irrigated",10));
            consolBook.see("farm",patch2,64,Map.of("crops",2,"mature",0,"maxAge",5,"irrigated",8));
            consolBook.see("farm",stray1,64,Map.of("crops",1,"mature",0,"maxAge",0,"irrigated",4));
            // Even when standing right beside stray1 (-136,62,-189), bestFarm MUST pick consolidated patch3 (-192,60,-78)!
            var nearStray=new ExperienceBook.Point("minecraft:overworld",-136,62,-189);
            var rankedBest=consolBook.bestFarm(nearStray,campRef);
            assert rankedBest!=null && rankedBest.at().equals(patch3)
                : "Consolidated 3-crop age-5 farm must outrank closer 1-tile age-0 patch: "+rankedBest;
            // Planting an adjacent tile 4m away from patch3 merges into one landmark instead of multiplying farm entries!
            long farmCountBefore=consolBook.places.stream().filter(l->"farm".equals(l.type())).count();
            consolBook.see("farm",new ExperienceBook.Point("minecraft:overworld",-190,60,-76),64,
                Map.of("crops",4,"mature",0,"maxAge",5,"irrigated",10));
            long farmCountAfter=consolBook.places.stream().filter(l->"farm".equals(l.type())).count();
            assert farmCountAfter==farmCountBefore : "Adjacent farm tiles within 16m must consolidate into one patch landmark";
            // As soon as patch2 has a MATURE crop, it immediately outranks immature patches for harvest!
            consolBook.see("farm",patch2,64,Map.of("crops",2,"mature",1,"maxAge",7,"irrigated",8));
            var matureBest=consolBook.bestFarm(nearStray,campRef);
            assert matureBest!=null && matureBest.at().equals(patch2)
                : "Patch with mature wheat must outrank immature patches immediately: "+matureBest;

            // 24. Codex 13:43 ready-recipe preservation & ripening-likelihood return:
            // Carrying 3 iron_ingot + 2 stick right by a workbench during food_recovery (meals=0, healthy hp=20 food=17):
            // craft:iron_pickaxe MUST survive food_recovery filtering and rank #1 (never dropped as unrelated craft!),
            // whereas starving critical emergency (food=5, hp=8) still prioritizes food!
            var readyIdx=new RecipePriorities();
            readyIdx.add(new RecipePriorities.Recipe("iron_pickaxe",List.of(
                List.of("iron_ingot"),List.of("iron_ingot"),List.of("iron_ingot"),List.of("stick"),List.of("stick")),3,0,true));
            var readyBag=Map.of("iron_ingot",3,"stick",9);
            var readyGoal=readyIdx.nearestUpgrade(2,readyBag,Set.of(),List.of("craft:iron_pickaxe"));
            assert readyGoal!=null && readyGoal.missing()==0 && "iron_pickaxe".equals(readyGoal.output());
            var readyBook=new ExperienceBook();
            readyBook.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12 without intervening death",
                0,12,0,17,0,69,List.of("explore"),"",List.of());
            var readyAvail=new ArrayList<>(List.of("gather:logs","craft:iron_pickaxe","move:explore"));
            var readyAdv=new ProjectAdvisor(readyBook,new ProjectAdvisor.Situation(sitePt,69,20,17,0,2,1,true,false,10,0,false,false),readyAvail);
            readyAdv.upgrade(readyGoal,"craft:iron_pickaxe");
            readyAdv.applyObjective();
            readyAdv.plan("rxdr",false);
            assert readyAvail.getFirst().equals("craft:iron_pickaxe") && !readyAvail.contains("gather:logs")
                : "Ready craft:iron_pickaxe must survive food_recovery when healthy & rank #1: "+readyAvail;
            // Starving/critical (hp=8, food=5): food stays #1 and ready craft does not override emergency survival!
            var starveAvail=new ArrayList<>(List.of("craft:iron_pickaxe","hunt:sheep","move:explore"));
            var starveAdv=new ProjectAdvisor(readyBook,new ProjectAdvisor.Situation(sitePt,69,8,5,0,2,1,true,false,10,0,false,false),starveAvail);
            starveAdv.upgrade(readyGoal,"craft:iron_pickaxe");
            starveAdv.applyObjective();
            starveAdv.plan("rxdr",false);
            assert !starveAvail.contains("craft:iron_pickaxe") : "Starving critical emergency must defer non-food crafts: "+starveAvail;
            // Ripening-likelihood bonus: an older growing patch left ticking for 3 days outranks a fresh patch on day 69!
            var ripeBook=new ExperienceBook();
            var oldGrowing=new ExperienceBook.Point("minecraft:overworld",-192,60,-78);
            var freshGrowing=new ExperienceBook.Point("minecraft:overworld",-156,62,-91);
            ripeBook.see("farm",oldGrowing,65,Map.of("crops",2,"mature",0,"maxAge",5,"irrigated",8));
            ripeBook.see("farm",freshGrowing,69,Map.of("crops",2,"mature",0,"maxAge",5,"irrigated",8));
            var ripePick=ripeBook.bestFarm(freshGrowing,campRef,69);
            assert ripePick!=null && ripePick.at().equals(oldGrowing)
                : "Growing field left ticking across elapsed days should rank higher as ripening-likely: "+ripePick;

            // 25. Codex 14:33 bag-driven ready meal -> workbench acquisition -> craft path under critical hunger (2 HP, 1 hunger):
            // 3 wheat + 77 planks + 3 iron + 9 sticks:
            // (a) With nearby workbench -> craft:bread beats hunt:sheep & move:explore even at 2 HP, 1 hunger!
            // (b) Without nearby workbench (no table in bag, planks available) -> craft:crafting_table survives urgent food<=6 filter & ranks #1!
            // (c) Without nearby workbench (table in bag) -> place:crafting_table survives urgent food<=6 filter & ranks #1!
            // (d) Same visit after bread crafted/eaten (food recovered) -> craft:iron_pickaxe ranks #1!
            var breadIdx=new RecipePriorities();
            breadIdx.add(new RecipePriorities.Recipe("bread",List.of(List.of("wheat"),List.of("wheat"),List.of("wheat")),0,0,true));
            breadIdx.meals.put("bread",5);
            breadIdx.add(new RecipePriorities.Recipe("iron_pickaxe",List.of(
                List.of("iron_ingot"),List.of("iron_ingot"),List.of("iron_ingot"),List.of("stick"),List.of("stick")),3,0,true));
            var fullInputsBag=Map.of("wheat",3,"birch_planks",77,"iron_ingot",3,"stick",9);
            assert "bread".equals(breadIdx.readyCraftableMeal(fullInputsBag)) : "Bag-driven lookup must detect bread before action cap";
            // (a) Critical hunger (2 HP, 1 hunger) WITH nearby table:
            var critWithTable=new ArrayList<>(List.of("hunt:sheep","move:camp","move:explore","craft:bread","craft:iron_pickaxe"));
            var critBook=new ExperienceBook();
            critBook.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12 without intervening death",
                0,12,0,1,0,74,List.of("craft","hunt","explore"),"craft:bread",List.of("craft:bread"));
            var critAdvA=new ProjectAdvisor(critBook,new ProjectAdvisor.Situation(sitePt,74,2,1,0,2,1,true,false,10,0,false,false),critWithTable);
            critAdvA.survival(breadIdx,fullInputsBag,true);
            critAdvA.upgrade(breadIdx.nearestUpgrade(2,fullInputsBag,Set.of(),critWithTable),"craft:iron_pickaxe");
            critAdvA.applyObjective();
            critAdvA.plan("rxdr",false);
            assert critWithTable.getFirst().equals("craft:bread")
                : "At 2 HP / 1 hunger with 3 wheat & nearby table, craft:bread must rank #1 (no scouting!): "+critWithTable;
            // (b) Critical hunger (2 HP, 1 hunger) WITHOUT nearby table -> resolves craft:crafting_table from bag & keeps it through food<=6 filter!
            var critNoTable=new ArrayList<>(List.of("hunt:sheep","move:explore","craft:crafting_table"));
            var mealNoTable=breadIdx.meal(fullInputsBag,critNoTable);
            assert mealNoTable!=null && "craft:crafting_table".equals(mealNoTable.action())
                : "3 wheat without nearby table must resolve craft:crafting_table: "+mealNoTable;
            var critAdvB=new ProjectAdvisor(critBook,new ProjectAdvisor.Situation(sitePt,74,2,1,0,2,1,true,false,10,0,false,false),critNoTable);
            critAdvB.survival(breadIdx,fullInputsBag,true);
            critAdvB.plan("rxdr",false);
            assert critNoTable.getFirst().equals("craft:crafting_table")
                : "craft:crafting_table for 3 wheat must survive critical hunger filter and rank #1: "+critNoTable;
            // (c) Critical hunger WITHOUT nearby table, carrying crafting_table -> place:crafting_table ranks #1!
            var bagWithTable=Map.of("wheat",3,"crafting_table",1,"iron_ingot",3,"stick",9);
            var critPlaceTable=new ArrayList<>(List.of("move:explore","place:crafting_table"));
            var critAdvC=new ProjectAdvisor(critBook,new ProjectAdvisor.Situation(sitePt,74,2,1,0,2,1,true,false,10,0,false,false),critPlaceTable);
            critAdvC.survival(breadIdx,bagWithTable,true);
            critAdvC.plan("rxdr",false);
            assert critPlaceTable.getFirst().equals("place:crafting_table")
                : "place:crafting_table for 3 wheat must survive critical hunger filter and rank #1: "+critPlaceTable;
            // (d) Same visit after bread baked & eaten (hunger=10, hp=14, still meals=0) -> craft:iron_pickaxe ranks #1!
            var postBreadBag=Map.of("iron_ingot",3,"stick",9);
            var sameVisitAvail=new ArrayList<>(List.of("move:explore","craft:iron_pickaxe"));
            var sameVisitAdv=new ProjectAdvisor(critBook,new ProjectAdvisor.Situation(sitePt,74,14,10,0,2,1,true,false,10,0,false,false),sameVisitAvail);
            sameVisitAdv.survival(breadIdx,postBreadBag,true);
            sameVisitAdv.upgrade(breadIdx.nearestUpgrade(2,postBreadBag,Set.of(),sameVisitAvail),"craft:iron_pickaxe");
            sameVisitAdv.applyObjective();
            sameVisitAdv.plan("rxdr",false);
            assert sameVisitAvail.getFirst().equals("craft:iron_pickaxe")
                : "After bread eaten at same table, craft:iron_pickaxe must rank #1: "+sameVisitAvail;

            // 26. Gate 3 Tier-3 (iron_pickaxe) deep mining guidance for iron armor + diamonds (Y 16..-54):
            var t3Idx=new RecipePriorities();
            t3Idx.add(new RecipePriorities.Recipe("diamond_pickaxe",List.of(
                List.of("diamond"),List.of("diamond"),List.of("diamond"),List.of("stick"),List.of("stick")),4,0,true));
            var t3Bag=Map.of("torch",16,"stick",4);
            var t3Book=new ExperienceBook();
            // Surface Y=63 with iron_pickaxe (tier 3), armor=1, healthy & provisioned -> recommends mine:descend for iron armor & diamonds!
            var t3SurfAvail=new ArrayList<>(List.of("move:explore","mine:descend","gather:logs"));
            var t3SurfAdv=new ProjectAdvisor(t3Book,new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",0,63,0),
                77,20,18,3,3,1,true,false,10,0,false,false),t3SurfAvail);
            t3SurfAdv.mining(t3Idx,t3Bag,250,false);
            var t3SurfRep=t3SurfAdv.plan("rxdr",false);
            assert t3SurfAvail.getFirst().equals("mine:descend") && String.valueOf(t3SurfRep.get("mining")).contains("iron armor")
                : "Tier 3 pick on surface when provisioned must recommend mine:descend for iron armor & diamonds: "+t3SurfAvail;
            for(int stock:List.of(7,8,16)) {
                var routes=new ArrayList<>(List.of("mine:descend","mine:cave","craft:torch","move:explore"));
                if(stock==16) routes.add("mine:vein");
                var caveAdvisor=new ProjectAdvisor(t3Book,new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",0,63,0),
                    77,20,18,3,3,1,true,false,10,0,false,false),routes);
                caveAdvisor.mining(t3Idx,Map.of("torch",stock,"stick",4),250,false);
                caveAdvisor.plan("rxdr",false);
                assert routes.contains("mine:cave")==(stock>=8);
                assert routes.getFirst().equals(stock<8?"craft:torch":stock==8?"mine:cave":"mine:vein") : routes;
            }
            {
                var stock=new ArrayList<>(List.of("mine:branch","mine:surface","move:explore"));
                var smeltReturn=new ProjectAdvisor(t3Book,new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",0,16,0),
                    77,20,18,3,3,1,true,false,10,0,false,false),stock);
                smeltReturn.mining(t3Idx,Map.of("raw_iron",3,"iron_ingot",1,"torch",12),200,true);
                smeltReturn.plan("rxdr",false);
                assert stock.getFirst().equals("mine:surface") : stock;
            }
            // Deep diamond layer Y=-52 with exposed diamond_ore -> gather:diamond_ore ranks #1, mine:branch active!
            var t3DeepAvail=new ArrayList<>(List.of("mine:descend","mine:branch","gather:diamond_ore","mine:surface"));
            var t3DeepAdv=new ProjectAdvisor(t3Book,new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",0,-52,0),
                77,20,18,3,3,12,true,false,10,0,false,false),t3DeepAvail);
            t3DeepAdv.mining(t3Idx,t3Bag,200,true);
            t3DeepAdv.plan("rxdr",false);
            assert t3DeepAvail.getFirst().equals("gather:diamond_ore") && t3DeepAvail.indexOf("mine:branch")<t3DeepAvail.indexOf("mine:descend")
                : "At Y=-52 with tier 3 pick, gather:diamond_ore must rank #1 and mine:branch beat mine:descend: "+t3DeepAvail;

            // 27. Codex 16:14 mixed priorities & commitment fallback eligibility + unsuccessful protected_station loop guard:
            // (a) Active food_recovery at 5/12 (meals=1, hunger=18): commitment.nextAction MUST NEVER fall back to unrelated mine:descend or gather:stone!
            var mixBook=new ExperienceBook();
            mixBook.progress.syncObjective("food_recovery","Secure safe food reserve","edibleNutrition>=12 without intervening death",
                5,12,0,18,0,82,List.of("explore"),"",List.of());
            var mixAvail=new ArrayList<>(List.of("mine:cave","mine:descend","gather:stone","build:work","move:explore"));
            var mixAdv=new ProjectAdvisor(mixBook,new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",-167,64,-54),
                82,20,18,1,3,1,true,false,10,0,false,false),mixAvail);
            mixAdv.farmStatus(4,0,5,"-154, 62, -89",37,true);
            mixAdv.applyObjective();
            mixAdv.syncCommitment("day","Fenced Wheat Garden Base");
            mixAdv.plan("rxdr",false);
            assert !mixAvail.contains("mine:cave") && !mixAvail.contains("mine:descend") && !mixAvail.contains("build:work")
                && "move:explore".equals(mixBook.progress.commitment.nextAction)
                : "During food_recovery (5/12), mine:descend/build:work must be deferred and commitment must pick move:explore: "+mixBook.progress.commitment.nextAction+" avail="+mixAvail;
            // (b) Even if ONLY unrelated actions remain in allowed, commitment.nextAction MUST NOT advertise mine:descend or gather:stone for food_recovery!
            var noFoodAvail=new ArrayList<>(List.of("gather:stone","ponder"));
            var noFoodAdv=new ProjectAdvisor(mixBook,new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",-167,64,-54),
                82,20,18,1,3,1,true,false,10,0,false,false),noFoodAvail);
            noFoodAdv.applyObjective();
            noFoodAdv.syncCommitment("day","Fenced Wheat Garden Base");
            noFoodAdv.plan("rxdr",false);
            assert !"gather:stone".equals(mixBook.progress.commitment.nextAction) && !"mine:descend".equals(mixBook.progress.commitment.nextAction)
                : "Commitment fallback must never pick unrelated gather:stone/mine:descend during food_recovery: "+mixBook.progress.commitment.nextAction;
            // (c) Repeated protected_station mine:descend failures trigger clean strategy switch instead of infinite 0-step loop!
            var protBook=new ExperienceBook();
            protBook.progress.syncObjective("upgrade:diamond_pickaxe","Upgrade to diamond_pickaxe","diamond_pickaxe crafted",
                2,5,0,20,0,82,List.of("mine_descend","explore"),"mine:descend",List.of("mine:descend"),"craft:diamond_pickaxe",false);
            protBook.progress.recordObjectiveAttempt("mine:descend",false,2,0,20,"protected_station",0,82,List.of("mine_descend","explore"),false,64,0);
            protBook.progress.recordObjectiveAttempt("mine:descend",false,2,0,20,"protected_station",0,82,List.of("mine_descend","explore"),false,64,0);
            assert protBook.progress.activeObjective.failedApproaches.contains("mine_descend")
                && "explore".equals(protBook.progress.activeObjective.approach)
                : "Two protected_station mine:descend failures must switch strategy cleanly instead of looping";

            // 28. Codex 16:42 collision-aware bounded pasture verifier (PastureRules):
            // (a) Valid 5x5 fenced pen with closed gate -> valid=true, interiorArea=9, gateCount=1
            var penGrid=new PastureRules.Cell[7][7];
            for(int x=0;x<7;x++) for(int z=0;z<7;z++) penGrid[x][z]=PastureRules.Cell.FLOOR;
            for(int i=1;i<=5;i++) {
                penGrid[1][i]=PastureRules.Cell.WALL;
                penGrid[5][i]=PastureRules.Cell.WALL;
                penGrid[i][1]=PastureRules.Cell.WALL;
                penGrid[i][5]=PastureRules.Cell.WALL;
            }
            penGrid[3][1]=PastureRules.Cell.GATE;
            var okEnc=PastureRules.verifyEnclosure(penGrid,3,3);
            assert okEnc.valid() && okEnc.interiorArea()==9 && okEnc.gateCount()==1
                : "Valid 5x5 closed-gate pen must verify: "+okEnc;
            // (b) 1-block open gap (12+ loose fences prove nothing!) -> invalid ("open_gap")
            penGrid[5][3]=PastureRules.Cell.FLOOR;
            var gapEnc=PastureRules.verifyEnclosure(penGrid,3,3);
            assert !gapEnc.valid() && "open_gap".equals(gapEnc.reason())
                : "Pen with 1-block gap must fail verification: "+gapEnc;
            penGrid[5][3]=PastureRules.Cell.WALL;
            // (c) Step-out slope block inside/adjacent to fence -> invalid ("step_out_escape")
            penGrid[4][4]=PastureRules.Cell.STEP_OUT;
            var stepEnc=PastureRules.verifyEnclosure(penGrid,3,3);
            assert !stepEnc.valid() && "step_out_escape".equals(stepEnc.reason())
                : "Pen with step-out escape block must fail verification: "+stepEnc;
            penGrid[4][4]=PastureRules.Cell.FLOOR;
            // (d) Sealed box with NO gate -> invalid ("no_gate")
            penGrid[3][1]=PastureRules.Cell.WALL;
            var noGateEnc=PastureRules.verifyEnclosure(penGrid,3,3);
            assert !noGateEnc.valid() && "no_gate".equals(noGateEnc.reason())
                : "Enclosure without a fence gate must fail verification: "+noGateEnc;

            // 29. Self-chosen cow ranching loop, breeding-pair conservation, Mind herd parsing, & diary deduplication:
            var herdIdea=Mind.parse("{\"goal\":\"Lure cow to pasture\",\"action\":\"herd:cow\",\"journal\":\"Bringing a cow home.\"}");
            assert "herd".equals(herdIdea.action()) && "cow".equals(herdIdea.target()) : "Mind must parse herd:cow cleanly";
            assert PastureRules.isRanchProjectText("Build Fenced Cow Pasture") && !PastureRules.isRanchProjectText("Mine Iron Ore");
            var ranchBook=new ExperienceBook();
            var ranchAvail=new ArrayList<>(List.of("hunt:cow","herd:cow","breed:cow","move:explore"));
            var ranchAdv=new ProjectAdvisor(ranchBook,new ProjectAdvisor.Situation(sitePt,85,20,18,3,3,1,true,false,10,0,false,false),ranchAvail);
            ranchAdv.ranching(true,"-155, 62, -90",2,0,6,true);
            var ranchRep=ranchAdv.plan("rxdr",false);
            assert ranchAvail.getFirst().equals("breed:cow") && ranchAvail.indexOf("herd:cow")<ranchAvail.indexOf("hunt:cow")
                && String.valueOf(ranchRep.get("herdStatus")).contains("conserve breeding pair")
                : "Self-chosen cow ranch must prioritize breed:cow & herd:cow and conserve last 2 breeders: "+ranchAvail;
            // Diary deduplication across ALL stored entries (stops 6 identical poetic paragraphs!):
            var ms=new Mindset();
            ms.applyPonder(new Mind.PonderResult("Damp earth clings to my boots by the riverside.",
                "Ambitious rancher",List.of("Build cow ranch"),List.of(),"","Cow Ranch",List.of("Build pen"),0,
                List.of("Rule A"),Map.of(),null,false,"continue"),100,0,70,0);
            ms.applyPonder(new Mind.PonderResult("A completely new reflection about forging iron armor underground.",
                "Ambitious rancher",List.of("Build cow ranch"),List.of(),"","Cow Ranch",List.of("Build pen"),0,
                List.of("Rule A"),Map.of(),null,false,"continue"),200,0,70,0);
            ms.applyPonder(new Mind.PonderResult("Damp earth clings to my boots by the quiet riverside!",
                "Ambitious rancher",List.of("Build cow ranch"),List.of(),"","Cow Ranch",List.of("Build pen"),0,
                List.of("Rule A"),Map.of(),null,false,"continue"),300,0,70,0);
            assert ms.diary.size()==2 : "Duplicate diary prose across history must be skipped: "+ms.diary;

            // 30. Codex 17:05 Bounded Motivational Heuristics & Externally Verified Aspirations:
            var mot=new MotivationState();
            var live0=new LinkedHashMap<String,Integer>(Map.of("armor_score",0,"pick_tier",3,"deep_mine_y",64,"bread_crafted",1));
            mot.migrateLegacyIfNeeded(42,20,90,20,live0);
            assert mot.migrated && mot.chronicStressInt()<=MotivationState.CHRONIC_STRESS_CAP
                : "Migration must initialize bounded stress without fear lock: "+mot.chronicStressInt();
            // (a) Productive repetition MUST NOT be punished by low novelty!
            for(int i=0;i<10;i++) mot.recordActionOutcome("farm:harvest",true,"");
            assert mot.driveInt()>=50 : "Productive harvesting repetition must not drain drive: "+mot.driveInt();
            // Unproductive repetition DOES drain drive (raising derived boredom)
            int driveBeforeStall=mot.driveInt();
            for(int i=0;i<5;i++) mot.recordActionOutcome("move:explore",false,"");
            assert mot.driveInt()<driveBeforeStall-15 && mot.derivedBoredom(0,false)>55
                : "Unproductive repetition must lower drive and raise derived boredom";
            // (b) Whitelist + reject invented, impossible, and already-met aspirations:
            var cands=mot.eligibleCandidates(live0,false,0,0,false,0,0);
            assert !mot.proposeAspiration("invented_metric","Win","why",cands,1,1) : "Invented metric must be rejected";
            assert !mot.proposeAspiration("herd_calves","Breed calf","why",cands,1,1) : "Impossible herd_calves without pen must be rejected";
            assert !mot.proposeAspiration("pick_tier","Iron pick","why",
                mot.eligibleCandidates(Map.of("armor_score",15,"pick_tier",4,"deep_mine_y",-50,"bread_crafted",10),false,0,0,false,0,0),1,1)
                : "Already-met pick_tier=4 must be rejected";
            // Valid next-rung armor aspiration (0 -> 6)
            assert mot.proposeAspiration("armor_score","Forge iron armor","stop dying to skeletons",cands,1,2)
                && mot.activeAspiration!=null && mot.activeAspiration.target==6;
            // (c) Interrupted aspiration survives survival detour AND JSON save/reload, then resumes!
            assert !mot.evaluateExternal(live0,true,3) && mot.activeAspiration.pausedForSurvival;
            Path motFile=Files.createTempDirectory("steve-mot").resolve("mindset.json");
            try {
                var savedMs=new Mindset();
                savedMs.motivation=mot;
                Files.writeString(motFile,Mindset.JSON.toJson(savedMs));
                var reloadedMs=Mindset.load(motFile);
                mot=reloadedMs.motivation;
                assert mot.activeAspiration!=null && "armor_score".equals(mot.activeAspiration.metricId)
                    && mot.activeAspiration.target==6 : "Interrupted aspiration must persist across reload";
            } finally {
                Files.deleteIfExists(motFile);
                Files.deleteIfExists(motFile.getParent());
            }
            // (d) Survival override: while starving (food=4, meals=0), aspiration MUST NOT outrank survival/food actions!
            var survAvail=new ArrayList<>(List.of("craft:iron_chestplate","farm:harvest","move:explore"));
            var survAdv=new ProjectAdvisor(ranchBook,new ProjectAdvisor.Situation(sitePt,87,12,4,0,3,0,true,false,60,10,false,false),survAvail);
            survAdv.survival(new RecipePriorities(),Map.of(),true);
            survAdv.applyMotivation(mot);
            survAdv.plan("rxdr",false);
            assert survAvail.getFirst().equals("farm:harvest") && !survAvail.contains("craft:iron_chestplate")
                : "Survival/food must always outrank aspiration: "+survAvail;
            // When safe & fed, bounded motivation tie-break lifts matching aspiration action cleanly!
            var safeAvail=new ArrayList<>(List.of("move:explore","craft:iron_chestplate"));
            mot.evaluateExternal(live0,false,4);
            var safeAdv=new ProjectAdvisor(ranchBook,new ProjectAdvisor.Situation(sitePt,87,20,18,3,3,0,true,false,40,10,false,false),safeAvail);
            safeAdv.applyMotivation(mot);
            safeAdv.plan("rxdr",false);
            assert safeAvail.getFirst().equals("craft:iron_chestplate")
                : "When safe and fed, bounded aspiration tie-break should prioritize matching action: "+safeAvail;
            // (e) External completion + out-of-order/duplicate callback safety + drop/re-equip anti-exploit!
            double fulfBefore=mot.fulfillment;
            double stressBefore=mot.chronicStress;
            var liveMet=new LinkedHashMap<String,Integer>(Map.of("armor_score",6,"pick_tier",3,"deep_mine_y",64,"bread_crafted",1));
            assert mot.evaluateExternal(liveMet,false,10) : "First verified armor>=6 must complete aspiration";
            assert mot.activeAspiration==null && mot.fulfillment>fulfBefore+15 && mot.chronicStress<stressBefore-10
                : "Verified aspiration completion must raise fulfillment and relieve chronic stress";
            double fulfAfter=mot.fulfillment;
            // Out-of-order (seq=9) and duplicate (seq=10) callbacks MUST be ignored!
            assert !mot.evaluateExternal(liveMet,false,9) && !mot.evaluateExternal(liveMet,false,10)
                && Math.abs(mot.fulfillment-fulfAfter)<0.001 : "Out-of-order/duplicate callbacks must not double-reward";
            // Drop/unequip armor (armor_score -> 0) and re-equip (armor_score -> 6) MUST NOT re-allow or retrigger armor_score:6!
            assert !mot.evaluateExternal(Map.of("armor_score",0),false,11);
            var afterUnequipCands=mot.eligibleCandidates(Map.of("armor_score",0,"pick_tier",3,"deep_mine_y",64,"bread_crafted",1),false,0,0,false,0,0);
            assert afterUnequipCands.stream().noneMatch(c->"armor_score".equals(c.metricId()) && c.target()==6)
                : "Monotonic highWater must prevent unequip/re-equip retrigger of armor_score:6";
            assert !mot.proposeAspiration("armor_score","Re-equip cheese","exploit",
                List.of(new MotivationState.Candidate("armor_score","gear",0,6,"fake")),2,12)
                : "Completed aspiration key armor_score:6 must never retrigger via drop/re-equip";
            // (f) Active-elapsed-time hedonic adaptation + fast acute vs slow chronic stress + bounded bond:
            mot.acuteStress=80;
            mot.chronicStress=75;
            mot.bond=70;
            for(int i=0;i<20;i++) mot.tickActive(15,false,20f,18,true,false,false);
            assert mot.acuteStressInt()==0 : "Acute stress must decay fast once safe: "+mot.acuteStressInt();
            assert mot.chronicStressInt()<65 : "Chronic stress must recover steadily when safe/fed (no fear lock): "+mot.chronicStressInt();
            assert mot.fulfillment<fulfAfter-5 : "Fulfillment must hedonically adapt back toward baseline over active time";
            assert mot.bondInt()<60 : "Bond must decay gently back toward baseline (never permanent following): "+mot.bondInt();

            for(String destination:List.of("farm","bed","camp","furnace","land","death_loot")) {
                assert !ActionHistory.openEndedTravel(destination);
            }
            assert ProjectProgress.ranchStage(true,4,0)==2;
            assert ProjectProgress.ranchStage(false,2,1)==0;
            assert ProjectProgress.ranchStage(true,2,1)==3;
            assert !ProjectProgress.pursueRanch(true,true,false,true,true,List.of("mine:vein","move:explore"));
            assert !ProjectProgress.pursueRanch(false,false,false,false,true,List.of("move:explore","ponder"));
            assert ProjectProgress.pursueRanch(true,true,false,false,true,List.of("build:work"));
            assert ProjectProgress.pursueRanch(false,false,true,false,true,List.of("breed:cow"));
            assert ProjectAdvisor.needsDiggingPick(65,3,15,250,1,1);
            assert !ProjectAdvisor.needsDiggingPick(-40,3,15,250,1,1);
            assert !ProjectAdvisor.needsDiggingPick(65,3,15,250,2,1);
            assert !ProjectAdvisor.needsDiggingPick(65,3,15,250,1,0);
            assert !ProjectAdvisor.needsDiggingPick(65,4,15,1500,1,2);
            assert ProjectAdvisor.needsSparePick(65,2,131,1,2,4);
            assert !ProjectAdvisor.needsSparePick(20,2,131,1,2,4);
            assert !ProjectAdvisor.needsSparePick(65,2,131,2,2,4);
            assert !ProjectAdvisor.needsSparePick(65,2,131,1,3,4);
            assert !ProjectAdvisor.needsSparePick(65,3,131,1,2,4);
            assert !ActionHistory.needsStone(28,Map.of("acacia_fence",3),false);
            assert ActionHistory.needsStone(28,Map.of("cobblestone",4),false);
            assert ActionHistory.needsStone(14,Map.of(),true);
            assert ActionHistory.needsStone(2,Map.of(),false);
            assert ActionHistory.stoneSource(true,true,false,false).equals("gather:stone");
            assert ActionHistory.stoneSource(true,true,true,false).equals("mine:stone");
            assert ActionHistory.stoneSource(true,false,false,false).equals("mine:stone");
            assert ActionHistory.stoneSource(true,true,true,true).isEmpty();
            assert ActionHistory.stoneSource(false,true,false,false).isEmpty();
            assert ActionHistory.openEndedTravel("explore");
            assert !ActionHistory.verifiedExcursion("explore",0,0);
            assert !ActionHistory.verifiedExcursion("east",0.7,0);
            assert ActionHistory.verifiedExcursion("explore",6,-8);
            assert !ActionHistory.verifiedExcursion("bed",20,0);
            assert PastureRules.canExtendBank(2,2,true,false);
            assert !PastureRules.canExtendBank(0,4,true,false);
            assert !PastureRules.canExtendBank(1,1,true,false);
            assert !PastureRules.canExtendBank(1,2,false,false);
            assert !PastureRules.canExtendBank(1,2,true,true);
            assert !PastureRules.canCompost(37,-1) && PastureRules.canCompost(38,0);
            assert PastureRules.canCompost(19,6) && !PastureRules.canCompost(18,6);
            assert PastureRules.canCompost(0,8);
            assert PastureRules.primaryPlot(List.of(1,2,8,9,10,16),i->List.of(i-1,i+1)).equals(Set.of(8,9,10));
            assert PastureRules.primaryPlot(List.of(10,9,2,1),i->List.of(i-1,i+1)).equals(Set.of(9,10));
            // 31. Codex 17:56 Work Order — Sustainable Farm & Livestock Regressions:
            // (a) Edge-connected hydrated crop counter separates connected vs isolated vs empty soil vs dry crops!
            var fieldGrid=new PastureRules.PlotState[7][7];
            for(int x=0;x<7;x++) for(int z=0;z<7;z++) fieldGrid[x][z]=PastureRules.PlotState.OTHER;
            // 4 edge-connected hydrated crops (1 mature) + 1 isolated crop + 2 empty farmland + 2 dry crops + 3 expandable adjacent
            fieldGrid[2][2]=PastureRules.PlotState.MATURE_HYDRATED_CROP;
            fieldGrid[2][3]=PastureRules.PlotState.HYDRATED_CROP;
            fieldGrid[3][2]=PastureRules.PlotState.HYDRATED_CROP;
            fieldGrid[3][3]=PastureRules.PlotState.HYDRATED_CROP;
            fieldGrid[6][6]=PastureRules.PlotState.HYDRATED_CROP; // isolated 1-tile outpost
            fieldGrid[1][2]=PastureRules.PlotState.EMPTY_FARMLAND;
            fieldGrid[1][3]=PastureRules.PlotState.EMPTY_FARMLAND;
            fieldGrid[2][1]=PastureRules.PlotState.DRY_CROP;
            fieldGrid[3][1]=PastureRules.PlotState.DRY_CROP;
            fieldGrid[4][2]=PastureRules.PlotState.EXPANDABLE;
            fieldGrid[4][3]=PastureRules.PlotState.EXPANDABLE;
            fieldGrid[2][4]=PastureRules.PlotState.EXPANDABLE;
            var fr=PastureRules.analyzeField(fieldGrid);
            assert fr.connectedPlanted()==4 && fr.connectedMature()==1 && fr.isolatedPlanted()==1
                && fr.emptyFarmland()==2 && fr.dryCrops()==2 && fr.expandableAdjacent()==3 && !fr.terrainLimited()
                : "Edge-connected hydrated analysis mismatch: "+fr;
            // Unloaded = unknown (never completes!), and old achievement NEVER bypasses 8/18 target!
            assert !PastureRules.farmTargetMet(false,20,PastureRules.FARM_CHECKPOINT_CROPS) : "Unloaded field must never count as complete";
            assert !PastureRules.farmTargetMet(true,4,PastureRules.FARM_CHECKPOINT_CROPS) : "4 crops must not satisfy >=8 checkpoint";

            // (b) 4 plants + 32 seeds + hoe + nutrition < 12 with safe hunger (hp=18, food=10, daylight):
            //     keeps farm:plant and farm:till eligible during ordinary food_recovery & blocks walking away mid-batch!
            var sustBook=new ExperienceBook();
            sustBook.progress.achievements.add("achieved Plant a renewable crop plot"); // old achievement must NOT bypass!
            var mainPt=new ExperienceBook.Point("minecraft:overworld",-154,62,-89);
            var outpostPt=new ExperienceBook.Point("minecraft:overworld",-192,60,-78);
            sustBook.see("farm",mainPt,90,Map.of("connected",4,"crops",4,"mature",1,"maxAge",7,"irrigated",6));
            sustBook.selectOrKeepMainFarm(mainPt,mainPt,90);
            sustBook.see("farm",new ExperienceBook.Point("minecraft:overworld",-147,62,-94),90,Map.of("crops",6));
            assert sustBook.selectOrKeepMainFarm(mainPt,mainPt,90).at().equals(mainPt);
            // Interruption / restart persistence: reload JSON and add an outpost -> STILL keeps mainPt!
            Path farmFile=Files.createTempDirectory("steve-mainfarm").resolve("exp.json");
            try {
                sustBook.save(farmFile);
                sustBook=ExperienceBook.load(farmFile);
                sustBook.see("farm",outpostPt,91,Map.of("connected",1,"crops",1,"mature",0,"maxAge",1,"irrigated",2));
                var kept=sustBook.selectOrKeepMainFarm(outpostPt,mainPt,91);
                assert kept!=null && kept.at().equals(mainPt) : "Main field must persist & resume across restart: "+kept;
            } finally {
                Files.deleteIfExists(farmFile);
                Files.deleteIfExists(farmFile.getParent());
            }
            var expandAvail=new ArrayList<>(List.of("gather:logs","build:work","hunt:sheep","move:explore","farm:till","farm:plant","farm:harvest"));
            assert MotionWindow.followCommitment("move:bed",true,false,"");
            assert !MotionWindow.followCommitment("move:bed",true,true,"");
            assert !MotionWindow.followCommitment("move:bed",true,false,"move:bed -> FAIL:unreachable");
            assert !MotionWindow.followCommitment("move:explore",true,false,"");
            var motionTest=new MotionWindow();
            for(int i=0;i<8;i++) motionTest.sample(i,-583.075,65+i%2,2455.925,true,true,"move:camp");
            assert motionTest.stuck : "Fence collision and repeated jumping must not count as travel";
            motionTest.sample(8,-580,65,2455,true,false,"move:camp");
            assert !motionTest.stuck;
            for(int i=9;i<20;i++) motionTest.sample(i,-580,65,2455,false,true,"craft:bread");
            assert !motionTest.stuck;
            assert MotionWindow.routine("craft:bread",false,false);
            assert !MotionWindow.routine("gather:logs",true,false);
            assert !MotionWindow.routine("gather:stone",false,true);
            assert !MotionWindow.routine("mine:descend",false,false);
            var stuckArea=new ExperienceBook();
            var retryActions=List.of("hunt:sheep","move:camp","move:explore");
            retryActions.forEach(stuckArea.progress::finished);
            var routes=new ArrayList<>(retryActions);
            routes.add("move:east");
            var daylight=new ProjectAdvisor.Situation(mainPt,92,13,17,0,0,0,false,false,20,0,false,false);
            new ProjectAdvisor(stuckArea,daylight,routes).retryElsewhere(retryActions);
            assert routes.equals(List.of("move:east"));
            var cookChoices=new ArrayList<>(List.of("hunt:pig","gather:stone","move:explore"));
            var cookPlan=new ProjectAdvisor(stuckArea,daylight,cookChoices);
            cookPlan.cookingRoute(1,0,"gather:stone");
            assert cookChoices.contains("hunt:pig");
            cookPlan.cookingRoute(13,0,"gather:stone");
            assert !cookChoices.contains("hunt:pig") && cookChoices.contains("gather:stone");
            var onlyHunt=new ArrayList<>(List.of("hunt:pig","rest"));
            new ProjectAdvisor(stuckArea,daylight,onlyHunt).cookingRoute(4,0,null);
            assert onlyHunt.contains("hunt:pig");
            var trapped=new ArrayList<>(retryActions);
            new ProjectAdvisor(stuckArea,daylight,trapped).retryElsewhere(retryActions);
            assert trapped.equals(retryActions);
            var atNight=new ArrayList<>(retryActions);
            atNight.add("move:east");
            new ProjectAdvisor(stuckArea,new ProjectAdvisor.Situation(mainPt,92,13,17,0,0,0,false,true,20,0,false,false),atNight).retryElsewhere(retryActions);
            assert atNight.contains("move:camp");
            var safeRecoverySit=new ProjectAdvisor.Situation(mainPt,92,18,10,0,3,1,true,false,40,10,false,false);
            var expandAdv=new ProjectAdvisor(sustBook,safeRecoverySit,expandAvail);
            expandAdv.survival(new RecipePriorities(),Map.of(),true);
            expandAdv.sustainableFarming(true,fr,32,true,PastureRules.safeToExpandFarm(18f,10,false,false),mainPt.coords(),4,1,0);
            expandAdv.plan("rxdr",false);
            assert expandAvail.contains("farm:till") && expandAvail.contains("farm:plant")
                && expandAvail.getFirst().equals("farm:harvest")
                && expandAvail.indexOf("farm:plant")<expandAvail.indexOf("hunt:sheep")
                && expandAvail.indexOf("farm:till")<expandAvail.indexOf("gather:logs")
                : "Safe visit under nutrition<12 must harvest, plant, and expand before walking away: "+expandAvail;

            // (c) Emergency escape (HP<=9, food<=6, night, danger) ALWAYS interrupts farm expansion!
            assert !PastureRules.safeToExpandFarm(9f,14,false,false);
            assert !PastureRules.safeToExpandFarm(18f,6,false,false);
            assert !PastureRules.safeToExpandFarm(18f,14,true,false);
            assert !PastureRules.safeToExpandFarm(18f,14,false,true);
            var emergAvail=new ArrayList<>(List.of("farm:till","farm:plant","move:land","interact:bed"));
            var emergAdv=new ProjectAdvisor(sustBook,new ProjectAdvisor.Situation(mainPt,92,8,5,0,3,1,true,true,40,10,false,false),emergAvail);
            emergAdv.survival(new RecipePriorities(),Map.of(),true);
            emergAdv.sustainableFarming(true,fr,32,true,false,mainPt.coords(),4,1,0);
            emergAdv.plan("rxdr",false);
            assert emergAvail.getFirst().equals("move:land") && emergAvail.indexOf("interact:bed")<emergAvail.indexOf("farm:till")
                : "Emergency escape/safety must always interrupt farm expansion: "+emergAvail;

            // (d) Losing a breeder (adults drop to 1) re-protects remaining breeding cow & prioritizes herd:cow even without LLM saying 'ranch'!
            var lossAvail=new ArrayList<>(List.of("hunt:cow","herd:cow","move:explore"));
            var lossAdv=new ProjectAdvisor(sustBook,new ProjectAdvisor.Situation(mainPt,92,20,18,3,3,1,true,false,40,10,false,false),lossAvail);
            lossAdv.ranching(true,"-150, 62, -85",1,0,4,false,true,15,"");
            var lossRep=lossAdv.plan("rxdr",false);
            assert lossAvail.getFirst().equals("herd:cow") && lossAvail.indexOf("herd:cow")<lossAvail.indexOf("hunt:cow")
                && String.valueOf(lossRep.get("herdStatus")).contains("need 1 more adult cow")
                : "Losing a breeder must protect remaining cow and prioritize herd:cow: "+lossAvail;
            // (e) Non-home cow pen blueprint anchors locally near cows/farm, NOT 200 blocks away at an old scouted base!
            var penMs=new Mindset();
            penMs.hasScoutedSite=true; penMs.siteX=33; penMs.siteY=73; penMs.siteZ=-30;
            var penBp=new Mindset.BuildBlueprint();
            penBp.name="Riverside Cow Pen"; penBp.isHome=false;
            var op1=new Mindset.BuildOp(); op1.op="walls"; op1.block="oak_fence"; op1.from=List.of(0,0,0); op1.to=List.of(4,0,4);
            var op2=new Mindset.BuildOp(); op2.op="place"; op2.block="oak_fence_gate"; op2.at=List.of(2,0,0);
            penBp.ops=List.of(op1,op2);
            penMs.applyPonder(new Mind.PonderResult("Building a pen right where the cows graze.",
                "Practical farmer",List.of("Raise cows"),List.of(),"","Cow Pen",List.of("Build pen"),0,
                List.of(),Map.of(),penBp,false,"build:work"),400,-154,62,-89);
            assert penMs.activeBuild!=null && Math.abs(penMs.activeBuild.anchorX-(-156))<=2 && penMs.activeBuild.anchorY==62
                : "Non-home cow pen must anchor locally near farm/cows, not 200m away at old site: "+
                  (penMs.activeBuild!=null?penMs.activeBuild.anchorX+","+penMs.activeBuild.anchorY+","+penMs.activeBuild.anchorZ:"null");

            // 32. Codex 19:05 + rxdr 19:09 — Avoid move:farm<->explore ping-pong on recently inspected immature field,
            //     release 85m farm leash when local wildlife is hunted out, and surface real farm-vs-animals choice!
            assert PastureRules.shouldStayNearFarm(true,0,false) : "Fresh food search may check local area around farm first";
            assert !PastureRules.shouldStayNearFarm(true,2,false) : "After 2 empty local legs, 85m leash must release for outward herd search";
            assert PastureRules.shouldStayNearFarm(true,3,true) : "Live local animal trail still allows staying nearby";
            var pingAvail=new ArrayList<>(List.of("move:farm","move:explore","move:north"));
            var pingAdv=new ProjectAdvisor(sustBook,new ProjectAdvisor.Situation(mainPt,97,20,6,0,3,1,true,false,40,10,false,false),pingAvail);
            pingAdv.foodStrategy(true,false,2,5,4,false,"{west=251}");
            var pingRep=pingAdv.plan("rxdr",false);
            assert pingAvail.getFirst().equals("move:explore") && pingAvail.indexOf("move:explore")<pingAvail.indexOf("move:farm")
                && String.valueOf(pingRep.get("foodChoice")).contains("hunted out")
                : "Recently inspected immature field with no work must yield to outward expedition: "+pingAvail;

            // 33. Codex 20:02 Modpack / Shared-World Ownership Safeguards:
            // (a) Foreign/village farms must NOT count as owned when ownedFarms is empty or far away; own farm accepted!
            var plots=PastureRules.LOCAL_PLOTS;
            assert plots.getFirst().distanceSquared()==0 && plots.getLast().distanceSquared()==324;
            assert plots.size()<300 && plots.contains(new PastureRules.Offset(2,-4));
            for(int i=1;i<plots.size();i++) assert plots.get(i).distanceSquared()>=plots.get(i-1).distanceSquared();
            assert PastureRules.usableFootprint(121,-1,1,0,20);
            assert !PastureRules.usableFootprint(121,-6,20,10,110);
            assert !PastureRules.usableFootprint(121,0,0,1,0);
            assert !PastureRules.usableFootprint(121,0,1,0,90);
            assert PastureRules.villageBedAvailable(14000,false,true,true);
            assert !PastureRules.villageBedAvailable(14000,true,true,true);
            assert !PastureRules.villageBedAvailable(14000,false,false,true);
            assert !PastureRules.villageBedAvailable(14000,false,true,false);
            assert !PastureRules.villageBedAvailable(26000,false,true,true);
            var tileBook=new ExperienceBook();
            assert !tileBook.tends("local",mainPt,null);
            tileBook.tendedTiles.put(ExperienceBook.tileKey("local",mainPt),"minecraft:wheat");
            assert tileBook.tends("local",mainPt,"minecraft:wheat");
            assert !tileBook.tends("local",new ExperienceBook.Point(mainPt.dimension(),mainPt.x()+1,mainPt.y(),mainPt.z()),null);
            assert !tileBook.tends("local",new ExperienceBook.Point(mainPt.dimension(),mainPt.x(),mainPt.y()+1,mainPt.z()),null);
            assert !tileBook.tends("other",mainPt,null);
            assert !tileBook.tends("local",mainPt,"minecraft:carrots");
            // (b) Named, tamed/pet, and penned livestock must ALWAYS be protected from hunting; wild unpenned allowed!
            assert PastureRules.isProtectedPrey(true,false,false) : "Named livestock must be protected";
            assert PastureRules.isProtectedPrey(false,true,false) : "Tamed/pet livestock must be protected";
            assert PastureRules.isProtectedPrey(false,false,true) : "Penned livestock must be protected";
            assert !PastureRules.isProtectedPrey(false,false,false) : "Wild unpenned unnamed livestock remains huntable";
            // (c) Village/structure blocks and station floors must be protected from breaking!
            assert PastureRules.isForeignStructureProtected(true,false,true) : "Station floors must always be protected";
            assert PastureRules.isForeignStructureProtected(false,true,false) : "Village/structure blocks must be protected";
            assert !PastureRules.isForeignStructureProtected(false,false,false) : "Wild forest/cave blocks remain gatherable";

            // 34. Universal unknown/modded mob close-in, climb, damage wake-up & persistent mob-trait memory:
            assert !ExperienceBook.shouldWakeFromIgnore(8.5,65.0,9.0,65.0,69.0,false) : "Blocked mob below fence stays ignored";
            assert ExperienceBook.shouldWakeFromIgnore(6.9,65.0,9.0,65.0,69.0,false) : "Mob closing >=2m wakes immediately";
            assert ExperienceBook.shouldWakeFromIgnore(8.0,68.5,9.0,65.0,69.0,false) : "Mob climbing to player Y wakes immediately";
            assert ExperienceBook.shouldWakeFromIgnore(3.9,65.0,5.0,65.0,69.0,false) : "Mob within 4m wakes immediately";
            assert ExperienceBook.shouldWakeFromIgnore(12.0,65.0,12.0,65.0,69.0,true) : "Any player damage wakes all ignores";
            var mobBook=new ExperienceBook();
            assert mobBook.noteMobTrait("modpack:shadow_stalker",true,0.0,1);
            assert !mobBook.noteMobTrait("modpack:shadow_stalker",true,7.5,2) : "Second breach should not re-trigger newlyBreached";
            assert mobBook.mobCanBreach("modpack:shadow_stalker") && mobBook.mobHitsHard("modpack:shadow_stalker");
            assert !mobBook.dangerousMobNotes().isEmpty() && mobBook.dangerousMobNotes().getFirst().contains("shadow_stalker");
            for(int i=0;i<40;i++) mobBook.noteMobTrait("modpack:mob_"+i,false,6.0,2);
            assert mobBook.mobTraits.size()<=32 : "Mob trait memory must stay bounded <=32";
            Path mobFile=file.resolveSibling("mob-traits-test.json");
            mobBook.save(mobFile);
            var reloadedMobBook=ExperienceBook.load(mobFile);
            assert reloadedMobBook.mobTraits!=null && reloadedMobBook.mobTraits.size()==mobBook.mobTraits.size();
            Files.deleteIfExists(mobFile);

            // 35. Codex 07:58 Generalized short persistent dependency commitment for carried gear inputs:
            // Carrying 1 iron_ingot + 3 raw_iron + 2 stick at stone tier -> commits to smelt:raw_iron (or move:furnace across station travel)
            // and protects against irrelevant quick guesses (craft:wooden_axe, craft:acacia_fence_gate, build:work) until iron_pickaxe is crafted!
            var depIdx=new RecipePriorities();
            depIdx.smeltInputs.put("iron_ingot",List.of("raw_iron"));
            depIdx.add(new RecipePriorities.Recipe("iron_pickaxe",List.of(List.of("iron_ingot"),List.of("iron_ingot"),
                List.of("iron_ingot"),List.of("stick"),List.of("stick")),3,0,true));
            var depBag=Map.of("iron_ingot",1,"raw_iron",3,"stick",2,"cobblestone",64);
            var depNeed=depIdx.nearestTierUpgrade(2,depBag,Set.of(),List.of("smelt:raw_iron"));
            assert depNeed!=null && "iron_pickaxe".equals(depNeed.output());
            // (a) Furnace local: commits to smelt:raw_iron and prunes irrelevant craft:wooden_axe / craft:acacia_fence_gate / build:work!
            var depBook=new ExperienceBook();
            var depAvail=new ArrayList<>(List.of("craft:wooden_axe","craft:acacia_fence_gate","build:work","smelt:raw_iron","interact:bed","ponder"));
            var depSit=new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",-573,65,2452),18,20,20,6,2,1,true,false,10,0,false,false);
            assert ProjectAdvisor.prospectLayer(3,15,80)==-50;
            assert ProjectAdvisor.prospectLayer(3,15,35)==16;
            assert ProjectAdvisor.prospectLayer(2,15,100)==16;
            assert ProjectAdvisor.prospectLayer(3,4,200)==16;
            var cargo=new ArrayList<>(List.of("mine:branch","mine:surface","interact:bed","store:deposit","move:range"));
            var cargoAdv=new ProjectAdvisor(new ExperienceBook(),depSit,cargo);
            cargoAdv.inventoryPressure(1,360);
            cargoAdv.plan("rxdr",false);
            assert cargo.getFirst().equals("store:deposit") && cargo.containsAll(List.of("interact:bed","mine:surface"));
            assert !cargo.contains("mine:branch") && !cargo.contains("move:range");
            var stranded=new ArrayList<>(List.of("mine:branch","mine:surface"));
            new ProjectAdvisor(new ExperienceBook(),depSit,stranded).inventoryPressure(0,360);
            assert stranded.contains("mine:branch");
            var cargoBook=new ExperienceBook();
            var nearSite=new ExperienceBook.Point("minecraft:overworld",-513,65,2452);
            var oldSite=new ExperienceBook.Point("minecraft:overworld",-403,65,2452);
            cargoBook.see("home",nearSite,1,null);
            cargoBook.see("home",oldSite,2,null);
            var underground=new ExperienceBook.Point("minecraft:overworld",-513,40,2452);
            assert !BaseDiary.nearbyStorage(nearSite,underground);
            cargoBook.see("chest",underground,3,Map.of("diamond",1));
            cargoBook.see("chest",oldSite,3,Map.of());
            cargoBook.see("chest",oldSite,3,Map.of("bread",2));
            cargoBook.see("chest",oldSite,4,null);
            cargoBook.bases.observe(cargoBook,depSit.here(),4);
            var travel=new ArrayList<>(cargoBook.bases.returns(depSit.here(),5,cargoBook));
            travel.addAll(List.of("move:range","hunt:sheep","craft:chest","interact:bed"));
            var shortTrip=new ProjectAdvisor(cargoBook,depSit,new ArrayList<>(travel));
            shortTrip.inventoryPressure(0,40);
            assert !shortTrip.plan("rxdr",false).containsKey("cargoStep");
            var pack=new ProjectAdvisor(cargoBook,depSit,travel);
            pack.inventoryPressure(0,360);
            String go=(String)pack.plan("rxdr",false).get("cargoStep");
            assert go!=null && cargoBook.bases.resolve(go.substring(5),depSit.here()).at.equals(oldSite);
            assert !travel.contains("hunt:sheep") && travel.contains("interact:bed");
            cargoBook.see("home",depSit.here(),6,null);
            cargoBook.bases.observe(cargoBook,depSit.here(),6);
            var localPack=new ProjectAdvisor(cargoBook,depSit,travel);
            localPack.inventoryPressure(1,360);
            assert "craft:chest".equals(localPack.plan("rxdr",false).get("cargoStep"));
            var depAdv=new ProjectAdvisor(depBook,depSit,depAvail);
            depAdv.upgrade(depNeed,depIdx.next(depNeed.output(),depBag,depAvail));
            depAdv.upgradeDependency(depIdx,depBag,depNeed,false);
            depAdv.syncCommitment("day","River Ranch Pasture");
            var depRep=depAdv.plan("rxdr",false);
            assert depAvail.getFirst().equals("smelt:raw_iron") : "Must prioritize smelt:raw_iron when 1 ingot + 3 raw held: "+depAvail;
            assert !depAvail.contains("craft:wooden_axe") && !depAvail.contains("craft:acacia_fence_gate") && !depAvail.contains("build:work")
                : "Irrelevant quick guesses must be pruned while processing carried iron_pickaxe inputs: "+depAvail;
            assert depAvail.contains("interact:bed") && "smelt:raw_iron".equals(depBook.progress.commitment.nextAction)
                : "Commitment must lock onto smelt:raw_iron while preserving safety/bed: "+depRep;
            // (b) Across station travel (no local furnace, move:furnace available): commits to move:furnace!
            var depTravelAvail=new ArrayList<>(List.of("craft:wooden_axe","build:work","move:furnace","gather:logs"));
            var depTravelAdv=new ProjectAdvisor(new ExperienceBook(),depSit,depTravelAvail);
            depTravelAdv.upgradeDependency(depIdx,depBag,depNeed,false);
            depTravelAdv.plan("rxdr",false);
            assert depTravelAvail.getFirst().equals("move:furnace") && !depTravelAvail.contains("build:work")
                : "Across station travel, dependency commitment must route move:furnace first: "+depTravelAvail;
            // (c) Once smelted (3 iron_ingot + 2 stick): commits to craft:iron_pickaxe!
            var depReadyBag=Map.of("iron_ingot",3,"stick",2);
            var depReadyNeed=depIdx.nearestTierUpgrade(2,depReadyBag,Set.of(),List.of("craft:iron_pickaxe"));
            var depReadyAvail=new ArrayList<>(List.of("craft:wooden_axe","build:work","craft:iron_pickaxe"));
            var depReadyAdv=new ProjectAdvisor(new ExperienceBook(),depSit,depReadyAvail);
            depReadyAdv.upgradeDependency(depIdx,depReadyBag,depReadyNeed,false);
            depReadyAdv.plan("rxdr",false);
            assert depReadyAvail.getFirst().equals("craft:iron_pickaxe") && !depReadyAvail.contains("craft:wooden_axe")
                : "Once smelted, must lock onto craft:iron_pickaxe: "+depReadyAvail;

            // 36. Worn tier-3 iron pickaxe (25/250) + healthy stone backup (70/131) with 0 iron must NOT deadlock mining or strip mine:cave!
            var wornSit=new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",-598,62,2425),22,20,20,6,3,1,true,false,10,0,false,false);
            var wornAvail=new ArrayList<>(List.of("move:explore","mine:cave","mine:descend","mine:vein"));
            var wornAdv=new ProjectAdvisor(new ExperienceBook(),wornSit,wornAvail);
            wornAdv.mining(depIdx,Map.of("torch",16),25,70,false);
            var wornRep=wornAdv.plan("rxdr",false);
            assert wornAvail.contains("mine:cave") && (wornAvail.getFirst().equals("mine:vein") || wornAvail.getFirst().equals("mine:cave"))
                : "Worn iron pick + healthy stone backup must keep mine:cave and mine for iron/armor: "+wornAvail+" rep="+wornRep;
            assert !String.valueOf(wornRep.get("mining")).startsWith("Before a deep trip")
                : "Must not deadlock with 'Before a deep trip: replace worn pick' when stone backup >=48 dur and 0 iron held: "+wornRep;

            // 37. Codex 09:48 Armor-before-diamonds & secure low-armor night travel:
            // At tier 3 + armor 1, nearestMineableArmorUpgrade picks iron/paladin armor ahead of diamond armor/pickaxe,
            // and low-armor night travel (>90m from bed) prefers immediate shelter over risky long dark sprints!
            var armorIdx=new RecipePriorities();
            armorIdx.smeltInputs.put("iron_ingot",List.of("raw_iron"));
            armorIdx.add(new RecipePriorities.Recipe("iron_boots",List.of(
                List.of("iron_ingot"),List.of("iron_ingot"),List.of("iron_ingot"),List.of("iron_ingot")),0,2,true));
            armorIdx.add(new RecipePriorities.Recipe("diamond_chestplate",List.of(
                List.of("diamond"),List.of("diamond"),List.of("diamond"),List.of("diamond"),
                List.of("diamond"),List.of("diamond"),List.of("diamond"),List.of("diamond")),0,8,true));
            var armNeed=armorIdx.nearestMineableArmorUpgrade(Map.of("iron_ingot",1),Set.of(),List.of("mine:descend"));
            assert armNeed!=null && "iron_boots".equals(armNeed.output())
                : "Under-armored player must target mineable iron armor ahead of diamond armor: "+armNeed;
            var threeIron=Map.of("iron_ingot",3);
            assert armorIdx.armorBeforeReplacement(threeIron,Set.of(),false,2,100,1)==null;
            assert armorIdx.armorBeforeReplacement(threeIron,Set.of(),true,2,25,1)==null;
            assert armorIdx.armorBeforeReplacement(threeIron,Set.of("iron_boots"),true,2,100,1)==null;
            var saveForBoots=armorIdx.armorBeforeReplacement(threeIron,Set.of(),true,2,100,1);
            assert saveForBoots!=null && saveForBoots.output().equals("iron_boots") && saveForBoots.missing()==1;
            var nightLowArmorAvail=new ArrayList<>(List.of("move:bed","shelter","move:explore"));
            var nightLowArmorSit=new ProjectAdvisor.Situation(new ExperienceBook.Point("minecraft:overworld",-539,64,2435),25,20,18,4,3,1,true,true,10,0,false,false);
            var nightLowArmorAdv=new ProjectAdvisor(new ExperienceBook(),nightLowArmorSit,nightLowArmorAvail);
            nightLowArmorAdv.duskSafety(true,"-614, 58, 2436",140);
            nightLowArmorAdv.plan("rxdr",false);
            assert nightLowArmorAvail.getFirst().equals("shelter")
                : "Low-armor (<4) player 140m from bed at night must prefer immediate shelter over risky dark sprint: "+nightLowArmorAvail;

            System.out.println("Closed-loop objective, respawn guard, and strategy-switch tests passed");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(file.getParent());
        }
    }
}
