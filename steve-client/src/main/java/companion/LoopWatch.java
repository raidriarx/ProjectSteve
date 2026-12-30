package companion;

import java.util.*;

/**
 * Pure-Java behavioral loop & stall detector.
 * Tracks timestamped positions, skill transitions, and failures so Steve notices REAL loops
 * without false-triggering on stale history or active swimming/crafting.
 */
final class LoopWatch {
    record PosSample(int sec,double x,double y,double z,boolean inWater,boolean idleExpected) {}
    record Event(int sec,String kind,String action,String detail) {}
    record MacroSample(int sec,double x,double y,double z,int progressHash,boolean atHome,boolean nightOrSunset,String skill) {}

    private final Deque<PosSample> positions=new ArrayDeque<>();
    private final Deque<Event> events=new ArrayDeque<>();
    private final Deque<Event> recentActions=new ArrayDeque<>();
    private final Deque<MacroSample> macroSamples=new ArrayDeque<>();
    private final Deque<Event> macroCompleted=new ArrayDeque<>();
    private int oceanSeconds;
    private int lastAlertSec=-100;
    private int lastMacroSampleSec=-100;
    private int lastMacroAlertSec=-180;
    private int lastActionChangeSec=-100;
    private String lastTrackedSkill="";
    String activeAlert="";
    String bannedAction="";
    int bannedUntilSec=-1;
    private String secondBannedAction="";
    private int secondBannedUntilSec=-1;

    void recordPosition(int sec,double x,double y,double z,boolean inWater,boolean idleExpected) {
        positions.addLast(new PosSample(sec,x,y,z,inWater,idleExpected));
        while(!positions.isEmpty() && sec-positions.peekFirst().sec>30) positions.removeFirst();
        if(inWater && !idleExpected) oceanSeconds++;
        else oceanSeconds=0;
    }

    void recordAction(int sec,String action) {
        if(action==null || action.isBlank()) return;
        if(!recentActions.isEmpty() && recentActions.peekLast().action.equals(action) && sec-recentActions.peekLast().sec<5) return;
        recentActions.addLast(new Event(sec,"action",action,""));
        while(recentActions.size()>8) recentActions.removeFirst();
        events.addLast(new Event(sec,"action",action,""));
        prune(sec);
    }

    void recordFailure(int sec,String skillId,String reason) {
        events.addLast(new Event(sec,"fail",skillId,reason==null?"":reason));
        prune(sec);
    }

    private void prune(int sec) {
        while(!events.isEmpty() && sec-events.peekFirst().sec>50) events.removeFirst();
        while(!recentActions.isEmpty() && sec-recentActions.peekFirst().sec>130) recentActions.removeFirst();
        while(!macroSamples.isEmpty() && sec-macroSamples.peekFirst().sec>300) macroSamples.removeFirst();
        while(!macroCompleted.isEmpty() && sec-macroCompleted.peekFirst().sec>360) macroCompleted.removeFirst();
        if(sec>=bannedUntilSec) bannedAction="";
        if(sec>=secondBannedUntilSec) secondBannedAction="";
    }

    void recordMacro(int sec,double x,double y,double z,int progressHash,boolean atHome,boolean nightOrSunset,String skill) {
        if(sec-lastMacroSampleSec<10) return;
        lastMacroSampleSec=sec;
        macroSamples.addLast(new MacroSample(sec,x,y,z,progressHash,atHome,nightOrSunset,skill==null?"idle":skill));
        prune(sec);
    }

    void recordCompletedLabel(int sec,String label) {
        if(label==null || label.isBlank()) return;
        macroCompleted.addLast(new Event(sec,"done",label,""));
        while(macroCompleted.size()>12) macroCompleted.removeFirst();
        prune(sec);
    }

    void clearAlert() {
        activeAlert="";
        recentActions.clear();
        events.removeIf(e->"fail".equals(e.kind));
    }

    boolean isBanned(int sec,String action) {
        if(action==null) return false;
        return (sec<bannedUntilSec && action.equals(bannedAction)) ||
               (sec<secondBannedUntilSec && action.equals(secondBannedAction));
    }

