package companion;

import java.util.*;

/** Soft recommendations only. The executor owns preconditions, interrupts and navigation. */
final class ProjectAdvisor {
    record Situation(ExperienceBook.Point here,long day,int hp,int food,int meals,int tier,int armor,
                     boolean shield,boolean night,int boredom,int social,boolean quiet,boolean addressed) {}
    record Step(String action,int score,String reason) {}
    String compostStep="";
    private final ExperienceBook book;
    private final Situation s;
    private final List<String> allowed;
    private final Map<String,Step> options=new LinkedHashMap<>();
    private final Map<String,Set<ExperienceBook.Point>> stationAlternatives=new HashMap<>();
    private final List<String> cautions=new ArrayList<>();
    private final Map<String,Object> report=new LinkedHashMap<>();

    ProjectAdvisor(ExperienceBook book,Situation s,List<String> allowed) {
        this.book=book; this.s=s; this.allowed=allowed;
        if(s.tier>book.peakTier) book.progress.milestone("pick tier "+s.tier);
        if(s.armor>book.peakArmor) book.progress.milestone("armor "+s.armor);
        book.peakTier=Math.max(book.peakTier,s.tier);
        book.peakArmor=Math.max(book.peakArmor,s.armor);
        if(s.tier<book.peakTier || s.armor<book.peakArmor)
            report.put("previousBest",Map.of("pickTier",book.peakTier,"armor",book.peakArmor));
    }
    private boolean recentFailure(String a) {
        return book.progress.recent.stream().limit(5).anyMatch(a::equals);
    }
    Situation situation() {return s;}
    void offer(String action,int score,String why) {
        if(!allowed.contains(action)) return;
        var old=options.get(action);
        if(old==null || old.score<score) options.put(action,new Step(action,score,why));
    }
    void reuse(String item,ExperienceBook.Point known) {
        for(String verb:List.of("craft:","place:")) {
            String action=verb+item;
            if(!allowed.contains(action)) continue;
            var alternatives=stationAlternatives.computeIfAbsent(action,k->new HashSet<>());
            if(alternatives.isEmpty()) cautions.add(action+" duplicates station at "+known.coords());
            if(Math.abs(s.here.y()-known.y())<=6 && s.here.distance(known)<=48*48) alternatives.add(known);
            options.put(action,new Step(action,-50,"reuse station"));
            if(known.equals(book.camps.get(s.here.dimension()))) offer("move:camp",71,"use existing "+item);
        }
    }
    void deferDuplicates(boolean explicitProject,boolean allowOutpost) {
        if(s.addressed || explicitProject || allowOutpost || s.hp<=8 || s.food<=8) return;
        var defer=new HashSet<String>();
        stationAlternatives.forEach((action,points)->{
            if(points.size()>=2 || points.size()==1 && book.experience(s.here,action,s.day)<=-2) defer.add(action);
        });
        if(!defer.isEmpty() && allowed.stream().anyMatch(a->!defer.contains(a) && !Set.of("rest","ponder","continue").contains(a)))
            allowed.removeIf(defer::contains);
    }
    private boolean nightInterruptActive;
    private String nightSafetyAction="";
    private String readyGearUpgrade="";
    private String readyGearPrereq="";

    /** Safe dusk/night interruption: returns to distant remembered bed (even >85m), or prioritizes nearby refuge, and suppresses unrelated build/stone detours. */
    void duskSafety(boolean hasRememberedBed,String bedCoords,int bedDist) {
        if(!s.night || s.addressed || s.armor>=8) {
            nightInterruptActive=false;
            nightSafetyAction="";
            return;
        }
        if(allowed.contains("interact:bed")) {
            offer("interact:bed",124,"sleep in nearby bed before monsters overwhelm you");
            nightSafetyAction="interact:bed";
        } else if(allowed.contains("move:bed") && hasRememberedBed &&
                  !(allowed.contains("mine:surface") && book.experience(s.here,"move:bed",s.day)<=-1)) {
            // Protect low-armor players from dangerous long night sprints across modded terrain: prefer immediate shelter when far from bed!
            int safeNightRun=s.armor<4?90:(s.armor<8?160:260);
            boolean tooFarAtNight=bedDist>=0 && bedDist>safeNightRun && allowed.contains("shelter");
            int score=tooFarAtNight?110:120;
            String label=bedCoords.isEmpty()?"remembered bed":(bedCoords+(bedDist>=0?" ("+bedDist+"m)":""));
            offer("move:bed",score,"return to "+label+" for the night");
            if(allowed.contains("shelter")) offer("shelter",tooFarAtNight?118:112,"build nearby night refuge");
            nightSafetyAction=tooFarAtNight?"shelter":"move:bed";
        } else if(allowed.contains("mine:surface") && hasRememberedBed) {
            offer("mine:surface",118,"climb to surface before heading to bed");
            nightSafetyAction="mine:surface";
        } else if(allowed.contains("shelter")) {
            offer("shelter",118,"build safe refuge for the night");
            nightSafetyAction="shelter";
        } else if(allowed.contains("move:camp")) {
            offer("move:camp",114,"return to camp for night safety");
            nightSafetyAction="move:camp";
        } else if(allowed.contains("rest")) {
            nightSafetyAction="rest";
        }
        nightInterruptActive=!nightSafetyAction.isEmpty() || (book.progress.commitment!=null && book.progress.commitment.pauseReasons!=null && book.progress.commitment.pauseReasons.contains("dusk_safety"));
        if(nightInterruptActive) {
            // Suppress unrelated build/stone/log/duplicate-station detours at dusk/night while preserving safety, emergency food/bed crafting & failover!
            var keep=new HashSet<String>(List.of("interact:bed","move:bed","shelter","move:camp","move:land",
                "escape","mine:surface","rest","ponder","continue","visit","invite","smelt:collect","store:withdraw",
                "craft:white_bed","place:white_bed","craft:crafting_table","place:crafting_table"));
            var obj=book.progress.activeObjective;
            if(obj!=null) {
                obj.ensureLists();
                if(!obj.nextAction.isEmpty() && ("food_recovery".equals(obj.id) || "bed_setup".equals(obj.id)))
                    keep.add(obj.nextAction);
            }
            for(String a:allowed) {
                if(a.endsWith("_bed") || a.startsWith("smelt:") && !a.endsWith("_log") && !a.equals("smelt:sand") && !a.equals("smelt:cobblestone"))
                    keep.add(a);
            }
            if(!readyGearUpgrade.isEmpty()) keep.add(readyGearUpgrade);
            if(!readyGearPrereq.isEmpty() && !readyGearPrereq.startsWith("move:explore")) keep.add(readyGearPrereq);
            if(allowed.stream().anyMatch(a->keep.contains(a) && !Set.of("rest","ponder","continue").contains(a))) {
                allowed.removeIf(a->!keep.contains(a));
            } else {
                // Even if bed/shelter is temporarily unavailable at night, NEVER advertise build:work/build:scout while night-paused!
                allowed.removeIf(a->a.startsWith("build:"));
            }
        }
    }

    void syncCommitment(String phase,String currentProject) {
        syncCommitment(phase,currentProject,false);
    }

