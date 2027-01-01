package companion;

import java.util.*;

/** A furnace screen establishes an outstanding batch. Travel failures only defer a visit. */
final class FurnaceBatches {
    private final Map<String,Integer> deadlines=new HashMap<>();

    // The bounded station list is a convenience cache. Own pending smelts survive eviction.
    static List<String> pendingPositions(Properties memory,String batchKey) {
        String prefix=batchKey+".";
        return memory.stringPropertyNames().stream()
            .filter(k->k.startsWith(prefix) && "pending".equals(memory.getProperty(k)))
            .map(k->k.substring(prefix.length())).filter(pos->AStar.Cell.parse(pos)!=null)
            .sorted().toList();
    }

    // Use elapsed world ticks so a sleep or reconnect cannot reset a bad route.
    static void failedRoute(Properties memory,String key,long now) {
        long retry=retryAt(memory,key);
        if(now<retry) return;
        int strikes=1;
        if(retry>0 && now-retry<24000) {
            try { strikes=Math.min(4,1+Integer.parseInt(memory.getProperty(key).split(",")[0])); }
            catch(RuntimeException ignored) {}
        }
        long delay=switch(strikes) { case 1->1800; case 2->6000; case 3->12000; default->24000; };
        memory.setProperty(key,strikes+","+(now+delay));
    }
    static long retryAt(Properties memory,String key) {
        String value=memory.getProperty(key);
        if(value==null) return 0;
        try {return Long.parseLong(value.split(",")[1]);}
        catch(RuntimeException invalid) {return 0;}
    }
    static boolean seekAlternative(Properties memory,String key,long now) {
        return now<retryAt(memory,key) && !memory.getProperty(key,"").startsWith("1,");
    }

    int ready(Properties memory,String key) {
        // Tick counts restart on reconnect. Recheck the real screen before crediting any output.
        return deadlines.getOrDefault(key,memory.containsKey(key)?1:0);
    }

    void observed(Properties memory,String key,int deadline) {
        if(deadline>0) {
            memory.setProperty(key,"pending");
            deadlines.put(key,deadline);
        } else {
            memory.remove(key);
            deadlines.remove(key);
        }
    }

    void defer(Properties memory,String key,int retry) {
        if(ready(memory,key)>0) deadlines.put(key,retry);
    }
}
