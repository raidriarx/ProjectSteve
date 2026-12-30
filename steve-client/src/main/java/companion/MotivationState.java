package companion;

import java.util.*;

/**
 * Bounded 4-family motivational heuristic state + externally verified self-authored Aspirations.
 *
 * Designed strictly as gameplay heuristics (not claims of biological fidelity):
 * - Four families: drive (novelty/seeking), fulfillment (mastery/confidence with active-time hedonic adaptation),
 *   stress (fast acuteStress + slow chronicStress channels, capped to prevent chronic fear lock), and bond (warmth,
 *   bounded so it never causes permanent following).
 * - Single writer, active-elapsed-time decay (never wall-clock offline jumps), idempotent milestone/novelty keys,
 *   and safe legacy save migration without duplicate rewards across restarts.
 * - Aspirations accept ONLY whitelisted external metric IDs with baseline + positive delta, external monotonic
 *   verification (immune to drop/pickup or re-equip exploits), and out-of-order/duplicate callback protection.
 */
final class MotivationState {
    static final int DRIVE_BASELINE=50;
    static final int FULFILLMENT_BASELINE=45;
    static final int BOND_BASELINE=35;
    static final int CHRONIC_STRESS_CAP=85;

    static final Set<String> KNOWN_METRICS=Set.of(
        "armor_score",
        "pick_tier",
        "pen_cows",
        "herd_calves",
        "bread_crafted",
        "deep_mine_y",
        "build_complete"
    );

    static final class Aspiration {
        String metricId="";
        String want="";
        String why="";
        String category="gear";
        int baseline=0;
        int target=0;
        int highestObserved=0;
        boolean achieved=false;
        boolean pausedForSurvival=false;
        int setAtPonder=0;
        long createdSeq=0;

        String key() { return metricId+":"+target; }

        boolean lowerIsBetter() { return "deep_mine_y".equals(metricId); }

        boolean metBy(int observed) {
            return lowerIsBetter()?observed<=target:observed>=target;
        }

        boolean madeProgress(int observed) {
            return lowerIsBetter()?observed<highestObserved:observed>highestObserved;
        }

        Map<String,Object> toMap() {
            var m=new LinkedHashMap<String,Object>();
            m.put("metricId",metricId);
            m.put("want",want);
            if(why!=null && !why.isBlank()) m.put("why",why);
            m.put("category",category);
            m.put("baseline",baseline);
            m.put("target",target);
            m.put("observed",highestObserved);
            if(pausedForSurvival) m.put("pausedForSurvival",true);
            return m;
        }
    }

    /** Candidate next-rung aspiration grounded in live world state. */
    record Candidate(String metricId,String category,int current,int target,String hint) {
        Map<String,Object> toMap() {
            var m=new LinkedHashMap<String,Object>();
            m.put("metricId",metricId);
            m.put("category",category);
            m.put("current",current);
            m.put("target",target);
            m.put("hint",hint);
            return m;
        }
    }

    // Core 4 motivational families (stored as doubles for smooth active-time decay, exposed as clamped 0..100 ints).
    double drive=DRIVE_BASELINE;
    double fulfillment=FULFILLMENT_BASELINE;
    double acuteStress=0;
    double chronicStress=20;
    double bond=BOND_BASELINE;

    boolean migrated=false;
    long activeSeconds=0;
    long lastEventSeq=0;
    String lastActionFamily="";
    int unproductiveStreak=0;
    String lastAchievedSummary="";

    Aspiration activeAspiration;
    Map<String,Integer> highWater=new LinkedHashMap<>();
    Set<String> rewardedMilestones=new LinkedHashSet<>();
    Set<String> rewardedNovelty=new LinkedHashSet<>();
    Set<String> completedAspirations=new LinkedHashSet<>();

    int driveInt() { return Math.clamp((int)Math.round(drive),0,100); }
    int fulfillmentInt() { return Math.clamp((int)Math.round(fulfillment),0,100); }
    int acuteStressInt() { return Math.clamp((int)Math.round(acuteStress),0,100); }
    int chronicStressInt() { return Math.clamp((int)Math.round(chronicStress),0,CHRONIC_STRESS_CAP); }
    int bondInt() { return Math.clamp((int)Math.round(bond),0,100); }

