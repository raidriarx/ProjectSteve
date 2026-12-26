package companion;

import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Items;

/**
 * Coordinates Skill selection, preconditions, bounded failure cooldowns, and model-directed actions.
 */
final class SkillRunner {
    final SkillContext ctx;
    private Skill active;
    private final Map<String,Integer> cooldownUntil=new HashMap<>();
    private final Map<String,Integer> failures=new HashMap<>();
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

    private boolean isCoolingDown(String id) {
        return ctx.ticks<cooldownUntil.getOrDefault(id,0);
    }

    /** Returns only actions whose real-world preconditions are currently satisfiable. */
    List<String> availableActions() {
        var actions=new ArrayList<>(List.of("continue","rest","explore"));
        if(ctx.campDistance()>10) actions.add("camp");
        if(ctx.allowWorldModify && ctx.hasShelter()) {
            Skill craft=nextCraftSkill();
            if(craft!=null && craft.canRun(ctx)) actions.add("craft");
            if(ctx.hasPickaxe() && ctx.count(Items.COBBLESTONE)<16) actions.add("mine");
        }
        return actions;
    }

    /** Routes a validated model choice ("rest", "camp", "explore", "mine", "craft") into a Skill. */
    boolean direct(String action) {
        Skill candidate=switch(action) {
            case "rest" -> new Skills.RestSkill(240);
            case "camp" -> new Skills.ReturnToCampSkill();
            case "explore" -> new Skills.ExploreAreaSkill();
            case "mine" -> new Skills.MineStoneSkill(Math.max(8,ctx.count(Items.COBBLESTONE)+8));
            case "craft" -> nextCraftSkill();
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
        var stonePick=new Skills.CraftToolSkill(Items.STONE_PICKAXE);
        if(stonePick.canRun(ctx)) return stonePick;
        var furnace=new Skills.CraftToolSkill(Items.FURNACE);
        if(furnace.canRun(ctx)) return furnace;
        var woodPick=new Skills.CraftToolSkill(Items.WOODEN_PICKAXE);
        if(woodPick.canRun(ctx)) return woodPick;
        return null;
    }

    /** Chooses the next autonomous skill using explicit preconditions and prerequisite ordering. */
    private Skill pickNextSkill() {
        if(ctx.allowWorldModify) {
            // Stage 1: Establish workbench -> wooden pickaxe -> 16 cobble -> shelter.
            if(!ctx.hasWorkbench()) {
                var setup=new Skills.SetupCampSkill();
                if(setup.canRun(ctx) && !isCoolingDown(setup.id())) return setup;
                var wood=new Skills.HarvestWoodSkill();
                if(wood.canRun(ctx) && !isCoolingDown(wood.id())) return wood;
            } else if(!ctx.hasShelter()) {
                var shelter=new Skills.BuildShelterSkill();
                if(shelter.canRun(ctx) && !isCoolingDown(shelter.id())) return shelter;
                var mine16=new Skills.MineStoneSkill(16);
                if(mine16.canRun(ctx) && !isCoolingDown(mine16.id())) return mine16;
                var woodPick=new Skills.CraftToolSkill(Items.WOODEN_PICKAXE);
                if(woodPick.canRun(ctx) && !isCoolingDown(woodPick.id())) return woodPick;
                var wood=new Skills.HarvestWoodSkill();
                if(wood.canRun(ctx) && !isCoolingDown(wood.id())) return wood;
            } else {
                // Stage 2: Upgrade to stone pickaxe & place furnace near camp.
                if(ctx.count(Items.STONE_PICKAXE)==0) {
                    var stonePick=new Skills.CraftToolSkill(Items.STONE_PICKAXE);
                    if(stonePick.canRun(ctx) && !isCoolingDown(stonePick.id())) return stonePick;
                    var mine3=new Skills.MineStoneSkill(3);
                    if(mine3.canRun(ctx) && !isCoolingDown(mine3.id())) return mine3;
                }
                if(!ctx.hasFurnace()) {
                    var furnace=new Skills.CraftToolSkill(Items.FURNACE);
                    if(furnace.canRun(ctx) && !isCoolingDown(furnace.id())) return furnace;
                    var mine8=new Skills.MineStoneSkill(8);
                    if(mine8.canRun(ctx) && !isCoolingDown(mine8.id())) return mine8;
                }
            }
        }

        // Stage 3 (also runs on non-modifying servers): alternate exploring and returning to camp.
        if(alternateReturn && ctx.campDistance()>8) {
            alternateReturn=false;
            return new Skills.ReturnToCampSkill();
        }
        alternateReturn=ctx.hasShelter() || ctx.hasWorkbench();
        return new Skills.ExploreAreaSkill();
    }

    void tick() {
        ctx.ticks++;
        ctx.c.options.attackKey.setPressed(false);
        if(ctx.c.player.currentScreenHandler!=ctx.c.player.playerScreenHandler) return;
        ctx.loadLandmarks();
        if(ctx.ticks<ctx.waitUntil) {
            if(!ctx.phase.isEmpty()) ctx.label(ctx.phase);
            return;
        }

        if(active==null) {
            active=pickNextSkill();
            if(active!=null) active.onStart(ctx);
            else return;
        }

        var status=active.tick(ctx);
        if(status==Skill.Status.SUCCEEDED) {
            failures.remove(active.id());
            active.onStop(ctx);
            active=null;
            ctx.waitUntil=ctx.ticks+25;
        } else if(status==Skill.Status.FAILED) {
            int count=failures.merge(active.id(),1,Integer::sum);
            // Bounded exponential-ish backoff (6s, 12s, 24s) so Steve never spins on impossible goals.
            int backoff=Math.min(480,120*(1<<Math.min(2,count-1)));
            cooldownUntil.put(active.id(),ctx.ticks+backoff);
            Journal.say("Setback","Couldn't finish "+active.project().toLowerCase(Locale.ROOT)+". Switching plans.");
            active.onStop(ctx);
            active=null;
            ctx.waitUntil=ctx.ticks+20;
        }
    }
}
