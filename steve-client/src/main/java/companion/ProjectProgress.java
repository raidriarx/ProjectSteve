package companion;

import java.util.*;

/** Tracks completed work & persistent closed-loop objectives across Ponder, interruptions, and reconnects. */
final class ProjectProgress {
    /** Use the same one-stack reserve as storage when cargo space is scarce.
     * Unknown mod drops do not suppress an ore. Never count a block as nine ingots. */
    static boolean oreReserveMet(String ore,Map<String,Integer> bag,int freeSlots) {
        if(ore==null || !ore.endsWith("_ore")) return false;
        String material=ore.substring(0,ore.length()-4);
        String drop=material.equals("lapis")?"lapis_lazuli":material;
        int stock=bag.getOrDefault(drop,0)+bag.getOrDefault("raw_"+material,0)+
            bag.getOrDefault(material+"_ingot",0)+bag.getOrDefault(ore,0)+bag.getOrDefault("deepslate_"+ore,0);
        return stock>=64 && (freeSlots<=3 || stock>=128);
    }

    /**
     * Reusable persisted objective state: tracks chosen objective, measurable success condition,
     * current approach, last verified progress, failure reason, and failed approaches for strategy switching.
     */
    static final class ActiveObjective {
        String id="";
        String label="";
        String successCondition="";
        String approach="";
        String targetAction="";
        String nextAction="";
        int baselineMetric;
        int lastVerifiedMetric;
        int lastLiveMetric;
        int lastFoodLevel=20;
        int lastRawSupply;
        int consumedMeals;
        int bestDepthY=Integer.MAX_VALUE;
        int bestFarmDist=Integer.MAX_VALUE;
        int targetMetric=1;
        int deathsAtStart;
        String lastOutcome="";
        String lastFailureReason="";
        int approachFailures;
        List<String> failedApproaches=new ArrayList<>();
        List<String> prerequisiteActions=new ArrayList<>();
        long updatedDay;

        void ensureLists() {
            if(failedApproaches==null) failedApproaches=new ArrayList<>();
            if(prerequisiteActions==null) prerequisiteActions=new ArrayList<>();
            if(id==null) id="";
            if(label==null) label="";
            if(successCondition==null) successCondition="";
            if(approach==null) approach="";
            if(targetAction==null) targetAction="";
            if(nextAction==null) nextAction="";
            if(lastOutcome==null) lastOutcome="";
            if(lastFailureReason==null) lastFailureReason="";
        }
    }

    /** Shared concise live commitment across Fast & Ponder: objective, next feasible action, paused project + why, resume trigger. */
    static final class LiveCommitment {
        String objective="";
        String nextAction="";
        String pausedProject="";
        String pauseReason="";
        List<String> pauseReasons=new ArrayList<>();
        String resumeCondition="";
        String resumedProject="";
        String phaseAtSet="day";
        long updatedDay;

        void ensureStrings() {
            if(objective==null) objective="";
            if(nextAction==null) nextAction="";
            if(pausedProject==null) pausedProject="";
            if(pauseReason==null) pauseReason="";
            if(pauseReasons==null) pauseReasons=new ArrayList<>();
            if(pauseReasons.isEmpty() && !pauseReason.isBlank()) {
                for(String part:pauseReason.split("\\+")) {
                    String s=part.strip();
                    if(!s.isEmpty() && !pauseReasons.contains(s)) pauseReasons.add(s);
                }
            }
            if(resumeCondition==null) resumeCondition="";
            if(resumedProject==null) resumedProject="";
            if(phaseAtSet==null) phaseAtSet="day";
        }
    }

    final List<String> recent=new ArrayList<>();
    final List<String> achievements=new ArrayList<>();
    final Map<String,Integer> bestBuild=new LinkedHashMap<>();
    final Map<String,String> verifiedBuilds=new LinkedHashMap<>();
    ActiveObjective activeObjective;
    LiveCommitment commitment;
    static int ranchStage(boolean pen,int adults,int calves) {
        if(!pen) return 0;
        if(adults<2) return 1;
        return calves>0?3:2;
    }

