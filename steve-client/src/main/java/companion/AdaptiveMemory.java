package companion;

import java.util.*;

/**
 * One instance per world. Actions are opaque executor tokens, including full mod namespaces.
 * Feedback comes from changed capabilities and observed outcomes, never from model prose.
 */
final class AdaptiveMemory {
    record State(Map<String,Integer> bag, int tier, int armor, int food, int health,
                 int edible, Set<String> stations, String area) {
        static int number(Object o, int fallback) { return o instanceof Number n?n.intValue():fallback; }
        static State read(Map<String,Object> observation) {
            Map<?,?> self=observation.get("self") instanceof Map<?,?> m?m:observation;
            var items=new TreeMap<String,Integer>();
            if(observation.getOrDefault("inv",observation.get("inventory")) instanceof Map<?,?> bag)
                bag.forEach((key,n)->items.put(key.toString(),number(n,0)));
            var stations=new TreeSet<String>();
            if(observation.get("localStations") instanceof Collection<?> list)
                for(Object s:list) {
                    // Station summaries include distance ("crafting_table (11m)"). Walking one
                    // step changes that suffix but does not create a station or clear a failure.
                    stations.add(s.toString().replaceFirst(" [(][0-9]+m[)]$",""));
                }
            return new State(Map.copyOf(items),number(self.get("pickTier"),0),
                number(self.get("armor"),number(self.get("armorScore"),0)),
                number(self.get("food"),20),number(self.get("hp"),number(self.get("health"),20)),
                number(self.get("edible"),number(self.get("edibleFoodCount"),0)),
                Set.copyOf(stations),Objects.toString(observation.get("area"),Objects.toString(self.get("biome"),"unknown")));
        }
        int count(String id) { return bag.getOrDefault(id,bag.getOrDefault("minecraft:"+id,0)); }
        boolean betterThan(State old) {
            return tier>old.tier || armor>old.armor || edible>old.edible ||
                food>old.food || !old.stations.containsAll(stations);
        }
    }
    record Attempt(String action,State before,int started) {}
    record Penalty(int failures,int retryAt,State state) {}
    private final Map<String,Penalty> penalties=new LinkedHashMap<>();
    private final Deque<String> history=new ArrayDeque<>();
    private State now;
    private Attempt pending;
    private int seconds, lastAdvance;
    private String lastEffect="";
    private String outcome="";
    void completed(boolean success) { if(pending!=null) outcome=success?"OK":"FAIL"; }
    /** Clears an in-flight attempt when interrupted by combat/eating so survival reflexes never penalize valid skills. */
    void interrupted() { pending=null; outcome=""; }
    boolean underway(String action) {
        return pending!=null && pending.action.equals(action) && outcome.isEmpty();
    }
    private Properties owner;

    void chosen(String token) {
        if(now==null || token==null || token.isBlank() || token.equals("continue")) return;
        if(pending!=null && pending.action.equals(token)) return;
        outcome=""; pending=new Attempt(token,now,seconds);
    }

    private static boolean escape(String a) {
        return Set.of("move:land","mine:surface","move:camp","camp","sleep","interact:bed","escape","ponder").contains(a);
    }
    private static boolean travel(String a) {
        return a.startsWith("move:") || a.startsWith("head") || a.equals("explore") || a.equals("camp");
    }

    private static boolean isBulkTerrain(String id) {
        String p=id.contains(":")?id.substring(id.indexOf(':')+1):id;
        return Set.of("cobblestone","cobbled_deepslate","stone","deepslate","dirt","sand",
            "sandstone","gravel","diorite","granite","andesite","tuff","netherrack").contains(p);
    }

    // A decision timer firing during an unfinished action isn't an execution failure.
    private void feedback(boolean alert,boolean finished,boolean failed,boolean verified) {
        if(pending==null) return;
        State before=pending.before;
        String a=pending.action;
        var gains=new ArrayList<String>();
        boolean meaningfulGain=false;
        for(var e:new TreeMap<>(now.bag).entrySet()) {
            int prev=before.bag.getOrDefault(e.getKey(),0);
            int delta=e.getValue()-prev;
            if(delta>0) {
                gains.add("+"+delta+" "+e.getKey());
                // Surplus bulk stone/dirt/sand beyond a full stack doesn't count as real mining progress by itself!
                if(prev<64 || !isBulkTerrain(e.getKey())) meaningfulGain=true;
            }
        }
        boolean improved=now.betterThan(before);
        boolean gained=meaningfulGain && !travel(a);
        boolean changedArea=!before.area.equals(now.area);
        boolean movement=travel(a) && changedArea;
        boolean production=a.startsWith("craft") || a.startsWith("gather") || a.startsWith("mine") || a.startsWith("smelt");
        boolean spentBuildBlocks=a.startsWith("build:") && !failed && before.bag.entrySet().stream()
            .anyMatch(e->now.bag.getOrDefault(e.getKey(),0)<e.getValue());
        boolean effect=improved || gained || movement || spentBuildBlocks || (verified && !production && !travel(a));
        if(a.startsWith("craft:")) {
            String target=a.substring(6);
            int produced=now.count(target)-before.count(target);
            // Inventory intermediates and incidental pickups cannot stand in for a requested tool.
            // Verified comes from CraftSkill checking the resolved item's count (including aliases).
            effect=!failed && (produced>0 || verified);
            improved=false;
            gained=produced>0;
            gains.clear();
            if(gained) gains.add("+"+produced+" "+target);
        } else if(failed && !gained) {
            effect=false;
        }
        if(!effect && !alert && !finished && !failed && seconds-pending.started<75) return;

        if(effect) {
            penalties.remove(a);
            lastEffect=a+" "+(gained?String.join(", ",gains.stream().limit(3).toList()):movement?"changed area":improved?"capabilities improved":"executor OK");
            if(improved || gained || !travel(a) && verified && !a.equals("rest")) lastAdvance=seconds;
        } else if(!escape(a)) {
            int strikes=penalties.containsKey(a)?penalties.get(a).failures+1:1;
            int duration=Math.min(240,55*(1<<Math.min(strikes-1,2)));
            penalties.put(a,new Penalty(strikes,seconds+duration,now));
            lastEffect=a+(failed?" failed":" no measured gain");
            if(penalties.size()>32) penalties.remove(penalties.keySet().iterator().next());
        }
        if(!lastEffect.isEmpty()) {
            history.addFirst(lastEffect);
            owner.setProperty("adaptive.last",lastEffect);
        }
        lastEffect="";
        outcome="";
        if(history.size()>4) history.removeLast();
        pending=null;
    }

