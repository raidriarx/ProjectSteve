package companion;

import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BlockTags;

/**
 * LLM-first universal Skill executor with dynamic grounded affordances (<=18 non-dominated choices),
 * rolling outcome trace, and safe underground/surface execution (zero hard-coded quest rails!).
 */
final class SkillRunner {
    final SkillContext ctx;
    String compostStep="";
    private Skill active;
    private String activeKey="";
    private final Map<String,Integer> cooldownUntil=new HashMap<>();
    private final Map<String,Integer> failures=new HashMap<>();
    final Deque<String> recentTrace=new ArrayDeque<>();
    private net.minecraft.util.math.BlockPos immobileAnchor, areaAnchor;
    private int areaStart, nextPocketCheck;
    private int immobileTicks;
    private int lastSetbackLog=-400;
    boolean readyForNextDecision;
    AdaptiveMemory planner;
    PlayerMemoryBridge playerMemory;
    String lastOutcome="";

    SkillRunner(MinecraftClient client,Brain brain,boolean allowWorldModify) {
        this.ctx=new SkillContext(client,brain,allowWorldModify);
    }

    String observedAction(){return active==null?"idle":activeKey.isEmpty()?active.id():activeKey;}
    boolean hasActiveSkill() { return active!=null; }
    String activeSkillId() { return active==null?"idle":active.id(); }
    boolean isResting() { return active instanceof Skills.RestSkill; }
    boolean isPondering() { return active instanceof Skills.PonderSkill; }

    boolean isProductiveTask() {
        return active instanceof Skills.GatherSkill || active instanceof Skills.CraftSkill ||
               active instanceof Skills.PlaceSkill || active instanceof Skills.SmeltSkill ||
               active instanceof Skills.HuntSkill || active instanceof Skills.InteractSkill ||
               active instanceof Skills.BuildShelterSkill || active instanceof Skills.EscapeSkill ||
               active instanceof WorldSkills.MineSkill || active instanceof CaveSkill || active instanceof CompostSkill || active instanceof WorldSkills.FarmSkill ||
               active instanceof WorldSkills.BreedSkill || active instanceof WorldSkills.StoreSkill ||
               active instanceof ArchitectSkill;
    }

    boolean isIdleExpected() {
        return active instanceof Skills.RestSkill ||
               active instanceof Skills.PonderSkill ||
               (!ctx.nav.active() && (active instanceof Skills.CraftSkill ||
                active instanceof Skills.SmeltSkill || active instanceof Skills.InteractSkill ||
                active instanceof CompostSkill || active instanceof WorldSkills.StoreSkill)) ||
               ((ctx.c.options.attackKey.isPressed() || ctx.isActivelyMining()) &&
                (active instanceof Skills.GatherSkill || active instanceof CaveSkill || active instanceof WorldSkills.MineSkill ||
                 active instanceof WorldSkills.FarmSkill || active instanceof Skills.EscapeSkill ||
                 active instanceof ArchitectSkill));
    }

    int campDistance() { return ctx.campDistance(); }

    void recordTrace(String entry) {
        recentTrace.addLast(entry);
        while(recentTrace.size()>4) recentTrace.removeFirst();
    }

    void stopActive() {
        if(playerMemory!=null) playerMemory.interrupt();
        if(active!=null) {
            active.onStop(ctx);
            active=null;
        }
        activeKey="";
        ctx.nav.clear();
        ctx.c.options.attackKey.setPressed(false);
    }

    void handleCraftingBench() { ctx.handleCraftingBench(); }
    void handleFurnaceScreen() { ctx.handleFurnaceScreen(); }
    void handleChestScreen() { ctx.handleChestScreen(); }

    private boolean isCoolingDown(String id) { return ctx.ticks<cooldownUntil.getOrDefault(id,0); }

