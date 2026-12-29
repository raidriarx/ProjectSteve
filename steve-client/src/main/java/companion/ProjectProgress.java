package companion;

import java.util.*;

/** Tracks completed work independently of how often the LLM renames its goal. */
final class ProjectProgress {
    final List<String> recent=new ArrayList<>();
    final List<String> achievements=new ArrayList<>();
    final Map<String,Integer> bestBuild=new LinkedHashMap<>();
    final Map<String,String> verifiedBuilds=new LinkedHashMap<>();
    int attempts;
    String lastSite="";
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