    // An established field makes ranching possible. It does not make every exploration leg a cow search.
    static boolean pursueRanch(boolean chosen,boolean blueprint,boolean pen,boolean belowGround,
                                boolean gearAlternative,List<String> actions) {
        if(pen && (actions.contains("breed:cow") || actions.contains("herd:cow"))) return true;
        if(belowGround) return false;
        if(blueprint && actions.contains("build:work")) return true;
        if(!chosen) return false;
        if(!gearAlternative) return true;
        return pen ? actions.contains("move:explore") : !blueprint && actions.contains("ponder");
    }

    int attempts;
    String lastSite="";

    /** Synchronizes the single shared Fast/Ponder live commitment across dusk/dawn phase transitions & nested survival interrupts. */
    void syncCommitment(String phase,long day,String currentProject,String liveObjective,String exactNext,
                        boolean nightInterrupt,String nightAction,boolean foodInterrupt) {
        syncCommitment(phase,day,currentProject,liveObjective,exactNext,nightInterrupt,nightAction,foodInterrupt,false);
    }

    void syncCommitment(String phase,long day,String currentProject,String liveObjective,String exactNext,
                        boolean nightInterrupt,String nightAction,boolean foodInterrupt,boolean slept) {
        if(commitment==null) commitment=new LiveCommitment();
        commitment.ensureStrings();
        String curPhase=(phase==null || phase.isBlank())?"day":phase.toLowerCase(Locale.ROOT);
        boolean isNightPhase="sunset".equals(curPhase) || "night".equals(curPhase);
        String proj=currentProject==null?"":currentProject.strip();
        String objLabel=(liveObjective==null || liveObjective.isBlank())?proj:liveObjective.strip();
        String next=exactNext==null?"":exactNext.strip();

        boolean wasPaused=!commitment.pausedProject.isEmpty() || !commitment.pauseReasons.isEmpty();
        boolean hadNightPause=commitment.pauseReasons.contains("dusk_safety");
        // Night pause stays active throughout sunset/night until actual daylight (!isNightPhase) OR confirmed sleep,
        // even if a bed/shelter action is temporarily unavailable on one tick!
        boolean nightStillActive=nightInterrupt || (hadNightPause && isNightPhase && !slept);
        // Food pause tracks the exact food_recovery invariant (edibleNutrition>=12), NOT meals==0!
        boolean foodStillActive=foodInterrupt;

        var activeBlockers=new ArrayList<String>();
        if(nightStillActive) activeBlockers.add("dusk_safety");
        if(foodStillActive) activeBlockers.add("food_recovery");

        if(!activeBlockers.isEmpty()) {
            // Capture the interrupted non-survival project once and NEVER clobber it on nested pauses.
            String projLower=proj.toLowerCase(Locale.ROOT);
            if(commitment.pausedProject.isEmpty() && !proj.isEmpty() &&
               !projLower.contains("sleep") && !projLower.contains("night") && !projLower.contains("food")) {
                commitment.pausedProject=proj;
            }
            // Invariant: NEVER simultaneously paused and resumed!
            commitment.resumedProject="";
            commitment.pauseReasons=activeBlockers;
            commitment.pauseReason=String.join("+",activeBlockers);
            var conds=new ArrayList<String>();
            if(nightStillActive) conds.add("dawn_or_slept");
            if(foodStillActive) conds.add("edibleNutrition>=12");
            commitment.resumeCondition=String.join(" && ",conds);
            if(nightStillActive) {
                commitment.objective="Return to bed or safe refuge for the night";
                String chosen=(nightAction!=null && !nightAction.isBlank())?nightAction:next;
                commitment.nextAction=chosen.startsWith("build:")?"":chosen;
            } else {
                commitment.objective=objLabel.isEmpty()?"Secure safe food reserve":objLabel;
                commitment.nextAction=next.startsWith("build:")?"":next;
            }
            commitment.phaseAtSet=curPhase;
            commitment.updatedDay=day;
            return;
        }

        // ALL blocking conditions cleared -> resume the paused project ONCE!
        if(wasPaused) {
            commitment.resumedProject=commitment.pausedProject;
            commitment.pausedProject="";
            commitment.pauseReasons.clear();
            commitment.pauseReason="";
            commitment.resumeCondition="";
        } else {
            // Already resumed on a prior turn — clear one-shot resume marker so it only triggers once.
            commitment.resumedProject="";
        }

        String activeTitle=!objLabel.isEmpty()?objLabel:(!commitment.resumedProject.isEmpty()?commitment.resumedProject:proj);
        commitment.objective=activeTitle;
        commitment.nextAction=next;
        commitment.phaseAtSet=curPhase;
        commitment.updatedDay=day;
    }