    void syncCommitment(String phase,String currentProject,boolean slept) {
        var obj=book.progress.activeObjective;
        String liveObj=obj!=null?obj.label:"";
        // Single source of truth: food pause matches the exact food_recovery objective (edibleNutrition<12), NOT meals==0!
        boolean foodInterrupt=obj!=null && "food_recovery".equals(obj.id);
        boolean isNight="sunset".equalsIgnoreCase(phase) || "night".equalsIgnoreCase(phase);
        boolean willPause=nightInterruptActive || foodInterrupt ||
            (book.progress.commitment!=null && book.progress.commitment.pauseReasons!=null &&
             book.progress.commitment.pauseReasons.contains("dusk_safety") && isNight && !slept);
        if(willPause && allowed.stream().anyMatch(a->!a.startsWith("build:"))) {
            allowed.removeIf(a->a.startsWith("build:"));
            options.keySet().removeIf(a->a.startsWith("build:"));
        }
        // During food_recovery (<12 nutrition), also defer deep mine:descend until provisioned (>=2 meals / >=12 nutrition)!
        if(foodInterrupt && allowed.stream().anyMatch(a->!expedition(a) && !a.startsWith("build:"))) {
            allowed.removeIf(ProjectAdvisor::expedition);
            options.keySet().removeIf(ProjectAdvisor::expedition);
        }
        java.util.function.Predicate<String> eligibleForCommitment=a->{
            if(willPause && a.startsWith("build:")) return false;
            if(foodInterrupt && expedition(a)) return false;
            if(obj==null) return true;
            if(!readyGearUpgrade.isEmpty() && a.equals(readyGearUpgrade) && s.hp>10 && s.food>8) return true;
            if(!readyGearPrereq.isEmpty() && a.equals(readyGearPrereq) && s.hp>10 && s.food>8) return true;
            if("food_recovery".equals(obj.id)) {
                return ProjectProgress.isRelevantAction(obj,a,List.of()) ||
                    Set.of("mine:surface","move:land","move:camp","interact:bed","move:bed","shelter","store:withdraw").contains(a);
            }
            return ProjectProgress.isRelevantAction(obj,a,List.of());
        };
        String exactNext="";
        if(!nightSafetyAction.isEmpty() && allowed.contains(nightSafetyAction) && !(willPause && nightSafetyAction.startsWith("build:"))) {
            exactNext=nightSafetyAction;
        } else if(!foodInterrupt && !readyGearUpgrade.isEmpty() && allowed.contains(readyGearUpgrade) && s.hp>10 && s.food>8) {
            exactNext=readyGearUpgrade;
        } else if(!foodInterrupt && !readyGearPrereq.isEmpty() && allowed.contains(readyGearPrereq) && s.hp>10 && s.food>8) {
            exactNext=readyGearPrereq;
        } else if(obj!=null && !obj.nextAction.isEmpty() && allowed.contains(obj.nextAction) && eligibleForCommitment.test(obj.nextAction)) {
            exactNext=obj.nextAction;
        } else {
            // Pick highest-scoring ELIGIBLE option (never fall back to unrelated mine:descend/gather:stone/build:work for food_recovery!).
            var bestOpt=options.values().stream()
                .filter(st->allowed.contains(st.action) && st.score>0 &&
                    eligibleForCommitment.test(st.action) &&
                    !Set.of("continue","ponder","rest").contains(st.action))
                .max(Comparator.comparingInt(st->st.score)).orElse(null);
            if(bestOpt!=null) {
                exactNext=bestOpt.action;
            } else {
                exactNext=allowed.stream()
                    .filter(a->eligibleForCommitment.test(a) && !Set.of("continue","ponder","rest").contains(a))
                    .findFirst()
                    .orElse("");
            }
        }
        book.progress.syncCommitment(phase,s.day,currentProject,liveObj,exactNext,nightInterruptActive,nightSafetyAction,foodInterrupt,slept);
        book.progress.describeCommitment(report);
    }

    /** Surfaces verified bounded pasture herd status, boosts ranching when ready/chosen, and protects the last <=2 breeding cows! */
    void ranching(boolean hasVerifiedPen,String penCoords,int adultsInside,int calvesInside,int wheatHeld,
                  boolean ranchActive,boolean stableFieldReady,int safeNutrition,String cowCoverage) {
        boolean fed=safeNutrition>=12 && s.food>6;
        if(hasVerifiedPen) {
            String loc=penCoords==null || penCoords.isEmpty()?"nearby":penCoords;
            if(adultsInside<2) {
                report.put("herdStatus","Verified bounded cow pasture at "+loc+": "+adultsInside+" adult, "+calvesInside+
                    " calf inside — need "+(2-adultsInside)+" more adult cow(s) lured with wheat ("+wheatHeld+" held) via herd:cow!"+
                    (cowCoverage!=null && !cowCoverage.isEmpty()?" Search coverage: "+cowCoverage:""));
            } else if(adultsInside<4) {
                report.put("herdStatus","Verified bounded cow pasture at "+loc+": "+adultsInside+" adults, "+calvesInside+
                    " calves — breed with wheat ("+wheatHeld+" held) via breed:cow; conserve breeding pair!");
            } else {
                report.put("herdStatus","Thriving cow ranch at "+loc+": "+adultsInside+" adults, "+calvesInside+
                    " calves — keep >=2 breeders alive and harvest surplus for renewable beef & leather!");
            }
            // Only prioritize ranching when safe, daylight, and not in acute food/health emergency (hunger > 6 and hp > 10).
            if(s.food>6 && s.hp>10 && !s.night) {
                if(allowed.contains("breed:cow") && wheatHeld>=2 && (fed || wheatHeld>=4)) {
                    offer("breed:cow",(ranchActive || stableFieldReady)?109:101,"breed penned cows with wheat to expand herd");
                }
                if(allowed.contains("herd:cow") && adultsInside<4 && wheatHeld>=1 && (fed || adultsInside<2)) {
                    offer("herd:cow",(ranchActive || stableFieldReady || adultsInside<2)?108:99,"lure wild cow safely into bounded pasture");
                }
            }
            // Herd conservation: ALWAYS protect the last <=2 breeding cows (including after losing a breeder!) unless starving!
            if(adultsInside<=2 && s.food>6 && allowed.contains("hunt:cow")) {
                cautions.add("hunt:cow risks wiping out your last <=2 breeding cows — lure/breed first");
                var cur=options.get("hunt:cow");
                options.put("hunt:cow",new Step("hunt:cow",Math.min(cur!=null?cur.score:0,-35),"conserve breeding pair"));
            }
        } else if(ranchActive || (stableFieldReady && fed) || wheatHeld>=2) {
            report.put("herdStatus","Sustainable livestock phase: no verified bounded fenced pen near main field yet — "+
                (stableFieldReady?"field is stable; design/build a 1-layer fence + fence_gate pen on flat grass nearby (no step-outs), lure 2 adult cows, and breed!"
                    :"expand main field to >=8 contiguous crops first, then build a nearby fenced cow pen!")+
                (cowCoverage!=null && !cowCoverage.isEmpty()?" "+cowCoverage:""));
        }
    }

    /** Legacy 6-arg overload for existing callers/tests. */
    void ranching(boolean hasVerifiedPen,String penCoords,int adultsInside,int calvesInside,int wheatHeld,boolean ranchChosen) {
        ranching(hasVerifiedPen,penCoords,adultsInside,calvesInside,wheatHeld,ranchChosen,ranchChosen,14,"");
    }

    /**
     * Codex 17:56 Work Order: Sustainable main-field tracking & bounded 2-4 tile expansion during safe visits.
     * - Unloaded = unknown (never marks expansion complete).
     * - Keeps farm:plant and farm:till eligible during ordinary food_recovery at HP>9, hunger>6, daylight, safe.
     * - Ready meals & ripe harvest stay first; suppresses walking away mid-batch; critical safety always interrupts!
     */
    void sustainableFarming(boolean loaded,PastureRules.FieldReport field,int seeds,boolean hasHoe,boolean safeExpand,
                            String mainCoords,int dist,int wheatHeld,int safeNutrition) {
        String loc=mainCoords==null || mainCoords.isEmpty()?"chosen main field":mainCoords+(dist>=0?" ("+dist+"m away)":"");
        if(!loaded || field==null) {
            report.put("mainField","Main field at "+loc+" is UNLOADED (status unknown — never assume complete; revisit when safe).");
            return;
        }
        String limitNote=field.terrainLimited()?" [terrain-limited: 0 adjacent hydrated bank tiles left — extend nearby]":"";
        report.put("mainField","Main field at "+loc+": "+field.connectedPlanted()+"/"+PastureRules.FARM_SOFT_TARGET_CROPS+
            " edge-connected hydrated crops (checkpoint "+PastureRules.FARM_CHECKPOINT_CROPS+
            ", mature="+field.connectedMature()+", emptyFarmland="+field.emptyFarmland()+
            ", isolated="+field.isolatedPlanted()+", dry="+field.dryCrops()+
            ", expandable="+field.expandableAdjacent()+")"+limitNote);

        boolean atField=dist>=0 && dist<=48;
        boolean needsPlant=seeds>0 && field.emptyFarmland()>0 && allowed.contains("farm:plant");
        boolean needsExpand=seeds>0 && hasHoe && field.connectedPlanted()<PastureRules.FARM_SOFT_TARGET_CROPS &&
            field.expandableAdjacent()>0 && allowed.contains("farm:till");
        if(safeExpand && atField && (needsPlant || needsExpand || allowed.contains("farm:harvest"))) {
            if(allowed.contains("farm:harvest")) offer("farm:harvest",116,"harvest ripe crops and replant main field");
            if(needsPlant) offer("farm:plant",115,"plant carried seeds on empty hydrated farmland");
            if(needsExpand) offer("farm:till",114,"expand main riverside field (+2-4 adjacent hydrated tiles)");
            // No walking away to gather logs, build walls, hunt, or craft non-food boards while a safe local farm expansion batch is underway!
            for(String a:allowed) {
                boolean nonFoodCraft=a.startsWith("craft:") && !a.equals("craft:bread") && !a.endsWith("_hoe") &&
                    !a.equals("craft:crafting_table") && !a.equals("craft:bone_meal") && !a.contains("fence");
                if(a.equals("build:work") || a.equals("gather:logs") || a.startsWith("hunt:") || a.equals("move:explore") || nonFoodCraft) {
                    var cur=options.get(a);
                    int curScore=cur!=null?cur.score:0;
                    options.put(a,new Step(a,Math.min(curScore,40),"finish safe riverside farm batch first"));
                }
            }
        }
        if(safeNutrition>=12 && field.connectedPlanted()>=PastureRules.FARM_CHECKPOINT_CROPS && wheatHeld>=2) {
            report.put("surplusWheat","Immediate food covered ("+safeNutrition+" nutrition) with "+wheatHeld+" wheat held — reserve >=2 surplus wheat for luring/breeding cows!");
        }
    }

