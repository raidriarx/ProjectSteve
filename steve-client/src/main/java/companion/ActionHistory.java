package companion;

import java.util.*;

/** One observation per executed action. Only measured changes survive the prompt that proposed it. */
final class ActionHistory {
    record Snapshot(ExperienceBook.Point here,Map<String,Integer> bag,int hp,int food) {}
    record Episode(String action,long day,String dimension,boolean succeeded,String changes) {}
    private final List<Episode> episodes=new ArrayList<>();
    private transient String running;
    private transient Snapshot start;

    void begin(String key,Snapshot snapshot) {
        running=key;
        start=snapshot;
    }
    void interrupt() {running=null;start=null;}

    void finish(String key,Snapshot end,boolean success,long day) {
        Snapshot before=start;
        boolean matching=before!=null && Objects.equals(running,key);
        interrupt();
        if(!matching || !before.here.dimension().equals(end.here.dimension())) return;
        var changes=new ArrayList<String>();
        if(before.here.y()!=end.here.y()) changes.add("Y "+before.here.y()+" to "+end.here.y());
        long dx=end.here.x()-before.here.x(),dz=end.here.z()-before.here.z();
        long moved=Math.round(Math.hypot(dx,dz));
        if(moved>3) changes.add("moved "+moved+"m horizontally");
        if(end.hp<before.hp) changes.add("HP "+before.hp+" to "+end.hp);
        if(end.food>before.food) changes.add("food "+before.food+" to "+end.food);
        var delta=new TreeMap<String,Integer>();
        delta.putAll(end.bag);
        before.bag.forEach((id,n)->delta.merge(id,-n,Integer::sum));
        delta.entrySet().stream().filter(e->e.getValue()!=0)
            .sorted(Comparator.<Map.Entry<String,Integer>>comparingInt(e->-e.getValue()))
            .limit(3).forEach(e->changes.add((e.getValue()>0?"+":"")+e.getValue()+" "+e.getKey()));
        String text=changes.isEmpty()?"no measured travel or item change":String.join(", ",changes);
        episodes.addFirst(new Episode(key,day,end.here.dimension(),success,text));
        if(episodes.size()>64) episodes.removeLast();
    }

    // Previous builds called partial paths successful. A stationary replay cannot be a useful trip.
    boolean stalledTravel(String key,String dimension,long day) {
        int stalls=0;
        for(var e:episodes.stream().limit(6).toList()) {
            if(e.day>day || e.day<day-1 || !dimension.equals(e.dimension)) break;
            if(!key.equals(e.action)) {
                if(e.succeeded && !e.changes.equals("no measured travel or item change")) break;
                continue;
            }
            if(e.succeeded && !e.changes.equals("no measured travel or item change")) break;
            if(++stalls>=3) return true;
        }
        return false;
    }
    Map<String,String> recall(String dimension,List<String> allowed,boolean ponder) {
        var result=new LinkedHashMap<String,String>();
        for(var e:episodes) {
            if(!e.dimension.equals(dimension) || (!ponder && !allowed.contains(e.action))) continue;
            if(e.action.equals("rest") || e.action.equals("ponder")) continue;
            result.putIfAbsent(e.action,(e.succeeded?"done: ":"failed: ")+e.changes);
            if(result.size()>=(ponder?5:2)) break;
        }
        return result;
    }
    static Map<String,String> meanings(List<String> choices) {
        var out=new LinkedHashMap<String,String>();
        if(choices.contains("mine:descend")) out.put("mine:descend","dig stairs deeper underground");
        if(choices.contains("mine:branch")) out.put("mine:branch","tunnel horizontally underground");
        if(choices.contains("mine:surface")) out.put("mine:surface","climb back to open ground");
        if(choices.contains("build:scout")) out.put("build:scout","choose a suitable building site");
        if(choices.contains("build:work")) out.put("build:work","clear and place blueprint blocks");
        return out;
    }
}