    void describeCommitment(Map<String,Object> report) {
        if(commitment==null) return;
        commitment.ensureStrings();
        if(commitment.objective.isEmpty() && commitment.nextAction.isEmpty() && commitment.pausedProject.isEmpty()) return;
        var out=new LinkedHashMap<String,Object>();
        if(!commitment.objective.isEmpty()) out.put("objective",commitment.objective);
        if(!commitment.nextAction.isEmpty()) out.put("nextAction",commitment.nextAction);
        if(!commitment.pausedProject.isEmpty()) out.put("pausedProject",commitment.pausedProject);
        if(!commitment.pauseReason.isEmpty()) out.put("pauseReason",commitment.pauseReason);
        if(!commitment.resumeCondition.isEmpty()) out.put("resumeCondition",commitment.resumeCondition);
        if(!commitment.resumedProject.isEmpty() && commitment.pausedProject.isEmpty()) out.put("resumedProject",commitment.resumedProject);
        report.put("commitment",out);
    }

    /** Universal classifier mapping any action into a general strategy family (works across food, gear, building, & mods). */
    static String approachOf(String action) {
        if(action==null || action.isBlank()) return "other";
        if(action.startsWith("hunt:")) return "hunt";
        if(action.startsWith("herd:") || action.startsWith("breed:")) return "ranch";
        if(action.startsWith("smelt:") || action.equals("move:furnace")) return "smelt";
        if(action.startsWith("farm:") || action.equals("move:farm")) return "farm";
        if(action.equals("move:bed")) return "bed_travel";
        if(action.startsWith("move:base_")) return "base_return";
        if(action.equals("move:range") || action.equals("move:explore") || action.equals("move:north") || action.equals("move:south") ||
           action.equals("move:east") || action.equals("move:west")) return "explore";
        if(action.startsWith("gather:") && action.endsWith("_ore")) return "mine_ore";
        if(action.equals("mine:cave") || action.equals("mine:descend") || action.equals("mine:branch") || action.equals("mine:vein")) return "mine_descend";
        if(action.startsWith("craft:")) return "craft";
        if(action.startsWith("place:")) return "place";
        if(action.startsWith("build:")) return "build";
        if(action.startsWith("gather:")) return "gather";
        if(action.startsWith("store:")) return "store";
        return "other";
    }

    /**
     * Synchronizes a measurable objective (food recovery, bed setup, gear upgrade, etc.) with live world state.
     * Persists across Ponder/interruptions/reconnects, tracks confirmed eating across replenishment, and rejects respawn false positives!
     */
    void syncObjective(String id,String label,String successCondition,int currentMetric,int targetMetric,
                       int totalDeaths,long day,List<String> viableApproaches) {
        syncObjective(id,label,successCondition,currentMetric,targetMetric,0,20,totalDeaths,day,viableApproaches);
    }

    void syncObjective(String id,String label,String successCondition,int currentMetric,int targetMetric,
                       int rawSupply,int foodLevel,int totalDeaths,long day,List<String> viableApproaches) {
        syncObjective(id,label,successCondition,currentMetric,targetMetric,rawSupply,foodLevel,totalDeaths,day,viableApproaches,"",List.of());
    }

    void syncObjective(String id,String label,String successCondition,int currentMetric,int targetMetric,
                       int rawSupply,int foodLevel,int totalDeaths,long day,List<String> viableApproaches,
                       String exactNextAction,List<String> prerequisites) {
        syncObjective(id,label,successCondition,currentMetric,targetMetric,rawSupply,foodLevel,totalDeaths,day,
            viableApproaches,exactNextAction,prerequisites,"",currentMetric>=targetMetric);
    }

