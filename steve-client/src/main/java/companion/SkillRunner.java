package companion;

import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Items;

/**
 * Coordinates Skill selection driven by Needs, RPG ClassBrain, explicit preconditions,
 * bounded backoff cooldowns, and Qwen model choices.
 */
final class SkillRunner {
    final SkillContext ctx;
    private Skill active;
    private final Map<String,Integer> cooldownUntil=new HashMap<>();
    private final Map<String,Integer> failures=new HashMap<>();
    private int lastSetbackLog=-400;
    private boolean alternateReturn;

    SkillRunner(MinecraftClient client,Brain brain,boolean allowWorldModify) {
        this.ctx=new SkillContext(client,brain,allowWorldModify);
    }

    boolean hasActiveSkill() { return active!=null; }
    boolean isResting() { return active instanceof Skills.RestSkill; }
    int campDistance() { return ctx.campDistance(); }

    void stopActive() {
        if(active!=null) {
            active.onStop(ctx);
            active=null;
        }
        ctx.nav.clear();
        ctx.c.options.attackKey.setPressed(false);
    }

    void handleCraftingBench() { ctx.handleCraftingBench(); }
    void handleFurnaceScreen() { ctx.handleFurnaceScreen(); }

    private boolean isCoolingDown(String id) {
        return ctx.ticks<cooldownUntil.getOrDefault(id,0);
    }

    String activeSkillId() { return active==null?"idle":active.id(); }
    boolean isIdleExpected() {
        return active instanceof Skills.RestSkill || active instanceof Skills.SleepSkill ||
               active instanceof Skills.SmeltSkill || active instanceof Skills.CraftGearSkill ||
               active instanceof Skills.DynamicCraftSkill;
    }

    /** Returns only actions whose real-world preconditions are currently satisfiable. */
    List<String> availableActions(ClassBrain.Archetype arch,int caution) {
        var actions=new ArrayList<>(List.of("continue","rest","explore","head"));
        if(ctx.campDistance()>8) actions.add("camp");
        if(new Skills.SleepSkill().canRun(ctx)) actions.add("sleep");
        if(new Skills.LevelUpSkill(arch,caution).canRun(ctx)) actions.add("levelup");
        boolean wantHunt=Combat.countSafeFood(ctx.c.player)<6 || (!ctx.hasBed() && ctx.bestWoolCount()<3);
        if(wantHunt && new Skills.HuntFoodSkill(arch).canRun(ctx)) actions.add("hunt");
        if(ctx.allowWorldModify && ctx.hasShelter()) {
            Skill craft=nextCraftSkill();
            if(craft!=null && craft.canRun(ctx) || !RecipeEngine.craftableNow(ctx.c,1).isEmpty()) actions.add("craft");
            if(new Skills.SmeltSkill().canRun(ctx)) actions.add("smelt");
            if(ctx.hasPickaxe() && ctx.count(Items.COBBLESTONE)<16) actions.add("mine");
        }
        return actions;
    }

    /** Routes a validated model choice (with optional target!) into a Skill if its preconditions hold. */
    boolean direct(String action,String target,ClassBrain.Archetype arch,int caution,boolean forceBreakLoop) {
        // Protect cave/water escape from routine explore, UNLESS Qwen explicitly breaks a loop with "head" or "rest"!
        if(active instanceof Skills.EscapeToSurfaceSkill && !forceBreakLoop && !"head".equals(action)) return false;
        Skill candidate=switch(action) {
            case "head" -> new Skills.HeadDirectionSkill(target);
            case "rest" -> new Skills.RestSkill(240);
            case "camp" -> new Skills.ReturnToCampSkill();
            case "sleep" -> new Skills.SleepSkill();
            case "explore" -> new Skills.ExploreAreaSkill();
            case "levelup" -> new Skills.LevelUpSkill(arch,caution);
            case "hunt" -> new Skills.HuntFoodSkill(arch);
            case "smelt" -> new Skills.SmeltSkill();
            case "mine" -> new Skills.MineStoneSkill(Math.max(8,ctx.count(Items.COBBLESTONE)+8));
            case "craft" -> {
                if(target!=null && !target.isBlank()) {
                    var item=RecipeEngine.resolveItem(target);
                    var plan=RecipeEngine.findCraftableRecipe(ctx.c,item);
                    if(plan!=null) yield new Skills.DynamicCraftSkill(plan);
                }
                yield nextCraftSkill();
            }
            default -> null;
        };
        if(candidate==null || !candidate.canRun(ctx)) return false;
        if(active!=null) active.onStop(ctx);
        active=candidate;
        active.onStart(ctx);
        return true;
    }