    /**
     * Dynamically generates <=18 concrete, 100% executable, non-dominated grounded affordances
     * ("verb:target" or "verb") directly from live Minecraft world state, RecipeManager, and FuelRegistry.
     */
    List<String> availableActions(ClassBrain.Archetype arch,int caution,LoopWatch loopWatch,int seconds,boolean nightOrSunset) {
        var choices=new LinkedHashSet<String>();
        if(active==null) ctx.recallBatch();
        compostStep="";
        var p=ctx.c.player;
        var w=ctx.c.world;
        boolean sky=p!=null && w!=null && Skills.EscapeSkill.onOpenSurface(w,p.getBlockPos());
        boolean skyOverhead=p!=null && w!=null && w.isSkyVisible(p.getBlockPos());
        boolean surfaceSky=sky || skyOverhead;
        boolean nearSurfaceSky=p!=null && w!=null && (surfaceSky ||
            w.isSkyVisible(p.getBlockPos().north(3)) || w.isSkyVisible(p.getBlockPos().south(3)) ||
            w.isSkyVisible(p.getBlockPos().east(3)) || w.isSkyVisible(p.getBlockPos().west(3)));
        int discipline=ctx.mindset!=null && ctx.mindset.tuning!=null?ctx.mindset.tuning.stationDiscipline:80;
        boolean homeConsolidated=surfaceSky && discipline>=60 && (ctx.hasLocalShelter() || (ctx.mindset!=null && (ctx.mindset.hasScoutedSite || ctx.mindset.activeBuild!=null)));
        // A station usable for a local action must suppress duplicate crafts too.
        int stationRadius=homeConsolidated?160:64;
        boolean nearTable=ctx.hasKnownStationForDedup("table",stationRadius);
        boolean nearFurnace=ctx.hasKnownStationForDedup("furnace",stationRadius);
        boolean nearBed=ctx.hasKnownStationForDedup("bed",homeConsolidated?96:32);
        boolean nearChest=ctx.hasKnownStationForDedup("chest",stationRadius);

        if(active!=null && loopWatch.activeAlert.isEmpty()) choices.add("continue");
        // Voluntary Long Think ("ponder"): agent can pause to reflect anytime — EXCEPT while actively mining an exposed ore vein!
        boolean miningOreVein=active instanceof WorldSkills.MineSkill m && m.isMiningOreVein();
        if(ctx.mindset!=null && seconds<ctx.mindset.lastPonderSec) ctx.mindset.lastPonderSec=-999;
        if(!isPondering() && !miningOreVein && (ctx.mindset==null || seconds-ctx.mindset.lastPonderSec>=35)) choices.add("ponder");
        if(new Skills.LevelUpSkill(arch,caution).canRun(ctx)) choices.add("levelup");

        // 1. Live nearby animals -> breed:<animal> (when >=2 adults + breeding food) & hunt:<animal> (exclude non-food pets!)
        if(w!=null && p!=null) {
            var animalCounts=new LinkedHashMap<String,Integer>();
            for(var e:w.getEntities()) {
                if(e instanceof AnimalEntity a && a.isAlive() && !a.isBaby() &&
                   !(a instanceof net.minecraft.entity.passive.TameableEntity) &&
                   !(a instanceof net.minecraft.entity.passive.AbstractHorseEntity) &&
                   !(a instanceof net.minecraft.entity.passive.TurtleEntity) &&
                   !(a instanceof net.minecraft.entity.passive.FoxEntity) &&
                   !(a instanceof net.minecraft.entity.passive.PolarBearEntity) &&
                   !(a instanceof net.minecraft.entity.passive.PandaEntity) &&
                   !(a instanceof net.minecraft.entity.passive.BeeEntity) &&
                   Skills.HuntSkill.isReachablePrey(ctx.c,a) &&
                   p.squaredDistanceTo(a)<=64*64 && (p.canSee(a) || (sky && w.isSkyVisible(a.getBlockPos())))) {
                    String name=a.getType().getName().getString().toLowerCase(Locale.ROOT).replace(' ','_');
                    animalCounts.merge(name,1,Integer::sum);
                }
            }
            int addedBreed=0, addedHerd=0, addedHunt=0;
            var verifiedPen=WorldSkills.HerdSkill.scanVerifiedPen(ctx);
            for(var entry:animalCounts.entrySet()) {
                if(addedBreed<2 && entry.getValue()>=2 && WorldSkills.BreedSkill.findBreedablePair(ctx,entry.getKey()).size()==2) {
                    choices.add("breed:"+entry.getKey());
                    addedBreed++;
                }
                if(addedHerd<2 && verifiedPen!=null && WorldSkills.HerdSkill.findOutsideCandidate(ctx,verifiedPen,entry.getKey())!=null) {
                    choices.add("herd:"+entry.getKey());
                    addedHerd++;
                }
                if(addedHunt<2) {
                    choices.add("hunt:"+entry.getKey());
                    addedHunt++;
                }
            }
        }

        // 2. Personal bed or a temporary village bed at night, OR long-range dusk/night return (`move:bed`) to personal owned bed only!
        boolean localBedNow=ctx.sleepTarget()!=null;
        if((nightOrSunset || !ctx.bedBound) && localBedNow) {
            choices.add("interact:bed");
        } else if(nightOrSunset && ctx.bed!=null) {
            choices.add("move:bed");
        }

        if(ctx.allowWorldModify) {
            // 2b. Freeform Architect building & inland homestead site scouting!
            Map<String,Integer> buildMissing=Map.of();
            if(ctx.mindset!=null && ctx.mindset.activeBuild!=null) {
                var bp=ctx.mindset.activeBuild;
                boolean buildReachableHere=p!=null && !ctx.isTrulyUnderground() && Math.abs(p.getBlockY()-bp.anchorY)<=14;
                var rep=ArchitectSkill.analyzeBuild(ctx,bp);
                buildMissing=rep.missingMaterials();
                if(buildReachableHere && rep.total()>0 && (rep.canActNow() || rep.remaining()==0)) choices.add("build:work");
                else if(nearSurfaceSky && ArchitectSkill.needsNewSite(ctx,bp)) choices.add("build:scout");
            } else if(sky && !ctx.hasLocalShelter() && (ctx.mindset==null || !ctx.mindset.hasScoutedSite)) {
                choices.add("build:scout");
            }

            // 3. Universal Farming affordances FIRST on surface (including under forest canopy!) so they are never clipped by the 18-action cap!
            // Consolidate farms: only till new plots adjacent to the best existing farm (<=32m) unless no farm exists within 260m!
            if(nearSurfaceSky) {
                var bestFarm=ctx.mainFarmTarget();
                boolean canExpandHere=bestFarm==null || p==null ||
                    p.getBlockPos().getSquaredDistance(bestFarm)<=48*48 ||
                    p.getBlockPos().getSquaredDistance(bestFarm)>260*260;
                if(WorldSkills.FarmSkill.findMatureCrop(ctx)!=null) choices.add("farm:harvest");
                else if(p.getHungerManager().getFoodLevel()<=14 && Combat.totalSafeNutrition(ctx.c)==0 &&
                        WorldSkills.FarmSkill.findImmatureCrop(ctx)!=null) {
                    compostStep=CompostSkill.next(ctx);
                    if(compostStep.equals("farm:compost")) choices.add(compostStep);
                }
                if(ctx.count(Items.BONE_MEAL)>0 && WorldSkills.FarmSkill.findImmatureCrop(ctx)!=null) choices.add("farm:grow");
                if(ctx.hasPlantableSeeds() && WorldSkills.FarmSkill.findEmptyFarmland(ctx)!=null) choices.add("farm:plant");
                if(canExpandHere && ctx.hasHoe() && WorldSkills.FarmSkill.findTillablePlot(ctx)!=null) choices.add("farm:till");
                if(ctx.countPlantableSeeds()<8 && WorldSkills.FarmSkill.findGrassTarget(ctx)!=null) choices.add("farm:seeds");
            }

            // 4. Universal Chest storage affordances (offer deposit when bags are tight, withdraw only when useful items are cached!)
            if(ctx.hasLocalChest()) {
                if(ctx.freeInventorySlots()<=6 && ctx.canTransfer("deposit")) choices.add("store:deposit");
                if(ctx.hasWithdrawableInChest(buildMissing) && ctx.canTransfer("withdraw")) choices.add("store:withdraw");
            }

            // 5. Live gatherable blocks (all vanilla + modded ores, logs, stone — tool-tier checked; skip while swimming in open water!)
            boolean inOpenWater=p!=null && w!=null && (p.isTouchingWater() || !w.getFluidState(p.getBlockPos()).isEmpty()) && !ctx.isTrulyUnderground();
            boolean gatherPaused=inOpenWater || (failures.getOrDefault("gather",0)>=2 && isCoolingDown("gather"));
            var gatherable=gatherPaused?List.<String>of():ctx.scanGatherableResources(44);
            boolean needStone=!inOpenWater && ctx.hasPickaxe() &&
                ActionHistory.needsStone(ctx.count(Items.COBBLESTONE),buildMissing,
                    nearSurfaceSky && nightOrSunset && !ctx.hasLocalShelter());
            String source=ActionHistory.stoneSource(needStone,gatherable.contains("stone"),
                isCoolingDown("gather:stone") || loopWatch.isBanned(seconds,"gather:stone") || loopWatch.isBanned(seconds,"gather"),
                isCoolingDown("mine:stone") || isCoolingDown("mine"));
            if(!source.isEmpty()) choices.add(source);
            // Stone has one source of truth above. Do not reinsert it as generic gathering when stocked.
            // Underground, exposed ores are handled by mine:vein (line-of-sight verified) instead of blind 44m gather:*_ore!
            boolean trulyUnderground=ctx.isTrulyUnderground();
            gatherable.stream().filter(resource->!"stone".equals(resource) && !(trulyUnderground && resource.endsWith("_ore"))).limit(4)
                .forEach(resource->choices.add("gather:"+resource));

            // 6. Universal underground mining affordances (genuinely underground — NEVER fire mine:surface under birch canopies at Y=74!)
            int pickTier=ctx.bestPickaxeTier();
            if(pickTier>0) {
                if(trulyUnderground && WorldSkills.MineSkill.findNearbyOre(ctx,12)!=null) choices.add("mine:vein");
                if(!inOpenWater && (trulyUnderground || !nightOrSunset) && pickTier>=2 &&
                   ctx.count(Items.TORCH)>=8 && !isCoolingDown("mine:cave") && CaveSkill.available(ctx))
                    choices.add("mine:cave");
                if(!inOpenWater && p!=null && p.getBlockY()>-54 && (pickTier>=2 || ctx.count(Items.COBBLESTONE)<3) &&
                   (trulyUnderground || WorldSkills.MineSkill.isDryInlandStart(ctx,p.getBlockPos(),7) ||
                    WorldSkills.MineSkill.findDryMineSpot(ctx,p.getBlockPos(),7)!=null))
                    choices.add("mine:descend");
                if(trulyUnderground && pickTier>=2) choices.add("mine:branch");
            }
            if(trulyUnderground && !(p!=null && w!=null && p.isTouchingWater() && w.isSkyVisible(p.getBlockPos())) && !isCoolingDown("mine:surface"))
                choices.add("mine:surface");

            // 7. Universal RecipeManager craftables (pruned for dominance & station dedup, boosted for active build & active objective target!)
            Map<String,Integer> craftBoost=buildMissing;
            var objPriority=playerMemory!=null?playerMemory.priorityObjectiveActions():List.<String>of();
            if(!objPriority.isEmpty() || compostStep.startsWith("craft:")) {
                var boosted=new LinkedHashMap<String,Integer>(buildMissing);
                if(compostStep.startsWith("craft:")) boosted.put(compostStep.substring(6),1);
                for(String act:objPriority) {
                    if(act.startsWith("craft:")) boosted.putIfAbsent(act.substring(6),1);
                }
                craftBoost=boosted;
            }
            var craftables=RecipeEngine.craftableNow(ctx.c,ctx.hasLocalWorkbench(),nearTable,nearFurnace,nearBed,nearChest,6,craftBoost);
            for(var item:craftables) if(!item.equals("composter") || compostStep.equals("craft:composter")) choices.add("craft:"+item);

            // 8. Placeable utility blocks ALREADY in bag: gate by local reachability (NOT 160m dedup radius!)
            // so a player underground at Y=37 carrying a crafting_table can actually place it when the surface table is unreachable!
            if(!inOpenWater) {
                for(var item:RecipeEngine.placeableUtilityInBag(ctx.c,ctx.hasLocalWorkbench(),ctx.hasLocalFurnace(),ctx.hasLocalBed(),ctx.hasLocalChest()))
                    if(!item.equals("composter") || compostStep.equals("place:composter")) choices.add("place:"+item);
            }

            // 9. Universal Furnace smelting & collection (FuelRegistry gated; skip new loads while furnace is busy!)
            if(ctx.hasLocalFurnace()) {
                boolean furnaceBusy=ctx.furnaceReadyTick()>ctx.ticks;
                if(ctx.furnaceReadyTick()>0 && ctx.ticks>=ctx.furnaceReadyTick()) choices.add("smelt:collect");
                else if(!furnaceBusy && RecipeEngine.hasUsableFuel(ctx.c)) {
                    var smeltables=RecipeEngine.smeltableInBag(ctx.c);
                    for(int i=0;i<Math.min(4,smeltables.size());i++) choices.add("smelt:"+smeltables.get(i));
                }
            }

            // 10. Emergency quick shelter ONLY at night/sunset if no nearby home build is underway
            boolean nearActiveBuild=p!=null && ctx.mindset!=null && ctx.mindset.activeBuild!=null &&
                p.getBlockPos().getSquaredDistance(ctx.mindset.activeBuild.anchorX,ctx.mindset.activeBuild.anchorY,ctx.mindset.activeBuild.anchorZ)<=48*48;
            if(!inOpenWater && sky && nightOrSunset && !isCoolingDown("shelter") && ctx.count(Items.COBBLESTONE)>=16 && !ctx.hasLocalShelter() && !nearActiveBuild)
                choices.add("shelter");
        }

        // 11. Grounded movement & rest (only offer move:land when ACTUALLY in water or perched on leaves — never interrupt healthy fixed-destination swimming!)
        boolean onLeaves=p!=null && w!=null && w.getBlockState(p.getBlockPos().down()).isIn(BlockTags.LEAVES);
        boolean fixedWaterTravel=active instanceof Skills.MoveSkill m && m.isFixedTravel() && p!=null && p.getHealth()>10f;
        if(p!=null && (onLeaves || (p.isTouchingWater() && !fixedWaterTravel))) choices.add("move:land");
        if(!nightOrSunset && ctx.hasRecentDeathLoot()) choices.add("move:death_loot");
        var campPos=ctx.campAnchor();
        boolean campVerticallyReachable=sky || (p!=null && campPos!=null && Math.abs(campPos.getY()-p.getBlockY())<=6);
        boolean atActiveHomestead=p!=null && (
            (ctx.mindset!=null && ctx.mindset.activeBuild!=null &&
                p.getBlockPos().getSquaredDistance(ctx.mindset.activeBuild.anchorX,ctx.mindset.activeBuild.anchorY,ctx.mindset.activeBuild.anchorZ)<=22*22) ||
            (ctx.mindset!=null && ctx.mindset.hasScoutedSite &&
                p.getBlockPos().getSquaredDistance(ctx.mindset.siteX,ctx.mindset.siteY,ctx.mindset.siteZ)<=22*22) ||
            ctx.hasFurnaceWithin(18) || ctx.hasChestWithin(18) || ctx.hasWorkbenchWithin(18)
        );
        if(ctx.campDistance()>16 && campVerticallyReachable && (!atActiveHomestead || (p!=null && p.getHealth()<=9f))) choices.add("move:camp");
        var knownFarm=ctx.mainFarmTarget();
        if(nearSurfaceSky && knownFarm!=null && p!=null && p.getBlockPos().getSquaredDistance(knownFarm)>28*28 &&
           p.getBlockPos().getSquaredDistance(knownFarm)<=420*420) choices.add("move:farm");
        var knownFurnace=ctx.furnace!=null?ctx.furnace:(playerMemory!=null?playerMemory.rememberedStation(ctx.c,"furnace"):null);
        if(p!=null && !ctx.hasLocalFurnace() && knownFurnace!=null && !ctx.isStationUnreachable(knownFurnace) &&
           p.getBlockPos().getSquaredDistance(knownFurnace)<=220*220 &&
           (RecipeEngine.countSmeltableFood(ctx.c)>0 || !RecipeEngine.smeltableInBag(ctx.c).isEmpty())) {
            choices.add("move:furnace");
        }
        if(!nightOrSunset && !nearSurfaceSky && p!=null && w!=null && !p.isTouchingWater() &&
            (!ctx.isTrulyUnderground() || localBedNow) && !isCoolingDown("move:outside"))
            choices.add("move:outside");
        if(nearSurfaceSky && p!=null && !p.isTouchingWater() && playerMemory!=null) choices.addAll(playerMemory.trips(ctx.c));
        boolean safeToExplore=!nightOrSunset || (p!=null && Combat.totalArmorScore(p)>=8);
        if(nearSurfaceSky && safeToExplore) {
            choices.add("move:explore");
            // Offer real compass expedition choices in daytime/armored play so Alden (or rxdr's chat advice!) can venture far!
            if(choices.size()<=14) {
                choices.add("move:north");
                choices.add("move:east");
                choices.add("move:south");
                choices.add("move:west");
            }
        }
        boolean hungry=p!=null && p.getHungerManager().getFoodLevel()<=12;
        if((nightOrSunset && !hungry && ctx.hasLocalShelter() && !lastOutcome.startsWith("Take a breather")) || choices.isEmpty())
            choices.add("rest");

        var list=new ArrayList<>(choices);
        list.removeIf(a->{
            String verb=a.contains(":")?a.substring(0,a.indexOf(':')):a;
            return !"continue".equals(a) && !"rest".equals(a) && !"move:explore".equals(a) && !"mine:surface".equals(a) &&
                (loopWatch.isBanned(seconds,a) || loopWatch.isBanned(seconds,verb));
        });
        if(list.isEmpty()) list.add("rest");
        // Hard cap <= 18 entries to keep grammar decoding fast, while guaranteeing survival/objective essentials survive!
        if(list.size()>18) {
            var mustKeep=new ArrayList<String>();
            if(playerMemory!=null) {
                for(String act:playerMemory.priorityObjectiveActions())
                    if(list.contains(act) && !mustKeep.contains(act)) mustKeep.add(act);
            }
            for(String essential:List.of(compostStep,"store:deposit","move:outside","build:scout","interact:bed","smelt:raw_iron","smelt:collect","craft:iron_pickaxe","craft:iron_chestplate","craft:iron_leggings","craft:iron_helmet","craft:iron_boots","gather:stone","mine:stone","move:bed","shelter","move:furnace","farm:harvest","farm:plant","farm:till","farm:grow","craft:bread","move:farm","breed:cow","herd:cow","mine:surface","mine:vein","mine:cave","move:explore")) {
                if(list.contains(essential) && !mustKeep.contains(essential)) mustKeep.add(essential);
            }
            if(ctx.freeInventorySlots()<=1)
                for(String action:List.of("place:chest","place:barrel","craft:chest","craft:barrel"))
                    if(list.contains(action)) mustKeep.add(action);
            for(String a:list) if(a.startsWith("move:base_") || a.equals("move:range")) mustKeep.add(a);
            var trimmed=new ArrayList<>(list.subList(0,18));
            int slot=17;
            for(String req:mustKeep) {
                if(!trimmed.contains(req) && slot>=0) {
                    while(slot>=0 && mustKeep.contains(trimmed.get(slot))) slot--;
                    if(slot>=0) trimmed.set(slot--,req);
                }
            }
            return trimmed;
        }
        return list;
    }