    /** Call at a decision boundary with the same mutable list used by the constrained decoder. */
    void observe(Map<String,Object> context,List<String> allowed,Properties memory,int time) {
        if(owner!=memory || time<seconds) {
            owner=memory; pending=null; penalties.clear(); history.clear(); lastAdvance=time; outcome="";
            if(memory.containsKey("adaptive.last")) history.add("previous: "+memory.getProperty("adaptive.last"));
        }
        seconds=time;
        now=State.read(context);
        boolean alert=!Objects.toString(context.get("loopAlert"),"").isBlank();
        boolean idle="idle".equals(context.get("active"));
        feedback(alert,idle || !outcome.isEmpty(),outcome.equals("FAIL"),outcome.equals("OK"));
        penalties.entrySet().removeIf(e->{
            var pen=e.getValue();
            return seconds>=pen.retryAt+240 || now.tier!=pen.state.tier ||
                !now.stations.equals(pen.state.stations) || !now.area.equals(pen.state.area) ||
                ((e.getKey().startsWith("craft:") || e.getKey().startsWith("smelt:")) &&
                 !now.bag.equals(pen.state.bag));
        });

        var excluded=new ArrayList<String>();
        var candidates=new ArrayList<String>();
        for(String a:allowed) {
            var pen=penalties.get(a);
            if(!escape(a) && ((underway(a) && allowed.contains("continue") && !alert) || (pen!=null && pen.retryAt>time) || (alert && a.equals("continue"))))
                excluded.add(a);
            else candidates.add(a);
        }
        boolean alternative=candidates.stream().anyMatch(a->!a.equals("continue") && !a.equals("rest"));
        if(alternative) {
            allowed.clear();allowed.addAll(candidates);
        } else excluded.clear();

        var summary=new LinkedHashMap<String,Object>();
        summary.put("gaps",gaps(now));
        summary.put("secondsWithoutGain",Math.max(0,time-lastAdvance));
        if(!history.isEmpty()) summary.put("effects",List.copyOf(history));
        if(!excluded.isEmpty()) summary.put("deferred",excluded);
        if(pending!=null) summary.put("underway",pending.action);
        if(alert || !penalties.isEmpty()) summary.put("adapt","Try another method or change location before retrying.");
        if(allowed.size()>1 && (!excluded.isEmpty() || alert || time-lastAdvance>=90)) {
            // Never manufacture a target or demote a way out of immediate danger.
            allowed.sort(Comparator.comparingInt((String a)->priority(a,now)).reversed());
        }
        int high=0;
        try { high=Integer.parseInt(memory.getProperty("adaptive.bestTier","0")); }
        catch(NumberFormatException ignored) {}
        memory.setProperty("adaptive.bestTier",String.valueOf(Math.max(high,now.tier)));
        if(high>now.tier) summary.put("lostTier",high);
        allowed.stream().filter(a->priority(a,now)>=80)
            .max(Comparator.comparingInt(a->priority(a,now))).ifPresent(a->summary.put("opportunity",a));
        context.put("strategy",summary);
    }

    private static List<String> gaps(State s) {
        var out=new ArrayList<String>();
        if(s.health<=8) out.add("recover health");
        if(s.food<=12 || s.edible<2) out.add("food reserve");
        if(s.tier<3) out.add(switch(s.tier) {
            case 0 -> "need a pick to collect stone";
            case 1 -> "need stone-tier pick for iron";
            default -> "need iron-tier pick for diamonds";
        });
        if(s.armor<8) out.add("protection");
        if(s.count("ender_eye")==0 && s.tier>=3) out.add("locate a route to the End");
        return out;
    }

    private static int priority(String a,State s) {
        if(a.equals("move:land")) return 100;
        if(a.equals("mine:surface")) {
            // Only urge immediate surface return on real underground emergencies (lost pick, low HP, or out of food)!
            return (s.tier==0 || s.health<=10 || (s.food<=10 && s.edible==0))?100:15;
        }
        if(s.health<=8 && escape(a)) return 95;
        if((s.food<=12 || s.edible<2) && (a.startsWith("hunt") || a.startsWith("farm:harvest") || a.startsWith("smelt:collect"))) return 90;
        if(a.startsWith("craft:") && a.endsWith("_pickaxe") && s.count(a.substring(6))==0) return 85;
        if(s.tier==1 && s.count("cobblestone")<3 && a.equals("gather:stone")) return 82;
        if(a.startsWith("craft:") && s.count(a.substring(6))>0) return -1;
        if(a.startsWith("build:")) return 75;
        if(a.startsWith("craft") || a.startsWith("smelt") || a.startsWith("place:")) return 60;
        if(a.startsWith("gather") || a.startsWith("mine") || a.startsWith("farm") || a.startsWith("breed")) return 50;
        if(travel(a)) return 30;
        return 0;
    }
}
