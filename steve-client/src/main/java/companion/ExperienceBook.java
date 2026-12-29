package companion;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Long-term observations. One file per player/world, coordinates scoped by dimension. */
final class ExperienceBook {
    private static final Gson JSON=new Gson();
    record Point(String dimension,int x,int y,int z) {
        long distance(Point p) {
            if(!dimension.equals(p.dimension)) return Long.MAX_VALUE;
            long dx=x-p.x,dy=y-p.y,dz=z-p.z;
            return dx*dx+dy*dy+dz*dz;
        }
        String cell(){return dimension+"/"+(x>>5)+"/"+(y>>5)+"/"+(z>>5);}
        String coords(){return x+","+y+","+z;}
    }
    record Landmark(String type,Point at,long day,Map<String,Integer> contents) {}
    record Lesson(String cell,String action,int balance,long day) {}
    record Danger(Point at,int deaths,long day) {}
    record Bond(int conversations,int sharedGames,int visits,long lastDay) {}
    final List<Landmark> places=new ArrayList<>();
    final List<Lesson> lessons=new ArrayList<>();
    final List<Danger> risks=new ArrayList<>();
    final Map<String,Bond> friends=new LinkedHashMap<>();
    final Map<String,Integer> interests=new LinkedHashMap<>();
    final ProjectProgress progress=new ProjectProgress();
    int peakTier,peakArmor;
    String project="",phase="";
    long sinceDay;
    transient boolean readOnly;

    static ExperienceBook load(Path file) {
        if(Files.notExists(file)) return new ExperienceBook();
        try {
            var book=JSON.fromJson(Files.readString(file),ExperienceBook.class);
            if(book!=null && book.places!=null && book.lessons!=null && book.friends!=null &&
                book.risks!=null && book.interests!=null) return book;
        } catch(IOException | RuntimeException ex) {
            System.err.println("Steve experience read failed: "+ex);
        }
        // Preserve a damaged history for diagnosis.
        var blank=new ExperienceBook();
        blank.readOnly=true;
        return blank;
    }
    void save(Path file) {
        if(readOnly) return;
        try {
            Files.createDirectories(file.getParent());
            Path tmp=file.resolveSibling(file.getFileName()+".tmp");
            Files.writeString(tmp,JSON.toJson(this));
            try { Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch(AtomicMoveNotSupportedException e) { Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING); }
        } catch(IOException e) {System.err.println("Steve experience write failed: "+e);}
    }

    void see(String type,Point at,long day,Map<String,Integer> contents) {
        var previous=places.stream().filter(l->l.at.equals(at)&&l.type.equals(type)).findFirst();
        places.removeIf(l->l.at.equals(at) && l.type.equals(type));
        // An unopened container is unknown. Never manufacture a new inventory snapshot.
        var stock=contents!=null ? Map.copyOf(contents) : previous.map(Landmark::contents).orElse(Map.of());
        places.addFirst(new Landmark(type,at,day,stock));
        if(places.size()>96) places.removeLast();
    }
    List<Landmark> nearby(Point here) {
        return places.stream().filter(l->here.dimension.equals(l.at.dimension))
            .sorted(Comparator.comparingLong(l->here.distance(l.at))).toList();
    }
    void death(Point here,long day) {
        var prior=risks.stream().filter(r->r.at.distance(here)<=24*24).findFirst();
        prior.ifPresent(risks::remove);
        risks.addFirst(new Danger(here,1+prior.filter(r->day-r.day<=7).map(Danger::deaths).orElse(0),day));
        if(risks.size()>24) risks.removeLast();
    }
    Optional<Danger> danger(Point here,long day) {
        return risks.stream().filter(r->day>=r.day && day-r.day<=7 && here.distance(r.at)<=48*48)
            .max(Comparator.comparingInt(Danger::deaths));
    }
    int experience(Point here,String action,long day) {
        return lessons.stream().filter(l->l.cell.equals(here.cell()) && l.action.equals(action)
            && day>=l.day && day-l.day<=3).mapToInt(Lesson::balance).findFirst().orElse(0);
    }
    void result(Point here,String action,boolean ok,long day) {
        if(action==null || action.isBlank() || action.equals("rest") || action.equals("continue")) return;
        progress.finished(action);
        int score=experience(here,action,day);
        lessons.removeIf(l->l.cell.equals(here.cell()) && l.action.equals(action));
        lessons.addFirst(new Lesson(here.cell(),action,ok?Math.min(3,Math.max(0,score)+1):
            Math.max(-4,Math.min(0,score)-1),day));
        if(lessons.size()>128) lessons.removeLast();
        String domain=action.split(":",2)[0];
        if(Set.of("build","farm","breed","mine","hunt","move").contains(domain))
            interests.compute(domain,(k,v)->Math.clamp((v==null?0:v)+(ok?1:-1),-6,6));
    }
    void social(String name,String event,long day) {
        Bond b=friends.getOrDefault(name,new Bond(0,0,0,day));
        friends.put(name,new Bond(b.conversations+("chat".equals(event)?1:0),
            b.sharedGames+("game".equals(event)?1:0),b.visits+("visit".equals(event)?1:0),day));
    }
    void track(String title,String step,long day) {
        if(!Objects.equals(project,title) || !Objects.equals(phase,step)) {
            project=title; phase=step; sinceDay=day;
        }
    }
}