    /** Executes a validated LLM decision (action, target) via universal primitives. */
    boolean direct(String action,String target,ClassBrain.Archetype arch,int caution,
                   LoopWatch loopWatch,int seconds,boolean forceOverride) {
        if("continue".equals(action)) return true;
        // Keep the reversible route alive across a routine change of plan. Decision-making
        // resumes at the entrance with fresh inventory; combat, food and forced recovery remain independent.
        if(!forceOverride && active instanceof CaveSkill cave && ctx.c.player!=null &&
           !ctx.c.player.isTouchingWater() && ctx.c.player.getHealth()>10 &&
           ctx.c.player.getHungerManager().getFoodLevel()>8) {
            if(CaveRules.requestsReturn(action,target)) cave.requestReturn();
            return "mine".equals(action) && "cave".equals(target);
        }
        // Never interrupt an active exposed ore vein break just to philosophize!
        if(!forceOverride && "ponder".equals(action) && active instanceof WorldSkills.MineSkill m && m.isMiningOreVein()) return true;
        boolean urgentFoodMove="move".equals(action) &&
            ("explore".equals(target) || "land".equals(target) || "north".equals(target) || "south".equals(target) || "east".equals(target) || "west".equals(target)) &&
            ctx.c.player!=null && Combat.countSafeFood(ctx.c.player)<2 && ctx.c.player.getHungerManager().getFoodLevel()<=14;
        if(!forceOverride && !urgentFoodMove && isProductiveTask() && "move".equals(action)) return false;
        // Commit to climbing/mining out once EscapeSkill or MineSkill(surface) is underway!
        if(!forceOverride && (active instanceof Skills.EscapeSkill || "mine:surface".equals(activeKey)) &&
           ("move".equals(action) || ("mine".equals(action) && "surface".equals(target)))) return true;

        Skill candidate=switch(action) {
            case "ponder" -> new Skills.PonderSkill();
            case "build" -> new ArchitectSkill(target);
            case "gather" -> new Skills.GatherSkill(target);
            case "mine" -> "cave".equals(target)?new CaveSkill():new WorldSkills.MineSkill(target);
            case "craft" -> new Skills.CraftSkill(target);
            case "place" -> new Skills.PlaceSkill(target);
            case "smelt" -> new Skills.SmeltSkill(target);
            case "farm" -> "compost".equals(target)?new CompostSkill():new WorldSkills.FarmSkill(target);
            case "breed" -> new WorldSkills.BreedSkill(target);
            case "herd" -> new WorldSkills.HerdSkill(target);
            case "hunt" -> new Skills.HuntSkill(target,arch);
            case "store" -> new WorldSkills.StoreSkill(target);
            case "interact" -> new Skills.InteractSkill(target);
            case "move" -> new Skills.MoveSkill(target);
            case "shelter" -> new Skills.BuildShelterSkill();
            case "levelup" -> new Skills.LevelUpSkill(arch,caution);
            case "rest" -> new Skills.RestSkill(180);
            default -> null;
        };
        if(candidate==null) return false;
        String label=target.isEmpty()?action:action+":"+target;
        // Never wipe & restart an already-running identical skill (even on loopAlert override: restarting resets heading/replans/activeBreak!).
        if(active!=null && label.equals(activeKey)) return true;
        if(!candidate.canRun(ctx)) {
            if("gather:stone".equals(label) || "mine:stone".equals(label)) cooldownUntil.put(label,ctx.ticks+500);
            String reason=explainCannotRun(action,target);
            lastOutcome=label+" -> FAIL:"+reason;
            recordTrace(lastOutcome);
            loopWatch.recordFailure(seconds,action,reason);
            readyForNextDecision=true;
            return false;
        }
        if(active!=null) active.onStop(ctx);
        active=candidate;
        activeKey=label;
        if(playerMemory!=null) playerMemory.onBegin(ctx.c,label);
        readyForNextDecision=false;
        loopWatch.recordAction(seconds,action);
        active.onStart(ctx);
        return true;
    }