    /** Derived boredom view (0..100) for Brain/LoopWatch compatibility without a separate hardcoded boredom counter. */
    int derivedBoredom(int homeSeconds,boolean nightOrSunset) {
        int base=Math.clamp((int)Math.round(100.0-drive),0,100);
        if(!nightOrSunset && homeSeconds>45) base=Math.min(100,base+Math.min(25,(homeSeconds-45)/6));
        return base;
    }

    /** Derived joy view (0..100) for Brain/Journal compatibility. */
    int derivedJoy() {
        return Math.clamp((int)Math.round(fulfillment*0.75 + Math.max(0,drive-40)*0.45),0,100);
    }

    /** Derived caution view (10..90) combining slow chronic stress and fast acute stress — never permanently locked at 100! */
    int derivedCaution() {
        return Math.clamp((int)Math.round(chronicStress*0.80 + acuteStress*0.30),10,90);
    }

    void sanitize() {
        if(highWater==null) highWater=new LinkedHashMap<>();
        if(rewardedMilestones==null) rewardedMilestones=new LinkedHashSet<>();
        if(rewardedNovelty==null) rewardedNovelty=new LinkedHashSet<>();
        if(completedAspirations==null) completedAspirations=new LinkedHashSet<>();
        if(lastActionFamily==null) lastActionFamily="";
        if(lastAchievedSummary==null) lastAchievedSummary="";
        trimSet(rewardedMilestones,256);
        trimSet(rewardedNovelty,256);
        trimSet(completedAspirations,128);
        clamp();
    }

    private static void trimSet(Set<String> set,int max) {
        while(set.size()>max) {
            var it=set.iterator();
            if(!it.hasNext()) break;
            it.next();
            it.remove();
        }
    }

    private void clamp() {
        drive=Math.clamp(drive,8.0,100.0);
        fulfillment=Math.clamp(fulfillment,10.0,100.0);
        acuteStress=Math.clamp(acuteStress,0.0,100.0);
        chronicStress=Math.clamp(chronicStress,5.0,(double)CHRONIC_STRESS_CAP);
        bond=Math.clamp(bond,10.0,90.0);
    }

    /** One-time safe migration from legacy boredom/joy/caution/social saves + seeding monotonic high-water marks. */
    void migrateLegacyIfNeeded(int legacyBoredom,int legacyJoy,int legacyCaution,int legacySocial,Map<String,Integer> liveMetrics) {
        sanitize();
        if(!migrated) {
            drive=Math.clamp(100.0-legacyBoredom,20.0,75.0);
            fulfillment=Math.clamp(35.0+legacyJoy*0.35,25.0,70.0);
            acuteStress=0.0;
            chronicStress=Math.clamp(legacyCaution*0.75,15.0,(double)CHRONIC_STRESS_CAP);
            bond=Math.clamp(60.0-legacySocial*0.35,20.0,65.0);
            migrated=true;
        }
        // Always seed/advance monotonic high-water marks from live observed state on load without triggering rewards!
        if(liveMetrics!=null) {
            for(var e:liveMetrics.entrySet()) {
                if(!KNOWN_METRICS.contains(e.getKey()) || e.getValue()==null) continue;
                updateHighWater(e.getKey(),e.getValue());
            }
        }
        clamp();
    }

    private int updateHighWater(String metricId,int observed) {
        boolean lower="deep_mine_y".equals(metricId);
        Integer prev=highWater.get(metricId);
        int next=prev==null?observed:(lower?Math.min(prev,observed):Math.max(prev,observed));
        highWater.put(metricId,next);
        return next;
    }

    int highWaterOf(String metricId,int fallback) {
        return highWater.getOrDefault(metricId,fallback);
    }

