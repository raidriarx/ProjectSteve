package companion;

import java.util.*;

/**
 * Pure-Java behavioral loop & stall detector.
 * Detects spatial stalls, ABAB action ping-pong, repeated skill failures, and ocean drift,
 * then produces a concrete diagnostic alert so Qwen (Mind) can recognize and break the loop itself!
 */
final class LoopWatch {
    record PosSample(int sec,double x,double y,double z,boolean inWater,boolean idleExpected) {}
    record Event(int sec,String kind,String action,String detail) {}

    private final Deque<PosSample> positions=new ArrayDeque<>();
    private final Deque<Event> events=new ArrayDeque<>();
    private final Deque<String> recentActions=new ArrayDeque<>();
    private int oceanSeconds;
    private int lastAlertSec=-100;
    String activeAlert="";

    void recordPosition(int sec,double x,double y,double z,boolean inWater,boolean idleExpected) {
        positions.addLast(new PosSample(sec,x,y,z,inWater,idleExpected));
        while(!positions.isEmpty() && sec-positions.peekFirst().sec>30) positions.removeFirst();
        if(inWater && !idleExpected) oceanSeconds++;
        else oceanSeconds=Math.max(0,oceanSeconds-2);
    }

    void recordAction(int sec,String action) {
        if(action==null || action.isBlank()) return;
        if(!recentActions.isEmpty() && recentActions.peekLast().equals(action)) return;
        recentActions.addLast(action);
        while(recentActions.size()>8) recentActions.removeFirst();
        events.addLast(new Event(sec,"action",action,""));
        pruneEvents(sec);
    }

    void recordFailure(int sec,String skillId,String reason) {
        events.addLast(new Event(sec,"fail",skillId,reason==null?"":reason));
        pruneEvents(sec);
    }

    private void pruneEvents(int sec) {
        while(!events.isEmpty() && sec-events.peekFirst().sec>60) events.removeFirst();
    }

    void clearAlert() { activeAlert=""; }

    /**
     * Evaluates recent motion & event history and returns a fresh loop diagnosis if stuck/oscillating,
     * or empty string if progressing normally. Throttled to avoid spamming the LLM.
     */
    String check(int sec,String terrain,String campDir) {
        pruneEvents(sec);
        if(sec-lastAlertSec<14) return "";

        // 1. Adrift in open water for >12 seconds.
        if(oceanSeconds>=12 && "open_water".equals(terrain)) {
            lastAlertSec=sec;
            activeAlert="ADRIFT_IN_OCEAN: Swimming in open water for "+oceanSeconds+"s with no dry land reached. "+
                "Camp is "+campDir+". Use action='head' with target='land' or target='camp' to swim steadily to dry land!";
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
                activeAlert="REPEATED_FAILURE: Skill '"+entry.getKey()+"' failed "+entry.getValue()+
                    " times in 45s (terrain="+terrain+", camp="+campDir+"). Stop retrying '"+entry.getKey()+
                    "' and pick a DIFFERENT action or head in a clear direction!";
                return activeAlert;
            }
        }

        // 3. ABAB action ping-pong (e.g. evade -> camp -> evade -> camp or escape -> explore -> escape -> explore).
        if(recentActions.size()>=4) {
            var list=new ArrayList<>(recentActions);
            int n=list.size();
            String a=list.get(n-4), b=list.get(n-3), c=list.get(n-2), d=list.get(n-1);
            if(a.equals(c) && b.equals(d) && !a.equals(b)) {
                lastAlertSec=sec;
                activeAlert="STATE_PINGPONG: Oscillating back and forth between '"+a+"' and '"+b+
                    "' (terrain="+terrain+", camp="+campDir+"). Break the cycle with a different strategy (e.g. head toward land/camp/compass direction or rest)!";
                return activeAlert;
            }
        }

        // 4. Spatial stall: non-idle for >=16s while staying inside a 3.5-block box.
        if(positions.size()>=8) {
            var newest=positions.peekLast();
            double minX=newest.x, maxX=newest.x, minZ=newest.z, maxZ=newest.z;
            int activeSamples=0;
            for(var p:positions) {
                if(newest.sec-p.sec>18) continue;
                if(p.idleExpected) return "";
                activeSamples++;
                minX=Math.min(minX,p.x); maxX=Math.max(maxX,p.x);
                minZ=Math.min(minZ,p.z); maxZ=Math.max(maxZ,p.z);
            }
            if(activeSamples>=8 && (maxX-minX)<3.5 && (maxZ-minZ)<3.5) {
                lastAlertSec=sec;
                activeAlert="SPATIAL_STALL: Barely moved for 18s (terrain="+terrain+", camp="+campDir+
                    "). Pick a fresh direction with action='head' or switch goals!";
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

    /** Compass bearing from (x,z) to (tx,tz), e.g. "east (185m)". */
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