    /**
     * Surfaces the real strategic food choice without hardcoding:
     * 1. Avoids move:farm <-> move:explore ping-pong on a recently inspected immature field with no ripe crops or safe work.
     * 2. Tells Alden plainly when local wildlife is hunted out (0 animals across N scouting legs) so he decides whether to
     *    grow/tend the riverside field until food is self-sufficient OR venture farther outward (150-350m) for fresh herds!
     */
    void foodStrategy(boolean checkedTodayImmature,boolean hasFarmWork,int emptyFoodExplores,
                      int connectedCrops,int maxCropAge,boolean safeExpand,String travelCoverage) {
        if(checkedTodayImmature && !hasFarmWork && allowed.contains("move:farm")) {
            cautions.add("move:farm: field already checked today with 0 ripe crops and no safe expansion work right now");
            var cur=options.get("move:farm");
            options.put("move:farm",new Step("move:farm",Math.min(cur!=null?cur.score:0,-55),
                "recently inspected immature field has no viable work right now"));
        }
        if(s.meals<2 || s.food<=12) {
            boolean depleted=emptyFoodExplores>=2;
            String farmSide=safeExpand
                ?"grow/expand main field ("+connectedCrops+" connected crops, max stage "+maxCropAge+"/7) until bread covers food"
                :"main field ("+connectedCrops+" crops, max stage "+maxCropAge+"/7) needs time to ripen (or hunger>6 to expand)";
            String huntSide=depleted
                ?"local valley hunted out ("+emptyFoodExplores+" empty scouting legs) — 85m leash released, venture 150-350m outward (move:explore or move:north/east/south/west) for fresh cow/sheep herds"
                :"hunt nearby wildlife or scout outward for herds";
            report.put("foodChoice","Decide strategy: [Farm] "+farmSide+"  VS  [Animals] "+huntSide+
                (travelCoverage!=null && !travelCoverage.isEmpty()?" | "+travelCoverage:""));
            if(depleted && !s.night && s.hp>9) {
                offer("move:explore",106,"venture far beyond hunted-out valley for fresh cow/sheep herds");
            }
        }
    }