    /**
     * Single-writer active-elapsed-time update (called once per active gameplay second).
     * Decays fulfillment back toward baseline (hedonic adaptation), decays acuteStress rapidly,
     * recovers chronicStress slowly when safe/fed (preventing fear lock), and decays bond back toward baseline.
     */
    void tickActive(int dtSec,boolean inDanger,float hp,int food,boolean atHome,boolean nightOrSunset,boolean nearFriend) {
        sanitize();
        int dt=Math.clamp(dtSec,0,30);
        if(dt==0) return;
        activeSeconds+=dt;

        // 1. Acute stress (fast channel: spikes in danger, clears fast once safe)
        if(inDanger) {
            acuteStress+=dt*10.0;
        } else {
            acuteStress-=dt*4.5;
        }
        if(hp<=8f) acuteStress=Math.max(acuteStress,65.0);

        // 2. Chronic stress (slow channel: builds from starvation/unhealed night exposure, recovers steadily when safe & fed!)
        if(food<=6) {
            chronicStress+=dt*0.35;
        } else if(food<=10) {
            chronicStress+=dt*0.10;
        } else if(!inDanger && hp>=16f) {
            double recover=(atHome?0.22:0.12);
            if(chronicStress>20.0) chronicStress-=dt*recover;
        }
        if(nightOrSunset && !atHome && !inDanger && food<=12) {
            chronicStress+=dt*0.08;
        }

        // 3. Fulfillment (hedonic adaptation strictly by active elapsed time back toward baseline!)
        if(fulfillment>FULFILLMENT_BASELINE) {
            fulfillment=Math.max(FULFILLMENT_BASELINE,fulfillment-dt*0.055);
        } else if(fulfillment<FULFILLMENT_BASELINE) {
            fulfillment=Math.min(FULFILLMENT_BASELINE,fulfillment+dt*0.03);
        }

        // 4. Drive (gentle drift toward baseline when idle, cabin-lingering during daytime lowers drive slightly)
        if(atHome && !nightOrSunset && food>=14 && hp>=18f) {
            drive-=dt*0.08;
        } else if(drive>DRIVE_BASELINE) {
            drive=Math.max(DRIVE_BASELINE,drive-dt*0.04);
        }

        // 5. Bond (bounded warmth: rises gently near friend, ALWAYS decays back toward baseline so never permanent following!)
        if(nearFriend) {
            bond=Math.min(72.0,bond+dt*0.35);
        } else if(bond>BOND_BASELINE) {
            bond=Math.max(BOND_BASELINE,bond-dt*0.08);
        } else if(bond<BOND_BASELINE) {
            bond=Math.min(BOND_BASELINE,bond+dt*0.04);
        }

        clamp();
    }

    /** Records an observed action result. Low novelty NEVER punishes productive repetition! */
    void recordActionOutcome(String action,boolean productiveProgress,String noveltyKey) {
        sanitize();
        String family=action==null?"":(action.contains(":")?action.substring(0,action.indexOf(':')):action);
        if(productiveProgress) {
            unproductiveStreak=0;
            // Productive repetition (harvesting, mining deeper/gaining ore, placing build blocks) keeps drive healthy!
            if(drive<56.0) drive=Math.min(56.0,drive+4.0);
            // Tiny diminishing-return fulfillment nudge capped well below real milestone surges.
            if(fulfillment<50.0) fulfillment=Math.min(50.0,fulfillment+1.0);
        } else {
            if(!family.isEmpty() && family.equals(lastActionFamily)) {
                unproductiveStreak++;
                drive-=Math.min(10.0,3.5 + unproductiveStreak*1.5);
            } else {
                unproductiveStreak=1;
                drive-=2.0;
            }
        }
        lastActionFamily=family;
        if(noveltyKey!=null && !noveltyKey.isBlank() && rewardedNovelty.add(noveltyKey)) {
            drive=Math.min(100.0,drive+12.0);
        }
        clamp();
    }

    /** Death raises slow chronic stress (capped!) and clears acute spike on respawn; never locks forever. */
    void onDeath(int deathCount) {
        sanitize();
        String key="death:"+deathCount;
        if(rewardedNovelty.add(key)) {
            chronicStress=Math.min(CHRONIC_STRESS_CAP,chronicStress+16.0);
            fulfillment=Math.max(15.0,fulfillment-10.0);
            acuteStress=20.0;
        }
        clamp();
    }

