package companion;

import java.util.*;

/** Bounded backward planning. Ingredient slots consume inventory once, including tag alternatives.
 * A hint describes one recipe batch; it never grants a craft or bypasses live feasibility checks. */
final class RecipePriorities {
    record Recipe(String output,List<List<String>> slots,int tier,int armor,boolean table) {}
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
    Need nearestUpgrade(int tier,Map<String,Integer> bag,Set<String> dominated,List<String> available) {
        Need best=null;
        int score=Integer.MIN_VALUE;
        for(var recipe:gear) {
            if(recipe.tier<=tier && recipe.armor==0 || dominated.contains(recipe.output)) continue;
            var n=estimate(recipe,bag);
            boolean now=available.contains("craft:"+n.output);
            boolean hasMaterial=n.reserved.keySet().stream().anyMatch(id->!id.equals("stick"));
            boolean smelt=n.deficits.keySet().stream().anyMatch(id->canSmelt(id,available)!=null);
            boolean source=n.deficits.keySet().stream().anyMatch(id->sourceStep(id,bag,available)!=null);
            if(!now && !hasMaterial && !smelt && !source) continue;
            int value=(now?1000:0)+(smelt?35:source?18:0)+(n.tier>tier?60:0)+10*n.held/recipe.slots.size()
                -n.missing*9 + Math.min(8,n.armor)+Math.min(4,n.tier);
            if(value>score) { score=value; best=n; }
        }
        return best;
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
        var inputs=smeltInputs.getOrDefault(material,List.of());
        if(inputs.isEmpty()) return null;
        if(inputs.stream().anyMatch(id->bag.getOrDefault(id,0)>0)) {
            if(allowed.contains("smelt:collect")) return "smelt:collect";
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