    private String explainCannotRun(String action,String target) {
        if("craft".equals(action)) {
            var item=RecipeEngine.resolveItem(ctx.c,target);
            if(item==null) return "unknown item";
            var step=RecipeEngine.findNextCraftStep(ctx.c,item);
            if(step==null) return RecipeEngine.describeMissing(ctx.c,item);
            if(!step.fits2x2() && !ctx.hasLocalWorkbench()) return "need local crafting_table";
        }
        if("gather".equals(action)) return "no reachable "+target+" or missing tool";
        if("mine".equals(action)) return "need pickaxe or valid underground spot";
        if("smelt".equals(action)) return "need furnace, fuel, and smeltable item";
        if("farm".equals(action)) return "farm precondition not met";
        if("breed".equals(action)) return "need 2 adult "+target+" + breeding food";
        if("herd".equals(action)) return "need verified bounded fenced pen + outside "+target+" + breeding food";
        if("store".equals(action)) return "no local chest";
        return "precondition not met";
    }

    /** Minimal fallback ONLY when Ollama is offline. */
    private Skill offlineFallback(Needs needs,ClassBrain.Archetype arch) {
        var lvl=new Skills.LevelUpSkill(arch,needs.caution);
        if(lvl.canRun(ctx) && !isCoolingDown(lvl.id())) return lvl;
        if(ctx.allowWorldModify) {
            if(ctx.count(Items.CRAFTING_TABLE)>0 && !ctx.hasLocalWorkbench()) return new Skills.PlaceSkill("crafting_table");
            if(!ctx.hasPickaxe()) {
                var tryPick=new Skills.CraftSkill("wooden_pickaxe");
                if(tryPick.canRun(ctx) && !isCoolingDown("craft")) return tryPick;
                var tryTable=new Skills.CraftSkill("crafting_table");
                if(!ctx.hasLocalWorkbench() && tryTable.canRun(ctx) && !isCoolingDown("craft")) return tryTable;
                var tryLogs=new Skills.GatherSkill("logs");
                if(tryLogs.canRun(ctx) && !isCoolingDown("gather")) return tryLogs;
            }
        }
        return new Skills.MoveSkill("explore");
    }

