package companion;

import java.util.*;

final class BrainTestAdaptive {
    static void testCraftEvidence() {
        var memory=new Properties();
        var planner=new AdaptiveMemory();
        var context=new HashMap<String,Object>();
        var options=List.of("craft:stone_pickaxe","move:explore","continue");
        context.put("localStations",List.of("crafting_table (12m)"));
        context.put("active","idle");
        planner.observe(context,new ArrayList<>(options),memory,0);
        planner.chosen("craft:stone_pickaxe");
        context.put("active","craft");
        context.put("inv",Map.of("stick",4));
        context.put("localStations",List.of("crafting_table (11m)"));
        planner.observe(context,new ArrayList<>(options),memory,2);
        assert planner.underway("craft:stone_pickaxe") && !memory.containsKey("adaptive.last");
        planner.completed(false);
        context.put("active","idle");
        context.put("localStations",List.of("crafting_table (10m)","chest (5m)"));
        planner.observe(context,new ArrayList<>(options),memory,3);
        assert memory.getProperty("adaptive.last").equals("craft:stone_pickaxe failed");
        context.put("localStations",List.of("crafting_table (9m)","chest (4m)"));
        var allowed=new ArrayList<>(options);
        planner.observe(context,allowed,memory,4);
        assert !allowed.contains("craft:stone_pickaxe");
        context.put("inv",Map.of("stick",6,"stone_pickaxe",1));
        planner.observe(context,new ArrayList<>(options),memory,70);
        planner.chosen("craft:stone_pickaxe");
        planner.completed(true);
        context.put("inv",Map.of("stick",4,"stone_pickaxe",2));
        planner.observe(context,new ArrayList<>(options),memory,73);
        assert memory.getProperty("adaptive.last").equals("craft:stone_pickaxe +1 stone_pickaxe");
    }
    static void run() {
        testCraftEvidence();
        var planner=new AdaptiveMemory();
        var memory=new Properties();
        var ctx=new HashMap<String,Object>();
        ctx.put("self",Map.of("pickTier",1));
        ctx.put("active","idle");
        ctx.put("area","spawn");
        var options=List.of("gather:stone","farm:seeds","mine:vein","move:explore","mine:surface","rest");
        var available=new ArrayList<>(options);
        planner.observe(ctx,available,memory,0);
        planner.chosen("gather:stone");
        ctx.put("active","gather");
        available.add("continue");
        planner.observe(ctx,available,memory,5);
        assert available.contains("continue") && !available.contains("gather:stone");
        planner.completed(false);
        ctx.put("active","idle");
        available=new ArrayList<>(options);
        planner.observe(ctx,available,memory,10);
        assert !available.contains("gather:stone");
        planner.chosen("farm:seeds");
        planner.completed(false);
        available=new ArrayList<>(options);
        planner.observe(ctx,available,memory,20);
        assert !available.contains("farm:seeds") && !available.contains("gather:stone");
        assert available.contains("mine:surface");
        planner.chosen("mine:vein");
        planner.completed(true);
        ctx.put("inv",Map.of("coal",2,"mod:coal",1));
        available=new ArrayList<>(options);
        planner.observe(ctx,available,memory,25);
        assert memory.getProperty("adaptive.last").contains("+2 coal");
        assert memory.getProperty("adaptive.last").contains("+1 mod:coal");
        assert !memory.getProperty("adaptive.last").contains("iron");
        planner.chosen("mine:vein");
        planner.completed(true);
        planner.observe(ctx,available,memory,27);
        assert !available.contains("mine:vein");
        ctx.put("area","new place");
        available=new ArrayList<>(options);
        planner.observe(ctx,available,memory,30);
        assert available.contains("mine:vein");
        ctx.put("self",Map.of("pickTier",0));
        planner=new AdaptiveMemory();
        planner.observe(ctx,available,memory,0);
        assert ctx.get("strategy").toString().contains("lostTier=1");
        var only=new ArrayList<>(List.of("continue"));
        ctx.put("loopAlert","stuck");
        planner.observe(ctx,only,memory,5);
        assert !only.isEmpty();

        // Surplus bulk terrain (>64 cobble) should not mask unproductive branch-mining loops.
        var bulkCtx=new HashMap<String,Object>();
        bulkCtx.put("self",Map.of("pickTier",2));
        bulkCtx.put("active","idle");
        bulkCtx.put("area","mine");
        bulkCtx.put("inv",Map.of("cobblestone",100));
        var bulkOpts=new ArrayList<>(List.of("mine:branch","mine:descend","mine:surface"));
        var bulkMem=new Properties();
        planner=new AdaptiveMemory();
        planner.observe(bulkCtx,bulkOpts,bulkMem,0);
        planner.chosen("mine:branch");
        planner.completed(true);
        bulkCtx.put("inv",Map.of("cobblestone",118));
        bulkOpts=new ArrayList<>(List.of("mine:branch","mine:descend","mine:surface"));
        planner.observe(bulkCtx,bulkOpts,bulkMem,20);
        assert !bulkOpts.contains("mine:branch");

        // Building places blocks (reducing bag counts); spending blocks during build:work is real progress, not stagnation!
        var buildCtx=new HashMap<String,Object>();
        buildCtx.put("self",Map.of("pickTier",2));
        buildCtx.put("active","build");
        buildCtx.put("area","camp");
        buildCtx.put("inv",Map.of("cobblestone",120,"birch_planks",40));
        var buildOpts=new ArrayList<>(List.of("build:work","gather:logs","move:explore"));
        var buildMem=new Properties();
        planner=new AdaptiveMemory();
        planner.observe(buildCtx,buildOpts,buildMem,0);
        planner.chosen("build:work");
        buildCtx.put("inv",Map.of("cobblestone",113,"birch_planks",40));
        buildOpts=new ArrayList<>(List.of("build:work","gather:logs","move:explore"));
        planner.observe(buildCtx,buildOpts,buildMem,80);
        assert buildOpts.contains("build:work");

        System.out.println("Adaptive planning scenarios passed");
    }
}
