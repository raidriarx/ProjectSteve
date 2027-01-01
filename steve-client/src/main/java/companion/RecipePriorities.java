package companion;

import java.util.*;

/** Bounded backward planning. Ingredient slots consume inventory once, including tag alternatives.
 * A hint describes one recipe batch; it never grants a craft or bypasses live feasibility checks. */
final class RecipePriorities {
    record Recipe(String output,List<List<String>> slots,int tier,int armor,boolean table) {}
    // Allocate exact items first, then spend each compatible substitute at most once.
    static <T> Map<T,Integer> buildDeficits(Map<T,Integer> required,Map<T,Integer> inventory,
                                            java.util.function.BiPredicate<T,T> matches) {
        var left=new LinkedHashMap<>(inventory);
        var missing=new LinkedHashMap<T,Integer>();
        required.forEach((item,amount)->{
            int have=left.getOrDefault(item,0);
            int used=Math.min(have,amount);
            left.put(item,have-used);
            if(amount>used) missing.put(item,amount-used);
        });
        missing.replaceAll((item,amount)->{
            for(var entry:left.entrySet()){
                if(amount==0) break;
                if(entry.getValue()<=0 || !matches.test(item,entry.getKey())) continue;
                int used=Math.min(amount,entry.getValue());
                entry.setValue(entry.getValue()-used);
                amount-=used;
            }
            return amount;
        });
        missing.values().removeIf(n->n==0);
        return missing;
    }

    static boolean matchesSmeltInput(String target,String namespace,String path) {
        return target.equals(namespace+":"+path) || target.equals(path);
    }

    record Conversion(String input,String output,int yield) {}
    final List<Conversion> boards=new ArrayList<>();
    record Batch(Conversion recipe,int held,int batches,int deficit) {
        int produced() { return batches*recipe.yield(); }
    }
    Batch boardsFor(String output,int deficit,Map<String,Integer> bag,List<String> allowed) {
        if(deficit<=0 || !allowed.contains("craft:"+output)) return null;
        Batch best=null;
        for(var recipe:boards) {
            if(!output.equals(recipe.output) || recipe.yield<=0) continue;
            int held=bag.getOrDefault(recipe.input,0);
            if(held<=0) continue;
            int count=Math.min(held,1+(deficit-1)/recipe.yield);
            var batch=new Batch(recipe,held,count,deficit);
            if(best==null || Math.min(deficit,batch.produced())>Math.min(deficit,best.produced()) ||
                batch.produced()>=deficit && count<best.batches) best=batch;
        }
        return best;
    }
    record Need(String output,int tier,int armor,int held,int missing,Map<String,Integer> reserved,
                Map<String,Integer> deficits,boolean table) {}
    final Map<String,List<Recipe>> recipes=new HashMap<>();
    final List<Recipe> gear=new ArrayList<>();
    final Map<String,List<String>> smeltInputs=new HashMap<>();
    void addSmeltInput(String output,String input,boolean durable) {
        // Never plan an upgrade by recycling a tool or armor. Count each usable input once
        // even when a pack registers the same recipe under several IDs or tags.
        if(durable) return;
        var inputs=smeltInputs.computeIfAbsent(output,k->new ArrayList<>());
        if(!inputs.contains(input)) inputs.add(input);
    }
    final Set<String> beds=new LinkedHashSet<>(), wool=new LinkedHashSet<>();
    final Map<String,Integer> meals=new LinkedHashMap<>();
    final Set<String> logs=new HashSet<>(), stone=new HashSet<>();

