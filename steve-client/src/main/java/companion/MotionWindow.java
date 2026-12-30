package companion;

import java.util.*;

/** Small rolling window of actual displacement, independent of route length and camera motion. */
final class MotionWindow {
    private record Sample(int sec,double x,double y,double z,boolean moving,boolean collision,String action) {}
    private final Deque<Sample> recent=new ArrayDeque<>();
    boolean stuck;
    void clear(){ recent.clear(); stuck=false; }
    Map<String,Object> sample(int sec,double x,double y,double z,boolean moving,boolean collision,String action){
        if(!recent.isEmpty() && (sec<=recent.getLast().sec || sec-recent.getLast().sec>2)) clear();
        recent.addLast(new Sample(sec,x,y,z,moving,collision,action));
        while(recent.size()>8) recent.removeFirst();
        int attempts=0,contacts=0;
        double max=0;
        var actions=new LinkedHashSet<String>();
        for(var s:recent){
            if(s.moving) attempts++;
            if(s.collision) contacts++;
            max=Math.max(max,Math.hypot(s.x-x,s.z-z));
            actions.add(s.action);
        }
        stuck=attempts>=4 && max<0.9 && Math.abs(y-recent.getFirst().y)<1.2;
        return Map.of("seconds",sec-recent.getFirst().sec,"actions",List.copyOf(actions),
            "travelAttempts",attempts,"collisionSamples",contacts,"horizontalRange",Math.round(max*10)/10.0,
            "status",stuck?"blocked: change route or approach":moving?"navigating":"stationary");
    }

    static boolean followCommitment(String action,boolean night,boolean blocked,String outcome){
        if(blocked || action.isEmpty() || outcome.contains(" -> FAIL")) return false;
        if(action.equals("move:bed") || action.equals("move:camp")) return night;
        return !night && Set.of("move:farm","move:furnace","move:explore","move:north","move:south",
            "move:west","move:east","move:land").contains(action);
    }

    static boolean routine(String action,boolean night,boolean blocked){
        if(action.equals("interact:bed")) return night;
        if(night || blocked) return false;
        return switch(action){
            case "craft:bread","craft:planks","smelt:collect","farm:harvest","farm:plant",
                "farm:grow","gather:logs","gather:stone" -> true;
            default -> false;
        };
    }
}