    /** Root-cause chronic stress relief (idempotent per eventKey so restarts never double-apply). */
    void onStressRelief(String eventKey,double chronicDrop,double fulfillmentBoost) {
        sanitize();
        if(eventKey==null || eventKey.isBlank() || !rewardedMilestones.add("relief:"+eventKey)) return;
        chronicStress=Math.max(10.0,chronicStress-Math.max(0.0,chronicDrop));
        fulfillment=Math.min(100.0,fulfillment+Math.max(0.0,fulfillmentBoost));
        clamp();
    }

    /** Social / animal care warmth event (bounded so it never causes permanent following). */
    void onWarmthEvent(double bondBoost,double driveBoost) {
        sanitize();
        bond=Math.min(78.0,bond+Math.clamp(bondBoost,0.0,15.0));
        drive=Math.min(100.0,drive+Math.clamp(driveBoost,0.0,8.0));
        clamp();
    }

    /** Computes valid, unmet, reachable next-rung aspiration candidates grounded strictly in live world state. */
    List<Candidate> eligibleCandidates(Map<String,Integer> liveMetrics,boolean hasVerifiedPen,int penAdults,
                                       int wheatHeld,boolean hasActiveBuild,int buildMatched,int buildTotal) {
        sanitize();
        var out=new ArrayList<Candidate>();
        int armor=Math.max(highWaterOf("armor_score",0),liveMetrics.getOrDefault("armor_score",0));
        if(armor<15) {
            int target=armor<6?6:(armor<12?12:15);
            if(!completedAspirations.contains("armor_score:"+target)) {
                out.add(new Candidate("armor_score","gear",armor,target,
                    "Craft & equip iron armor (armorScore "+armor+" -> "+target+") to shrug off skeletons"));
            }
        }
        int pick=Math.max(highWaterOf("pick_tier",0),liveMetrics.getOrDefault("pick_tier",0));
        if(pick==2 && !completedAspirations.contains("pick_tier:3")) {
            out.add(new Candidate("pick_tier","gear",pick,3,"Smelt iron and forge an iron pickaxe (tier 2 -> 3)"));
        } else if(pick==3 && !completedAspirations.contains("pick_tier:4")) {
            out.add(new Candidate("pick_tier","gear",pick,4,"Mine deep (Y<=-32) for diamonds and forge a diamond pickaxe (tier 3 -> 4)"));
        }
        if(pick>=2) {
            int curDepth=Math.min(highWaterOf("deep_mine_y",64),liveMetrics.getOrDefault("deep_mine_y",64));
            int targetDepth=pick>=3?(curDepth>16?16:-32):16;
            if(curDepth>targetDepth && !completedAspirations.contains("deep_mine_y:"+targetDepth)) {
                out.add(new Candidate("deep_mine_y","explore",curDepth,targetDepth,
                    "Descend a safe dry mine to Y<="+targetDepth+" for rich iron/diamond veins"));
            }
        }
        if(hasVerifiedPen) {
            int curCows=Math.max(highWaterOf("pen_cows",0),penAdults);
            if(curCows<2 && !completedAspirations.contains("pen_cows:2")) {
                out.add(new Candidate("pen_cows","ranch",curCows,2,
                    "Lure 2 adult cows with wheat into the verified fenced pasture (herd:cow)"));
            } else if(penAdults>=2) {
                int curCalves=Math.max(highWaterOf("herd_calves",0),liveMetrics.getOrDefault("herd_calves",0));
                int targetCalves=curCalves+1;
                if(!completedAspirations.contains("herd_calves:"+targetCalves)) {
                    out.add(new Candidate("herd_calves","ranch",curCalves,targetCalves,
                        "Breed your penned cows with wheat to raise a new calf inside the pasture"));
                }
            }
        }
        int curBread=Math.max(highWaterOf("bread_crafted",0),liveMetrics.getOrDefault("bread_crafted",0));
        if(wheatHeld>=2 || curBread<6) {
            int targetBread=curBread+2;
            if(!completedAspirations.contains("bread_crafted:"+targetBread)) {
                out.add(new Candidate("bread_crafted","ranch",curBread,targetBread,
                    "Harvest wheat and bake "+(targetBread-curBread)+" more bread for a reliable pantry"));
            }
        }
        if(hasActiveBuild && buildTotal>0 && buildMatched<buildTotal) {
            if(!completedAspirations.contains("build_complete:"+buildTotal)) {
                out.add(new Candidate("build_complete","build",buildMatched,buildTotal,
                    "Finish the current active blueprint ("+buildMatched+"/"+buildTotal+" blocks)"));
            }
        }
        return out;
    }