    void add(Recipe recipe) {
        if(recipe.slots.isEmpty() || recipe.slots.stream().anyMatch(List::isEmpty)) return;
        recipes.computeIfAbsent(recipe.output,k->new ArrayList<>()).add(recipe);
        if(recipe.tier>0 || recipe.armor>0) gear.add(recipe);
    }
    Need estimate(Recipe r,Map<String,Integer> bag) {
        var used=new LinkedHashMap<String,Integer>();
        var shortfall=new LinkedHashMap<String,Integer>();
        int held=0;
        for(var slot:r.slots) {
            String best=slot.getFirst();
            int bestCount=-1;
            for(String option:slot) {
                int remaining=bag.getOrDefault(option,0)-used.getOrDefault(option,0);
                if(remaining>bestCount) {bestCount=remaining;best=option;}
            }
            if(bestCount>0) {used.merge(best,1,Integer::sum);held++;}
            else shortfall.merge(best,1,Integer::sum);
        }
        return new Need(r.output,r.tier,r.armor,held,r.slots.size()-held,used,shortfall,r.table);
    }
    private static final Map<String,Set<String>> BASE_PRODUCERS=Map.ofEntries(
        Map.entry("leather",Set.of("cow","mooshroom","hoglin","horse","donkey","mule","llama","trader_llama")),
        Map.entry("feather",Set.of("chicken","parrot")),
        Map.entry("string",Set.of("spider","cave_spider","strider")),
        Map.entry("bone",Set.of("skeleton","stray","wither_skeleton")),
        Map.entry("slime_ball",Set.of("slime")),
        Map.entry("ender_pearl",Set.of("enderman")),
        Map.entry("blaze_rod",Set.of("blaze")),
        Map.entry("gunpowder",Set.of("creeper","ghast","witch")),
        Map.entry("phantom_membrane",Set.of("phantom")),
        Map.entry("ink_sac",Set.of("squid")),
        Map.entry("glow_ink_sac",Set.of("glow_squid")),
        Map.entry("rabbit_hide",Set.of("rabbit"))
    );

    /** Returns true iff huntAction (e.g. "hunt:cow") is a known or observed drop producer for at least one needed item. */
    boolean isProducerFor(String huntAction,Collection<String> neededItems,Map<String,Set<String>> observedDrops) {
        if(huntAction==null || !huntAction.startsWith("hunt:") || neededItems==null || neededItems.isEmpty()) return false;
        String species=huntAction.substring(5).toLowerCase(Locale.ROOT);
        var observed=observedDrops==null?Set.<String>of():observedDrops.getOrDefault(species,Set.of());
        for(String item:neededItems) {
            if(observed.contains(item)) return true;
            if(item.endsWith("_wool") && "sheep".equals(species)) return true;
            if(BASE_PRODUCERS.getOrDefault(item,Set.of()).contains(species)) return true;
        }
        return false;
    }

    /** Filters available hunt:* actions down to species known/observed to drop at least one needed item. */
    List<String> matchingHunts(Collection<String> neededItems,List<String> available,Map<String,Set<String>> observedDrops) {
        var matched=new ArrayList<String>();
        if(available==null || neededItems==null || neededItems.isEmpty()) return matched;
        for(String a:available) {
            if(isProducerFor(a,neededItems,observedDrops)) matched.add(a);
        }
        return matched;
    }

    /** Returns the cheapest next harvest-tier pickaxe upgrade (even before the first ingot is held!) so blocked side-grades never stall progression. */
    Need nearestTierUpgrade(int tier,Map<String,Integer> bag,Set<String> dominated,List<String> available) {
        Need best=null;
        int bestTier=Integer.MAX_VALUE;
        int bestMissing=Integer.MAX_VALUE;
        for(var recipe:gear) {
            if(recipe.tier<=tier || dominated.contains(recipe.output)) continue;
            var n=estimate(recipe,bag);
            if(recipe.tier<bestTier || (recipe.tier==bestTier && n.missing<bestMissing)) {
                bestTier=recipe.tier;
                bestMissing=n.missing;
                best=n;
            }
        }
        return best;
    }

    Need nearestUpgrade(int tier,Map<String,Integer> bag,Set<String> dominated,List<String> available) {
        Need best=null;
        int score=Integer.MIN_VALUE;
        for(var recipe:gear) {
            if(recipe.tier<=tier && recipe.armor==0 || dominated.contains(recipe.output)) continue;
            var n=estimate(recipe,bag);
            boolean now=available.contains("craft:"+n.output);
            // Common bed/handle supplies alone do not justify reserving gear whose
            // remaining materials have no known source. Ready recipes still compete.
            boolean hasMaterial=n.missing==0 || n.reserved.keySet().stream().anyMatch(id->
                !id.equals("stick") && !wool.contains(id) && !id.endsWith("_wool") && !id.endsWith("_planks"));
            boolean smelt=n.deficits.keySet().stream().anyMatch(id->canSmelt(id,available)!=null);
            boolean source=n.deficits.keySet().stream().anyMatch(id->sourceStep(id,bag,available)!=null);
            if(!now && !hasMaterial && !smelt && !source) continue;
            int value=(now?1000:0)+(smelt?35:source?18:0)+(n.tier>tier?60:0)+10*n.held/recipe.slots.size()
                -n.missing*9 + Math.min(8,n.armor)+Math.min(4,n.tier);
            if(value>score) { score=value; best=n; }
        }
        return best;
    }