    /**
     * Evaluates recent motion & event history and returns a fresh loop diagnosis if genuinely stuck/oscillating.
     */
    String check(int sec,String terrain,String campDir,String activeSkill) {
        prune(sec);
        String curSkill=activeSkill==null?"":activeSkill;
        if(!curSkill.equals(lastTrackedSkill)) {
            lastTrackedSkill=curSkill;
            lastActionChangeSec=sec;
        }
        if(sec-lastAlertSec<20) return "";

        // 1. Adrift in open water for >14s without already swimming toward land.
        if(oceanSeconds>=14 && "open_water".equals(terrain) && !"move".equals(activeSkill)) {
            lastAlertSec=sec;
            activeAlert="ADRIFT_IN_OCEAN: In open water for "+oceanSeconds+"s (camp is "+campDir+
                "). Pick action='move' with target='land' to reach dry shore!";
            return activeAlert;
        }

        // 2. Repeated failure of the same skill (>=2 failures within 45s).
        var failCounts=new HashMap<String,Integer>();
        for(var e:events) {
            if("fail".equals(e.kind) && sec-e.sec<=45) failCounts.merge(e.action,1,Integer::sum);
        }
        for(var entry:failCounts.entrySet()) {
            if(entry.getValue()>=2) {
                String failed=entry.getKey();
                String failedVerb=failed.contains(":")?failed.substring(0,failed.indexOf(':')):failed;
                boolean switchingAway=!curSkill.isEmpty() && !"idle".equals(curSkill) &&
                    !curSkill.equals(failed) && !curSkill.equals(failedVerb);
                // Always ban the repeated failing action, but NEVER interrupt a brand-new DIFFERENT skill
                // that the bot already switched to (e.g. mine:stone after gather:stone failed)!
                bannedAction=failed;
                bannedUntilSec=sec+50;
                if(switchingAway) {
                    events.removeIf(e->"fail".equals(e.kind) && failed.equals(e.action));
                    continue;
                }
                lastAlertSec=sec;
                activeAlert="REPEATED_FAILURE: '"+failed+"' failed "+entry.getValue()+
                    " times in 45s (terrain="+terrain+", camp="+campDir+"). Do NOT pick '"+failed+
                    "'; choose a productive alternative (gather, hunt, craft, place, or move)!";
                return activeAlert;
            }
        }

        // 3. ABAB action ping-pong within the last 120 seconds (catches both fast reflexes AND 30m shuttle loops!).
        if(recentActions.size()>=4) {
            var list=new ArrayList<>(recentActions);
            int n=list.size();
            var e1=list.get(n-4);
            var e2=list.get(n-3);
            var e3=list.get(n-2);
            var e4=list.get(n-1);
            if(e4.sec-e1.sec<=120 && e1.action.equals(e3.action) && e2.action.equals(e4.action) && !e1.action.equals(e2.action)) {
                lastAlertSec=sec;
                bannedAction=e4.action;
                bannedUntilSec=sec+75;
                secondBannedAction=e3.action;
                secondBannedUntilSec=sec+45;
                activeAlert="STATE_PINGPONG: Oscillating between '"+e1.action+"' and '"+e2.action+
                    "' (terrain="+terrain+"). Break the cycle with a concrete step (gather logs/stone, hunt animals, craft/place gear, or move)!";
                return activeAlert;
            }
        }

        // 4. Spatial stall: non-idle for >=18s while trapped inside a 3.5-block box (give newly switched skills >=12s grace!).
        if(positions.size()>=10 && sec-lastActionChangeSec>=12) {
            var newest=positions.peekLast();
            double minX=newest.x, maxX=newest.x, minZ=newest.z, maxZ=newest.z;
            int activeSamples=0;
            for(var p:positions) {
                if(newest.sec-p.sec>20) continue;
                if(p.idleExpected) return "";
                activeSamples++;
                minX=Math.min(minX,p.x); maxX=Math.max(maxX,p.x);
                minZ=Math.min(minZ,p.z); maxZ=Math.max(maxZ,p.z);
            }
            if(activeSamples>=10 && (maxX-minX)<3.5 && (maxZ-minZ)<3.5) {
                lastAlertSec=sec;
                bannedAction=activeSkill==null?"":activeSkill;
                bannedUntilSec=sec+40;
                activeAlert="SPATIAL_STALL: Stuck in a 3m spot for 20s during '"+activeSkill+"' (terrain="+terrain+
                    "). Switch to a different task or direction!";
                return activeAlert;
            }
        }

        return "";
    }