    private Skill nextCraftSkill() {
        if(!ctx.hasWorkbench()) return null;
        for(var item:List.of(
            Items.WHITE_BED, Items.SHIELD, Items.IRON_SWORD, Items.STONE_SWORD,
            Items.IRON_PICKAXE, Items.STONE_PICKAXE, Items.WOODEN_PICKAXE,
            Items.FURNACE, Items.TORCH,
            Items.IRON_CHESTPLATE, Items.IRON_LEGGINGS, Items.IRON_HELMET, Items.IRON_BOOTS
        )) {
            var s=new Skills.CraftGearSkill(item);
            if(s.canRun(ctx)) return s;
        }
        return null;
    }

    /** Chooses the next autonomous skill from Needs, Hard-mode preparedness, and prerequisite chains. */
    private Skill pickNextSkill(Needs needs,ClassBrain.Archetype arch) {
        // 0. Always spend available RPG skill points promptly!
        var lvl=new Skills.LevelUpSkill(arch,needs.caution);
        if(lvl.canRun(ctx) && !isCoolingDown(lvl.id())) return lvl;

        // 0.25 If trapped under a cave ceiling, in a narrow pit/trench, or in water (outside own shelter), escape to open surface first!
        var pos=ctx.c.player.getBlockPos();
        boolean insideShelter=ctx.home!=null && pos.getSquaredDistance(ctx.home)<=4;
        if(!insideShelter && (ctx.c.player.isTouchingWater() || !Skills.EscapeToSurfaceSkill.onOpenSurface(ctx.c.world,pos))) {
            var esc=new Skills.EscapeToSurfaceSkill();
            if(esc.canRun(ctx) && !isCoolingDown(esc.id())) return esc;
        }

        // 0.4 Sleep at sunset/night if Steve has a bed!
        if("sleep".equals(needs.recommendedAction)) {
            var sleep=new Skills.SleepSkill();
            if(sleep.canRun(ctx) && !isCoolingDown(sleep.id())) return sleep;
        }
        // 0.5 Safety override on Hard: if Needs urges returning to shelter (night/low HP), do that BEFORE crafting/mining far away!
        if("camp".equals(needs.recommendedAction) && ctx.campDistance()>4) {
            var camp=new Skills.ReturnToCampSkill();
            if(camp.canRun(ctx) && !isCoolingDown(camp.id())) return camp;
        }

        if(ctx.allowWorldModify) {
            // Stage 1: Core Hard-mode survival foundation: wood -> workbench -> pickaxe + stone sword -> 16 cobble -> shelter.
            if(!ctx.hasWorkbench()) {
                var setup=new Skills.SetupCampSkill();
                if(setup.canRun(ctx) && !isCoolingDown(setup.id())) return setup;
                var wood=new Skills.HarvestWoodSkill();
                if(wood.canRun(ctx) && !isCoolingDown(wood.id())) return wood;
            } else if(!ctx.hasShelter()) {
                var shelter=new Skills.BuildShelterSkill();
                if(shelter.canRun(ctx) && !isCoolingDown(shelter.id())) return shelter;
                var sword=new Skills.CraftGearSkill(Items.STONE_SWORD);
                if(sword.canRun(ctx) && !isCoolingDown("craft_sword")) return sword;
                var mine16=new Skills.MineStoneSkill(16);
                if(mine16.canRun(ctx) && !isCoolingDown(mine16.id())) return mine16;
                var woodPick=new Skills.CraftGearSkill(Items.WOODEN_PICKAXE);
                if(woodPick.canRun(ctx) && !isCoolingDown(woodPick.id())) return woodPick;
                var wood=new Skills.HarvestWoodSkill();
                if(wood.canRun(ctx) && !isCoolingDown(wood.id())) return wood;
            } else {
                // Stage 2: Thrive & gear up for Hard mode (re-gear after death if pickaxe lost!).
                if(!ctx.hasPickaxe()) {
                    var craftPick=nextCraftSkill();
                    if(craftPick!=null && !isCoolingDown(craftPick.id())) return craftPick;
                    var wood=new Skills.HarvestWoodSkill();
                    if(wood.canRun(ctx) && !isCoolingDown(wood.id())) return wood;
                }
                var craft=nextCraftSkill();
                if(craft!=null && !isCoolingDown(craft.id())) return craft;

                var smelt=new Skills.SmeltSkill();
                if(smelt.canRun(ctx) && !isCoolingDown(smelt.id())) return smelt;

                int cobble=ctx.count(Items.COBBLESTONE);
                int needCobble=!ctx.hasFurnace()?8:(!ctx.hasStoneTierPickaxe()?3:(ctx.count(Items.STONE_SWORD)==0 && ctx.count(Items.IRON_SWORD)==0?2:0));
                if(needCobble>0 && cobble<needCobble) {
                    var mine=new Skills.MineStoneSkill(needCobble);
                    if(mine.canRun(ctx) && !isCoolingDown(mine.id())) return mine;
                }
            }
        }

        // Stage 3: Follow Needs recommendation (night shelter, hunting food, mining ore, camp, explore, rest).
        String rec=needs.recommendedAction;
        if("camp".equals(rec)) {
            var camp=new Skills.ReturnToCampSkill();
            if(camp.canRun(ctx) && !isCoolingDown(camp.id())) return camp;
        }
        if("hunt".equals(rec)) {
            var hunt=new Skills.HuntFoodSkill(arch);
            if(hunt.canRun(ctx) && !isCoolingDown(hunt.id())) return hunt;
        }
        if("rest".equals(rec)) {
            return new Skills.RestSkill(200);
        }
        if("mine".equals(rec) && ctx.allowWorldModify) {
            var mine=new Skills.MineStoneSkill(Math.max(12,ctx.count(Items.COBBLESTONE)+6));
            if(mine.canRun(ctx) && !isCoolingDown(mine.id())) return mine;
        }

        // Default alternating explore / return-to-camp rhythm (respecting failure cooldowns).
        if(alternateReturn && ctx.campDistance()>8 && !isCoolingDown("camp")) {
            alternateReturn=false;
            return new Skills.ReturnToCampSkill();
        }
        alternateReturn=ctx.hasShelter() || ctx.hasWorkbench();
        if(!isCoolingDown("explore")) return new Skills.ExploreAreaSkill();
        return new Skills.RestSkill(160);
    }