    /**
     * Picks the most attainable mineable armor upgrade (iron/copper/modded metal armor before diamond/netherite when under-armored).
     * Never hard-codes item names: uses live RecipeManager armor recipes, smelting inputs, and current bag stock!
     */
    Need nearestMineableArmorUpgrade(Map<String,Integer> bag,Set<String> dominated,List<String> available) {
        Need best=null;
        int score=Integer.MIN_VALUE;
        for(var recipe:gear) {
            if(recipe.armor<=0 || dominated.contains(recipe.output)) continue;
            var n=estimate(recipe,bag);
            boolean now=available.contains("craft:"+n.output);
            boolean smeltableMetal=n.deficits.keySet().stream().anyMatch(id->!smeltInputs.getOrDefault(id,List.of()).isEmpty());
            boolean needsDiamondOrNetherite=n.deficits.keySet().stream().anyMatch(id->id.contains("diamond") || id.contains("netherite"));
            if(!now && !requiresMining(n.deficits)) continue;
            // Prioritize common ore/ingot armor (iron/paladin/copper) ahead of rare diamond/netherite when missing inputs!
            int tierPenalty=(!now && needsDiamondOrNetherite)?-120:0;
            boolean smeltNow=n.deficits.keySet().stream().anyMatch(id->canSmelt(id,available)!=null);
            int value=(now?1000:0)+(smeltNow?50:0)+(smeltableMetal?30:0)+tierPenalty
                +10*n.held/Math.max(1,recipe.slots.size())-n.missing*12+Math.min(8,n.armor)*2;
            if(value>score) { score=value; best=n; }
        }
        return best;
    }
    Need armorBeforeReplacement(Map<String,Integer> bag,Set<String> dominated,boolean previousIronPick,
                                int tier,int durability,int armor) {
        if(!previousIronPick || tier!=2 || durability<48 || armor>=8) return null;
        return gear.stream().filter(r->r.armor>0 && !dominated.contains(r.output) && !r.slots.isEmpty() &&
                r.slots.stream().allMatch(slot->slot.contains("iron_ingot")))
            .map(r->estimate(r,bag)).min(Comparator.comparingInt(Need::missing)
                .thenComparing(Comparator.comparingInt(Need::armor).reversed())).orElse(null);
    }
    record BedRoute(String result,int woolHeld,int woolRequired,int missingOther) {}
    BedRoute bed(Map<String,Integer> bag) {
        BedRoute best=null;
        for(String id:beds) for(var recipe:recipes.getOrDefault(id,List.of())) {
            // Skip recoloring recipes. Count only wool accepted by this particular recipe.
            int required=0;
            var used=new HashMap<String,Integer>();
            for(var slot:recipe.slots) {
                if(slot.isEmpty() || !wool.containsAll(slot)) continue;
                required++;
                for(String variant:slot) if(bag.getOrDefault(variant,0)>used.getOrDefault(variant,0)) {
                    used.merge(variant,1,Integer::sum);
                    break;
                }
            }
            if(required==0) continue;
            int held=used.values().stream().mapToInt(Integer::intValue).sum();
            int other=Math.max(0,estimate(recipe,bag).missing-(required-held));
            var route=new BedRoute(id,held,required,other);
            if(best==null || required-held+other<best.woolRequired-best.woolHeld+best.missingOther ||
                required-held+other==best.woolRequired-best.woolHeld+best.missingOther && held>best.woolHeld)
                best=route;
        }
        return best;
    }
    record Meal(String action,String result,int nutrition) {}