    private AStar.Cell landing;
    private net.minecraft.util.math.BlockPos exitEdge;
    private final Walk.Navigator perchPath=new Walk.Navigator();
    private int exitUntil,checkPerch;
    private boolean stepOffPerch() {
        var c=ctx.c;
        var p=c.player;
        var pos=p.getBlockPos();
        if(landing!=null && (ctx.ticks>=exitUntil || p.getHealth()<16 ||
            p.getY()<landing.y()+0.5 || p.getBlockPos().getSquaredDistance(landing.x(),landing.y(),landing.z())>64)) {
            landing=null;
        }
        if(landing==null && ctx.ticks>=checkPerch && p.isOnGround() && !isPondering()) {
            checkPerch=ctx.ticks+40;
            if(!c.world.getBlockState(pos.down()).isIn(net.minecraft.registry.tag.BlockTags.LEAVES)) return false;
            int failures=(int)recentTrace.stream().filter(t->t.contains("-> FAIL")).count();
            var grid=Walk.worldGrid(c.world,false);
            var exit=PerchExit.find(grid,new AStar.Cell(pos.getX(),pos.getY(),pos.getZ()),p.getHealth(),failures,
                q->c.world.getBlockState(new net.minecraft.util.math.BlockPos(q.x(),q.y()-1,q.z()))
                    .isIn(net.minecraft.registry.tag.BlockTags.LEAVES),
                q->{
                    var support=new net.minecraft.util.math.BlockPos(q.x(),q.y()-1,q.z());
                    return c.world.getBlockState(support).isSideSolidFullSquare(c.world,support,net.minecraft.util.math.Direction.UP);
                });
            if(exit==null) return false;
            exitEdge=new net.minecraft.util.math.BlockPos(exit.edge().x(),exit.edge().y(),exit.edge().z());
            perchPath.clear();
            if(!exitEdge.equals(pos) && !perchPath.plan(c.world,pos,exitEdge::equals,exitEdge,128,8)) return false;
            landing=exit.ground();
            stopActive();
            if(planner!=null) planner.interrupted();
            exitUntil=ctx.ticks+100;
            checkPerch=ctx.ticks+200;
            readyForNextDecision=true;
            Journal.say("Recovery","Trapped in the canopy. Stepping down to clear ground.");
        }
        if(landing==null) return false;
        Walk.release(c);
        if(perchPath.active()) {
            if(perchPath.follow(c,false)==Walk.Navigator.StepResult.STUCK) landing=null;
            return true;
        }
        if(p.isOnGround() && !pos.equals(exitEdge)) {landing=null;return false;}
        var target=new net.minecraft.util.math.Vec3d(landing.x()+0.5,landing.y(),landing.z()+0.5);
        if(target.subtract(p.getPos()).horizontalLength()>0.26) Walk.moveToward(c,target,false);
        c.options.jumpKey.setPressed(false);
        ctx.label("Stepping down from canopy");
        return true;
    }