    void farmStatus(int totalCrops,int matureCrops,int maxAge,String coords,int dist) {
        farmStatus(totalCrops,matureCrops,maxAge,coords,dist,true);
    }
    void farmStatus(int totalCrops,int matureCrops,int maxAge,String coords,int dist,boolean loaded) {
        String loc=coords.isEmpty()?"nearby":coords+(dist>=0?" ("+dist+"m away)":"");
        if(matureCrops>0) {
            report.put("farmStatus",matureCrops+"/"+totalCrops+" crops MATURE at "+loc+" — harvest and craft bread now!");
        } else if(totalCrops>0) {
            report.put("farmStatus",totalCrops+" growing crops at "+loc+" (max stage "+maxAge+"/7; stay within 80m or bonemeal so crops keep ticking)");
            // Gently prefer nearby productive work over wandering out of simulation-distance=6 while crops are growing!
            boolean hasLocalAlternative=s.meals>0 || allowed.stream().anyMatch(a->
                a.startsWith("hunt:") || a.startsWith("smelt:") || a.equals("move:furnace") ||
                a.equals("farm:till") || a.equals("farm:plant") || a.equals("farm:grow"));
            if(dist>=0 && dist<=80 && hasLocalAlternative) {
                for(String move:List.of("move:explore","move:north","move:east","move:south","move:west")) {
                    if(allowed.contains(move)) {
                        var cur=options.get(move);
                        options.put(move,new Step(move,(cur!=null?cur.score:0)-25,"stay within 80m so farm crops grow"));
                    }
                }
            }
        } else if(!coords.isEmpty()) {
            String state=loaded?"verified empty (replant/expand crop plot)":"unloaded/unknown (return via move:farm to check & tend)";
            report.put("farmStatus","Remembered farm at "+loc+" — "+state);
        }
    }
    void material(String id,int deficit,String next) {
        if(deficit<=0 || (!s.addressed && s.meals==0)) return;
        String why="need "+deficit+" more "+id;
        offer("craft:"+id,80,why);
        offer("gather:"+id,78,why);
        if(next!=null) offer(next,79,why);
        for(var l:book.nearby(s.here)) {
            if(!l.type().equals("chest") || l.contents().getOrDefault(id,0)<=0) continue;
            report.putIfAbsent("checkStorage",id+" last seen at "+l.at().coords());
            if(s.here.distance(l.at())<=25) offer("store:withdraw",84,why+"; check cached supplies");
            break;
        }
    }
    void boardSupply(RecipePriorities index,Map<String,Integer> bag,Map<?,?> missing) {
        if(s.addressed || s.meals==0) return;
        boolean needsLogs=missing.keySet().stream().anyMatch(index.logs::contains);
        for(var e:missing.entrySet()) {
            if(!(e.getValue() instanceof Number n)) continue;
            var plan=index.boardsFor(e.getKey().toString(),n.intValue(),bag,allowed);
            if(plan==null) continue;
            var recipe=plan.recipe();
            String action="craft:"+recipe.output();
            if(book.experience(s.here,action,s.day)<=-2) continue;
            report.put("convertInBag",Map.of("input",recipe.input(),"held",plan.held(),
                "perInput",recipe.yield(),"output",recipe.output(),"shortBy",plan.deficit(),
                "batches",plan.batches(),"produces",plan.produced()));
            offer(action,102,"convert carried "+recipe.input()+" in inventory");
            if(!needsLogs && plan.produced()>=plan.deficit() && book.experience(s.here,action,s.day)>-2)
                allowed.remove("gather:logs");
            // Recompute from actual inventory on the next observation before allocating more logs.
            return;
        }
    }
    /**
     * Feeds persistent activeObjective progress, failure reasons, and strategy switches into the NEXT decision.
     * Penalizes repeated ineffective approaches while preserving safety overrides and autonomous choice.
     */
    void applyObjective() {
        var obj=book.progress.activeObjective;
        if(obj==null) return;
        obj.ensureLists();
        book.progress.describeObjective(report);
        if(s.addressed) return;
        boolean readyLocalApproach=Set.of("smelt","craft","place","farm","hunt").contains(obj.approach);
        boolean hasExactPrereq=!obj.nextAction.isEmpty() && allowed.contains(obj.nextAction) &&
            !obj.failedApproaches.contains(ProjectProgress.approachOf(obj.nextAction));
        // Pause extra hunting when carried raw inputs/wool already close the gap via a direct craft/place/smelt prerequisite!
        boolean pauseHunting=hasExactPrereq && !obj.nextAction.startsWith("hunt:") &&
            ("food_recovery".equals(obj.id) || "bed_setup".equals(obj.id));
        if(hasExactPrereq) offer(obj.nextAction,115,"next step for "+obj.label);
        // Persist survival focus across respawns & low-nutrition food recovery:
        // Always defer discretionary build:work/build:scout whenever food_recovery is active (edibleNutrition<12),
        // even when carrying 1 small snack (meals==1)! And at 0 meals, defer all unrelated gathering/crafting too,
        // while preserving night-safety (move:bed, interact:bed, shelter), dependencies, farming, social & failover!
        if("food_recovery".equals(obj.id)) {
            if(allowed.stream().anyMatch(a->!a.startsWith("build:") && !expedition(a) && !Set.of("rest","ponder","continue").contains(a))) {
                allowed.removeIf(a->a.startsWith("build:") || expedition(a));
            }
            if(s.meals==0) {
                var keep=new HashSet<String>(List.of("move:land","escape","mine:surface","interact:bed","move:bed","shelter","move:camp","move:furnace",
                    "rest","ponder","continue","visit","invite","store:withdraw","smelt:collect","farm:harvest",
                    "farm:compost","farm:grow","farm:plant","farm:till","farm:seeds","move:farm","craft:bone_meal","craft:bread",
                    "move:explore","move:north","move:east","move:south","move:west"));
                if(!obj.nextAction.isEmpty()) keep.add(obj.nextAction);
                keep.addAll(obj.prerequisiteActions);
                // NEVER drop a ready zero-missing gear/tier upgrade (e.g. craft:iron_pickaxe with 3 iron + 2 sticks in bag!)
                // when the player is healthy & not starving!
                if(!readyGearUpgrade.isEmpty() && allowed.contains(readyGearUpgrade) && s.hp>10 && s.food>8) {
                    keep.add(readyGearUpgrade);
                    offer(readyGearUpgrade,116,"craft ready upgrade "+readyGearUpgrade.substring(6)+" (all ingredients in bag)");
                } else if(!readyGearPrereq.isEmpty() && allowed.contains(readyGearPrereq) && s.hp>12 && s.food>10) {
                    keep.add(readyGearPrereq);
                    offer(readyGearPrereq,111,"set up workbench to craft ready upgrade");
                }
                for(String a:allowed) {
                    if(a.startsWith("hunt:") || (a.startsWith("smelt:") && !a.endsWith("_log") && !a.equals("smelt:sand") && !a.equals("smelt:cobblestone")))
                        keep.add(a);
                }
                boolean hasSurvivalOption=allowed.stream().anyMatch(a->keep.contains(a) && !Set.of("rest","ponder","continue").contains(a));
                if(hasSurvivalOption) {
                    allowed.removeIf(a->!keep.contains(a));
                }
            }
        }
        for(String a:allowed) {
            if(Set.of("mine:surface","move:land","move:camp","interact:bed","escape","rest","ponder").contains(a)) continue;
            String app=ProjectProgress.approachOf(a);
            if(obj.failedApproaches.contains(app)) {
                String why=obj.lastFailureReason.isEmpty()?"ineffective":obj.lastFailureReason;
                cautions.add(a+" ("+app+" failed: "+why+"; try "+obj.approach+")");
                var cur=options.get(a);
                int curScore=cur!=null?cur.score:0;
                options.put(a,new Step(a,Math.min(curScore,-65),"avoid failed "+app));
            } else if(pauseHunting && "hunt".equals(app)) {
                var cur=options.get(a);
                int curScore=cur!=null?cur.score:0;
                options.put(a,new Step(a,Math.min(curScore,40),"carried inputs suffice; do "+obj.nextAction+" first"));
            } else if(!obj.approach.isEmpty() && app.equals(obj.approach)) {
                // Generalize exact-prerequisite filtering across ALL targeted verbs (craft/place/smelt/hunt/gather):
                // never boost unrelated recipes/stations/species (e.g. craft:wooden_pickaxe or craft:furnace for stone_pickaxe,
                // or hunt:pig for leather_boots) just because they share the broad verb!
                boolean hasSpecificTargets=!obj.prerequisiteActions.isEmpty() || !obj.nextAction.isEmpty() || !obj.targetAction.isEmpty();
                boolean verbTargeted=Set.of("craft","place","smelt","hunt","gather").contains(obj.approach);
                if(hasSpecificTargets && verbTargeted && (obj.id.startsWith("upgrade:") || "bed_setup".equals(obj.id)) &&
                   !obj.prerequisiteActions.contains(a) && !a.equals(obj.nextAction) && !a.equals(obj.targetAction)) continue;
                // Breaking tall grass (farm:seeds) does not directly produce edible food; don't boost it over move:farm/harvest/hunt during food_recovery!
                if("food_recovery".equals(obj.id) && "farm:seeds".equals(a)) continue;
                // For general "explore" strategy, boost move:explore cleanly without biasing forever toward move:north!
                if(!"explore".equals(obj.approach) || "move:explore".equals(a)) {
                    offer(a,109,"active strategy ("+obj.approach+") for "+obj.label);
                }
            } else if(readyLocalApproach && "explore".equals(app)) {
                // When a direct ready approach (smelt/craft/place/farm/hunt) is available right here, discourage wandering away!
                var cur=options.get(a);
                int curScore=cur!=null?cur.score:0;
                options.put(a,new Step(a,curScore-40,"finish ready "+obj.approach+" first"));
            }
        }
    }
    void wornPick(String id,int remaining,int max,int tier) {
        if(max<=0 || remaining<=0 || (long)remaining*4>max || tier<s.tier) return;
        report.put("wornPick",id+" still carried, "+remaining+"/"+max+
            " durability. Replace soon or upgrade before a long mining trip.");
        offer("craft:"+id,remaining<10?90:84,"replace worn pick");
    }
    void gear(String action,int newTier,int protection,boolean duplicate) {
        if(duplicate) {
            cautions.add(action+" duplicates usable gear");
            offer(action,-35,"conserve materials");
        } else if(newTier>s.tier) offer(action,92,"upgrade harvest tier "+s.tier+" to "+newTier);
        else if(protection>0) offer(action,Math.min(91,82+protection),"improve protection");
    }
    private boolean advancing;
    void observeBuild(Map<String,Object> context,int design) {
        if(!(context.get("mindset") instanceof Map<?,?> state &&
            state.get("activeBuild") instanceof Map<?,?> build &&
            build.get("progress") instanceof String text)) return;
        var counts=java.util.regex.Pattern.compile("^([0-9]{1,6})/([0-9]{1,6})").matcher(text);
        if(!counts.find()) return;
        String site=s.here.dimension()+" "+build.get("anchor")+" #"+design;
        int gain=book.progress.construction(String.valueOf(build.get("name")),site,
                Integer.parseInt(counts.group(1)),Integer.parseInt(counts.group(2)));
        advancing=gain>0;
        if(advancing) report.put("blueprint","+"+gain+" matching blocks above previous best. Completion still requires verification.");
    }
    void reconcileGoal(Map<String,Object> context) {
        if(foodDetour && ("build".equals(context.get("active")) || s.food<=6 &&
           Set.of("gather","breed","place","inspect","rest").contains(String.valueOf(context.get("active")))))
            allowed.remove("continue");
        // Revalidate stale "before nightfall" / night-urgency goals once dawn arrives!
        if(!s.night && context.get("goal") instanceof Map<?,?> goal) {
            String gText=String.valueOf(goal.get("text"));
            if(staleNightGoal(gText)) {
                String clean=gText.replaceAll("(?i)\\s*(before nightfall|for night safety|night-safe route|skip dangerous night)","").strip();
                if(clean.isEmpty()) clean="Resume daytime progression";
                context.put("goal",Map.of("text",clean,"revalidatedAtDawn",true));
            }
        }
        String replacement=s.meals==0?"Secure food, then prepare irrigated farmland":"Prepare irrigated farmland";
        if(context.get("goal") instanceof Map<?,?> goal && seedStorage(String.valueOf(goal.get("text"))))
            context.put("goal",Map.of("text",replacement,"stale",true));
        // A rejected plan can otherwise reinforce itself through several independent prompt fields.
        // Keep the player's chat, original saved plan, phase indices and blueprint untouched.
        if(context.get("mindset") instanceof Map<?,?> raw) {
            var state=new LinkedHashMap<String,Object>();
            raw.forEach((k,v)->state.put(String.valueOf(k),v));
            for(String key:List.of("project","projectTitle","phase"))
                if(state.get(key) instanceof String text && seedStorage(text))
                    state.put(key,replacement);
            if(state.get("rules") instanceof List<?> rules)
                state.put("rules",rules.stream().filter(r->!seedStorage(String.valueOf(r))).toList());
            if(state.get("phases") instanceof List<?> phases)
                state.put("phases",phases.stream().map(r->seedStorage(String.valueOf(r))?replacement:r).toList());
            context.put("mindset",state);
        }
    }
    private static boolean staleNightGoal(String objective) {
        if(objective==null || objective.isBlank()) return false;
        String text=objective.toLowerCase(Locale.ROOT);
        return text.contains("before nightfall") || text.contains("night-safe") || text.contains("for night safety");
    }
    private static boolean seedStorage(String objective) {
        String text=objective.toLowerCase(Locale.ROOT);
        if(!text.contains("seed") || text.matches(".*\\b(never|avoid|don't|do not|withdraw|retrieve|take)\\b.*")) return false;
        return text.matches(".*\\b(store|deposit|stash|put|storing|depositing)\\b[^.,;]{0,32}\\bseeds?\\b.*")
            || text.matches(".*\\bseeds? (storage|deposit|into (the )?chest)\\b.*");
    }
    void projectReview(String phase,String goal,int seeds,boolean protectedFromWeather) {
        if(seedStorage(phase) || seedStorage(goal)) {
            report.put("blockedObjective","Storage keeps seeds in inventory. Revise that phase. Plantable seeds carried: "+seeds);
            if(seeds>0 && s.meals<2) {
                offer("farm:plant",100,"use carried seeds");
                offer("farm:till",96,"prepare irrigated soil");
            }
            offer("ponder",85,"replace unsupported storage goal");
        }
        if(!s.addressed && s.hp>9 && s.food>8 && (!s.night || protectedFromWeather)
           && book.history.stalledTravel("move:camp",s.here.dimension(),s.day)) {
            report.put("route","Repeated camp trips stalled. Change position or activity first.");
            if(allowed.stream().anyMatch(a->!Set.of("move:camp","continue","rest","ponder").contains(a)))
                allowed.remove("move:camp");
        }
    }
    // Defer discretionary work only when there is a real alternative. Retain escape,
    // ongoing food preparation, player requests and the unfinished blueprint.
    // Carrying enough cookable food changes the bottleneck to processing it.
    // Retain hunting as a fallback if there is genuinely no other useful action.
    void cookingRoute(int raw,int safeNutrition,String next) {
        if(s.addressed || safeNutrition>=12 || raw<=0 || safeNutrition+raw*5<12) return;
        if(next!=null && !next.isBlank() && allowed.contains(next)) {
            offer(next,117,"prepare carried food ("+raw+" cookable items)");
            report.put("processingFood",next);
        }
        if(allowed.stream().anyMatch(a->a.equals("gather:stone") || a.equals("mine:stone") ||
           a.equals("farm:harvest") || a.equals("move:furnace") || a.equals("smelt:collect") ||
           a.equals(next) || (!s.night && s.hp>9 && a.equals("move:explore")))) {
            allowed.removeIf(a->a.startsWith("hunt:"));
            report.put("foodSupply","Enough raw food in bag. Find cooking materials or a furnace before hunting again.");
        }
    }
    private boolean foodDetour;
    private MotivationState motivation;
    void applyMotivation(MotivationState ms) { this.motivation=ms; }
    private void provisioning(RecipePriorities.Meal meal) {
        if(s.meals>0 || s.food>14 || s.addressed) return;
        report.put("priority","No safe meals. Secure food before resuming the project. Seeds need time to grow.");
        if(meal!=null) offer(meal.action(),119,"prepare "+meal.result()+" now (ingredients ready in bag)");
        offer("farm:harvest",112,"harvest food now");
        boolean canSource=meal!=null || allowed.contains("farm:harvest");
        if(s.hp>9) {
            for(String a:allowed) if(a.startsWith("hunt:") && options.containsKey(a)) {
                offer(a,110,"hunt for food now");
                canSource=true;
            }
            if(!s.night && !canSource) {
                offer("mine:surface",107,"return to surface for food");
                offer("move:explore",105,"scout for food");
                canSource=allowed.contains("mine:surface") || allowed.contains("move:explore");
            }
        }
        foodDetour=canSource && s.food<=12;
        if(foodDetour) allowed.removeIf(a->a.equals("build:work") || a.equals("build:scout") || expedition(a));
        if(foodDetour && s.food<=6) {
            // A starving player (food <= 6) cannot sprint or stop to till soil.
            // Keep ready-meal craft/workbench prerequisites & harvest open!
            var urgent=new HashSet<>(List.of("move:land","escape","mine:surface","farm:harvest",
                "store:withdraw","smelt:collect","move:furnace","move:farm","continue","interact:bed"));
            urgent.addAll(List.of("farm:grow","craft:bone_meal",compostStep));
            if(s.night || s.hp<=9) urgent.add("move:camp");
            else urgent.addAll(List.of("move:explore","move:north","move:east","move:south","move:west"));
            if(meal!=null) {
                urgent.add(meal.action());
                if(allowed.contains("place:crafting_table")) urgent.add("place:crafting_table");
                if(allowed.contains("craft:crafting_table")) urgent.add("craft:crafting_table");
                if(allowed.contains("craft:"+meal.result())) urgent.add("craft:"+meal.result());
            }
            for(String a:allowed)
                if(a.startsWith("hunt:") && options.containsKey(a)) urgent.add(a);
            allowed.removeIf(a->!urgent.contains(a));
        }
    }
    void survival(RecipePriorities index,Map<String,Integer> bag,boolean hasBed) {
        if(!s.night && !s.addressed) offer("move:outside",87,"walk out of cover to scout or resume outdoor work");
        boolean low=s.meals<2 || s.food<=14;
        var meal=index.meal(bag,allowed);
        if(meal!=null) offer(meal.action(),low?109:65,"prepare "+meal.result()+" (food +"+meal.nutrition()+")");
        boolean ownsBed=hasBed || index.beds.stream().anyMatch(bag::containsKey);
        boolean needsWool=false;
        if(!ownsBed) {
            var route=index.bed(bag);
            if(route!=null) {
                needsWool=route.woolHeld()<route.woolRequired();
                report.put("bedRoute",(route.woolHeld()==0?"bed (any matching color)":route.result())+": "+route.woolHeld()+"/"+route.woolRequired()+
                    " compatible wool, "+route.missingOther()+" other ingredients missing");
                if(!needsWool) {
                    var action=index.next(route.result(),bag,allowed);
                    if(action!=null) offer(action,s.night?103:81,"make a bed");
                }
            }
        }
        for(String a:allowed) {
            if(a.startsWith("craft:") && index.beds.contains(a.substring(6)) && !ownsBed)
                offer(a,s.night?106:83,"secure a bed");
            if(a.startsWith("place:") && index.beds.contains(a.substring(6)) && !hasBed)
                offer(a,s.night?106:82,"set up bed");
            if(a.equals("interact:bed") && !s.night) offer(a,75,"set respawn point");
            if(a.equals("hunt:sheep") && needsWool && s.hp>8)
                offer(a,low?101:77,"food and wool for a bed");
            if(low && s.hp>8 && Set.of("hunt:cow","hunt:chicken","hunt:pig","hunt:rabbit","hunt:sheep").contains(a))
                offer(a,s.meals==0?104:98,"hunt for food");
            if(low && a.startsWith("breed:") && s.food>=12) offer(a,66,"grow herd");
        }
        provisioning(meal);
        if(low) {
            report.put("food",s.meals+" safe food items, hunger "+s.food+"/20");
            offer("farm:harvest",108,"replenish food");
            offer("farm:plant",88,"grow food for later");
            offer("farm:till",74,"prepare a food plot");
            if(s.food<=12 && s.meals==0 && !s.night) {
                offer("mine:surface",97,"return for food");
                offer("move:explore",70,"search for food");
            }
        }
        // Reserve the first iron ingots for iron_pickaxe rather than spending them on a shield at stone tier!
        if(s.armor<8 && !s.shield && (s.tier>=3 || bag.getOrDefault("iron_ingot",0)>=4))
            offer("craft:shield",78,"basic defense");
    }
    // Use live pick/armor recipes as the trigger across ALL harvest tiers (tier 2 -> iron; tier >= 3 -> iron armor & diamonds/modded tiers!).
    // Three blocks of clearance per stair plus a reserve for a vein and the way back.
    private RecipePriorities.Need armorReserve;
    void reserveArmor(RecipePriorities.Need armor) {
        armorReserve=armor;
        if(allowed.size()>1) allowed.remove("craft:iron_pickaxe");
        report.put("resourcePlan","Stone can mine iron. Save iron for "+armor.output()+" before another iron pick.");
    }