    /**
     * Validates and sets a self-authored Aspiration from Long Think.
     * Rejects invented/unknown metricIds, already-met goals, impossible prerequisites, or completed keys!
     */
    boolean proposeAspiration(String metricId,String want,String why,List<Candidate> eligible,int ponderCount,long eventSeq) {
        sanitize();
        if(metricId==null || !KNOWN_METRICS.contains(metricId)) return false;
        if(want==null || want.isBlank()) return false;
        Candidate matched=null;
        if(eligible!=null) {
            for(var c:eligible) {
                if(metricId.equals(c.metricId())) { matched=c; break; }
            }
        }
        if(matched==null) return false; // impossible, already-met, or prerequisite-missing!
        String key=matched.metricId()+":"+matched.target();
        if(completedAspirations.contains(key)) return false;
        // Require strict positive delta from external baseline!
        boolean lower="deep_mine_y".equals(matched.metricId());
        if(lower?(matched.target()>=matched.current()):(matched.target()<=matched.current())) return false;
        // Keep existing active aspiration of same metric+target without resetting progress!
        if(activeAspiration!=null && !activeAspiration.achieved && key.equals(activeAspiration.key())) {
            activeAspiration.want=Mind.clean(want,96);
            if(why!=null && !why.isBlank()) activeAspiration.why=Mind.clean(why,120);
            return true;
        }
        var asp=new Aspiration();
        asp.metricId=matched.metricId();
        asp.category=matched.category();
        asp.want=Mind.clean(want,96);
        asp.why=Mind.clean(why,120);
        asp.baseline=matched.current();
        asp.target=matched.target();
        asp.highestObserved=matched.current();
        asp.achieved=false;
        asp.pausedForSurvival=false;
        asp.setAtPonder=ponderCount;
        asp.createdSeq=eventSeq;
        activeAspiration=asp;
        return true;
    }

    /**
     * Externally checks monotonic metrics against the active aspiration.
     * - Ignores out-of-order / duplicate eventSeq callbacks.
     * - Uses monotonic highWater so drop/pickup or unequip/re-equip NEVER retriggers!
     * - Returns true ONLY on first verified completion of this aspiration.
     */
    boolean evaluateExternal(Map<String,Integer> liveMetrics,boolean survivalDetourActive,long eventSeq) {
        sanitize();
        if(eventSeq<=lastEventSeq) return false;
        lastEventSeq=eventSeq;
        if(liveMetrics!=null) {
            for(var e:liveMetrics.entrySet()) {
                if(!KNOWN_METRICS.contains(e.getKey()) || e.getValue()==null) continue;
                updateHighWater(e.getKey(),e.getValue());
            }
        }
        if(activeAspiration==null || activeAspiration.achieved) return false;
        activeAspiration.pausedForSurvival=survivalDetourActive;

        Integer rawObs=liveMetrics!=null?liveMetrics.get(activeAspiration.metricId):null;
        if(rawObs==null) return false;
        // Monotonic observed value: dropping & picking up gear or unequipping & re-equipping CANNOT regress or retrigger!
        int monotonic=highWaterOf(activeAspiration.metricId,rawObs);
        boolean progress=activeAspiration.madeProgress(monotonic);
        if(progress) {
            activeAspiration.highestObserved=monotonic;
            drive=Math.min(100.0,drive+8.0);
        }
        if(activeAspiration.metBy(monotonic)) {
            String key=activeAspiration.key();
            activeAspiration.achieved=true;
            boolean firstTime=completedAspirations.add(key);
            if(firstTime && rewardedMilestones.add("aspiration:"+key)) {
                fulfillment=Math.min(100.0,fulfillment+24.0);
                drive=Math.min(100.0,drive+14.0);
                double stressDrop="armor_score".equals(activeAspiration.metricId) || "bread_crafted".equals(activeAspiration.metricId)?16.0:8.0;
                chronicStress=Math.max(10.0,chronicStress-stressDrop);
                if("ranch".equals(activeAspiration.category)) bond=Math.min(78.0,bond+10.0);
                lastAchievedSummary="Achieved aspiration: "+activeAspiration.want+" ("+activeAspiration.metricId+" -> "+activeAspiration.target+")";
            }
            activeAspiration=null;
            clamp();
            return firstTime;
        }
        clamp();
        return false;
    }