    /**
     * Long-horizon (2.5-5 min) macro-loop detector: catches cabin fever (staying home forever in daytime),
     * multi-step macro cycles (A->B->C->A->B->C), and extended zero-progress stagnation.
     */
    String checkMacro(int sec,boolean nightOrSunset,int boredom,String campDir) {
        prune(sec);
        if(sec-lastMacroAlertSec<120 || sec-lastAlertSec<25) return "";

        // 1. MACRO_CABIN_FEVER: lingering at home during daytime for >=150s with no progress and high boredom.
        if(!nightOrSunset && boredom>=60 && macroSamples.size()>=12) {
            var list=new ArrayList<>(macroSamples);
            var newest=list.get(list.size()-1);
            int firstHomeSec=newest.sec;
            int refHash=newest.progressHash;
            boolean stuckHome=newest.atHome;
            for(int i=list.size()-1;i>=0 && stuckHome;i--) {
                var s=list.get(i);
                if(!s.atHome || s.nightOrSunset || s.progressHash!=refHash) break;
                firstHomeSec=s.sec;
            }
            if(stuckHome && newest.sec-firstHomeSec>=150) {
                lastMacroAlertSec=sec;
                lastAlertSec=sec;
                bannedAction="rest"; bannedUntilSec=sec+90;
                secondBannedAction="move:camp"; secondBannedUntilSec=sec+90;
                activeAlert="MACRO_CABIN_FEVER: Lingering around home for "+(newest.sec-firstHomeSec)+
                    "s during daytime with no new progress (boredom="+boredom+
                    "). Leave home purposefully to gather, mine, farm, or explore and bring back upgrades!";
                return activeAlert;
            }
        }

        // 2. MACRO_CYCLE: period-2 (4 completions) or period-3 (6 completions) cycle over 45-300s without capability gain.
        if(macroCompleted.size()>=4 && macroSamples.size()>=4) {
            var done=new ArrayList<>(macroCompleted);
            int n=done.size();
            var newest=macroSamples.peekLast();
            boolean period2=done.get(n-4).action.equals(done.get(n-2).action) &&
                done.get(n-3).action.equals(done.get(n-1).action) &&
                !done.get(n-4).action.equals(done.get(n-3).action);
            boolean period3=n>=6 && done.get(n-6).action.equals(done.get(n-3).action) &&
                done.get(n-5).action.equals(done.get(n-2).action) &&
                done.get(n-4).action.equals(done.get(n-1).action) &&
                !(done.get(n-6).action.equals(done.get(n-5).action) && done.get(n-5).action.equals(done.get(n-4).action));
            int startSec=period3?done.get(n-6).sec:done.get(n-4).sec;
            boolean progressed=false;
            for(var s:macroSamples) {
                if(s.sec>=startSec && s.progressHash!=newest.progressHash) { progressed=true; break; }
            }
            if(!progressed && (period2 || period3) && done.get(n-1).sec-startSec<=300) {
                lastMacroAlertSec=sec;
                lastAlertSec=sec;
                String f=done.get(n-1).action;
                String prev=done.get(n-2).action;
                bannedAction=f; bannedUntilSec=sec+90;
                secondBannedAction=prev; secondBannedUntilSec=sec+60;
                String pattern=period3?(done.get(n-6).action+" -> "+done.get(n-5).action+" -> "+done.get(n-4).action):(prev+" -> "+f);
                activeAlert="MACRO_CYCLE: Repeating macro loop ["+pattern+"] with no progress! Break out and commit to a genuinely different progression step (craft tools, mine deeper, farm, or explore).";
                return activeAlert;
            }
        }

        // 3. MACRO_STAGNATION: >=210s (3.5 min) in daytime with zero progressHash advance.
        if(!nightOrSunset && macroSamples.size()>=18) {
            var list=new ArrayList<>(macroSamples);
            var newest=list.get(list.size()-1);
            int earliestSame=newest.sec;
            var counts=new LinkedHashMap<String,Integer>();
            for(int i=list.size()-1;i>=0;i--) {
                var s=list.get(i);
                if(s.progressHash!=newest.progressHash) break;
                if(!s.nightOrSunset) {
                    earliestSame=s.sec;
                    counts.merge(s.skill,1,Integer::sum);
                }
            }
            if(newest.sec-earliestSame>=210) {
                lastMacroAlertSec=sec;
                lastAlertSec=sec;
                String topVerb=counts.entrySet().stream()
                    .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("move");
                activeAlert="MACRO_STAGNATION: No inventory/gear/base progress for "+(newest.sec-earliestSame)+
                    "s (mostly '"+topVerb+"', camp="+campDir+"). Rethink your goal and switch to a concrete step that actually upgrades tools, gear, food, or home!";
                return activeAlert;
            }
        }
        return "";
    }

    List<String> recentFailureSummary() {
        var out=new ArrayList<String>();
        for(var e:events) if("fail".equals(e.kind)) out.add(e.action+(e.detail.isEmpty()?"":": "+e.detail));
        while(out.size()>4) out.remove(0);
        return out;
    }

    static String bearingTo(int x,int z,int tx,int tz) {
        int dx=tx-x, dz=tz-z;
        int dist=(int)Math.round(Math.hypot(dx,dz));
        if(dist<3) return "here ("+dist+"m)";
        String ns=dz<-dist*0.38?"north":dz>dist*0.38?"south":"";
        String ew=dx>dist*0.38?"east":dx<-dist*0.38?"west":"";
        String dir=(ns+ew).isEmpty()?(Math.abs(dx)>=Math.abs(dz)?(dx>=0?"east":"west"):(dz>=0?"south":"north")):ns+ew;
        return dir+" ("+dist+"m)";
    }
}