    // Both immediate advice and persistent objectives must agree on where to start branching.
    static int prospectLayer(int tier,int armor,int uses) {
        return tier>=3 && armor>=12 && uses>=48 ? -50 : 16;
    }

    static boolean needsSparePick(int y,int tier,int uses,int tools,int iron,int freeSlots) {
        int clearance=3*Math.min(64,Math.max(0,y-16));
        return tools==1 && tier==2 && iron<3 && freeSlots>=2 && uses<clearance+48;
    }

    // A stair step normally clears three blocks. Reserve the last vein and escape capacity.
    static boolean needsDiggingPick(int y,int tier,int armor,int uses,int tools,int freeSlots) {
        int descent=Math.max(0,y-prospectLayer(tier,armor,uses));
        return tier>=3 && tools==1 && freeSlots>=1 && uses<3L*descent+80;
    }

    private static boolean expedition(String action) {
        return action.equals("mine:cave") || action.equals("mine:descend") || action.equals("mine:branch");
    }

    private void preferGallery(Map<String,Integer> bag,int priority) {
        if(allowed.contains("mine:cave")) {
            offer("mine:cave",priority,"follow the visible dry opening, light the route and inspect exposed ore");
            report.put("route","Prefer the open cave to tunneling. Mark the way out and turn back with three torches left.");
        } else if(bag.getOrDefault("torch",0)<8) {
            offer("craft:torch",priority,"pack eight torches so an open cave is an option");
        }
    }

