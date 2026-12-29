package companion;

import java.util.*;

/** Tracks completed work & persistent closed-loop objectives across Ponder, interruptions, and reconnects. */
final class ProjectProgress {
    /**
     * Reusable persisted objective state: tracks chosen objective, measurable success condition,
     * current approach, last verified progress, failure reason, and failed approaches for strategy switching.
     */
    static final class ActiveObjective {
        String id="";
        String label="";
        String successCondition="";
        String approach="";
        int baselineMetric;
        int lastVerifiedMetric;
        int targetMetric=1;
        int deathsAtStart;
        String lastOutcome="";
        String lastFailureReason="";
        int approachFailures;
        List<String> failedApproaches=new ArrayList<>();
        long updatedDay;

        void ensureLists() {
            if(failedApproaches==null) failedApproaches=new ArrayList<>();
            if(id==null) id="";
            if(label==null) label="";
            if(successCondition==null) successCondition="";
            if(approach==null) approach="";
            if(lastOutcome==null) lastOutcome="";
            if(lastFailureReason==null) lastFailureReason="";
        }
    }

    final List<String> recent=new ArrayList<>();
    final List<String> achievements=new ArrayList<>();
    final Map<String,Integer> bestBuild=new LinkedHashMap<>();
    final Map<String,String> verifiedBuilds=new LinkedHashMap<>();
    ActiveObjective activeObjective;
    int attempts;
    String lastSite="";

    /** Universal classifier mapping any action into a general strategy family (works across food, gear, building, & mods). */
    static String approachOf(String action) {
        if(action==null || action.isBlank()) return "other";
        if(action.startsWith("hunt:")) return "hunt";
        if(action.startsWith("smelt:")) return "smelt";
        if(action.startsWith("farm:")) return "farm";
        if(action.equals("move:explore") || action.equals("move:north") || action.equals("move:south") ||
           action.equals("move:east") || action.equals("move:west")) return "explore";
        if(action.startsWith("gather:") && action.endsWith("_ore")) return "mine_ore";
        if(action.equals("mine:descend") || action.equals("mine:branch") || action.equals("mine:vein")) return "mine_descend";
        if(action.startsWith("craft:")) return "craft";
        if(action.startsWith("build:")) return "build";
        if(action.startsWith("gather:")) return "gather";
        if(action.startsWith("store:")) return "store";
        return "other";
    }

    /**
     * Synchronizes a measurable objective (food recovery, gear upgrade, build, etc.) with live world state.
     * Persists across Ponder/interruptions/reconnects and rejects respawn false positives!
     */
    void syncObjective(String id,String label,String successCondition,int currentMetric,int targetMetric,
                       int totalDeaths,long day,List<String> viableApproaches) {
        if(id==null || id.isBlank() || targetMetric<=0) return;
        var viable=viableApproaches==null?List.<String>of():viableApproaches;
        if(activeObjective!=null) activeObjective.ensureLists();
        if(activeObjective!=null && activeObjective.id.equals(id)) {
            if(totalDeaths>activeObjective.deathsAtStart) {
                // Intervening death: never count respawn resets as completion or verified gain!
                activeObjective.deathsAtStart=totalDeaths;
                activeObjective.lastVerifiedMetric=Math.min(activeObjective.lastVerifiedMetric,currentMetric);
                activeObjective.lastFailureReason="interrupted_by_death";
                activeObjective.lastOutcome="reset after death";
                activeObjective.updatedDay=day;
            } else {
                if(currentMetric>activeObjective.lastVerifiedMetric) {
                    activeObjective.lastVerifiedMetric=currentMetric;
                    activeObjective.approachFailures=0;
                    activeObjective.lastFailureReason="";
                    activeObjective.failedApproaches.clear();
                    activeObjective.updatedDay=day;
                }
                if(currentMetric>=targetMetric) {
                    milestone("achieved "+activeObjective.label);
                    activeObjective=null;
                    return;
                }
            }
            activeObjective.label=label;
            activeObjective.successCondition=successCondition;
            activeObjective.targetMetric=targetMetric;
            pickViableApproach(activeObjective,viable);
            return;
        }
        if(currentMetric>=targetMetric) return;
        var obj=new ActiveObjective();
        obj.id=id;
        obj.label=label;
        obj.successCondition=successCondition;
        obj.baselineMetric=currentMetric;
        obj.lastVerifiedMetric=currentMetric;
        obj.targetMetric=targetMetric;
        obj.deathsAtStart=totalDeaths;
        obj.updatedDay=day;
        pickViableApproach(obj,viable);
        activeObjective=obj;
    }

    private static void pickViableApproach(ActiveObjective obj,List<String> viable) {
        obj.ensureLists();
        if(viable.isEmpty()) return;
        if(!obj.approach.isEmpty() && viable.contains(obj.approach) && !obj.failedApproaches.contains(obj.approach)) return;
        for(String v:viable) {
            if(!obj.failedApproaches.contains(v)) { obj.approach=v; return; }
        }
        // All viable approaches were tried once — cycle cleanly so the agent is never permanently deadlocked.
        obj.failedApproaches.clear();
        obj.approach=viable.getFirst();
    }