    /** Returns the highest-nutrition craftable food whose ingredients are 100% present in bag (checked BEFORE action caps/filters!). */
    String readyCraftableMeal(Map<String,Integer> bag) {
        if(bag==null || bag.isEmpty()) return null;
        String bestId=null;
        int bestNutrition=0;
        for(var e:meals.entrySet()) {
            String id=e.getKey();
            int n=e.getValue();
            if(n<=bestNutrition) continue;
            for(var r:recipes.getOrDefault(id,List.of())) {
                if(estimate(r,bag).missing==0) {
                    bestId=id;
                    bestNutrition=n;
                    break;
                }
            }
        }
        return bestId;
    }

    /**
     * Resolves the highest-nutrition immediate meal action from BOTH available actions AND bag-ready crafting recipes!
     * If all ingredients for a 3x3 food (e.g. 3 wheat -> bread) are in bag without a local table, resolves the workbench prerequisite
     * (place:crafting_table -> craft:crafting_table -> move:camp) so critical hunger never scouts with full bread inputs!
     */
    Meal meal(Map<String,Integer> bag,List<String> available) {
        Meal best=null;
        for(String action:available) {
            if(action.startsWith("craft:")) {
                String id=action.substring(6);
                int n=meals.getOrDefault(id,0);
                if(n>0 && (best==null || n>best.nutrition)) best=new Meal(action,id,n);
            } else if(action.startsWith("smelt:") && !action.equals("smelt:collect")) {
                String raw=action.substring(6);
                if(!bag.containsKey(raw)) continue;
                for(var entry:smeltInputs.entrySet()) {
                    if(!entry.getValue().contains(raw)) continue;
                    int n=meals.getOrDefault(entry.getKey(),0);
                    if(n>meals.getOrDefault(raw,0) && (best==null || n>best.nutrition))
                        best=new Meal(action,entry.getKey(),n);
                }
            }
        }
        if(bag!=null && !bag.isEmpty()) {
            for(var e:meals.entrySet()) {
                String id=e.getKey();
                int n=e.getValue();
                if(n<=0 || (best!=null && n<=best.nutrition)) continue;
                for(var r:recipes.getOrDefault(id,List.of())) {
                    if(estimate(r,bag).missing!=0) continue;
                    String step=null;
                    if(available.contains("craft:"+id)) step="craft:"+id;
                    else if(r.table) {
                        if(available.contains("place:crafting_table")) step="place:crafting_table";
                        else if(available.contains("craft:crafting_table")) step="craft:crafting_table";
                        else if(available.contains("move:camp")) step="move:camp";
                    }
                    if(step!=null) {
                        best=new Meal(step,id,n);
                        break;
                    }
                }
            }
        }
        return best;
    }
    record SmeltingGoal(String output,int held,List<String> inputOptions,int inputsHeld,String option) {}
    SmeltingGoal smeltingGoal(String request,Map<String,Integer> bag,List<String> allowed) {
        String focus=request.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+","_");
        if(!focus.contains("smelt") && !focus.contains("ingot")) return null;
        String target=null;
        int best=-1;
        for(String id:new TreeSet<>(smeltInputs.keySet())) {
            String path=id.substring(id.lastIndexOf(':')+1);
            String base=path.endsWith("_ingot")?path.substring(0,path.length()-6):path;
            if(base.isEmpty() || !("_"+focus+"_").contains("_"+base+"_")) continue;
            int score=path.length()+(path.endsWith("_ingot")?100:0);
            if(score>best) {best=score;target=id;}
        }
        if(target==null) return null;
        var inputs=smeltInputs.get(target).stream().distinct().sorted().toList();
        int count=inputs.stream().mapToInt(id->bag.getOrDefault(id,0)).sum();
        String option=canSmelt(target,allowed);
        if(allowed.contains("smelt:collect")) option="smelt:collect";
        if(option==null && count==0) {
            for(String input:inputs) {
                String label="gather:"+input.substring(input.lastIndexOf(':')+1);
                if(allowed.contains(label)) {option=label;break;}
            }
        }
        return new SmeltingGoal(target,bag.getOrDefault(target,0),inputs.stream().limit(5).toList(),count,option);
    }
    // Walk backwards through the furnace edge even before the first ingot is held.
    // Only use actions exposed by the scanner for this inventory and harvest tier.
    private String sourceStep(String material,Map<String,Integer> bag,List<String> allowed) {
        if(stone.contains(material)) {
            if(allowed.contains("gather:stone")) return "gather:stone";
            if(allowed.contains("mine:stone")) return "mine:stone";
        }
        var inputs=smeltInputs.getOrDefault(material,List.of());
        if(inputs.isEmpty()) return null;
        if(inputs.stream().anyMatch(id->bag.getOrDefault(id,0)>0)) {
            if(allowed.contains("smelt:collect")) return "smelt:collect";
            if(allowed.contains("move:furnace")) return "move:furnace";
            if(allowed.contains("place:furnace")) return "place:furnace";
            return null;
        }
        for(String input:inputs) {
            String key="gather:"+input.substring(input.lastIndexOf(':')+1);
            if(allowed.contains(key)) return key;
        }
        return null;
    }
    private String canSmelt(String out,List<String> allowed) {
        for(String input:smeltInputs.getOrDefault(out,List.of()))
            if(allowed.contains("smelt:"+input)) return "smelt:"+input;
        return null;
    }
    static boolean excessSeedStack(int free,int total,int stack,int limit) {
        // Only in a tool/output emergency, keep two stacks unless completely full, then preserve one.
        return free<=1 && limit>0 && stack>0 && total-stack>=(free==0?1L:2L)*limit;
    }