    void mining(RecipePriorities index,Map<String,Integer> bag,int durability,boolean underground) {
        mining(index,bag,durability,durability,underground);
    }

    void mining(RecipePriorities index,Map<String,Integer> bag,int durability,int tier2Durability,boolean underground) {
        int cavePickDur=Math.max(durability,tier2Durability);
        if(s.tier<2 || s.hp<15 || s.food<14 || s.meals<2 || cavePickDur<48 ||
           bag.getOrDefault("torch",0)<8 || (s.night && !underground))
            allowed.remove("mine:cave");
        if(s.addressed || s.tier<2 || !s.here.dimension().equals("minecraft:overworld")) return;
        if(s.tier>=3) {
            boolean needArmor=s.armor<12;
            var nextPick=index.nearestTierUpgrade(s.tier,bag,Set.of(),allowed);
            if(!needArmor && nextPick==null) return;
            if(nextPick!=null && nextPick.missing()==0) {
                String next=index.next(nextPick.output(),bag,allowed);
                if(next!=null) offer(next,108,"finish "+nextPick.output()+" before mining deeper");
                return;
            }
            // If carrying raw iron/ores that can smelt into iron armor right now, process/surface cleanly.
            int rawIron=bag.getOrDefault("raw_iron",0)+bag.getOrDefault("iron_ore",0)+bag.getOrDefault("deepslate_iron_ore",0);
            int ironHeld=bag.getOrDefault("iron_ingot",0);
            if(needArmor && ironHeld+rawIron>=4) {
                report.put("mining","Carried iron ready for armor ("+ironHeld+" ingots, "+rawIron+" raw). Smelt & craft armor before deeper trips.");
                if(underground && allowed.contains("mine:surface") && !allowed.contains("smelt:raw_iron"))
                    offer("mine:surface",101,"return with iron for armor");
                return;
            }
            // Never deadlock when tier-3 pick is worn (<48) with 0 iron if a healthy tier-2 backup pickaxe (>=48) is carried!
            boolean canReplaceIronNow=durability<48 && allowed.contains("craft:iron_pickaxe");
            boolean hasHealthyBackup=tier2Durability>=48;
            if(s.hp<15 || s.food<14 || s.meals<2 || bag.getOrDefault("torch",0)<4 ||
               (durability<48 && (canReplaceIronNow || !hasHealthyBackup))) {
                String gap=s.hp<15?"recover health":s.food<14 || s.meals<2?"eat and pack two safe meals":
                    bag.getOrDefault("torch",0)<4?"prepare torches":"replace worn pick";
                report.put("mining","Before a deep trip (tier "+s.tier+"): "+gap);
                if(underground) offer("mine:surface",99,"resupply before going deeper");
                if(durability<48 && allowed.contains("craft:iron_pickaxe")) offer("craft:iron_pickaxe",94,"replace worn iron pick");
                else if(durability<48 && !hasHealthyBackup && allowed.contains("craft:stone_pickaxe")) offer("craft:stone_pickaxe",93,"craft backup stone pick to mine iron");
                if(bag.getOrDefault("torch",0)<4) offer("craft:torch",92,"light the deep mine");
                return;
            }
            if(s.night && !underground) return;
            boolean focusIron=needArmor || durability<48;
            String targetDesc=focusIron && nextPick!=null?"iron armor & "+nextPick.output():(focusIron?"iron armor & pick":nextPick.output());
            report.put("mining",(durability<48?"Worn tier "+s.tier+" pick with healthy stone backup":"Tier "+s.tier+" pick ready")
                +" (Y="+s.here.y()+", armor="+s.armor+"). Mine for "+targetDesc+
                ": take exposed veins first, then open galleries before tunneling.");
            offer("gather:diamond_ore",110,"diamonds for upgrade");
            offer("gather:iron_ore",focusIron?108:102,"iron for armor & gear");
            offer("mine:vein",106,"work exposed ore vein before tunneling");
            if(!allowed.contains("mine:cave") && !allowed.contains("mine:vein"))
                offer("craft:stone_pickaxe",104,"use a stone pick for the descent and reserve the stronger pick for ore");
            preferGallery(bag,101);
            int targetLayer=prospectLayer(s.tier,s.armor,durability);
            if(s.here.y()>targetLayer) offer("mine:descend",100,"descend toward Y="+targetLayer+" for "+targetDesc);
            else if(s.here.y()>=-58) offer("mine:branch",100,"branch mine at Y="+s.here.y()+" for "+targetDesc);
            else offer("mine:surface",94,"return toward ore layers");
            return;
        }
        if(armorReserve!=null) {
            int shortfall=armorReserve.deficits().getOrDefault("iron_ingot",0);
            int raw=bag.getOrDefault("raw_iron",0)+bag.getOrDefault("iron_ore",0)+bag.getOrDefault("deepslate_iron_ore",0);
            report.put("mining",armorReserve.output()+" needs "+shortfall+" more ingots. Have "+raw+" ore to process.");
            if(shortfall<=raw) {
                if(underground && !allowed.contains("smelt:raw_iron") && !allowed.contains("craft:"+armorReserve.output()))
                    offer("mine:surface",100,"bring iron back for armor");
            } else if(s.hp>=15 && s.food>=14 && s.meals>=2 && durability>=48 && (!s.night || underground)) {
                offer("gather:iron_ore",108,"collect iron for armor");
                offer("mine:vein",106,"inspect exposed veins");
                if(bag.getOrDefault("torch",0)<4) offer("craft:torch",102,"light the return route");
                else {
                    preferGallery(bag,101);
                    offer(s.here.y()>24?"mine:descend":s.here.y()>=10?"mine:branch":"mine:surface",98,"search iron layers for armor");
                }
            }
            return;
        }
        var route=index.recipes.getOrDefault("iron_pickaxe",List.of()).stream()
            .filter(r->r.tier()>s.tier && r.slots().stream().anyMatch(slot->slot.equals(List.of("iron_ingot"))))
            .map(r->index.estimate(r,bag)).min(Comparator.comparingInt(RecipePriorities.Need::missing)).orElse(null);
        if(route==null) return;
        int need=route.deficits().getOrDefault("iron_ingot",0);
        if(need==0) {
            String next=index.next(route.output(),bag,allowed);
            if(next!=null) offer(next,104,"finish iron pick before mining deeper");
            return;
        }
        if(need>0 && allowed.contains("craft:shield") && bag.getOrDefault("iron_ingot",0)<4) {
            cautions.add("craft:shield spends iron needed for iron_pickaxe");
            options.put("craft:shield",new Step("craft:shield",-35,"reserve iron for iron_pickaxe"));
        }
        var inputs=index.smeltInputs.getOrDefault("iron_ingot",List.of());
        if(!inputs.contains("raw_iron")) return;
        int raw=inputs.stream().distinct().filter(id->id.equals("raw_iron") || id.endsWith("iron_ore"))
            .mapToInt(id->bag.getOrDefault(id,0)).sum();
        if(raw>=need) {
            report.put("mining","Enough iron inputs for pick. Process ore and craft before digging deeper.");
            if(underground) offer("mine:surface",101,"return with iron");
            return;
        }
        if(s.hp<15 || s.food<14 || s.meals<2 || durability<48 || bag.getOrDefault("torch",0)<4) {
            String gap=s.hp<15?"recover health":s.food<14 || s.meals<2?"eat and pack two safe meals":
                durability<48?"replace worn pick":"prepare torches";
            report.put("mining","Before a deep trip: "+gap);
            if(underground) offer("mine:surface",99,"resupply before going deeper");
            if(durability<48) offer("craft:stone_pickaxe",93,"replace worn pick");
            if(bag.getOrDefault("torch",0)<4) offer("craft:torch",92,"light the mine");
            return;
        }
        if(s.night && !underground) return;
        report.put("mining","Iron pick short "+need+" ingots, "+raw+" ore inputs held. Y="+s.here.y()+
            ". Check exposed ore first. Check lit cave routes before digging stairs toward Y 16-40. Pack generation may differ.");
        offer("gather:iron_ore",108,"iron for pick");
        offer("mine:vein",104,"work exposed ore before tunneling");
        preferGallery(bag,100);
        if(allowed.contains("craft:stone_pickaxe") && !allowed.contains("mine:cave") && !allowed.contains("mine:vein"))
            offer("craft:stone_pickaxe",99,"pack a spare before leaving the workbench for a deep trip");
        if(s.here.y()>24) offer("mine:descend",98,"search lower for iron");
        else if(s.here.y()>=10) offer("mine:branch",98,"search this layer for iron");
        else offer("mine:surface",94,"return toward iron search layers");
    }
    void smelting(RecipePriorities.SmeltingGoal goal) {
        if(goal==null) return;
        var inputs=new LinkedHashMap<String,Object>();
        inputs.put("target",goal.output());
        inputs.put("alreadyHeld",goal.held());
        inputs.put("inputChoices",goal.inputOptions());
        inputs.put("inputCountInBag",goal.inputsHeld());
        if(goal.inputsHeld()==0 && !"smelt:collect".equals(goal.option()))
            inputs.put("blocker","Acquire an input before smelting. Fuel alone cannot make "+goal.output());
        else if(goal.option()==null) inputs.put("check","furnace access and fuel");
        if(goal.option()!=null) offer(goal.option(),95,goal.option().equals("smelt:collect")?
            "check finished batch":"toward "+goal.output());
        report.put("smeltingPlan",inputs);
    }
    /**
     * Generalized short persistent dependency commitment (Codex 07:58):
     * Whenever all deficits for a target gear upgrade (iron_pickaxe, armor, diamond_pickaxe, modded gear) are
     * ALREADY carried in bag as raw/smeltable inputs (or ready to craft), commit across station travel
     * (smelt:collect -> smelt:<raw> -> move:furnace -> place:furnace -> craft:<gear>) and protect the step
     * against irrelevant quick guesses (duplicate tools, fences, planks, discretionary builds)!
     */
    void upgradeDependency(RecipePriorities index,Map<String,Integer> bag,RecipePriorities.Need goal,boolean underground) {
        if(goal==null || s.addressed || s.hp<=10 || s.food<=8 || foodDetour) return;
        boolean tierOrArmor=goal.tier()>s.tier || goal.armor()>0;
        if(!tierOrArmor) return;
        String step=null;
        if(goal.missing()==0) {
            String craft="craft:"+goal.output();
            if(allowed.contains(craft)) { readyGearUpgrade=craft; step=craft; }
            else if(goal.table()) {
                if(allowed.contains("move:camp")) step="move:camp";
                else if(allowed.contains("place:crafting_table")) step="place:crafting_table";
                else if(allowed.contains("craft:crafting_table")) step="craft:crafting_table";
                else if(underground && allowed.contains("mine:surface")) step="mine:surface";
            }
        } else {
            // Check whether EVERY missing ingot/output in goal.deficits() is already covered by carried raw smelt inputs!
            boolean allCovered=true;
            String smeltAction=null;
            for(var e:goal.deficits().entrySet()) {
                int needQty=e.getValue()==null?0:e.getValue();
                if(needQty<=0) continue;
                var rawInputs=index.smeltInputs.getOrDefault(e.getKey(),List.of());
                if(rawInputs.isEmpty()) { allCovered=false; break; }
                int carriedRaw=0;
                for(String rawId:rawInputs) {
                    int cnt=bag.getOrDefault(rawId,0);
                    carriedRaw+=cnt;
                    if(cnt>0 && smeltAction==null && allowed.contains("smelt:"+rawId)) smeltAction="smelt:"+rawId;
                }
                if(carriedRaw<needQty) { allCovered=false; break; }
            }
            if(!allCovered) return;
            if(allowed.contains("smelt:collect")) step="smelt:collect";
            else if(smeltAction!=null) step=smeltAction;
            else if(allowed.contains("move:furnace")) step="move:furnace";
            else if(allowed.contains("place:furnace")) step="place:furnace";
            else if(underground && allowed.contains("mine:surface")) step="mine:surface";
            else if(allowed.contains("craft:furnace")) step="craft:furnace";
        }
        if(step==null || !allowed.contains(step)) return;
        readyGearPrereq=step;
        int pri=goal.tier()>s.tier?116:109;
        offer(step,pri,"process carried inputs for "+goal.output());
        report.put("processingGear",goal.output()+" -> "+step);
        // Protect this short dependency commitment against irrelevant quick guesses while keeping survival/safety/beds/food intact!
        var protect=new HashSet<String>(List.of(step,"continue","ponder","rest","escape","move:land","interact:bed",
            "move:bed","shelter","mine:surface","smelt:collect","move:furnace","store:withdraw","store:deposit","farm:harvest","craft:bread"));
        if(!readyGearUpgrade.isEmpty()) protect.add(readyGearUpgrade);
        for(String a:allowed) {
            if(a.endsWith("_bed") || a.startsWith("smelt:raw_") || a.equals("craft:"+goal.output())) protect.add(a);
        }
        if(allowed.stream().anyMatch(a->!protect.contains(a))) {
            allowed.removeIf(a->!protect.contains(a));
        }
    }