    void syncObjective(String id,String label,String successCondition,int currentMetric,int targetMetric,
                       int rawSupply,int foodLevel,int totalDeaths,long day,List<String> viableApproaches,
                       String exactNextAction,List<String> prerequisites,String targetAction,boolean goalSatisfied) {
        if(id==null || id.isBlank() || targetMetric<=0) return;
        var viable=viableApproaches==null?List.<String>of():viableApproaches;
        String nextStep=exactNextAction==null?"":exactNextAction.strip();
        String targetAct=targetAction==null?"":targetAction.strip();
        var prereqs=prerequisites==null?List.<String>of():prerequisites;
        if(activeObjective!=null) activeObjective.ensureLists();
        if(activeObjective!=null && activeObjective.id.equals(id)) {
            if(totalDeaths>activeObjective.deathsAtStart) {
                // Intervening death: reset consumption evidence & never count respawn resets as completion or verified gain!
                activeObjective.deathsAtStart=totalDeaths;
                activeObjective.consumedMeals=0;
                activeObjective.bestDepthY=Integer.MAX_VALUE;
                activeObjective.bestFarmDist=Integer.MAX_VALUE;
                activeObjective.lastVerifiedMetric=Math.min(activeObjective.lastVerifiedMetric,currentMetric);
                activeObjective.lastLiveMetric=currentMetric;
                activeObjective.lastRawSupply=rawSupply;
                activeObjective.lastFoodLevel=foodLevel;
                activeObjective.lastFailureReason="interrupted_by_death";
                activeObjective.lastOutcome="reset after death";
                activeObjective.updatedDay=day;
            } else {
                // Confirmed safe meal consumption: live reserve depleted AND hunger rose with zero intervening death!
                if("food_recovery".equals(id) && currentMetric<activeObjective.lastLiveMetric && foodLevel>activeObjective.lastFoodLevel) {
                    activeObjective.consumedMeals++;
                    // Lower replenishment baseline so restocking from the new post-meal reserve counts as real progress!
                    activeObjective.lastVerifiedMetric=currentMetric;
                    activeObjective.approachFailures=0;
                    activeObjective.lastFailureReason="";
                    activeObjective.lastOutcome="ate safe meal (hunger "+activeObjective.lastFoodLevel+"->"+foodLevel+", reserve "+currentMetric+"/"+targetMetric+")";
                    activeObjective.updatedDay=day;
                } else if(currentMetric>activeObjective.lastVerifiedMetric) {
                    activeObjective.lastVerifiedMetric=currentMetric;
                    activeObjective.approachFailures=0;
                    activeObjective.lastFailureReason="";
                    activeObjective.failedApproaches.clear();
                    activeObjective.updatedDay=day;
                } else if("food_recovery".equals(id) && rawSupply>activeObjective.lastRawSupply) {
                    // Raw food gathered is real intermediate progress (clears hunt failures), but NEVER completes safe reserve!
                    activeObjective.approachFailures=0;
                    activeObjective.lastFailureReason="";
                    activeObjective.lastOutcome="gathered cookable food ("+rawSupply+" raw)";
                    activeObjective.updatedDay=day;
                }
                activeObjective.lastLiveMetric=currentMetric;
                activeObjective.lastRawSupply=rawSupply;
                activeObjective.lastFoodLevel=foodLevel;
                // Strict completion: prerequisite inputs (e.g. 4 leather or 3 iron + 2 sticks) NEVER complete an equipment upgrade!
                if(goalSatisfied) {
                    milestone("achieved "+activeObjective.label+(activeObjective.consumedMeals>0?" (ate "+activeObjective.consumedMeals+" meal)":""));
                    activeObjective=null;
                    return;
                }
            }
            activeObjective.label=label;
            activeObjective.successCondition=successCondition;
            activeObjective.targetMetric=targetMetric;
            activeObjective.targetAction=targetAct;
            activeObjective.nextAction=nextStep;
            activeObjective.prerequisiteActions=new ArrayList<>(prereqs);
            if(!nextStep.isEmpty() && !activeObjective.failedApproaches.contains(approachOf(nextStep))) {
                activeObjective.approach=approachOf(nextStep);
            } else {
                pickViableApproach(activeObjective,viable);
            }
            return;
        }
        if(goalSatisfied) return;
        var obj=new ActiveObjective();
        obj.id=id;
        obj.label=label;
        obj.successCondition=successCondition;
        obj.baselineMetric=currentMetric;
        obj.lastVerifiedMetric=currentMetric;
        obj.lastLiveMetric=currentMetric;
        obj.lastRawSupply=rawSupply;
        obj.lastFoodLevel=foodLevel;
        obj.targetMetric=targetMetric;
        obj.deathsAtStart=totalDeaths;
        obj.targetAction=targetAct;
        obj.nextAction=nextStep;
        obj.prerequisiteActions=new ArrayList<>(prereqs);
        obj.updatedDay=day;
        if(!nextStep.isEmpty()) obj.approach=approachOf(nextStep);
        else pickViableApproach(obj,viable);
        activeObjective=obj;
    }

