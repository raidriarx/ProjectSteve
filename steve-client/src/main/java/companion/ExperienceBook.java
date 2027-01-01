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
    // Moving animals are observations, never durable landmarks. Expire on game ticks,
    // including after reconnects, independently of sleep and day/night time changes.
    record Survey(Point at,long tick,boolean visited) {}
    final List<Survey> surveys=new ArrayList<>();
    void surveyed(Point at,long tick) {
        recordSurvey(at,tick,true);
    }
    void recordSurvey(Point at,long tick,boolean visited) {
        surveys.removeIf(v->at.distance(v.at)<=8*8 && (visited || !v.visited));
        surveys.addFirst(new Survey(at,tick,visited));
        if(surveys.size()>48) surveys.removeLast();
    }
    String coverage(Point origin,long tick) {
        if(origin==null) return "";
        var points=surveys.stream().filter(v->v.visited && tick>=v.tick && tick-v.tick<=6000 &&
            v.at.dimension.equals(origin.dimension)).toList();
        if(points.isEmpty()) return "";
        var ranges=new TreeMap<String,Integer>();
        for(var v:points) {
            int dx=v.at.x-origin.x,dz=v.at.z-origin.z;
            int distance=(int)Math.hypot(dx,dz);
            if(distance<12) continue;
            String heading=Math.abs(dx)>Math.abs(dz)?(dx>0?"east":"west"):(dz>0?"south":"north");
            ranges.merge(heading,distance,Math::max);
        }
        return "Recent observed surface positions from "+origin.coords()+" (max horizontal blocks): "+
            (ranges.isEmpty()?"within 12 blocks":ranges.toString())+". Unvisited areas remain unknown.";
    }
    Point nextSurvey(Point here,List<Point> candidates,long tick,long day) {
        Point camp=camps.get(here.dimension);
        long best=Long.MIN_VALUE;
        Point choice=null;
        for(Point p:candidates) {
            if(p.distance(here)>68*68) continue;
            long novelty=surveys.stream().filter(v->tick>=v.tick && tick-v.tick<=(v.visited?6000:900))
                .mapToLong(v->v.at.distance(p)).min().orElse(900);
            long value=Math.min(900,novelty)-12L*Math.abs(here.y-p.y);
            if(camp!=null && camp.dimension.equals(here.dimension))
                value-=Math.max(0,p.distance(camp)-192*192);
            for(var risk:risks) if(day>=risk.day && day-risk.day<=3 && risk.at.distance(p)<20*20)
                value-=500L*risk.deaths;
            if(value>best) { best=value; choice=p; }
        }
        return choice;
    }
    record Sighting(String species,Point at,long tick) {}
    final List<Sighting> gameTracks=new ArrayList<>();
    void observeGame(Point here,long tick,Collection<Sighting> seen) {
        gameTracks.removeIf(old->old.at.dimension.equals(here.dimension) &&
            (old.tick>tick || tick-old.tick>6000 || here.distance(old.at)<=12*12));
        for(var animal:seen) {
            if(animal.tick!=tick || animal.at.distance(here)>48*48) continue;
            gameTracks.removeIf(old->animal.species.equals(old.species) && animal.at.distance(old.at)<=20*20);
            gameTracks.addFirst(animal);
            if(gameTracks.size()>24) gameTracks.removeLast();
        }
    }
    Sighting foodTrail(Point here,long tick,long day) {
        return gameTracks.stream().filter(a->a.tick<=tick && tick-a.tick<=6000 &&
                here.distance(a.at)<=128*128 && Math.abs(here.y-a.at.y)<=14)
            .min(Comparator.comparingLong(a->here.distance(a.at)+(tick-a.tick)
                + risks.stream().filter(r->r.at.distance(a.at)<=16*16 && day>=r.day && day-r.day<=3)
                    .mapToLong(r->r.deaths*1600L).sum())).orElse(null);
    }
    record Lesson(String cell,String action,int balance,long day) {}
    record Danger(Point at,int deaths,long day) {}
    record Bond(int conversations,int sharedGames,int visits,long lastDay) {}
    final List<Landmark> places=new ArrayList<>();
    final List<Lesson> lessons=new ArrayList<>();
    final List<Danger> risks=new ArrayList<>();
    // Durable knowledge is separate from short-lived, location-specific success/failure scores.
    record Craft(long day, String cell) {}
    final Map<String,Craft> crafts=new LinkedHashMap<>();
    final Set<Point> unstable=new LinkedHashSet<>();
    final BaseDiary bases=new BaseDiary();
    final Map<String,Point> camps=new LinkedHashMap<>();
    // Landmarks guide travel. Only a witnessed interaction grants permission to tend a tile.
    Map<String,String> tendedTiles=new LinkedHashMap<>();
    static String tileKey(String server,Point soil) {
        return server+"|"+soil.dimension()+"|"+soil.x()+","+soil.y()+","+soil.z();
    }
    boolean tends(String server,Point soil,String crop) {
        if(server==null || server.isBlank() || tendedTiles==null) return false;
        String recorded=tendedTiles.get(tileKey(server,soil));
        return recorded!=null && (crop==null || recorded.equals(crop));
    }
    Map<String,Point> mainFarms=new LinkedHashMap<>();
    record Encounter(String friend,String activity,long day,Point at,String biome) {}
    final List<Encounter> encounters=new ArrayList<>();
    /** Bounded rolling episode summary generated strictly from observed actions/outcomes during Ponder (separate from live facts!). */
    record EpisodeSummary(long day,String phase,String dimension,String area,String summary,List<String> tags) {}
    List<EpisodeSummary> episodeSummaries=new ArrayList<>();

    void recordEpisodeSummary(long day,String phase,String dimension,String area,String summary,Collection<String> tags) {
        if(summary==null || summary.isBlank()) return;
        if(episodeSummaries==null) episodeSummaries=new ArrayList<>();
        String clean=summary.strip();
        if(clean.length()>220) clean=clean.substring(0,220);
        if(!episodeSummaries.isEmpty()) {
            var last=episodeSummaries.getFirst();
            if(last.day==day && Objects.equals(last.phase,phase) && last.summary.equals(clean)) return;
        }
        var cleanTags=tags==null?List.<String>of():tags.stream().filter(t->t!=null && !t.isBlank())
            .map(t->t.toLowerCase(Locale.ROOT)).distinct().limit(8).toList();
        episodeSummaries.addFirst(new EpisodeSummary(day,phase==null?"day":phase,
            dimension==null?"minecraft:overworld":dimension,area==null?"":area,clean,cleanTags));
        while(episodeSummaries.size()>12) episodeSummaries.removeLast();
    }

    /** Ranks known farm landmarks by maturity, crop clustering, observed age, ripening likelihood over elapsed days, irrigation, and proximity. */
    Landmark bestFarm(Point here,Point camp) {
        return bestFarm(here,camp,-1);
    }

    Landmark bestFarm(Point here,Point camp,long currentDay) {
        if(here==null) return null;
        Landmark best=null;
        double bestScore=Double.NEGATIVE_INFINITY;
        for(var l:places) {
            if(!"farm".equals(l.type) || !here.dimension.equals(l.at.dimension)) continue;
            var stats=l.contents!=null?l.contents:Map.<String,Integer>of();
            int connected=stats.getOrDefault("connected",stats.getOrDefault("crops",0));
            int crops=stats.getOrDefault("crops",0);
            int mature=stats.getOrDefault("mature",0);
            int maxAge=stats.getOrDefault("maxAge",0);
            int irrigated=stats.getOrDefault("irrigated",0);
            long elapsed=(currentDay>=0 && currentDay>l.day)?(currentDay-l.day):0;
            // Growing crops left ticking across >=1 day are likely ripening/mature -> boost return priority!
            double ripeningBonus=(crops>0 && mature==0 && elapsed>0)?Math.min(elapsed,4)*(maxAge>=3?22.0:12.0):0.0;
            double distHere=Math.sqrt(here.distance(l.at));
            double distCamp=(camp!=null && here.dimension.equals(camp.dimension))?Math.sqrt(camp.distance(l.at)):distHere;
            double score=mature*120.0 + connected*38.0 + crops*12.0 + maxAge*10.0 + ripeningBonus + Math.min(irrigated,18)*5.0 - distCamp*0.05 - distHere*0.03;
            if(score>bestScore) { bestScore=score; best=l; }
        }
        return best;
    }

    /** Persists ONE chosen main field per dimension so Alden resumes the SAME field across sleep, combat, hunger & restart! */
    Landmark selectOrKeepMainFarm(Point here,Point camp,long currentDay) {
        if(here==null) return null;
        if(mainFarms==null) mainFarms=new LinkedHashMap<>();
        Point saved=mainFarms.get(here.dimension);
        if(saved!=null && !unstable.contains(saved)) {
            Landmark kept=places.stream()
                .filter(l->"farm".equals(l.type) && here.dimension.equals(l.at.dimension) && l.at.distance(saved)<=18*18)
                .findFirst().orElse(null);
            if(kept!=null) {
                mainFarms.put(here.dimension,kept.at);
                return kept;
            }
        }
        Landmark chosen=bestFarm(here,camp,currentDay);
        if(chosen!=null) mainFarms.put(here.dimension,chosen.at);
        return chosen;
    }

    /** Recalls top relevant past observed episode summaries for Fast (<=2) or Ponder (<=4). Never overrides live facts. */
    List<String> recallEpisodes(String dimension,String phase,String project,String activeObjective,
                                String pausedProject,List<String> allowed,boolean ponder) {
        if(episodeSummaries==null || episodeSummaries.isEmpty()) return List.of();
        var queryTokens=new HashSet<String>();
        for(String src:List.of(Objects.toString(phase,""),Objects.toString(project,""),
            Objects.toString(activeObjective,""),Objects.toString(pausedProject,""))) {
            for(String tok:src.toLowerCase(Locale.ROOT).split("[^a-z0-9_]+"))
                if(tok.length()>=3) queryTokens.add(tok);
        }
        if(allowed!=null) {
            for(String a:allowed) {
                int idx=a.indexOf(':');
                queryTokens.add(idx>0?a.substring(0,idx):a);
                if(idx>0) queryTokens.add(a.substring(idx+1));
            }
        }
        record Scored(EpisodeSummary e,int score,int index) {}
        var scored=new ArrayList<Scored>();
        for(int i=0;i<episodeSummaries.size();i++) {
            var e=episodeSummaries.get(i);
            int sc=Math.max(0,12-i); // mild recency tie-breaker
            if(Objects.equals(dimension,e.dimension)) sc+=8;
            if(Objects.equals(phase,e.phase)) sc+=4;
            if(e.tags!=null) {
                for(String t:e.tags) if(queryTokens.contains(t)) sc+=10;
            }
            String low=e.summary.toLowerCase(Locale.ROOT);
            for(String q:queryTokens) if(low.contains(q)) sc+=3;
            scored.add(new Scored(e,sc,i));
        }
        scored.sort((a,b)->b.score!=a.score?Integer.compare(b.score,a.score):Integer.compare(a.index,b.index));
        return scored.stream().limit(ponder?4:2)
            .map(s->"[past day "+s.e.day+" "+s.e.phase+"] "+s.e.summary).toList();
    }
    void encounter(String friend,String activity,long day,Point at,String biome) {
        if(encounters.stream().anyMatch(e->e.friend.equals(friend) && e.activity.equals(activity) &&
            e.day==day && e.at.distance(at)<32*32)) return;
        encounters.addFirst(new Encounter(friend,activity,day,at,biome));
        if(encounters.size()>16) encounters.removeLast();
    }
    void socialRecall(Map<String,Object> report,String friend,boolean visible,boolean reflect) {
        var recent=encounters.stream().filter(e->e.friend.equals(friend)).limit(reflect?3:1)
            .map(e->"Day "+e.day+" in "+e.biome+" ("+e.at.dimension+" "+e.at.coords()+"): "+e.activity).toList();
        if(!recent.isEmpty()) report.put("encountersWith_"+friend,recent);
        else if(!friends.containsKey(friend)) report.put("socialHistory","No recorded contact with "+friend+" in this world yet.");
        report.put("friendVisibleWithin12",visible);
    }
    final Map<String,Bond> friends=new LinkedHashMap<>();
    final Map<String,Integer> interests=new LinkedHashMap<>();
    Map<String,Set<String>> mobDrops=new LinkedHashMap<>();
    final ActionHistory history=new ActionHistory();
    final ProjectProgress progress=new ProjectProgress();

    record MobTrait(boolean canBreach,double maxDamage,int encounters,long lastDay) {}
    Map<String,MobTrait> mobTraits=new LinkedHashMap<>();

    /**
     * Universal wake-up rule for temporarily ignored melee mobs behind barriers:
     * wakes immediately on any player damage (modded AoE/teleporter), closing >= 2m,
     * climbing up to player's Y level, or entering <= 4m danger range.
     */
    static boolean shouldWakeFromIgnore(double currentDist,double currentY,double ignoredDist,
                                        double ignoredY,double playerY,boolean recentlyHurt) {
        if(recentlyHurt) return true;
        if(currentDist<=4.0) return true;
        if(ignoredDist-currentDist>=2.0) return true;
        return ignoredY<playerY-1.5 && currentY>=playerY-0.8 && currentDist<=12.0;
    }

    boolean noteMobTrait(String entityId,boolean breached,double hitDamage,long day) {
        if(entityId==null || entityId.isBlank()) return false;
        if(mobTraits==null) mobTraits=new LinkedHashMap<>();
        String key=entityId.toLowerCase(Locale.ROOT);
        var prev=mobTraits.get(key);
        boolean newlyBreached=breached && (prev==null || !prev.canBreach);
        double maxDmg=prev==null?hitDamage:Math.max(prev.maxDamage,hitDamage);
        int count=prev==null?1:Math.min(999,prev.encounters+1);
        mobTraits.remove(key);
        mobTraits.put(key,new MobTrait(breached || (prev!=null && prev.canBreach),maxDmg,count,day));
        while(mobTraits.size()>32) {
            var it=mobTraits.keySet().iterator();
            if(it.hasNext()) { it.next(); it.remove(); } else break;
        }
        return newlyBreached;
    }

    boolean mobCanBreach(String entityId) {
        if(entityId==null || mobTraits==null) return false;
        var t=mobTraits.get(entityId.toLowerCase(Locale.ROOT));
        return t!=null && t.canBreach;
    }

    boolean mobHitsHard(String entityId) {
        if(entityId==null || mobTraits==null) return false;
        var t=mobTraits.get(entityId.toLowerCase(Locale.ROOT));
        return t!=null && t.maxDamage>=5.0;
    }

    List<String> dangerousMobNotes() {
        if(mobTraits==null || mobTraits.isEmpty()) return List.of();
        var out=new ArrayList<String>();
        for(var e:mobTraits.entrySet()) {
            var t=e.getValue();
            if(!t.canBreach && t.maxDamage<5.0) continue;
            String shortName=e.getKey().contains(":")?e.getKey().substring(e.getKey().indexOf(':')+1):e.getKey();
            var traits=new ArrayList<String>();
            if(t.canBreach) traits.add("breaches barriers");
            if(t.maxDamage>=5.0) traits.add("heavy hitter ("+String.format(Locale.ROOT,"%.0f",t.maxDamage)+" dmg)");
            out.add(shortName+": "+String.join(", ",traits));
            if(out.size()>=6) break;
        }
        return out;
    }

    void recordMobDrop(String species,String item) {
        if(species==null || species.isBlank() || item==null || item.isBlank()) return;
        if(mobDrops==null) mobDrops=new LinkedHashMap<>();
        var set=mobDrops.computeIfAbsent(species.toLowerCase(Locale.ROOT),k->new LinkedHashSet<>());
        if(set.size()<16) set.add(item);
    }
    int peakTier,peakArmor,totalDeaths;
    String project="",phase="";
    long sinceDay;
    transient boolean readOnly;

    static ExperienceBook load(Path file) {
        if(Files.notExists(file)) return new ExperienceBook();
        try {
            var book=JSON.fromJson(Files.readString(file),ExperienceBook.class);
            if(book!=null && book.places!=null && book.lessons!=null && book.friends!=null &&
                book.risks!=null && book.interests!=null && book.crafts!=null) {
                if(book.mobDrops==null) book.mobDrops=new LinkedHashMap<>();
                if(book.mobTraits==null) book.mobTraits=new LinkedHashMap<>();
                if(book.episodeSummaries==null) book.episodeSummaries=new ArrayList<>();
                if(book.tendedTiles==null) book.tendedTiles=new LinkedHashMap<>();
                if(book.mainFarms==null) book.mainFarms=new LinkedHashMap<>();
                // Migrate positive executor outcomes from pre-history worlds. Never import LLM text.
                for(var lesson:book.lessons.reversed()) {
                    if(lesson.balance>0) book.recordCraft(lesson.action,lesson.cell,lesson.day);
                }
                return book;
            }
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
        // Consolidate nearby farm/pasture tiles (within 16 blocks) into a single patch landmark instead of scattering duplicate points!
        boolean clusterType="farm".equals(type) || "pasture".equals(type);
        var previous=clusterType
            ? places.stream().filter(l->type.equals(l.type) && l.at.dimension.equals(at.dimension) && l.at.distance(at)<=16*16).findFirst()
            : places.stream().filter(l->l.at.equals(at)&&l.type.equals(type)).findFirst();
        if(clusterType) {
            places.removeIf(l->type.equals(l.type) && l.at.dimension.equals(at.dimension) && l.at.distance(at)<=16*16);
        } else {
            places.removeIf(l->l.at.equals(at) && l.type.equals(type));
        }
        // An unopened container is unknown. Never manufacture a new inventory snapshot.
        var stock=contents!=null ? Map.copyOf(contents) : previous.map(Landmark::contents).orElse(Map.of());
        // Re-observing an edge plant updates the patch, not its geographic anchor.
        Point anchor="farm".equals(type) && previous.isPresent()?previous.get().at:at;
        places.addFirst(new Landmark(type,anchor,day,stock));
        if(places.size()>96) {
            // Preserve durable home, bed, farm & pasture landmarks when evicting oldest field stations.
            int evict=places.size()-1;
            for(int i=places.size()-1;i>=0;i--) {
                String t=places.get(i).type();
                if(!"bed".equals(t) && !"home".equals(t) && !"farm".equals(t) && !"pasture".equals(t)) { evict=i; break; }
            }
            unstable.remove(places.remove(evict).at);
        }
    }
    List<Landmark> nearby(Point here) {
        return places.stream().filter(l->here.dimension.equals(l.at.dimension) && !unstable.contains(l.at))
            .sorted(Comparator.comparingLong(l->here.distance(l.at))).toList();
    }
    // A field workbench must not silently move camp. Promote a new one only at the chosen site.
    Point updateCamp(Point here,Point site) {
        String dim=here.dimension;
        var tables=places.stream().filter(l->l.type.equals("table") && l.at.dimension.equals(dim) && !unstable.contains(l.at))
            .map(Landmark::at).toList();
        Point current=camps.get(dim);
        if(tables.isEmpty()) { camps.remove(dim); return null; }
        if(current==null || !tables.contains(current)) {
            if(current==null && site==null) current=tables.getLast();
            else {
                var anchor=site!=null?site:current;
                current=tables.stream().min(Comparator.comparingDouble(t->
                    Math.sqrt(anchor.distance(t))+3*Math.abs(anchor.y-t.y))).orElseThrow();
            }
        }
        if(site!=null && site.distance(current)>16*16) {
            current=tables.stream().filter(t->site.distance(t)<=16*16)
                .min(Comparator.comparingLong(site::distance)).orElse(current);
        }
        camps.put(dim,current);
        return current;
    }
    // Screen known alternatives before the navigator spends time finding an actual path.
    Point selectTable(Point here,Point current,int radius,java.util.function.Predicate<Point> usable) {
        Point best=null;
        double cost=Double.POSITIVE_INFINITY;
        var candidates=new LinkedHashSet<Point>();
        if(current!=null) candidates.add(current);
        for(var place:places) if(place.type.equals("table")) candidates.add(place.at);
        for(Point point:candidates) {
            long squared=point.distance(here);
            if(squared>(long)radius*radius || unstable.contains(point) || !usable.test(point)) continue;
            double score=Math.sqrt(squared)+3*Math.abs(here.y-point.y);
            if(point.equals(current)) score-=4;
            if(score<cost) { cost=score; best=point; }
        }
        return best;
    }
    void death(Point here,long day) {
        bases.finish(here,"interrupted by death",day);
        totalDeaths++;
        history.onDeath();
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
        if(ok) recordCraft(action,here.cell(),day);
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
    private void recordCraft(String action,String cell,long day) {
        if(!action.startsWith("craft:") || action.length()<=6) return;
        String item=action.substring(6);
        if(item.startsWith("minecraft:")) item=item.substring(10);
        if(!item.isBlank()) crafts.putIfAbsent(item,new Craft(day,cell));
    }

    void recall(Map<String,Object> report,Map<String,Integer> bag,List<String> actions,String focus,boolean ponder) {
        if(crafts.isEmpty()) return;
        String query=focus.toLowerCase(Locale.ROOT).replace(' ','_');
        var relevant=new LinkedHashSet<String>();
        if(report.get("gear") instanceof Map<?,?> gear && gear.get("candidate") instanceof String id &&
           crafts.containsKey(id)) relevant.add(id);
        for(String id:crafts.keySet()) {
            String path=id.substring(id.lastIndexOf(':')+1);
            if(query.contains(id) || query.contains(path) || (path.endsWith("_pickaxe") && peakTier>0))
                relevant.add(id);
        }
        String candidate=report.get("gear") instanceof Map<?,?> gear?Objects.toString(gear.get("candidate"),""):"";
        var replace=relevant.stream().filter(id->bag.getOrDefault(id,0)==0)
            .filter(id->candidate.equals(id) || (id.endsWith("_pickaxe") &&
                (query.contains(id) || candidate.isEmpty() && report.containsKey("previousBest"))))
            .limit(3).toList();
        for(String a:actions) if(a.startsWith("craft:") && crafts.containsKey(a.substring(6))) relevant.add(a.substring(6));
        var ids=new ArrayList<>(crafts.keySet());
        relevant.addAll(ids.reversed());
        report.put("craftedBefore",relevant.stream().limit(ponder?16:8).toList());
        if(!replace.isEmpty()) report.put("history","Already crafted "+String.join(", ",replace)+
            ". Absent from bag now. Crafting again is a replacement.");
    }
    void ground(Map<String,Object> context,Map<String,Object> report,Point here,Map<String,Integer> inventory,
                List<String> picks,List<String> tools) {
        // The compressed inventory in the tactical prompt often drops unique tools.
        var facts=new LinkedHashMap<String,Object>();
        facts.put("pickaxesInBag",List.copyOf(picks));
        if(!tools.isEmpty()) facts.put("toolsInBag",tools.stream().limit(8).toList());
        var local=new LinkedHashMap<String,String>();
        for(var place:nearby(here)) {
            if(place.at.distance(here)>16*16) break;
            local.putIfAbsent(place.type,place.at.coords());
        }
        if(!local.isEmpty()) facts.put("nearbyStations",local);
        var stored=new LinkedHashMap<String,String>();
        for(var place:nearby(here)) {
            if(!place.type.equals("chest")) continue;
            for(String item:place.contents.keySet()) {
                if(stored.size()>=3) break;
                if(crafts.containsKey(item) && !inventory.containsKey(item))
                    stored.putIfAbsent(item,place.at.coords());
            }
        }
        if(!stored.isEmpty()) facts.put("lastSeenInStorage",stored);
        // Captions are already deduplicated by Steve. Feeding them back reinforces invented events.
        context.remove("avoidRepeating");
        if(context.get("mindset") instanceof Map<?,?> mindset) {
            var filtered=new LinkedHashMap<>(mindset);
            filtered.remove("lastReflection");
            // A diary is creative prose. Repeating the last three entries as evidence
            // made invented achievements survive even when lastReflection was removed.
            filtered.remove("recentDiary");
            filtered.remove("completedBuilds");
            context.put("mindset",filtered);
        }
        if(context.get("recentMemories") instanceof List<?> recent)
            context.put("recentMemories",recent.stream().map(Object::toString).map(ProjectProgress::recalled).toList());
        if(!progress.verifiedBuilds.isEmpty()) {
            var entries=new ArrayList<>(progress.verifiedBuilds.entrySet());
            report.put("builtInPast",entries.reversed().stream().limit(3).map(Object::toString).toList());
        }
        var threats=dangerousMobNotes();
        if(!threats.isEmpty()) report.put("learnedThreats",threats);
        report.put("observedNow",facts);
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