    void upgrade(RecipePriorities.Need goal,String next) {
        var plan=new LinkedHashMap<String,Object>();
        plan.put("candidate",goal.output());
        if(goal.table()) plan.put("needsTable",true);
        if(!goal.deficits().isEmpty()) plan.put("missingForRoute",goal.deficits());
        else {
            plan.put("ingredientsInBag",goal.reserved());
            plan.put("method",goal.table()?"craft at table; no smelting required":"craft in inventory; no smelting required");
            String readyCraft="craft:"+goal.output();
            if(allowed.contains(readyCraft)) {
                readyGearUpgrade=readyCraft;
            } else if(goal.table()) {
                if(allowed.contains("place:crafting_table")) readyGearPrereq="place:crafting_table";
                else if(allowed.contains("craft:crafting_table")) readyGearPrereq="craft:crafting_table";
            }
        }
        report.put("gear",plan);
        goal.reserved().entrySet().stream().max(Map.Entry.comparingByValue()).ifPresent(e->
            reserve(e.getKey(),e.getValue(),e.getValue()+goal.deficits().getOrDefault(e.getKey(),0),goal.output()));
        if(next!=null) offer(next,goal.missing()==0 && goal.tier()>s.tier?112:(goal.tier()>s.tier?89:76),"toward "+goal.output());
        else if(goal.table() && goal.missing()==0) {
            offer("place:crafting_table",goal.tier()>s.tier?105:87,"workbench for "+goal.output());
            offer("craft:crafting_table",goal.tier()>s.tier?103:85,"workbench for "+goal.output());
        }
    }
    void reserve(String resource,int held,int cost,String goal) {
        if(cost<=0 || held<=0) return;
        report.put("reserve",Math.min(cost,held)+"/"+cost+" "+resource+" for "+goal);
    }
    // A failed journey can be useful evidence even if the destination still matters.
    // Rotate only recently exhausted approaches, and only when a different exit exists.
    void retryElsewhere(List<String> failed) {
        if(s.addressed || s.night || s.hp<=9 || s.food<=8 || failed.size()<2 ||
            allowed.contains("move:land") || allowed.contains("escape") || allowed.contains("continue")) return;
        var exits=List.of("move:explore","move:north","move:east","move:south","move:west");
        var fresh=exits.stream().filter(a->allowed.contains(a) && !failed.contains(a)).toList();
        if(fresh.isEmpty()) return;
        var exhausted=allowed.stream().filter(a->failed.contains(a) && recentFailure(a) &&
            (a.startsWith("hunt:") || a.equals("move:camp") || exits.contains(a))).toList();
        if(exhausted.isEmpty()) return;
        allowed.removeAll(exhausted);
        for(String route:fresh) offer(route,101,"try a different route after repeated failures here");
        report.put("blockedHere",exhausted);
    }