    private static void pickViableApproach(ActiveObjective obj,List<String> viable) {
        obj.ensureLists();
        if(viable.isEmpty()) return;
        // "explore" is a search fallback: whenever a direct actionable approach (smelt/craft/place/farm/hunt/mine_ore)
        // becomes viable and isn't in failedApproaches, immediately promote from "explore" to that direct approach!
        if("explore".equals(obj.approach)) {
            for(String v:viable) {
                if(!"explore".equals(v) && !obj.failedApproaches.contains(v)) {
                    obj.approach=v;
                    obj.approachFailures=0;
                    return;
                }
            }
        }
        if(!obj.approach.isEmpty() && viable.contains(obj.approach) && !obj.failedApproaches.contains(obj.approach)) return;
        for(String v:viable) {
            if(!obj.failedApproaches.contains(v)) { obj.approach=v; return; }
        }
        // All viable approaches were tried once — cycle cleanly so the agent is never permanently deadlocked.
        obj.failedApproaches.clear();
        obj.approach=viable.getFirst();
    }

    /** Framework-level relevance guard: prevents unrelated actions (e.g. craft:birch_planks or smelt:oak_log) from crediting or poisoning an active objective. */
    static boolean isRelevantAction(ActiveObjective obj,String action,List<String> viableApproaches) {
        if(obj==null || action==null || action.isBlank()) return false;
        obj.ensureLists();
        if(action.equals(obj.targetAction) || action.equals(obj.nextAction) || obj.prerequisiteActions.contains(action))
            return true;
        String app=approachOf(action);
        if("other".equals(app)) return false;
        if("food_recovery".equals(obj.id)) {
            if("hunt".equals(app) || "farm".equals(app) || "explore".equals(app)) return true;
            if("smelt".equals(app)) return !action.endsWith("_log") && !action.equals("smelt:sand") && !action.equals("smelt:cobblestone");
            return action.equals("craft:bread") || action.equals("craft:bone_meal") || action.equals("move:furnace") ||
                   action.equals("craft:furnace") || action.equals("place:furnace") ||
                   action.equals("craft:crafting_table") || action.equals("place:crafting_table");
        }
        if("bed_setup".equals(obj.id)) {
            return action.equals("hunt:sheep") || action.endsWith("_bed") || "explore".equals(app) ||
                   action.equals("craft:crafting_table") || action.equals("place:crafting_table");
        }
        if("farm_setup".equals(obj.id)) {
            return "farm".equals(app) || action.endsWith("_hoe") || "explore".equals(app);
        }
        if("ranch_setup".equals(obj.id)) {
            return "ranch".equals(app) || "build".equals(app) || action.endsWith("_fence") || action.endsWith("_fence_gate") || "explore".equals(app);
        }
        if(obj.id.startsWith("upgrade:")) {
            String target=obj.id.substring(8);
            if(action.equals("craft:"+target)) return true;
            boolean inViable=viableApproaches!=null && viableApproaches.contains(app);
            if("mine_ore".equals(app) || "mine_descend".equals(app)) return "mine_ore".equals(obj.approach) || "mine_descend".equals(obj.approach) || inViable;
            // For upgrade hunts (e.g. leather_boots -> hunt:cow), ONLY accept matching producer species bound in prerequisites!
            if("hunt".equals(app)) return obj.prerequisiteActions.contains(action) || action.equals(obj.nextAction);
            if("explore".equals(app)) return "explore".equals(obj.approach);
            if("smelt".equals(app)) return ("smelt".equals(obj.approach) || inViable) && !action.endsWith("_log") && !action.equals("smelt:sand") && !action.equals("smelt:cobblestone");
            return false; // Unrelated crafts/places/hunts (birch_planks, chest, hunt:pig for leather, etc.) are never credited or penalized!
        }
        return app.equals(obj.approach);
    }

