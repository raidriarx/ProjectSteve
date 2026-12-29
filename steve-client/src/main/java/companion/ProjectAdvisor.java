package companion;

import java.util.*;

/** Soft recommendations only. The executor owns preconditions, interrupts and navigation. */
final class ProjectAdvisor {
    record Situation(ExperienceBook.Point here,long day,int hp,int food,int meals,int tier,int armor,
                     boolean shield,boolean night,int boredom,int social,boolean quiet,boolean addressed) {}
    record Step(String action,int score,String reason) {}
    private final ExperienceBook book;
    private final Situation s;
    private final List<String> allowed;
    private final Map<String,Step> options=new LinkedHashMap<>();
    private final List<String> cautions=new ArrayList<>();
    private final Map<String,Object> report=new LinkedHashMap<>();

    ProjectAdvisor(ExperienceBook book,Situation s,List<String> allowed) {
        this.book=book; this.s=s; this.allowed=allowed;
        if(s.tier>book.peakTier) book.progress.milestone("pick tier "+s.tier);
        if(s.armor>book.peakArmor) book.progress.milestone("armor "+s.armor);
        book.peakTier=Math.max(book.peakTier,s.tier);
        book.peakArmor=Math.max(book.peakArmor,s.armor);
        if(s.tier<book.peakTier || s.armor<book.peakArmor)
            report.put("previousBest",Map.of("pickTier",book.peakTier,"armor",book.peakArmor));
    }
    void offer(String action,int score,String why) {
        if(!allowed.contains(action)) return;
        var old=options.get(action);
        if(old==null || old.score<score) options.put(action,new Step(action,score,why));
    }
    void reuse(String item,ExperienceBook.Point known) {
        for(String verb:List.of("craft:","place:")) {
            String action=verb+item;
            if(!allowed.contains(action)) continue;
            cautions.add(action+" duplicates station at "+known.coords());
            options.put(action,new Step(action,-50,"reuse station"));
            if(known.equals(book.camps.get(s.here.dimension()))) offer("move:camp",71,"use existing "+item);
        }
    }
    void material(String id,int deficit,String next) {
        if(deficit<=0) return;
        String why="need "+deficit+" more "+id;
        offer("craft:"+id,80,why);
        offer("gather:"+id,78,why);
        if(next!=null) offer(next,79,why);
        for(var l:book.nearby(s.here)) {
            if(!l.type().equals("chest") || l.contents().getOrDefault(id,0)<=0) continue;
            report.putIfAbsent("checkStorage",id+" last seen at "+l.at().coords());
            if(s.here.distance(l.at())<=25) offer("store:withdraw",84,why+"; check cached supplies");
            break;
        }
    }
    void gear(String action,int newTier,int protection,boolean duplicate) {
        if(duplicate) {
            cautions.add(action+" duplicates usable gear");
            offer(action,-35,"conserve materials");
        } else if(newTier>s.tier) offer(action,92,"upgrade harvest tier "+s.tier+" to "+newTier);
        else if(protection>0) offer(action,Math.min(91,82+protection),"improve protection");
    }
    void upgrade(RecipePriorities.Need goal,String next) {
        var plan=new LinkedHashMap<String,Object>();
        plan.put("candidate",goal.output());
        if(goal.table()) plan.put("needsTable",true);
        if(!goal.deficits().isEmpty()) plan.put("missingForRoute",goal.deficits());
        else {
            plan.put("ingredientsInBag",goal.reserved());
            plan.put("method",goal.table()?"craft at table; no smelting required":"craft in inventory; no smelting required");
        }
        report.put("gear",plan);
        goal.reserved().entrySet().stream().max(Map.Entry.comparingByValue()).ifPresent(e->
            reserve(e.getKey(),e.getValue(),e.getValue()+goal.deficits().getOrDefault(e.getKey(),0),goal.output()));
        if(next!=null) offer(next,goal.tier()>s.tier?89:76,"toward "+goal.output());
        else if(goal.table() && goal.missing()==0) {
            offer("place:crafting_table",87,"workbench for "+goal.output());
            offer("craft:crafting_table",85,"workbench for "+goal.output());
        }
    }
    void reserve(String resource,int held,int cost,String goal) {
        if(cost<=0 || held<=0) return;
        report.put("reserve",Math.min(cost,held)+"/"+cost+" "+resource+" for "+goal);
    }
    Map<String,Object> plan(String friend,boolean ponder) {
        book.progress.describe(report,ponder);
        var repeat=book.progress.repetitive();
        if(s.tier<=1) {
            report.put("harvest",s.tier==0?"a wooden pick can collect stone":"can collect stone now; need tier 2 for iron");
            if(s.tier==1) offer("gather:stone",74,"stone for a stronger pick");
        }
        if(book.progress.attempts>=8 && !repeat.isEmpty()) offer("ponder",69,"reconsider repetitive work");
        var danger=book.danger(s.here,s.day);
        danger.ifPresent(r->report.put("risk",r.deaths()+" recent deaths near "+r.at().coords()));
        var bond=book.friends.get(friend);
        if(bond!=null && (ponder || s.addressed || allowed.contains("visit")))
            report.put(friend,Map.of("conversations",bond.conversations(),"games",bond.sharedGames(),"visits",bond.visits()));
        if(!book.phase.isEmpty() && (ponder || s.addressed || s.tier<book.peakTier))
            report.put("resume",book.phase.substring(0,Math.min(80,book.phase.length())));
        var camp=book.camps.get(s.here.dimension());
        if(camp!=null) report.put("baseTable",camp.coords());
        var landmarks=new LinkedHashMap<String,String>();
        for(var l:book.nearby(s.here)) {
            landmarks.putIfAbsent(l.type(),l.at().coords()+" day "+l.day());
            if(landmarks.size()>=(ponder?7:3)) break;
        }
        if(!landmarks.isEmpty()) report.put("lastSeen",landmarks);
        boolean vulnerable=s.hp<=9 || s.food<=8 || (s.night && s.armor<5);
        if(vulnerable) {
            offer("interact:bed",115,"skip dangerous night");
            offer("move:camp",103,"regroup");
            if(s.hp<=9) offer("mine:surface",100,"return to surface");
        }
        offer("move:land",120,"get onto dry ground");
        offer("continue",86,"finish current work");
        offer("build:work",81,"advance existing design");
        offer("smelt:collect",87,"collect finished materials");
        if(s.meals<2 || s.food<=12) {
            offer("farm:harvest",99,"replenish food");
            for(String a:allowed) if(a.startsWith("hunt:")) offer(a,s.food<=12?98:72,"low food reserve");
        }
        if(!vulnerable && !s.quiet && !s.addressed && s.social>=65) {
            offer("invite",bond!=null && bond.sharedGames()>0?77:59,"invite "+friend+" to play");
            offer("visit",55,"catch up with "+friend);
        }
        if(!vulnerable && s.boredom>=70) {
            offer("move:explore",56,"discover somewhere new");
            offer("inspect",58,"investigate something interesting");
        }
        var ranked=new ArrayList<Step>();
        for(String a:allowed) {
            int learned=book.experience(s.here,a,s.day);
            boolean safety=Set.of("mine:surface","move:land","move:camp","interact:bed","escape").contains(a);
            var step=options.getOrDefault(a,new Step(a,0,""));
            int score=step.score;
            if(!safety) {
                score+=book.interests.getOrDefault(a.split(":",2)[0],0);
                if(repeat.contains(a) && score<70 && (a.startsWith("craft:") || a.startsWith("gather:"))) {
                    score-=45; cautions.add(a+" repeated; check stock against project needs");
                }
                if(learned<=-2) { score-=95; cautions.add(a+" failed repeatedly here"); }
                if(a.equals("move:death_loot") && danger.isPresent() && vulnerable) {
                    score-=90; cautions.add("unsafe loot recovery");
                }
            }
            ranked.add(new Step(a,score,step.reason));
        }
        ranked.sort(Comparator.comparingInt(Step::score).reversed());
        for(int i=0;i<ranked.size();i++) allowed.set(i,ranked.get(i).action);
        var advice=ranked.stream().filter(t->t.score>10 && !t.reason.isEmpty())
            .limit(ponder?3:2).map(t->t.action+" ("+t.reason+")").toList();
        if(!advice.isEmpty()) report.put("options",advice);
        if(!cautions.isEmpty()) report.put("avoid",cautions.stream().distinct().limit(3).toList());
        if(ponder && !book.interests.isEmpty()) report.put("activityAffinity",Map.copyOf(book.interests));
        return report;
    }
}