    /** Bounded tie-break alignment: returns true when an action advances the active aspiration (NEVER overrides survival!). */
    boolean matchesActiveAspiration(String action) {
        if(activeAspiration==null || activeAspiration.achieved || activeAspiration.pausedForSurvival || action==null) return false;
        return switch(activeAspiration.metricId) {
            case "armor_score" -> action.startsWith("craft:iron_") || action.equals("smelt:raw_iron") ||
                action.equals("smelt:collect") || action.equals("gather:iron_ore") || action.equals("mine:vein") ||
                action.equals("mine:descend") || action.equals("mine:branch") || action.equals("mine:cave");
            case "pick_tier" -> action.equals("craft:iron_pickaxe") || action.equals("craft:diamond_pickaxe") ||
                action.equals("smelt:raw_iron") || action.equals("smelt:collect") || action.equals("gather:iron_ore") ||
                action.equals("gather:diamond_ore") || action.equals("mine:vein") || action.equals("mine:descend") || action.equals("mine:branch") || action.equals("mine:cave");
            case "pen_cows" -> action.equals("herd:cow") || action.equals("farm:harvest");
            case "herd_calves" -> action.equals("breed:cow") || action.equals("herd:cow") || action.equals("farm:harvest");
            case "bread_crafted" -> action.equals("craft:bread") || action.equals("farm:harvest") || action.equals("move:farm");
            case "deep_mine_y" -> action.equals("mine:descend") || action.equals("mine:branch") || action.equals("mine:cave") || action.equals("mine:vein");
            case "build_complete" -> action.equals("build:work");
            default -> false;
        };
    }

    /** Concise human-readable felt state so Fast & Long Think respond naturally without robotic slider chasing. */
    String feltSummary() {
        var notes=new ArrayList<String>();
        if(acuteStress>=45) notes.add("heart pounding from immediate danger");
        else if(chronicStress>=60) notes.add("weary from recent close calls — better armor, food reserve, or sleep would bring real relief");
        else if(chronicStress<=25) notes.add("calm and steady");

        if(drive<=32) notes.add("restless from unproductive routine — eager for a real step forward");
        else if(drive>=72) notes.add("energized and curious");

        if(fulfillment>=68) notes.add("proud of recent progress");
        else if(fulfillment<=38) notes.add("ready to aim for a meaningful milestone");

        if(bond>=58) notes.add("warm toward home and companions");
        return notes.isEmpty()?"steady and ready":String.join("; ",notes);
    }

    Map<String,Object> toPromptMap(List<Candidate> candidates) {
        sanitize();
        var m=new LinkedHashMap<String,Object>();
        m.put("drive",driveInt());
        m.put("fulfillment",fulfillmentInt());
        m.put("acuteStress",acuteStressInt());
        m.put("chronicStress",chronicStressInt());
        m.put("bond",bondInt());
        m.put("felt",feltSummary());
        if(activeAspiration!=null && !activeAspiration.achieved) {
            m.put("activeAspiration",activeAspiration.toMap());
        }
        if(lastAchievedSummary!=null && !lastAchievedSummary.isBlank()) {
            m.put("lastAchieved",lastAchievedSummary);
        }
        if(candidates!=null && !candidates.isEmpty()) {
            m.put("aspirationCandidates",candidates.stream().map(Candidate::toMap).toList());
        }
        return m;
    }
}