    /**
     * Records an observed action outcome against the active objective.
     * Separates prerequisite progress from verified target completion, skips unrelated verbs, and switches strategy after 2 ineffective attempts!
     */
    void recordObjectiveAttempt(String action,boolean succeeded,int newMetric,String failureReason,
                                int totalDeaths,long day,List<String> viableApproaches) {
        recordObjectiveAttempt(action,succeeded,newMetric,0,20,failureReason,totalDeaths,day,viableApproaches);
    }

    void recordObjectiveAttempt(String action,boolean succeeded,int newMetric,int rawSupply,int foodLevel,
                                String failureReason,int totalDeaths,long day,List<String> viableApproaches) {
        boolean implicitSatisfied=activeObjective!=null && activeObjective.targetAction.isEmpty() && newMetric>=activeObjective.targetMetric;
        recordObjectiveAttempt(action,succeeded,newMetric,rawSupply,foodLevel,failureReason,totalDeaths,day,viableApproaches,implicitSatisfied);
    }

    void recordObjectiveAttempt(String action,boolean succeeded,int newMetric,int rawSupply,int foodLevel,
                                String failureReason,int totalDeaths,long day,List<String> viableApproaches,boolean goalSatisfied) {
        recordObjectiveAttempt(action,succeeded,newMetric,rawSupply,foodLevel,failureReason,totalDeaths,day,viableApproaches,goalSatisfied,Integer.MAX_VALUE);
    }

    void recordObjectiveAttempt(String action,boolean succeeded,int newMetric,int rawSupply,int foodLevel,
                                String failureReason,int totalDeaths,long day,List<String> viableApproaches,boolean goalSatisfied,int currentY) {
        recordObjectiveAttempt(action,succeeded,newMetric,rawSupply,foodLevel,failureReason,totalDeaths,day,viableApproaches,goalSatisfied,currentY,0);
    }

    void recordObjectiveAttempt(String action,boolean succeeded,int newMetric,int rawSupply,int foodLevel,
                                String failureReason,int totalDeaths,long day,List<String> viableApproaches,boolean goalSatisfied,int currentY,long movedHorizontal) {
        recordObjectiveAttempt(action,succeeded,newMetric,rawSupply,foodLevel,failureReason,totalDeaths,day,viableApproaches,goalSatisfied,currentY,movedHorizontal,Integer.MAX_VALUE);
    }

