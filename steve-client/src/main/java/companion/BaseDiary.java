package companion;

import java.util.*;
import companion.ExperienceBook.Point;

/** Permanent personal geography, independent of the working camp and block cache. */
final class BaseDiary {
    static final class Base {
        Point at;
        String origin;
        long founded,visited;
        int daysHere;
        Base(Point at,String origin,long day) {
            this.at=at;
            this.origin=origin;
            founded=visited=day;
            daysHere=1;
        }
    }
    final List<Base> sites=new ArrayList<>();

    Point departure;
    String purpose="";
    boolean leftBase;
    void leave(Point here,String goal) {
        if(departure!=null && departure.dimension().equals(here.dimension())) return;
        departure=nearest(here);
        leftBase=false;
        purpose=goal==null?"":goal;
    }
    Point nearest(Point here) {
        return sites.stream().map(b->b.at).filter(at->at.dimension().equals(here.dimension()))
            .min(Comparator.comparingLong(here::distance)).orElse(null);
    }
    void observe(ExperienceBook book,Point here,long day) {
        if(departure!=null && departure.dimension().equals(here.dimension())) {
            if(here.distance(departure)>36*36) leftBase=true;
            if(leftBase && here.distance(departure)<=24*24) {departure=null; purpose=""; leftBase=false;}
        }
        for(var l:book.places) {
            if(!here.dimension().equals(l.at().dimension())) continue;
            boolean house="home".equals(l.type());
            boolean field="farm".equals(l.type()) && l.contents()!=null && l.contents().getOrDefault("crops",0)>=4;
            if(!house && !field) continue;
            if(sites.stream().noneMatch(b->b.at.distance(l.at())<=48*48))
                sites.add(new Base(l.at(),house?"home":"farm",l.day()));
        }
        for(Base b:sites) if(here.distance(b.at)<=24*24 && day>b.visited) {
            b.visited=day;
            b.daysHere++;
        }
    }

    // Stable indices keep an old model answer bound to the same destination.
    Base resolve(String target,Point here) {
        if(!target.startsWith("base_")) return null;
        try {
            int i=Integer.parseInt(target.substring(5))-1;
            if(i>=0 && i<sites.size() && sites.get(i).at.dimension().equals(here.dimension())) return sites.get(i);
        } catch(NumberFormatException ignored) {}
        return null;
    }

    List<String> returns(Point here,long day,ExperienceBook book) {
        var candidates=sites.stream().filter(b->b.at.dimension().equals(here.dimension()) && here.distance(b.at)>36*36).toList();
        var options=new LinkedHashSet<String>();
        candidates.stream().filter(b->b.at.equals(departure)).findFirst().ifPresent(b->options.add(action(b)));
        candidates.stream().min(Comparator.comparingLong(b->here.distance(b.at))).ifPresent(b->options.add(action(b)));
        candidates.stream().max(Comparator.comparingLong(b->day-b.visited+Math.min(8,b.daysHere))).ifPresent(b->options.add(action(b)));
        candidates.stream().filter(b->!stock(book,b).isEmpty()).min(Comparator.comparingLong(b->here.distance(b.at)))
            .ifPresent(b->options.add(action(b)));
        return List.copyOf(options);
    }

    private String action(Base b) {return "move:base_"+(sites.indexOf(b)+1);}
    private Map<String,Integer> stock(ExperienceBook book,Base base) {
        var result=new LinkedHashMap<String,Integer>();
        for(var l:book.places) if(l.type().equals("chest") && l.at().distance(base.at)<=40*40 && l.contents()!=null)
            l.contents().forEach((item,n)->{if(n>0 && result.size()<6) result.merge(item,n,Integer::sum);});
        return result;
    }

    List<String> recall(ExperienceBook book,Point here,long day,List<String> allowed) {
        var notes=new ArrayList<String>();
        for(Base b:sites) {
            if(!b.at.dimension().equals(here.dimension())) continue;
            boolean nearby=here.distance(b.at)<=36*36;
            if(!nearby && !allowed.contains(action(b))) continue;
            var known=stock(book,b);
            notes.add((nearby?"Here":action(b))+" "+b.origin+" at "+b.at.coords()+" (~"+Math.round(Math.sqrt(here.distance(b.at)))+
                "m), first recorded day "+b.founded+", visited on "+b.daysHere+" days, last visit "+Math.max(0,day-b.visited)+
                " days ago"+(known.isEmpty()?"":", last seen chest items "+known));
        }
        return notes;
    }

    void advise(ProjectAdvisor advisor,ExperienceBook book,ProjectAdvisor.Situation s,List<String> allowed,
                int budget,Map<String,Integer> bag,boolean growing,boolean ripe) {
        if(s.addressed()) return;
        if(!ripe && !s.night() && s.boredom()>=45)
            advisor.offer("move:range",Math.min(85,45+s.boredom()/2),
                growing?"take a provisioned trip if crops can wait":"scout new terrain while provisioned");
        for(String action:allowed) if(action.startsWith("move:base_")) {
            Base b=resolve(action.substring(5),s.here());
            if(b==null) continue;
            long d=s.here().distance(b.at);
            if(b.at.equals(departure) && d>=(long)Math.max(36,budget-80)*Math.max(36,budget-80))
                advisor.offer(action,96,"turn back while daylight or supplies still cover the return trip");
            if(!s.night() && s.meals()>=2 && s.day()-b.visited>=2 && s.boredom()>=40)
                advisor.offer(action,Math.min(76,45+b.daysHere*3),"revisit a familiar place from day "+b.founded);
            for(String item:stock(book,b).keySet()) {
                if((item.equals("torch") && bag.getOrDefault(item,0)<8) ||
                   (item.endsWith("_pickaxe") && s.tier()<2 && bag.getOrDefault(item,0)==0)) {
                    advisor.offer(action,82,"check remembered "+item+" stock before crafting replacements");
                    break;
                }
            }
        }
    }

    static int range(int nutrition,int daylight,int hp,int food) {
        if(hp<16 || food<15 || nutrition<18 || daylight<2400) return 0;
        // Remaining daylight in ticks and carried food both constrain outbound travel.
        return Math.min(1200,Math.min(nutrition*20,(daylight-600)/6));
    }
}