    void inventoryPressure(int free,int travelBudget) {
        if(free>3 || s.addressed || s.hp<=10 || s.food<=8 || foodDetour || s.night) return;
        report.put("cargo",free+" slots free. Make room for drops and tool outputs before another trip.");
        if(!allowed.contains("store:deposit")) {
            if(free>1 || allowed.contains("mine:surface")) return;
            var nearest=book.bases.nearest(s.here);
            if(nearest==null) return;
            String step=null;
            if(nearest.distance(s.here)<=36*36 && Math.abs(s.here.y()-nearest.y())<=8) {
                for(String candidate:List.of("place:chest","place:barrel","craft:chest","craft:barrel"))
                    if(allowed.contains(candidate) && !stationAlternatives.containsKey(candidate)) {
                        step=candidate;
                        break;
                    }
            } else if(s.food>=15 && s.meals>0) {
                // Prefer a known store. If stock is unknown, only suggest a nearby familiar site.
                long best=Long.MAX_VALUE;
                for(String action:allowed) if(action.startsWith("move:base_")) {
                    var site=book.bases.resolve(action.substring(5),s.here);
                    if(site==null) continue;
                    long distance=site.at.distance(s.here);
                    boolean store=book.places.stream().anyMatch(l->l.type().equals("chest") && BaseDiary.nearbyStorage(site.at,l.at()));
                    long budgetSquared=(long)travelBudget*travelBudget;
                    if(distance>(store?budgetSquared:budgetSquared/4)) continue;
                    long cost=distance+(store?0:budgetSquared);
                    if(cost<best) { best=cost; step=action; }
                }
            }
            if(step==null) return;
            offer(step,118,step.startsWith("move:")?"return to a familiar base to organize cargo":"set up storage at this base before collecting more");
            report.put("cargoStep",step);
            if(free==0 && s.meals>0) allowed.removeIf(a->a.equals("move:range") || a.startsWith("hunt:") || a.equals("store:withdraw"));
            return;
        }
        offer("store:deposit",free<=1?121:101,"stash surplus in my chest before collecting more");
        if(free<=1) {
            // Pause discretionary extraction only when a storage action is actually available.
            allowed.removeIf(a->expedition(a) || a.equals("mine:vein") || a.startsWith("gather:") ||
                a.equals("move:range") || a.equals("store:withdraw"));
        }
    }

    Map<String,Object> plan(String friend,boolean ponder) {
        book.progress.describe(report,ponder);
        var repeat=book.progress.repetitive();
        if(s.tier<=1) {
            report.put("harvest",s.tier==0?"a wooden pick can collect stone":"can collect stone now; need tier 2 for iron");
            if(s.tier==1) offer("gather:stone",74,"stone for a stronger pick");
        }
        if(book.progress.attempts>=8 && !repeat.isEmpty()) offer("ponder",69,"reconsider repetitive work");
        var danger=book.danger(s.here,s.day);
        danger.ifPresent(r->report.put("risk",r.deaths()+" recent deaths near "+r.at().coords()));
        var bond=book.friends.get(friend);
        if(bond!=null && (ponder || s.addressed || allowed.contains("visit")))
            report.put(friend,Map.of("conversations",bond.conversations(),"games",bond.sharedGames(),"visits",bond.visits()));
        if(!book.phase.isEmpty() && !seedStorage(book.phase) && (ponder || s.addressed || s.tier<book.peakTier))
            report.put("resume",book.phase.substring(0,Math.min(80,book.phase.length())));
        var camp=book.camps.get(s.here.dimension());
        if(camp!=null) report.put("baseTable",camp.coords());
        var landmarks=new LinkedHashMap<String,String>();
        for(var l:book.nearby(s.here)) {
            landmarks.putIfAbsent(l.type(),l.at().coords()+" day "+l.day());
            if(landmarks.size()>=(ponder?7:3)) break;
        }
        if(!landmarks.isEmpty()) report.put("lastSeen",landmarks);
        boolean vulnerable=s.hp<=9 || s.food<=8 || (s.night && s.armor<5);
        if(vulnerable) {
            offer("interact:bed",115,"skip dangerous night");
            offer("move:camp",103,"regroup");
            if(s.hp<=9) offer("mine:surface",100,"return to surface");
        }
        offer("move:land",120,"get onto dry ground");
        offer("continue",86,"finish current work");
        offer("build:work",81,"advance existing design");
        offer("smelt:collect",87,"collect finished materials");
        if(!vulnerable && !s.quiet && !s.addressed && s.social>=65) {
            offer("invite",bond!=null && bond.sharedGames()>0?77:59,"invite "+friend+" to play");
            offer("visit",55,"catch up with "+friend);
        }
        if(!vulnerable && s.boredom>=70) {
            offer("move:explore",56,"discover somewhere new");
            offer("inspect",58,"investigate something interesting");
        }
        if(motivation!=null && !vulnerable && !foodDetour && !s.night && (s.meals>0 || s.food>12) &&
           motivation.activeAspiration!=null && !motivation.activeAspiration.achieved) {
            for(String a:allowed) {
                if(motivation.matchesActiveAspiration(a)) {
                    var cur=options.get(a);
                    int base=cur!=null?cur.score:55;
                    // Bounded tie-break bias only (<= +12, capped at 96) so survival/food/dusk_safety ALWAYS outrank!
                    int boosted=Math.min(96,base+12);
                    options.put(a,new Step(a,boosted,cur!=null && !cur.reason.isEmpty()?cur.reason:"advance aspiration: "+motivation.activeAspiration.want));
                }
            }
        }
        // Escalate only when several independent strategies keep failing in this same area.
        var failed=book.lessons.stream().filter(l->!(advancing && l.action().equals("build:work")) && l.cell().equals(s.here.cell()) && l.balance()<=-3 &&
            s.day>=l.day() && s.day-l.day()<=1).map(ExperienceBook.Lesson::action).toList();
        retryElsewhere(failed);
        if(!s.addressed && failed.size()>=2 && book.progress.attempts>=12) {
            report.put("failedHere",failed.stream().limit(4).toList());
            if(!vulnerable) {
                offer("move:explore",93,"change location after repeated failures");
                offer("ponder",90,"revise blocked project");
            }
            if(allowed.stream().anyMatch(a->!failed.contains(a) && !Set.of("rest","continue","ponder").contains(a))) {
                allowed.removeIf(a->failed.contains(a) && (a.startsWith("place:") || a.startsWith("gather:") ||
                    a.equals("build:scout") || a.equals("farm:seeds")) && recentFailure(a));
            }
        }
        var ranked=new ArrayList<Step>();
        for(String a:allowed) {
            int learned=book.experience(s.here,a,s.day);
            boolean safety=Set.of("mine:surface","move:land","move:camp","interact:bed","escape").contains(a);
            var step=options.getOrDefault(a,new Step(a,0,""));
            int score=step.score;
            if(!safety) {
                score+=book.interests.getOrDefault(a.split(":",2)[0],0);
                if(repeat.contains(a) && score<70 && (a.startsWith("craft:") || a.startsWith("gather:"))) {
                    score-=45; cautions.add(a+" repeated; check stock against project needs");
                }
                if(learned<=-2 && !(advancing && a.equals("build:work"))) { score-=95; cautions.add(a+" failed repeatedly here"); }
                if(a.equals("move:death_loot") && danger.isPresent() && vulnerable) {
                    score-=90; cautions.add("unsafe loot recovery");
                }
            }
            ranked.add(new Step(a,score,step.reason));
        }
        ranked.sort(Comparator.comparingInt(Step::score).reversed());
        for(int i=0;i<ranked.size();i++) allowed.set(i,ranked.get(i).action);
        var advice=ranked.stream().filter(t->t.score>10 && !t.reason.isEmpty())
            .limit(ponder?3:2).map(t->t.action+" ("+t.reason+")").toList();
        if(!advice.isEmpty()) report.put("options",advice);
        if(!cautions.isEmpty()) report.put("avoid",cautions.stream().distinct().limit(3).toList());
        if(ponder && !book.interests.isEmpty()) report.put("activityAffinity",Map.copyOf(book.interests));
        return report;
    }
}
