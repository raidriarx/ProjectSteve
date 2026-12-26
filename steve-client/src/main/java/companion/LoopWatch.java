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

    private final Deque<PosSample> positions=new ArrayDeque<>();
    private final Deque<Event> events=new ArrayDeque<>();
    private final Deque<Event> recentActions=new ArrayDeque<>();
    private int oceanSeconds;
    private int lastAlertSec=-100;
    String activeAlert="";
    String bannedAction="";
    int bannedUntilSec=-1;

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
        while(!recentActions.isEmpty() && sec-recentActions.peekFirst().sec>45) recentActions.removeFirst();
        if(sec>=bannedUntilSec) bannedAction="";
    }

    void clearAlert() {
        activeAlert="";
        recentActions.clear();
        events.removeIf(e->"fail".equals(e.kind));
    }

    boolean isBanned(int sec,String action) {
        return sec<bannedUntilSec && action!=null && action.equals(bannedAction);
    }

    /**
     * Evaluates recent motion & event history and returns a fresh loop diagnosis if genuinely stuck/oscillating.
     */
    String check(int sec,String terrain,String campDir,String activeSkill) {
        prune(sec);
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
                lastAlertSec=sec;
                bannedAction=entry.getKey();
                bannedUntilSec=sec+50;
                activeAlert="REPEATED_FAILURE: '"+entry.getKey()+"' failed "+entry.getValue()+
                    " times in 45s (terrain="+terrain+", camp="+campDir+"). Do NOT pick '"+entry.getKey()+
                    "'; choose a productive alternative (gather, hunt, craft, place, or move)!";
                return activeAlert;
            }
        }

        // 3. ABAB action ping-pong within the last 35 seconds.
        if(recentActions.size()>=4) {
            var list=new ArrayList<>(recentActions);
            int n=list.size();
            var e1=list.get(n-4);
            var e2=list.get(n-3);
            var e3=list.get(n-2);
            var e4=list.get(n-1);
            if(e4.sec-e1.sec<=35 && e1.action.equals(e3.action) && e2.action.equals(e4.action) && !e1.action.equals(e2.action)) {
                lastAlertSec=sec;
                bannedAction=e4.action;
                bannedUntilSec=sec+45;
                activeAlert="STATE_PINGPONG: Oscillating between '"+e1.action+"' and '"+e2.action+
                    "' (terrain="+terrain+"). Break the cycle with a concrete step (gather logs/stone, hunt animals, craft/place gear, or move)!";
                return activeAlert;
            }
        }

        // 4. Spatial stall: non-idle for >=18s while trapped inside a 3.5-block box.
        if(positions.size()>=10) {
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