    private int nextToolRecovery, nextEmergencyBench;

    private boolean recoverMiningTool(Needs needs,ClassBrain.Archetype arch,LoopWatch loopWatch,int seconds) {
        if(ctx.ticks<nextToolRecovery || !ctx.allowWorldModify || ctx.hasPickaxe() ||
           ctx.c.player.isTouchingWater() || ctx.c.player.getHealth()<14 ||
           ctx.c.player.getHungerManager().getFoodLevel()<12 || !ctx.isTrulyUnderground()) return false;
        nextToolRecovery=ctx.ticks+10;
        var recipe=RecipeEngine.findNextCraftStep(ctx.c,Items.STONE_PICKAXE);
        if(recipe==null) return false;
        if(recipe.fits2x2()) return direct("craft","stone_pickaxe",arch,needs.caution,loopWatch,seconds,false);
        // A table across a solid wall is not a route out. Check the actual path endpoint.
        if(ctx.hasLocalWorkbench() && ctx.table!=null) {
            var table=ctx.table;
            var here=ctx.c.player.getBlockPos();
            boolean reachable=ctx.canReachBlockFrom(here,table,3.6);
            if(!reachable) {
                var path=Walk.findPath(ctx.c.world,here,q->ctx.canReachBlockFrom(q,table,3.6),
                    table,ctx.nav.activeBlocked(),2400,64);
                reachable=!path.isEmpty() && ctx.canReachBlockFrom(path.getLast(),table,3.95);
            }
            if(reachable) return direct("craft","stone_pickaxe",arch,needs.caution,loopWatch,seconds,false);
            ctx.markStationUnreachable(table,1800);
            if(ctx.hasLocalWorkbench()) { nextToolRecovery=ctx.ticks+1; return false; }
        }
        if(ctx.count(Items.CRAFTING_TABLE)>0)
            return direct("place","crafting_table",arch,needs.caution,loopWatch,seconds,false);
        if(ctx.ticks<nextEmergencyBench || RecipeEngine.findNextCraftStep(ctx.c,Items.CRAFTING_TABLE)==null) return false;
        if(!direct("craft","crafting_table",arch,needs.caution,loopWatch,seconds,false)) return false;
        nextEmergencyBench=ctx.ticks+6000;
        return true;
    }