    /**
     * Records an observed action outcome against the active objective.
     * Credits only verified metric gains (never death respawns) and switches strategy after 2 ineffective attempts!
     */
    void recordObjectiveAttempt(String action,boolean succeeded,int newMetric,String failureReason,
                                int totalDeaths,long day,List<String> viableApproaches) {
        if(activeObjective==null) return;
        activeObjective.ensureLists();
        if(totalDeaths>activeObjective.deathsAtStart) {
            activeObjective.deathsAtStart=totalDeaths;
            activeObjective.lastVerifiedMetric=Math.min(activeObjective.lastVerifiedMetric,newMetric);
            activeObjective.lastFailureReason="interrupted_by_death";
            activeObjective.lastOutcome=action+" interrupted by death";
            activeObjective.updatedDay=day;
            return;
        }
        String app=approachOf(action);
        if("other".equals(app)) return;
        activeObjective.updatedDay=day;
        if(newMetric>activeObjective.lastVerifiedMetric) {
            activeObjective.lastVerifiedMetric=newMetric;
            activeObjective.approachFailures=0;
            activeObjective.lastFailureReason="";
            activeObjective.failedApproaches.clear();
            activeObjective.lastOutcome=action+" progressed ("+newMetric+"/"+activeObjective.targetMetric+")";
            if(newMetric>=activeObjective.targetMetric) {
                milestone("achieved "+activeObjective.label);
                activeObjective=null;
            }
            return;
        }
        // Only penalize approaches that either failed outright or matched the current active approach with zero progress.
        if(!succeeded || app.equals(activeObjective.approach)) {
            activeObjective.approachFailures++;
            String reason=(failureReason==null || failureReason.isBlank())
                ?(succeeded?"no_verified_progress":"failed"):failureReason.strip();
            activeObjective.lastFailureReason=reason;
            activeObjective.lastOutcome=action+" -> "+reason;
            if(activeObjective.approachFailures>=2) {
                if(!activeObjective.failedApproaches.contains(app)) activeObjective.failedApproaches.add(app);
                activeObjective.approachFailures=0;
                pickViableApproach(activeObjective,viableApproaches==null?List.of():viableApproaches);
            }
        }
    }

    void describeObjective(Map<String,Object> out) {
        if(activeObjective==null) return;
        activeObjective.ensureLists();
        var m=new LinkedHashMap<String,Object>();
        m.put("objective",activeObjective.label);
        m.put("success",activeObjective.successCondition);
        m.put("progress",activeObjective.lastVerifiedMetric+"/"+activeObjective.targetMetric);
        if(!activeObjective.approach.isEmpty()) m.put("approach",activeObjective.approach);
        if(!activeObjective.lastOutcome.isEmpty()) m.put("lastOutcome",activeObjective.lastOutcome);
        if(!activeObjective.lastFailureReason.isEmpty()) m.put("lastFailure",activeObjective.lastFailureReason);
        if(!activeObjective.failedApproaches.isEmpty()) m.put("avoidApproaches",List.copyOf(activeObjective.failedApproaches));
        out.put("activeObjective",m);
    }
    void finished(String token) {
        if(token==null || token.isBlank() || token.equals("continue") || token.equals("rest")) return;
        recent.addFirst(token);
        if(recent.size()>10) recent.removeLast();
        attempts=Math.min(1000,attempts+1);
    }
    void milestone(String what) {
        if(achievements.contains(what)) return;
        achievements.addFirst(what);
        while(achievements.size()>6) achievements.removeLast();
        attempts=0;
        recent.clear();
    }
    int construction(String name,String anchor,int done,int total) {
        if(total<=0 || done<0 || done>total) return 0;
        String key=name+" @ "+anchor+"/"+total;
        Integer previous=bestBuild.get(key);
        if(previous==null || done>previous) {
            if(previous!=null) { attempts=0; recent.clear(); }
            bestBuild.put(key,done);
            if(bestBuild.size()>16) bestBuild.remove(bestBuild.keySet().iterator().next());
            return previous==null?0:done-previous;
        }
        return 0;
    }
    static boolean canConfirm(int done,int total,boolean home,boolean habitable) {
        return total>=8 && done==total && (!home || habitable);
    }
    void confirm(String name,String at,int done,int total,boolean home,boolean habitable) {
        if(!canConfirm(done,total,home,habitable)) return;
        verifiedBuilds.put(name,at);
        if(verifiedBuilds.size()>24) verifiedBuilds.remove(verifiedBuilds.keySet().iterator().next());
        milestone("finished "+name+" @ "+at);
    }
    static String recalled(String entry) {
        return entry.startsWith("Finished building ")?"Past building note, verify on site: "+entry:entry;
    }
    List<String> repetitive() {
        if(attempts<5) return List.of();
        return recent.stream().distinct().filter(a->Collections.frequency(recent,a)>=3).toList();
    }
    void describe(Map<String,Object> out,boolean ponder) {
        if(!achievements.isEmpty() && (ponder || attempts>=6))
            out.put("milestones",List.copyOf(achievements.subList(0,Math.min(ponder?5:2,achievements.size()))));
        if(attempts>=6) out.put("actionsSinceMilestone",attempts);
    }
    // A design budget, not a blueprint. Alternate conversions share the same source inventory.
    static Map<String,Object> palette(Map<String,Integer> supply,Map<String,String> planksFromLog) {
        var palette=new LinkedHashMap<String,Integer>();
        var conversions=new LinkedHashMap<String,String>();
        supply.entrySet().stream().filter(e->e.getValue()>0)
            .sorted(Map.Entry.<String,Integer>comparingByValue().reversed().thenComparing(Map.Entry::getKey))
            .limit(8).forEach(e->{
                palette.put(e.getKey(),e.getValue());
                if(planksFromLog.containsKey(e.getKey())) conversions.put(e.getKey(),planksFromLog.get(e.getKey()));
            });
        var out=new LinkedHashMap<String,Object>();
        out.put("blocksCarried",palette);
        if(!conversions.isEmpty()) out.put("conversionPerLog",conversions);
        return out;
    }
}