    void tick(Needs needs,ClassBrain.Archetype arch,LoopWatch loopWatch,int seconds) {
        ctx.ticks++;
        ctx.c.options.attackKey.setPressed(false);
        if(ctx.c.player.currentScreenHandler!=ctx.c.player.playerScreenHandler) return;
        ctx.loadLandmarks();
        if(ctx.ticks%40==0 && Combat.autoEquipGear(ctx.c,arch)) {
            ctx.waitUntil=ctx.ticks+8;
            return;
        }
        if(ctx.ticks<ctx.waitUntil) {
            if(!ctx.phase.isEmpty()) ctx.label(ctx.phase);
            return;
        }

        if(active==null) {
            active=pickNextSkill(needs,arch);
            if(active!=null) {
                loopWatch.recordAction(seconds,active.id());
                active.onStart(ctx);
            } else return;
        }

        var status=active.tick(ctx);
        if(status==Skill.Status.SUCCEEDED) {
            failures.remove(active.id());
            active.onStop(ctx);
            active=null;
            ctx.waitUntil=ctx.ticks+25;
        } else if(status==Skill.Status.FAILED) {
            String failedId=active.id();
            String failedProj=active.project().toLowerCase(Locale.ROOT);
            int count=failures.merge(failedId,1,Integer::sum);
            int backoff=Math.min(600,120*(1<<Math.min(2,count-1)));
            cooldownUntil.put(failedId,ctx.ticks+backoff);
            loopWatch.recordFailure(seconds,failedId,failedProj);
            if(ctx.ticks-lastSetbackLog>=300) {
                lastSetbackLog=ctx.ticks;
                Journal.say("Setback","Couldn't finish "+failedProj+". Adapting plan.");
            }
            active.onStop(ctx);
            active=null;
            ctx.waitUntil=ctx.ticks+20;
        }
    }
}