    void recordObjectiveAttempt(String action,boolean succeeded,int newMetric,int rawSupply,int foodLevel,
                                String failureReason,int totalDeaths,long day,List<String> viableApproaches,boolean goalSatisfied,int currentY,long movedHorizontal,int farmDist) {
        if(activeObjective==null) return;
        activeObjective.ensureLists();
        if(totalDeaths>activeObjective.deathsAtStart) {
            activeObjective.deathsAtStart=totalDeaths;
            activeObjective.consumedMeals=0;
            activeObjective.bestDepthY=Integer.MAX_VALUE;
            activeObjective.bestFarmDist=Integer.MAX_VALUE;
            activeObjective.lastVerifiedMetric=Math.min(activeObjective.lastVerifiedMetric,newMetric);
            activeObjective.lastLiveMetric=newMetric;
            activeObjective.lastRawSupply=rawSupply;
            activeObjective.lastFoodLevel=foodLevel;
            activeObjective.lastFailureReason="interrupted_by_death";
            activeObjective.lastOutcome=action+" interrupted by death";
            activeObjective.updatedDay=day;
            return;
        }
        String app=approachOf(action);
        if("other".equals(app)) return;
        boolean ateMeal="food_recovery".equals(activeObjective.id) && newMetric<activeObjective.lastLiveMetric && foodLevel>activeObjective.lastFoodLevel;
        if(ateMeal) {
            activeObjective.updatedDay=day;
            activeObjective.consumedMeals++;
            activeObjective.lastVerifiedMetric=newMetric;
            activeObjective.lastLiveMetric=newMetric;
            activeObjective.lastRawSupply=rawSupply;
            activeObjective.lastFoodLevel=foodLevel;
            activeObjective.approachFailures=0;
            activeObjective.lastFailureReason="";
            activeObjective.lastOutcome="ate safe meal (hunger "+foodLevel+", reserve "+newMetric+"/"+activeObjective.targetMetric+")";
            return;
        }
        if(goalSatisfied && (action.equals(activeObjective.targetAction) || isRelevantAction(activeObjective,action,viableApproaches))) {
            activeObjective.updatedDay=day;
            milestone("achieved "+activeObjective.label+(activeObjective.consumedMeals>0?" (ate "+activeObjective.consumedMeals+" meal)":""));
            activeObjective=null;
            return;
        }
        // Skip unrelated verbs (e.g. craft:birch_planks or smelt:oak_log while upgrading leather_boots)!
        if(!isRelevantAction(activeObjective,action,viableApproaches)) return;
        activeObjective.updatedDay=day;
        if(newMetric>activeObjective.lastVerifiedMetric) {
            activeObjective.lastVerifiedMetric=newMetric;
            activeObjective.lastLiveMetric=newMetric;
            activeObjective.lastRawSupply=rawSupply;
            activeObjective.lastFoodLevel=foodLevel;
            activeObjective.approachFailures=0;
            activeObjective.lastFailureReason="";
            activeObjective.failedApproaches.clear();
            activeObjective.lastOutcome=action+" progressed ("+newMetric+"/"+activeObjective.targetMetric+")";
            if(goalSatisfied) {
                milestone("achieved "+activeObjective.label+(activeObjective.consumedMeals>0?" (ate "+activeObjective.consumedMeals+" meal)":""));
                activeObjective=null;
            }
            return;
        }
        if("food_recovery".equals(activeObjective.id) && rawSupply>activeObjective.lastRawSupply) {
            activeObjective.lastLiveMetric=newMetric;
            activeObjective.lastRawSupply=rawSupply;
            activeObjective.lastFoodLevel=foodLevel;
            activeObjective.approachFailures=0;
            activeObjective.lastFailureReason="";
            activeObjective.lastOutcome=action+" gathered cookable food ("+rawSupply+" raw; cook for safe reserve)";
            return;
        }
        // Exploring into a brand-new area (>=20m away) refreshes local wildlife availability — unban "hunt" cleanly!
        if(succeeded && "explore".equals(app) && movedHorizontal>=20 && activeObjective.failedApproaches.contains("hunt")) {
            activeObjective.failedApproaches.remove("hunt");
            activeObjective.approachFailures=0;
            activeObjective.lastFailureReason="";
            activeObjective.lastOutcome=action+" reached new hunting ground ("+movedHorizontal+"m)";
            pickViableApproach(activeObjective,viableApproaches==null?List.of():viableApproaches);
            return;
        }
        // Multi-leg travel toward a distant remembered farm or furnace counts as real intermediate progress while closing distance!
        if(succeeded && "move:furnace".equals(action) && movedHorizontal>=12) {
            activeObjective.lastLiveMetric=newMetric;
            activeObjective.lastRawSupply=rawSupply;
            activeObjective.lastFoodLevel=foodLevel;
            activeObjective.approachFailures=0;
            activeObjective.lastFailureReason="";
            activeObjective.lastOutcome="move:furnace advanced "+movedHorizontal+"m toward remembered furnace";
            return;
        }
        // Never ban "farm" mid-journey when move:farm reduced distance by >=10m, and never falsely complete food_recovery!
        if(succeeded && "move:farm".equals(action)) {
            int prevDist=activeObjective.bestFarmDist<=0?Integer.MAX_VALUE:activeObjective.bestFarmDist;
            boolean closedKnown=farmDist>=0 && farmDist<Integer.MAX_VALUE && (prevDist==Integer.MAX_VALUE || farmDist<=prevDist-10);
            boolean movedToward=farmDist==Integer.MAX_VALUE && movedHorizontal>=12;
            if(closedKnown || movedToward) {
                if(farmDist>=0 && farmDist<Integer.MAX_VALUE) activeObjective.bestFarmDist=farmDist;
                activeObjective.lastLiveMetric=newMetric;
                activeObjective.lastRawSupply=rawSupply;
                activeObjective.lastFoodLevel=foodLevel;
                activeObjective.approachFailures=0;
                activeObjective.lastFailureReason="";
                activeObjective.lastOutcome=farmDist>=0 && farmDist<Integer.MAX_VALUE
                    ?"move:farm closed distance to farm ("+farmDist+"m remaining)"
                    :"move:farm advanced "+movedHorizontal+"m toward farm";
                return;
            }
        }
        // Sustained safe underground descent toward ore layers (at least 4 blocks deeper than previous best without fluid failure)
        // counts as real expedition progress — never penalize safe depth progress as no_verified_progress, and never falsely complete!
        if(succeeded && activeObjective.id.startsWith("upgrade:") && currentY<Integer.MAX_VALUE &&
           ("mine:descend".equals(action) || "mine:cave".equals(action))) {
            int prevBest=activeObjective.bestDepthY==0?Integer.MAX_VALUE:activeObjective.bestDepthY;
            if((prevBest==Integer.MAX_VALUE && !"mine:cave".equals(action)) || (prevBest!=Integer.MAX_VALUE && currentY<=prevBest-4)) {
                activeObjective.bestDepthY=currentY;
                activeObjective.lastLiveMetric=newMetric;
                activeObjective.lastRawSupply=rawSupply;
                activeObjective.lastFoodLevel=foodLevel;
                activeObjective.approachFailures=0;
                activeObjective.lastFailureReason="";
                activeObjective.lastOutcome=action+" descended safely to Y="+currentY;
                return;
            }
        }
        // Completing a prerequisite step in the dependency chain (e.g. table -> furnace -> smelt -> collect) is real intermediate progress!
        if(succeeded && (action.equals(activeObjective.nextAction) || activeObjective.prerequisiteActions.contains(action)) &&
           !action.equals(activeObjective.targetAction) && !"mine:descend".equals(action) && !"mine:cave".equals(action)) {
            activeObjective.lastLiveMetric=newMetric;
            activeObjective.lastRawSupply=rawSupply;
            activeObjective.lastFoodLevel=foodLevel;
            activeObjective.approachFailures=0;
            activeObjective.lastFailureReason="";
            activeObjective.lastOutcome=action+" advanced prerequisite chain";
            return;
        }
        activeObjective.lastLiveMetric=newMetric;
        activeObjective.lastRawSupply=rawSupply;
        activeObjective.lastFoodLevel=foodLevel;
        // Only penalize relevant actions that either failed outright or matched the current active approach with zero progress.
        if(!succeeded || app.equals(activeObjective.approach)) {
            activeObjective.approachFailures++;
            String reason=(failureReason==null || failureReason.isBlank())
                ?(succeeded?"no_verified_progress":"failed"):failureReason.strip();
            activeObjective.lastFailureReason=reason;
            activeObjective.lastOutcome=action+" -> "+reason;
            if(activeObjective.approachFailures>=2) {
                if(!activeObjective.failedApproaches.contains(app)) activeObjective.failedApproaches.add(app);
                activeObjective.approachFailures=0;
                if(action.equals(activeObjective.nextAction)) activeObjective.nextAction="";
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
        m.put("progress",activeObjective.lastLiveMetric+"/"+activeObjective.targetMetric);
        if(activeObjective.consumedMeals>0) m.put("mealsEaten",activeObjective.consumedMeals);
        if(activeObjective.lastRawSupply>0 && "food_recovery".equals(activeObjective.id)) m.put("rawFoodHeld",activeObjective.lastRawSupply);
        if(!activeObjective.approach.isEmpty()) m.put("approach",activeObjective.approach);
        if(!activeObjective.nextAction.isEmpty()) m.put("nextStep",activeObjective.nextAction);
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