    void tick(Needs needs,ClassBrain.Archetype arch,LoopWatch loopWatch,int seconds,boolean modelOnline) {
        ctx.ticks++;
        ctx.c.options.attackKey.setPressed(false);
        if(ctx.c.player.currentScreenHandler!=ctx.c.player.playerScreenHandler) return;
        ctx.loadLandmarks();
        if(stepOffPerch()) return;
        if(ctx.ticks%40==0 && Combat.autoEquipGear(ctx.c,arch)) {
            ctx.waitUntil=ctx.ticks+8;
            return;
        }
        if(ctx.ticks%80==20 && ctx.dropExcessBulkIfFull(4)) {
            ctx.waitUntil=ctx.ticks+6;
            return;
        }
        // Universal dark-area torch lighting reflex (underground caves/mines & dark home rooms at night, 3s cadence!).
        // Never overlap CaveSkill / MineSkill / EscapeSkill, which manage dig-path-safe lighting themselves!
        if(ctx.allowWorldModify && ctx.ticks%60==15 && !isPondering() &&
           !(active instanceof CaveSkill) && !(active instanceof WorldSkills.MineSkill) && !(active instanceof Skills.EscapeSkill) &&
           WorldSkills.MineSkill.tryPlaceTorch(ctx)) {
            return;
        }
        if(ctx.ticks<ctx.waitUntil) {
            if(!ctx.phase.isEmpty()) ctx.label(ctx.phase);
            return;
        }

        // Physical safety reflex: escape deep water OR genuine underground enclosures (never fire under surface tree canopies!).
        var p=ctx.c.player;
        var w=ctx.c.world;
        var pos=p.getBlockPos();
        boolean sky=w.isSkyVisible(pos);
        boolean nearSky=sky || w.isSkyVisible(pos.north(2)) || w.isSkyVisible(pos.south(2)) ||
            w.isSkyVisible(pos.east(2)) || w.isSkyVisible(pos.west(2));
        if(sky && Skills.EscapeSkill.onOpenSurface(w,pos)) ctx.deliberateUnderground=false;
        boolean insideShelter=ctx.home!=null && pos.getSquaredDistance(ctx.home)<=9;
        boolean deepWater=p.isTouchingWater() && (p.isSubmergedInWater() || !Walk.safe(w,pos));
        boolean undergroundEmergency=!nearSky && (!ctx.hasPickaxe() || p.getHealth()<=6.0f);
        // If still stranded on a tall tree canopy after >=2 recent failures (e.g. drop >6 blocks so PerchExit declined),
        // auto-escape by safely climbing down through the leaves!
        boolean strandedOnCanopy=ctx.allowWorldModify && w.getBlockState(pos.down()).isIn(BlockTags.LEAVES) &&
            !Skills.EscapeSkill.onOpenSurface(w,pos) &&
            recentTrace.stream().filter(t->t.contains("-> FAIL")).count()>=2;
        // Generic sustained immobilization recovery (Codex 10:59): even if a single theoretical adjacent exit exists,
        // if stuck within <3m horizontally & <2m vertically for >=80s while actions keep failing off open surface, trigger EscapeSkill!
        if(!p.isSleeping() && !isPondering()) {
            if(immobileAnchor==null ||
               Math.hypot(pos.getX()-immobileAnchor.getX(),pos.getZ()-immobileAnchor.getZ())>=3.0 ||
               Math.abs(pos.getY()-immobileAnchor.getY())>=2) {
                immobileAnchor=pos;
                immobileTicks=0;
            } else {
                immobileTicks++;
            }
        }
        boolean sustainedImmobilized=ctx.allowWorldModify && immobileTicks>=1600 && !p.isSleeping() &&
            !Skills.EscapeSkill.onOpenSurface(w,pos) &&
            recentTrace.stream().filter(t->t.contains("-> FAIL")).count()>=3;
        // Detect being physically sealed in a 1x1 pillbox OR a tiny 2..8-tile sealed burrow (no open surface & no bed inside)
        // using exact AStar step-up/step-down headroom validity; EscapeSkill preserves stations and carves cleanly out!
        boolean hasWalkableExit=Walk.hasWalkableExit(w,pos,null);
        boolean sealedIn=ctx.allowWorldModify && (!hasWalkableExit || Walk.isSealedInTinyBurrow(w,pos)) && !p.isSleeping() && !Walk.tallObstacle(w,pos);
        // Small loops can cross the short motion threshold forever. On sustained local travel
        // failures test the entire connected component, excluding homes and water recovery.
        if(areaAnchor==null || areaAnchor.getSquaredDistance(pos)>12*12) {
            areaAnchor=pos.toImmutable();
            areaStart=ctx.ticks;
        }
        if(active==null && ctx.allowWorldModify && !insideShelter && !sealedIn && !p.isSleeping() &&
           !p.isTouchingWater() && ctx.ticks-areaStart>=1200 && ctx.ticks>=nextPocketCheck) {
            nextPocketCheck=ctx.ticks+200;
            if(Walk.sealedPocket(w,pos,65)) {
                sealedIn=true;
                System.out.println("ESCAPE bounded pocket after "+(ctx.ticks-areaStart)+" ticks at "+pos.toShortString());
            }
        }
        boolean shouldAutoEscape=active==null && (sealedIn || sustainedImmobilized || (!insideShelter && (deepWater || undergroundEmergency || strandedOnCanopy)));
        boolean inReach=undergroundEmergency && ctx.table!=null && ctx.c.world.isChunkLoaded(ctx.table) &&
            ctx.visibleBlockHitFrom(p.getEyePos(),ctx.table,3.8)!=null;
        if(shouldAutoEscape && undergroundEmergency && (!sealedIn || inReach) && !deepWater &&
            !sustainedImmobilized && recoverMiningTool(needs,arch,loopWatch,seconds)) return;
        if(shouldAutoEscape) {
            immobileTicks=0;
            immobileAnchor=pos;
            var esc=new Skills.EscapeSkill();
            if(esc.canRun(ctx) && !isCoolingDown("escape")) {
                active=esc;
                loopWatch.recordAction(seconds,"escape");
                active.onStart(ctx);
            }
        }

        if(active==null) {
            if(modelOnline) {
                readyForNextDecision=true;
                return;
            }
            active=offlineFallback(needs,arch);
            if(active!=null) {
                loopWatch.recordAction(seconds,active.id());
                active.onStart(ctx);
            } else return;
        }

        var status=active.tick(ctx);
        if(status==Skill.Status.SUCCEEDED) {
            String doneProj=active.project();
            String doneKey=activeKey.isEmpty()?active.id():activeKey;
            failures.remove(active.id());
            if(planner!=null) planner.completed(true);
            if(playerMemory!=null) playerMemory.onOutcome(ctx.c,doneKey,true);
            loopWatch.recordCompletedLabel(seconds,doneKey);
            // Using home stations & creations brings genuine satisfaction (joy)!
            if(active instanceof Skills.CraftSkill || active instanceof Skills.SmeltSkill ||
               active instanceof Skills.InteractSkill || active instanceof WorldSkills.FarmSkill ||
               active instanceof WorldSkills.StoreSkill) {
                ctx.b.reward(14);
            }
            lastOutcome=doneProj+" -> OK";
            recordTrace(lastOutcome);
            active.onStop(ctx);
            active=null;
            activeKey="";
            readyForNextDecision=true;
            ctx.waitUntil=ctx.ticks+12;
            // Finish recovery at the freshly placed bench before EscapeSkill walks away from it.
            if("place:crafting_table".equals(doneKey) && !ctx.hasPickaxe() && ctx.isTrulyUnderground() &&
               p.getHealth()>=14 && !p.isTouchingWater() && ctx.table!=null &&
               ctx.visibleBlockHitFrom(p.getEyePos(),ctx.table,3.8)!=null &&
               RecipeEngine.findNextCraftStep(ctx.c,Items.STONE_PICKAXE)!=null)
                direct("craft","stone_pickaxe",arch,needs.caution,loopWatch,seconds,false);
        } else if(status==Skill.Status.FAILED) {
            String failedId=active.id();
            if("move:outside".equals(activeKey) || "gather:stone".equals(activeKey) || "mine:stone".equals(activeKey))
                cooldownUntil.put(activeKey,ctx.ticks+900);
            String failedProj=active.project().toLowerCase(Locale.ROOT);
            String reason=active.failureReason();
            String failDetail=(reason==null || reason.isBlank())?failedProj:(failedProj+" ("+reason+")");
            int count=failures.merge(failedId,1,Integer::sum);
            int backoff=Math.min(400,100*(1<<Math.min(2,count-1)));
            cooldownUntil.put(failedId,ctx.ticks+backoff);
            if(planner!=null) planner.completed(false);
            if(playerMemory!=null) playerMemory.onOutcome(ctx.c,activeKey.isEmpty()?failedId:activeKey,false,reason);
            lastOutcome=failDetail+" -> FAIL";
            recordTrace(lastOutcome);
            loopWatch.recordFailure(seconds,failedId,failDetail);
            if(ctx.ticks-lastSetbackLog>=300) {
                lastSetbackLog=ctx.ticks;
                Journal.say("Setback","Couldn't finish "+failDetail+". Rethinking.");
            }
            active.onStop(ctx);
            active=null;
            activeKey="";
            readyForNextDecision=true;
            ctx.waitUntil=ctx.ticks+12;
        }
    }
}