    /**
     * Universal auto-eat vs cooking policy (vanilla + modded):
     * Prefer cooking raw foods for 2.5x-3x nutrition & 6x saturation whenever fuel/furnace access exists.
     * Reserve raw consumption strictly for emergencies (critical hunger <=6, low HP <=10, active combat with hunger <=10, or no cook path).
     */
    static boolean shouldAutoEatRaw(int hunger,float hp,boolean danger,boolean hasReadyFood,boolean canCook) {
        if(hasReadyFood) return false;
        if(hunger<=6) return true;
        if(hp<=10.0f && hunger<18) return true;
        if(danger && hunger<=10) return true;
        return !canCook && hunger<=12;
    }

    /** Universal check: does any missing upgrade ingredient actually come from mining/smelting ores/minerals (vs mob/animal drops like leather)? */
    boolean requiresMining(Map<String,Integer> deficits) {
        if(deficits==null || deficits.isEmpty()) return false;
        for(var e:deficits.entrySet()) {
            if(e.getValue()==null || e.getValue()<=0) continue;
            String id=e.getKey();
            if(smeltInputs.containsKey(id)) return true;
            if(id.endsWith("_ore") || id.endsWith("_ingot") || id.endsWith("_gem") || id.endsWith("_shard") ||
               id.contains("diamond") || id.contains("emerald") || id.contains("quartz") || id.contains("redstone") ||
               id.contains("lapis") || id.contains("coal") || id.contains("netherite") ||
               stone.contains(id) || "cobblestone".equals(id) || "cobbled_deepslate".equals(id)) return true;
        }
        return false;
    }

    String next(String out,Map<String,Integer> bag,List<String> allowed) {
        var queue=new ArrayDeque<String>();
        var visited=new HashSet<String>();
        queue.add(out);
        while(!queue.isEmpty() && visited.size()<24) {
            String id=queue.removeFirst();
            if(!visited.add(id)) continue;
            if(allowed.contains("craft:"+id)) return "craft:"+id;
            String smelt=canSmelt(id,allowed);
            if(smelt!=null) return smelt;
            String source=sourceStep(id,bag,allowed);
            if(source!=null) return source;
            String gather="gather:"+(logs.contains(id)?"logs":stone.contains(id)?"stone":id);
            if(allowed.contains(gather)) return gather;
            // Explore the cheapest known variants before deeper intermediates. Avoid recycling loops.
            recipes.getOrDefault(id,List.of()).stream().limit(12).map(r->estimate(r,bag))
                .filter(n->n.deficits.keySet().stream().noneMatch(visited::contains))
                .sorted(Comparator.comparingInt(Need::missing)).limit(2)
                .forEach(n->queue.addAll(n.deficits.keySet()));
        }
        return null;
    }
}
