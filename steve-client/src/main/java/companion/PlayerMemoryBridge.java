package companion;

import java.nio.file.Path;
import java.util.*;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.*;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.BlockPos;

/** Called on the client thread. Only compact snapshots go to the model. */
final class PlayerMemoryBridge {
    private ExperienceBook book;
    private Path file;
    private int lastSave;
    private boolean together,playing;
    private final Map<BlockPos,Map<String,Integer>> snapshots=new HashMap<>();
    private String dimension="";
    private RecipePriorities index;
    private final Map<String,String> planks=new HashMap<>();
    private Object recipeManager;
    private final Map<String,Item> equipment=new HashMap<>();
    private List<String> lastViableApproaches=List.of();
    private Mindset activeMindset;
    private List<MotivationState.Candidate> lastAspirationCandidates=List.of();
    private long motivationEventSeq=0;
    private int lastObservedY=64;

    List<MotivationState.Candidate> lastAspirationCandidates() { return lastAspirationCandidates; }
    long nextMotivationSeq() { return ++motivationEventSeq; }
    ExperienceBook book() { return book; }

    void open(Brain brain) {
        close();
        file=brain.file.resolveSibling(brain.file.getFileName()+".experience.json");
        book=ExperienceBook.load(file);
        lastSave=-30;
        together=playing=false;
        snapshots.clear();
    }
    void close() {
        if(book!=null) book.save(file);
        book=null; index=null; recipeManager=null; equipment.clear();
    }
    private static ExperienceBook.Point point(MinecraftClient c,BlockPos pos) {
        return new ExperienceBook.Point(c.world.getRegistryKey().getValue().toString(),pos.getX(),pos.getY(),pos.getZ());
    }
    private String farmServer(MinecraftClient c) {
        var server=c.getCurrentServerEntry();
        return server==null?"":server.address;
    }
    boolean tends(MinecraftClient c,BlockPos soil,String crop) {
        return ready(c) && book.tends(farmServer(c),point(c,soil),crop);
    }
    void recordTile(MinecraftClient c,BlockPos soil,String crop) {
        if(!ready(c) || farmServer(c).isBlank()) return;
        book.tendedTiles.put(ExperienceBook.tileKey(farmServer(c),point(c,soil)),crop);
    }
    private static long day(MinecraftClient c) {return c.world.getTimeOfDay()/24000L;}
    private boolean ready(MinecraftClient c){return book!=null && c!=null && c.player!=null && c.world!=null;}
    void onBuild(MinecraftClient c,String name,BlockPos pos,int done,int total,boolean home,boolean habitable) {
        if(!ready(c)) return;
        var at=point(c,pos);
        if(ProjectProgress.canConfirm(done,total,home,habitable) && visibleFriend(c))
            rememberEncounter(c,"I finished "+name+" with rxdr nearby");
        book.progress.confirm(name,at.dimension()+" "+at.coords(),done,total,home,habitable);
        book.save(file);
    }
    /** Immediately registers & persists a real planted farm landmark with observed edge-connected & cluster stats. */
    void onCropPlanted(MinecraftClient c,BlockPos farmlandPos,int crops,int mature,int maxAge,int irrigated) {
        onCropPlanted(c,farmlandPos,crops,crops,mature,maxAge,irrigated,0);
    }
    void onCropPlanted(MinecraftClient c,BlockPos farmlandPos,int connected,int crops,int mature,int maxAge,int irrigated,int emptyFarmland) {
        if(!ready(c) || farmlandPos==null) return;
        var at=point(c,farmlandPos);
        var stats=new LinkedHashMap<String,Integer>();
        stats.put("connected",connected);
        stats.put("crops",crops);
        stats.put("mature",mature);
        stats.put("maxAge",maxAge);
        stats.put("irrigated",irrigated);
        stats.put("emptyFarmland",emptyFarmland);
        book.see("farm",at,day(c),stats);
        if(book.mainFarms==null) book.mainFarms=new LinkedHashMap<>();
        book.mainFarms.putIfAbsent(at.dimension(),at);
        book.save(file);
    }
    /** Persists a collision-verified bounded pasture landmark with observed herd counts. */
    void onPastureVerified(MinecraftClient c,BlockPos center,int adults,int calves,int area) {
        if(!ready(c) || center==null) return;
        var at=point(c,center);
        book.see("pasture",at,day(c),Map.of("adults",adults,"calves",calves,"area",area));
        book.save(file);
    }
    void onDeath(MinecraftClient c) {
        if(!ready(c)) return;
        interrupt();
        book.death(point(c,c.player.getBlockPos()),day(c));
        book.save(file);
    }
    private boolean visibleFriend(MinecraftClient c) {
        return c.world.getPlayers().stream().anyMatch(p->p!=c.player &&
            p.getGameProfile().getName().equalsIgnoreCase("rxdr") &&
            c.player.squaredDistanceTo(p)<144 && c.player.canSee(p));
    }
    private void rememberEncounter(MinecraftClient c,String activity) {
        var pos=c.player.getBlockPos();
        var biome=c.world.getBiome(pos).getKey().map(k->k.getValue().toString()).orElse("unknown");
        book.encounter("rxdr",activity,day(c),point(c,pos),biome);
    }
    void onSocial(MinecraftClient c,String event) {
        if(!ready(c)) return;
        book.social("rxdr",event,day(c));
        switch(event) {
            case "chat" -> rememberEncounter(c,"I received a message from rxdr");
            case "visit" -> rememberEncounter(c,"I saw rxdr nearby");
            case "game" -> rememberEncounter(c,"I played tag with rxdr");
        }
    }
    private static ActionHistory.Snapshot snapshot(MinecraftClient c) {
        var bag=new HashMap<String,Integer>();
        for(var st:c.player.getInventory().main)
            if(!st.isEmpty()) bag.merge(id(st.getItem()),st.getCount(),Integer::sum);
        return new ActionHistory.Snapshot(point(c,c.player.getBlockPos()),bag,
            (int)Math.ceil(c.player.getHealth()),c.player.getHungerManager().getFoodLevel());
    }
    void onBegin(MinecraftClient c,String key) {
        if(ready(c)) book.history.begin(key,snapshot(c));
    }
    void interrupt() {
        if(book!=null) book.history.interrupt();
    }
    private String lastReadyGearAction="";
    private String lastReadyMealAction="";
    /** Returns active objective's exact target & next actions (plus any ready bag meal or zero-missing tier upgrade!) so they survive caps. */
    String committedStep() {
        if(book==null || book.progress==null || book.progress.commitment==null) return "";
        return Objects.toString(book.progress.commitment.nextAction,"");
    }

    List<String> priorityObjectiveActions() {
        var out=new ArrayList<String>();
        if(lastReadyMealAction!=null && !lastReadyMealAction.isEmpty()) out.add(lastReadyMealAction);
        if(lastReadyGearAction!=null && !lastReadyGearAction.isEmpty() && !out.contains(lastReadyGearAction)) out.add(lastReadyGearAction);
        if(book==null || book.progress.activeObjective==null) return out;
        var obj=book.progress.activeObjective;
        obj.ensureLists();
        if(!obj.nextAction.isEmpty() && !out.contains(obj.nextAction)) out.add(obj.nextAction);
        if(!obj.targetAction.isEmpty() && !out.contains(obj.targetAction)) out.add(obj.targetAction);
        return out;
    }
    private static boolean ownsEquipmentOrItem(MinecraftClient c,String target) {
        if(c==null || c.player==null || target==null || target.isBlank()) return false;
        for(var st:c.player.getInventory().main) if(!st.isEmpty() && id(st.getItem()).equals(target)) return true;
        for(var st:c.player.getInventory().armor) if(!st.isEmpty() && id(st.getItem()).equals(target)) return true;
        for(var st:c.player.getInventory().offHand) if(!st.isEmpty() && id(st.getItem()).equals(target)) return true;
        return false;
    }
    private boolean isObjectiveSatisfied(MinecraftClient c) {
        if(!ready(c) || book.progress.activeObjective==null) return false;
        String id=book.progress.activeObjective.id;
        if("food_recovery".equals(id)) return Combat.totalSafeNutrition(c)>=book.progress.activeObjective.targetMetric;
        if("bed_setup".equals(id)) {
            String dim=c.world.getRegistryKey().getValue().toString();
            return book.places.stream().anyMatch(l->"bed".equals(l.type()) && dim.equals(l.at().dimension()));
        }
        if(id.startsWith("upgrade:")) return ownsEquipmentOrItem(c,id.substring(8));
        return false;
    }
    private int lastObjectiveMetric(MinecraftClient c) {
        if(!ready(c) || book.progress.activeObjective==null) return 0;
        String id=book.progress.activeObjective.id;
        // Strict ready-to-eat safe-nutrition reserve (raw cookable foods tracked separately as rawSupply!).
        if("food_recovery".equals(id)) return Combat.totalSafeNutrition(c);
        if("bed_setup".equals(id) && index!=null) {
            var bag=new HashMap<String,Integer>();
            for(var st:c.player.getInventory().main) if(!st.isEmpty()) bag.merge(id(st.getItem()),st.getCount(),Integer::sum);
            if(index.beds.stream().anyMatch(bag::containsKey)) return 3;
            var route=index.bed(bag);
            return route==null?0:route.woolHeld();
        }
        if(id.startsWith("upgrade:") && index!=null) {
            String target=id.substring(8);
            var bag=new HashMap<String,Integer>();
            for(var st:c.player.getInventory().main) if(!st.isEmpty()) bag.merge(id(st.getItem()),st.getCount(),Integer::sum);
            // Measure ingredient progress only; completion is verified separately via ownsEquipmentOrItem(c,target)!
            var goal=index.nearestUpgrade(0,bag,Set.of(),List.of());
            if(goal!=null && goal.output().equals(target)) {
                return goal.reserved().values().stream().mapToInt(Integer::intValue).sum();
            }
        }
        return book.progress.activeObjective.lastVerifiedMetric;
    }
    void onOutcome(MinecraftClient c,String key,boolean success) {
        onOutcome(c,key,success,"");
    }
    void onOutcome(MinecraftClient c,String key,boolean success,String reason) {
        if(!ready(c)) return;
        book.history.finish(key,snapshot(c),success,day(c),reason);
        if(success) book.bases.arrived(point(c,c.player.getBlockPos()),key,day(c));
        // Learn actual observed mob drops from live gameplay (works for vanilla & modded species!).
        if(success && key.startsWith("hunt:") && !book.history.lastGained.isEmpty()) {
            String species=key.substring(5);
            for(String gained:book.history.lastGained) book.recordMobDrop(species,gained);
        }
        int before=book.crafts.size();
        book.result(point(c,c.player.getBlockPos()),key,success,day(c));
        if(activeMindset!=null && activeMindset.motivation!=null) {
            int curY=c.player.getBlockY();
            boolean deeperMine=key.startsWith("mine:") && curY<lastObservedY;
            boolean productive=success && (
                !book.history.lastGained.isEmpty() ||
                deeperMine ||
                key.startsWith("farm:") || key.startsWith("craft:") || key.startsWith("smelt:") ||
                key.startsWith("build:") || key.startsWith("breed:") || key.startsWith("herd:") ||
                key.equals("interact:bed") || key.startsWith("hunt:")
            );
            String noveltyKey="";
            if(success && !book.history.lastGained.isEmpty() && book.crafts.size()>before) {
                noveltyKey="craft:"+book.history.lastGained.iterator().next();
            } else if(success && key.equals("breed:cow")) {
                noveltyKey="breed_cow:"+day(c);
            }
            if(success && "craft:bread".equals(key) && book.history.lastGained.contains("bread")) {
                activeMindset.motivation.highWater.merge("bread_crafted",1,Integer::sum);
            }
            activeMindset.motivation.recordActionOutcome(key,productive,noveltyKey);
            if(success && key.equals("interact:bed")) {
                activeMindset.motivation.onStressRelief("sleep:"+day(c),10.0,4.0);
            }
            if(success && (key.startsWith("breed:") || key.startsWith("herd:"))) {
                activeMindset.motivation.onWarmthEvent(8.0,6.0);
            }
            lastObservedY=curY;
        }
        if(book.progress.activeObjective!=null) {
            int rawFood=RecipeEngine.countSmeltableFood(c);
            int foodLvl=c.player.getHungerManager().getFoodLevel();
            boolean satisfied=isObjectiveSatisfied(c);
            BlockPos fPos=rememberedFarm(c);
            int fDist=fPos!=null?(int)Math.round(Math.sqrt(c.player.getBlockPos().getSquaredDistance(fPos))):Integer.MAX_VALUE;
            book.progress.recordObjectiveAttempt(key,success,lastObjectiveMetric(c),rawFood,foodLvl,reason,
                book.totalDeaths,day(c),lastViableApproaches,satisfied,c.player.getBlockY(),book.history.lastMovedHorizontal,fDist);
            book.save(file);
        } else if(book.crafts.size()>before) {
            book.save(file);
        }
    }
    private static boolean matches(String type,BlockState st) {
        return switch(type) {
            case "table" -> st.isOf(Blocks.CRAFTING_TABLE);
            case "chest" -> SkillContext.isStorageBlock(st);
            case "bed" -> st.getBlock() instanceof BedBlock;
            case "furnace" -> st.getBlock() instanceof AbstractFurnaceBlock;
            case "farm" -> st.isOf(Blocks.FARMLAND) || st.getBlock() instanceof CropBlock;
            default -> false;
        };
    }
    private void checkSupport(MinecraftClient c,ExperienceBook.Point point,BlockPos pos) {
        if(c.world.getBlockState(pos.down()).isIn(net.minecraft.registry.tag.BlockTags.LEAVES))
            book.unstable.add(point);
        else book.unstable.remove(point);
    }
    void observedChest(SkillContext ctx) {
        if(ready(ctx.c)) see(ctx,"chest",ctx.chest);
    }
    private void see(SkillContext ctx,String type,BlockPos pos) {
        if(pos==null || !ctx.c.world.isChunkLoaded(pos)) return;
        if(!matches(type,ctx.c.world.getBlockState(pos))) return;
        Map<String,Integer> stock=null;
        if(type.equals("chest")) {
            var snap=ctx.chestCache.get(pos);
            if(snap!=null && snapshots.put(pos,snap)!=snap) stock=snap;
        }
        var at=point(ctx.c,pos);
        book.see(type,at,day(ctx.c),stock);
        checkSupport(ctx.c,at,pos);
    }
    BlockPos workbench(SkillContext ctx,int radius) {
        var c=ctx.c;
        if(!ready(c)) return null;
        var here=point(c,c.player.getBlockPos());
        var best=book.selectTable(here,ctx.table==null?null:point(c,ctx.table),radius,p->{
            var pos=new BlockPos(p.x(),p.y(),p.z());
            return c.world.isChunkLoaded(pos) && ctx.isLocallyAccessible(pos,radius)
                && matches("table",c.world.getBlockState(pos));
        });
        return best==null?null:new BlockPos(best.x(),best.y(),best.z());
    }
    BlockPos oldBase(MinecraftClient c,String target) {
        if(!ready(c)) return null;
        var base=book.bases.resolve(target,point(c,c.player.getBlockPos()));
        if(base==null) return null;
        var at=base.at;
        return new BlockPos(at.x(),at.y(),at.z());
    }
    int travelBudget(MinecraftClient c) {
        if(!ready(c)) return 0;
        int budget=BaseDiary.range(Combat.totalSafeNutrition(c),12000-(int)(c.world.getTimeOfDay()%24000),
            (int)c.player.getHealth(),c.player.getHungerManager().getFoodLevel());
        return book.bases.adjustedRange(point(c,c.player.getBlockPos()),day(c),budget);
    }
    BlockPos departure(MinecraftClient c,boolean start) {
        if(!ready(c)) return null;
        var here=point(c,c.player.getBlockPos());
        var diary=book.bases;
        if(start) diary.leave(here,activeMindset==null?"":activeMindset.projectTitle);
        var at=diary.departure;
        if(at==null || !at.dimension().equals(here.dimension())) at=diary.nearest(here);
        return at==null?null:new BlockPos(at.x(),at.y(),at.z());
    }
    List<String> trips(MinecraftClient c) {
        if(!ready(c)) return List.of();
        var here=point(c,c.player.getBlockPos());
        var actions=new ArrayList<>(book.bases.returns(here,day(c),book));
        var anchor=departure(c,false);
        int range=travelBudget(c);
        if(anchor!=null && range>0 && c.player.getBlockPos().getSquaredDistance(anchor)<(range-64)*(range-64))
            actions.add("move:range");
        return actions;
    }
    BlockPos camp(MinecraftClient c) {
        if(!ready(c)) return null;
        var p=book.camps.get(c.world.getRegistryKey().getValue().toString());
        if(p==null || book.unstable.contains(p)) return null;
        var pos=new BlockPos(p.x(),p.y(),p.z());
        if(c.world.isChunkLoaded(pos) && (!matches("table",c.world.getBlockState(pos)) ||
            c.world.getBlockState(pos.down()).isIn(net.minecraft.registry.tag.BlockTags.LEAVES))) return null;
        return pos;
    }
    private void observeGame(MinecraftClient c,ExperienceBook.Point here) {
        long tick=c.world.getTime();
        var seen=new ArrayList<ExperienceBook.Sighting>();
        for(var entity:c.world.getEntities()) {
            if(!(entity instanceof net.minecraft.entity.passive.AnimalEntity a) || !a.isAlive() ||
                a.isBaby() || a.hasCustomName() || a.squaredDistanceTo(c.player)>48*48) continue;
            String species=Registries.ENTITY_TYPE.getId(a.getType()).toString();
            if(!switch(species) {
                case "minecraft:sheep","minecraft:cow","minecraft:chicken","minecraft:pig","minecraft:rabbit" -> true;
                default -> false;
            } || !c.player.canSee(a)) continue;
            seen.add(new ExperienceBook.Sighting(species.substring(10),point(c,a.getBlockPos()),tick));
        }
        seen.sort(Comparator.comparingLong(a->-here.distance(a.at())));
        book.observeGame(here,tick,seen);
    }
    // Navigation should scout this area and reacquire a live target before hunting.
    BlockPos foodTarget(MinecraftClient c) {
        if(!ready(c)) return null;
        var here=point(c,c.player.getBlockPos());
        var trail=book.foodTrail(here,c.world.getTime(),day(c));
        if(trail==null) {
            var targets=new ArrayList<ExperienceBook.Point>();
            var origin=c.player.getBlockPos();
            for(int radius:new int[]{56,26}) {
              for(int step=0;step<16;step++) {
                double angle=step*Math.PI/8;
                var column=origin.add((int)Math.round(Math.cos(angle)*radius),0,(int)Math.round(Math.sin(angle)*radius));
                if(!c.world.isChunkLoaded(column)) continue;
                for(int dy=6;dy>=-6;dy--) {
                    var pos=column.up(dy);
                    if(!Walk.safe(c.world,pos) || !c.world.isSkyVisible(pos) ||
                       !c.world.getFluidState(pos).isEmpty() ||
                       c.world.getBlockState(pos.down()).isIn(net.minecraft.registry.tag.BlockTags.LEAVES)) continue;
                    targets.add(point(c,pos));
                    break;
                }
              }
              if(!targets.isEmpty()) break;
            }
            var next=book.nextSurvey(here,targets,c.world.getTime(),day(c));
            if(next==null) return null;
            // Briefly remember attempted headings too, so a blocked path does not monopolize scouting.
            book.recordSurvey(next,c.world.getTime(),false);
            return new BlockPos(next.x(),next.y(),next.z());
        }
        if(here.distance(trail.at())<=12*12) return null;
        var at=trail.at();
        return new BlockPos(at.x(),at.y(),at.z());
    }
    /** Returns the nearest remembered verified bed landmark in the current dimension (no fixed radius cap!). */
    BlockPos rememberedBed(MinecraftClient c) {
        if(!ready(c)) return null;
        String dim=c.world.getRegistryKey().getValue().toString();
        var here=point(c,c.player.getBlockPos());
        return book.places.stream()
            .filter(l->"bed".equals(l.type()) && dim.equals(l.at().dimension()) && !book.unstable.contains(l.at()))
            .min(Comparator.comparingLong(l->here.distance(l.at())))
            .map(l->new BlockPos(l.at().x(),l.at().y(),l.at().z()))
            .orElse(null);
    }
    /** Returns the persisted main field landmark in the current dimension (resumed across sleep, combat, hunger & restart!). */
    BlockPos rememberedFarm(MinecraftClient c) {
        if(!ready(c)) return null;
        var here=point(c,c.player.getBlockPos());
        var camp=book.camps.get(here.dimension());
        var main=book.selectOrKeepMainFarm(here,camp,day(c));
        return main!=null?new BlockPos(main.at().x(),main.at().y(),main.at().z()):null;
    }
    /** Returns the nearest remembered station/landmark of the given type in the current dimension. */
    BlockPos rememberedStation(MinecraftClient c,String type) {
        if(!ready(c) || type==null || type.isBlank()) return null;
        String dim=c.world.getRegistryKey().getValue().toString();
        var here=point(c,c.player.getBlockPos());
        return book.places.stream()
            .filter(l->type.equals(l.type()) && dim.equals(l.at().dimension()) && ("farm".equals(type) || !book.unstable.contains(l.at())))
            .min(Comparator.comparingLong(l->here.distance(l.at())))
            .map(l->new BlockPos(l.at().x(),l.at().y(),l.at().z()))
            .orElse(null);
    }
    private void survey(SkillContext ctx,ExperienceBook.Point here) {
        var c=ctx.c;
        if(!dimension.equals(here.dimension())) {
            dimension=here.dimension();
            snapshots.clear();
            ctx.chestCache.clear();
        }
        // Only invalidate a memory when the block is observable. Unloaded chunks are unknown.
        for(var l:List.copyOf(book.places)) {
            var p=l.at();
            if(!here.dimension().equals(p.dimension())) continue;
            var pos=new BlockPos(p.x(),p.y(),p.z());
            if(!c.world.isChunkLoaded(pos)) continue;
            if(l.type().equals("home")) {
                if(here.distance(p)<=12*12 && !ArchitectSkill.verifyShelterIntegrity(c.world,pos)) book.places.remove(l);
            } else if(l.type().equals("farm")) {
                // Retain known farm patches across unloads & revisits! Only refresh stats within close surface proximity (<=32m, |dy|<=8)
                // and ONLY positively invalidate an empty secondary patch when directly on site (<=16m, |dy|<=6) with full 14-block 3D check!
                if(here.distance(p)>32*32 || Math.abs(here.y()-p.y())>8) continue;
                int[] ps=WorldSkills.FarmSkill.patchStats(ctx,pos,14);
                boolean hasFarmland=false;
                for(int dx=-10;dx<=10 && !hasFarmland;dx++) for(int dz=-10;dz<=10 && !hasFarmland;dz++) for(int dy=-3;dy<=3 && !hasFarmland;dy++) {
                    var q=pos.add(dx,dy,dz);
                    if(c.world.isChunkLoaded(q) && matches("farm",c.world.getBlockState(q))) hasFarmland=true;
                }
                if(ps[0]>0 || hasFarmland) {
                    book.see("farm",p,day(c),Map.of("crops",ps[0],"mature",ps[1],"maxAge",ps[2],"irrigated",ps[3]));
                } else if(here.distance(p)<=16*16 && Math.abs(here.y()-p.y())<=6) {
                    long dimFarms=book.places.stream().filter(x->"farm".equals(x.type()) && here.dimension().equals(x.at().dimension())).count();
                    if(dimFarms>1) { book.places.remove(l); book.unstable.remove(p); }
                }
            } else if(!matches(l.type(),c.world.getBlockState(pos))) {
                if("chest".equals(l.type())) {
                    ctx.chestCache.remove(pos);
                    snapshots.remove(pos);
                }
                book.places.remove(l);
                book.unstable.remove(p);
            } else {
                if("chest".equals(l.type()) && l.contents()!=null && !l.contents().isEmpty())
                    ctx.chestCache.putIfAbsent(pos,l.contents());
                checkSupport(c,p,pos);
            }
        }
        see(ctx,"table",ctx.table);
        see(ctx,"furnace",ctx.furnace);
        see(ctx,"chest",ctx.chest);
        see(ctx,"bed",ctx.bed);
        if(ctx.farm!=null && c.world.isChunkLoaded(ctx.farm) && matches("farm",c.world.getBlockState(ctx.farm))) {
            int[] ps=WorldSkills.FarmSkill.patchStats(ctx,ctx.farm,12);
            book.see("farm",point(c,ctx.farm),day(c),Map.of("crops",ps[0],"mature",ps[1],"maxAge",ps[2],"irrigated",ps[3]));
        }
        // Keep ctx.farm synced to the highest-ranked consolidated farm cluster so stray 1-tile patches never shadow mature plots!
        BlockPos bestFarm=rememberedFarm(c);
        if(bestFarm!=null) {
            ctx.farm=bestFarm;
        } else if(ctx.farm!=null && book.places.stream().noneMatch(l->"farm".equals(l.type()) && here.dimension().equals(l.at().dimension()))) {
            book.see("farm",point(c,ctx.farm),day(c),null);
        }
        // If ctx.bed is remembered from properties in an unloaded chunk and absent from places, seed it!
        if(ctx.bed!=null && book.places.stream().noneMatch(l->"bed".equals(l.type()) && here.dimension().equals(l.at().dimension()))) {
            book.see("bed",point(c,ctx.bed),day(c),null);
        }
        if(ctx.home!=null && c.world.isChunkLoaded(ctx.home) && ArchitectSkill.verifyShelterIntegrity(c.world,ctx.home))
            book.see("home",point(c,ctx.home),day(c),null);
    }
    private static int number(Map<?,?> m,String key,int fallback) {
        return m.get(key) instanceof Number n?n.intValue():fallback;
    }
    private static String id(Item item) {
        var id=Registries.ITEM.getId(item);
        return id.getNamespace().equals("minecraft")?id.getPath():id.toString();
    }
    private void indexRecipes(MinecraftClient c) {
        var manager=c.world.getRecipeManager();
        if(manager==recipeManager && index!=null) return;
        var idx=new RecipePriorities();
        planks.clear();
        idx.stone.addAll(List.of("cobblestone","cobbled_deepslate"));
        var registry=c.world.getRegistryManager();
        equipment.clear();
        for(var entry:manager.listAllOfType(net.minecraft.recipe.RecipeType.CRAFTING)) {
            var r=entry.value();
            var out=r.getResult(registry);
            if(out.isEmpty() || r.getIngredients().size()>9) continue;
            var slots=new ArrayList<List<String>>();
            for(var ing:r.getIngredients()) {
                if(ing.isEmpty()) continue;
                var alternatives=new ArrayList<String>();
                for(var st:ing.getMatchingStacks()) {
                    String key=id(st.getItem());
                    if(st.isIn(net.minecraft.registry.tag.ItemTags.LOGS)) idx.logs.add(key);
                    if(st.isIn(net.minecraft.registry.tag.ItemTags.WOOL)) idx.wool.add(key);
                    alternatives.add(key);
                }
                slots.add(alternatives);
            }
            slots.sort(Comparator.comparingInt(List::size));
            String target=id(out.getItem());
            if(slots.size()==1 && out.isIn(net.minecraft.registry.tag.ItemTags.PLANKS))
                for(var log:slots.getFirst()) if(idx.logs.contains(log)) {
                    planks.put(log,out.getCount()+" "+target);
                    if(r.fits(2,2)) idx.boards.add(new RecipePriorities.Conversion(log,target,out.getCount()));
                }
            if(out.isIn(net.minecraft.registry.tag.ItemTags.BEDS)) idx.beds.add(target);
            if(Combat.isSafeFood(out)) idx.meals.put(target,out.get(net.minecraft.component.DataComponentTypes.FOOD).nutrition());
            int tier=out.getItem() instanceof PickaxeItem?RecipeEngine.harvestTier(out):0;
            // Exclude non-wearable AnimalArmorItem (horse/wolf armor extends ArmorItem in MC 1.21.1!)
            int armor=(out.getItem() instanceof ArmorItem a && !(out.getItem() instanceof AnimalArmorItem))?a.getProtection():0;
            if(tier>0 || armor>0) equipment.put(target,out.getItem());
            idx.add(new RecipePriorities.Recipe(target,slots,tier,armor,!r.fits(2,2)));
        }
        for(var entry:manager.listAllOfType(net.minecraft.recipe.RecipeType.SMELTING)) {
            var r=entry.value();
            var out=r.getResult(registry);
            if(out.isEmpty()) continue;
            if(Combat.isSafeFood(out)) idx.meals.put(id(out.getItem()),out.get(net.minecraft.component.DataComponentTypes.FOOD).nutrition());
            for(var ing:r.getIngredients()) for(var st:ing.getMatchingStacks())
                idx.addSmeltInput(id(out.getItem()),id(st.getItem()),st.isDamageable());
        }
        index=idx;
        recipeManager=manager;
    }
    private static String skillsGoal(Map<String,Object> context) {
        return context.get("goal") instanceof Map<?,?> m?Objects.toString(m.get("text"),""):"";
    }
    private void dependencies(MinecraftClient c,Map<String,Object> context,ProjectAdvisor advisor,List<String> allowed,int tier,SkillRunner skills) {
        indexRecipes(c);
        var bag=new HashMap<String,Integer>();
        for(var item:c.player.getInventory().main)
            if(!item.isEmpty()) bag.merge(id(item.getItem()),item.getCount(),Integer::sum);
        if(context.get("mindset") instanceof Map<?,?> m && m.get("activeBuild") instanceof Map<?,?> build &&
            build.get("missingMaterials") instanceof Map<?,?> missing) {
            int checked=0;
            for(var e:missing.entrySet()) {
                if(!(e.getValue() instanceof Number n) || n.intValue()<=0) continue;
                String need=e.getKey().toString();
                advisor.material(need,n.intValue(),checked++<6?index.next(need,bag,allowed):null);
            }
            advisor.boardSupply(index,bag,missing);
        }
        boolean localBed=context.get("localStations") instanceof Collection<?> stations &&
            stations.stream().anyMatch(v->v.toString().startsWith("bed ("));
        if(skills!=null) advisor.compostStep=skills.compostStep;
        advisor.survival(index,bag,localBed);
        var bestPick=java.util.stream.StreamSupport.stream(c.player.getInventory().main.spliterator(),false)
            .filter(st->st.getItem() instanceof PickaxeItem && RecipeEngine.harvestTier(st)==tier)
            .max(Comparator.comparingDouble(RecipeEngine::durabilityRatio));
        int bestTier2Dur=java.util.stream.StreamSupport.stream(c.player.getInventory().main.spliterator(),false)
            .filter(st->st.getItem() instanceof PickaxeItem && RecipeEngine.harvestTier(st)>=2)
            .mapToInt(st->st.isDamageable()?Math.max(0,st.getMaxDamage()-st.getDamage()):Integer.MAX_VALUE)
            .max().orElse(0);
        bestPick.ifPresent(st->advisor.wornPick(id(st.getItem()),st.getMaxDamage()-st.getDamage(),st.getMaxDamage(),tier));
        var dominated=new HashSet<String>();
        equipment.forEach((key,item)->{
            if(RecipeEngine.isDominatedEquipment(c.player,item.getDefaultStack())) dominated.add(key);
        });
        var reserveArmor=index.armorBeforeReplacement(bag,dominated,book.peakTier>=3,tier,bestTier2Dur,advisor.situation().armor());
        if(reserveArmor!=null && !advisor.situation().addressed()) {
            advisor.reserveArmor(reserveArmor);
        } else reserveArmor=null;
        advisor.mining(index,bag,bestPick.map(st->st.isDamageable()?st.getMaxDamage()-st.getDamage():Integer.MAX_VALUE).orElse(0),
            bestTier2Dur,allowed.contains("mine:surface") || allowed.contains("mine:branch"));
        for(String action:allowed) {
            if(!action.startsWith("craft:")) continue;
            var item=RecipeEngine.resolveItem(c,action.substring(6));
            if(item==null) continue;
            var stack=item.getDefaultStack();
            advisor.gear(action,item instanceof PickaxeItem?RecipeEngine.harvestTier(stack):0,
                item instanceof ArmorItem armor?armor.getProtection():0,RecipeEngine.isDominatedEquipment(c.player,stack));
        }
        var smelting=index.smeltingGoal(book.phase+" "+skillsGoal(context),bag,allowed);
        if(smelting!=null) {
            if(smelting.inputsHeld()>0) book.progress.milestone("obtained material for "+smelting.output());
            if(smelting.held()>0) book.progress.milestone("obtained "+smelting.output());
            advisor.smelting(smelting);
        }
        var goal=index.nearestUpgrade(tier,bag,dominated,allowed);
        var tierGoal=index.nearestTierUpgrade(tier,bag,dominated,allowed);
        var armorGoal=(tier>=3 && advisor.situation().armor()<8)?index.nearestMineableArmorUpgrade(bag,dominated,allowed):null;
        // Keep mining/upgrade commitments strictly non-contradictory:
        // - While below iron pick tier (tier<3), prioritize the missing pickaxe tier upgrade (iron_pickaxe) ahead of
        //   unready armor that also needs iron ingots (matching RecipeEngine's iron conservation & ProjectAdvisor.mining()).
        // - Once at tier>=3 and under-armored (armor<8), prioritize attainable mineable iron/Paladin armor ahead of rare diamonds!
        if(tier<3 && tierGoal!=null && index.requiresMining(tierGoal.deficits()) &&
           goal!=null && goal.missing()>0 && goal.tier()<=tier && !goal.output().equals(tierGoal.output())) {
            goal=tierGoal;
        }
        if(armorGoal!=null && (goal==null || goal.missing()>0)) {
            boolean goalReadyNow=goal!=null && goal.missing()==0;
            if(!goalReadyNow) goal=armorGoal;
        }
        // Prevent an unreachable non-mining side-grade (e.g. leather_boots with no cow nearby or failed cow hunt)
        // from permanently displacing core harvest-tier progression (iron_pickaxe -> torches + dry mine:descend)!
        if(goal!=null && !index.requiresMining(goal.deficits()) && goal.missing()>0 && tierGoal!=null &&
           !goal.output().equals(tierGoal.output()) && index.requiresMining(tierGoal.deficits())) {
            var matchingProducers=index.matchingHunts(goal.deficits().keySet(),allowed,book.mobDrops);
            boolean producerFailed=book.progress.activeObjective!=null &&
                ("upgrade:"+goal.output()).equals(book.progress.activeObjective.id) &&
                (book.progress.activeObjective.failedApproaches.contains("hunt") || book.progress.activeObjective.approachFailures>=1);
            boolean miningReady=allowed.stream().anyMatch(a->a.equals("mine:cave") || a.equals("mine:stone") || a.equals("gather:stone") || a.equals("mine:descend") || a.equals("mine:branch") ||
                a.equals("mine:vein") || a.startsWith("gather:") && a.endsWith("_ore") || a.equals("craft:torch") ||
                a.equals("gather:coal_ore") || a.startsWith("smelt:"));
            if((matchingProducers.isEmpty() || producerFailed) && miningReady) {
                goal=armorGoal!=null?armorGoal:tierGoal;
            }
        } else if(goal==null && (armorGoal!=null || (tierGoal!=null && index.requiresMining(tierGoal.deficits())))) {
            goal=armorGoal!=null?armorGoal:tierGoal;
        }
        int pickUses=bestPick.map(st->st.isDamageable()?st.getMaxDamage()-st.getDamage():Integer.MAX_VALUE).orElse(0);
        int prospectLayer=ProjectAdvisor.prospectLayer(tier,advisor.situation().armor(),pickUses);
        // With protection in place, unlock the next harvest tier before chasing another
        // unready armor variant. Keep immediately craftable upgrades and explicit requests.
        if(prospectLayer<0 && !advisor.situation().addressed() && tierGoal!=null &&
            (goal==null || goal.missing()>0) && index.requiresMining(tierGoal.deficits()))
            goal=tierGoal;
        if(reserveArmor!=null) goal=reserveArmor;
        String readyMeal=index.readyCraftableMeal(bag);
        lastReadyMealAction=readyMeal!=null?"craft:"+readyMeal:"";
        lastReadyGearAction=(goal!=null && goal.missing()==0)?"craft:"+goal.output():"";
        if(goal!=null) {
            advisor.upgrade(goal,index.next(goal.output(),bag,allowed));
            advisor.upgradeDependency(index,bag,goal,skills!=null && skills.ctx.isTrulyUnderground());
        }

        // Sync reusable closed-loop objective with unified prerequisite dependency chains:
        // 1. Food recovery stays active whenever actual safe nutrition < 12 (even for 2+ low-nutrition items totaling <12!).
        // 2. Next gate: Bed setup when no known bed exists in this dimension and carrying wool (or frequent deaths).
        // 3. Otherwise: Non-food gear upgrade (e.g. iron_pickaxe or modded progression).
        int safeNutrition=Combat.totalSafeNutrition(c);
        int rawFood=RecipeEngine.countSmeltableFood(c);
        int foodLvl=c.player.getHungerManager().getFoodLevel();
        String dim=c.world.getRegistryKey().getValue().toString();
        boolean knownBed=localBed || (skills!=null && skills.ctx.bed!=null && "minecraft:overworld".equals(dim)) ||
            book.places.stream().anyMatch(l->"bed".equals(l.type()) && dim.equals(l.at().dimension()));
        boolean ownsBed=knownBed || index.beds.stream().anyMatch(bag::containsKey);
        var bedRoute=ownsBed?null:index.bed(bag);
        // Always surface high-value direct farming affordances & persisted main-field status (Codex 17:56 Work Order!).
        var herePt=point(c,c.player.getBlockPos());
        var mainFarmLandmark=book.selectOrKeepMainFarm(herePt,book.camps.get(dim),day(c));
        BlockPos knownFarmPos=mainFarmLandmark!=null
            ?new BlockPos(mainFarmLandmark.at().x(),mainFarmLandmark.at().y(),mainFarmLandmark.at().z())
            :(skills!=null?skills.ctx.farm:null);
        int[] cStats=skills!=null?WorldSkills.FarmSkill.cropStats(skills.ctx,64):new int[]{0,0,0};
        int liveCrops=cStats[0], matureCrops=cStats[1], maxCropAge=cStats[2];
        int farmDist=knownFarmPos!=null?(int)Math.round(Math.sqrt(c.player.getBlockPos().getSquaredDistance(knownFarmPos))):-1;
        // Unloaded = unknown! Only analyze connected hydrated tiles when loaded and within close observation range (<=48m).
        boolean farmLoaded=knownFarmPos!=null && c.world.isChunkLoaded(knownFarmPos) && farmDist<=48;
        PastureRules.FieldReport fieldReport=(farmLoaded && skills!=null)?WorldSkills.FarmSkill.fieldReport(skills.ctx,knownFarmPos,12):null;
        int connectedPlanted=fieldReport!=null?fieldReport.connectedPlanted():0;
        int seedsHeld=skills!=null?skills.ctx.countPlantableSeeds():0;
        boolean hasHoe=skills!=null && skills.ctx.hasHoe();
        boolean nightPhase=context.get("self") instanceof Map<?,?> sm && Set.of("sunset","night").contains(String.valueOf(sm.get("phase")));
        boolean safeExpand=PastureRules.safeToExpandFarm(c.player.getHealth(),foodLvl,nightPhase,false);
        int wheatHeld=bag.getOrDefault("wheat",0);
        // Refresh main field landmark stats whenever observed loaded so saved counts stay grounded in reality!
        if(fieldReport!=null && knownFarmPos!=null && (fieldReport.connectedPlanted()>0 || fieldReport.emptyFarmland()>0)) {
            var fStats=new LinkedHashMap<String,Integer>();
            fStats.put("connected",fieldReport.connectedPlanted());
            fStats.put("crops",fieldReport.connectedPlanted()+fieldReport.isolatedPlanted());
            fStats.put("mature",fieldReport.connectedMature());
            fStats.put("maxAge",maxCropAge);
            fStats.put("irrigated",fieldReport.expandableAdjacent());
            fStats.put("emptyFarmland",fieldReport.emptyFarmland());
            book.see("farm",point(c,knownFarmPos),day(c),fStats);
        }
        book.bases.advise(advisor,book,advisor.situation(),allowed,travelBudget(c),bag,farmLoaded && liveCrops>0 && matureCrops==0,
            farmLoaded && matureCrops>0);
        boolean checkedTodayImmature=mainFarmLandmark!=null && mainFarmLandmark.day()==day(c) &&
            mainFarmLandmark.contents()!=null && mainFarmLandmark.contents().getOrDefault("mature",0)==0 &&
            matureCrops==0;
        int rememberedConnected=mainFarmLandmark!=null && mainFarmLandmark.contents()!=null
            ?mainFarmLandmark.contents().getOrDefault("connected",mainFarmLandmark.contents().getOrDefault("crops",0)):0;
        boolean wantsFieldGrowth=seedsHeld>0 && hasHoe && rememberedConnected<PastureRules.FARM_SOFT_TARGET_CROPS && safeExpand;
        boolean hasFarmWork=matureCrops>0 || bag.getOrDefault("bone_meal",0)>0 || wantsFieldGrowth;
        boolean farmWorthReturning=knownFarmPos!=null && farmDist>28 && farmDist<=380 && (!checkedTodayImmature || hasFarmWork);
        if(liveCrops>0 || knownFarmPos!=null) {
            advisor.farmStatus(liveCrops,matureCrops,maxCropAge,knownFarmPos!=null?knownFarmPos.toShortString():"",farmDist,farmLoaded);
            advisor.sustainableFarming(farmLoaded,fieldReport,seedsHeld,hasHoe,safeExpand,
                knownFarmPos!=null?knownFarmPos.toShortString():"",farmDist,wheatHeld,safeNutrition);
        }
        int emptyExplores=skills!=null?skills.ctx.emptyFoodExplores:0;
        if(allowed.stream().anyMatch(a->a.startsWith("hunt:")) && skills!=null) {
            skills.ctx.emptyFoodExplores=0;
            emptyExplores=0;
        }
        int obsConnected=fieldReport!=null?fieldReport.connectedPlanted():rememberedConnected;
        String foodCov=emptyExplores>=2?book.coverage(herePt,c.world.getTime()):"";
        advisor.foodStrategy(checkedTodayImmature,hasFarmWork,emptyExplores,obsConnected,maxCropAge,safeExpand,foodCov);
        if(checkedTodayImmature && !hasFarmWork && allowed.contains("move:farm") &&
           allowed.stream().anyMatch(a->!a.equals("move:farm") && !a.equals("continue") && !a.equals("ponder") && !a.equals("rest"))) {
            // Avoid returning to a recently inspected immature field when there is zero ripe/safe work right now!
            allowed.remove("move:farm");
        }
        if(allowed.contains("farm:harvest")) {
            advisor.offer("farm:harvest",118,"harvest mature crops for wheat/bread");
        } else if(allowed.contains("craft:bread")) {
            advisor.offer("craft:bread",117,"craft bread from harvested wheat");
        } else if(allowed.contains("farm:grow") && liveCrops>0) {
            advisor.offer("farm:grow",115,"bonemeal planted crops to harvest faster");
        } else if(allowed.contains("craft:bone_meal") && liveCrops>0 && matureCrops==0 && bag.getOrDefault("bone",0)>0) {
            advisor.offer("craft:bone_meal",113,"craft bone meal to ripen crops now");
        } else if(allowed.contains("farm:plant") && seedsHeld>0 && safeExpand) {
            advisor.offer("farm:plant",114,"plant carried seeds on irrigated farmland");
        } else if(allowed.contains("farm:till") && seedsHeld>0 && hasHoe && safeExpand &&
                  (!farmLoaded || fieldReport==null || fieldReport.connectedPlanted()<PastureRules.FARM_SOFT_TARGET_CROPS)) {
            advisor.offer("farm:till",111,"expand main riverside crop field (+2-4 adjacent hydrated tiles)");
        } else if(allowed.contains("move:farm") && farmWorthReturning) {
            advisor.offer("move:farm",107,"return to main field to harvest/expand crops");
        }

        // Explicit sustainable livestock phase (verified bounded pasture via collision-aware flood fill — never 12 loose fences!):
        var verifiedPen=skills!=null?WorldSkills.HerdSkill.scanVerifiedPen(skills.ctx):null;
        int[] penCows=verifiedPen!=null?WorldSkills.HerdSkill.countInsidePen(c.world,verifiedPen,"cow"):new int[]{0,0};
        if(verifiedPen!=null) {
            book.see("pasture",point(c,verifiedPen.center()),day(c),
                Map.of("adults",penCows[0],"calves",penCows[1],"area",verifiedPen.interiorArea()));
        }
        String projText=(context.get("mindset") instanceof Map<?,?> mm
            ? Objects.toString(mm.get("project"),"")+" "+Objects.toString(mm.get("projectTitle"),"")
            : book.project);
        // Verified stable field (>=8 contiguous hydrated crops observed loaded, or terrain-limited) unlocks explicit livestock phase!
        boolean stableFieldNow=PastureRules.farmTargetMet(farmLoaded,connectedPlanted,PastureRules.FARM_CHECKPOINT_CROPS)
            || (fieldReport!=null && fieldReport.terrainLimited() && connectedPlanted>=4);
        boolean hasPenBlueprint=activeMindset!=null && activeMindset.activeBuild!=null &&
            PastureRules.isRanchProjectText(activeMindset.activeBuild.name);
        boolean ranchActive=ProjectProgress.pursueRanch(PastureRules.isRanchProjectText(projText),hasPenBlueprint,
            verifiedPen!=null,skills!=null && skills.ctx.isTrulyUnderground(),goal!=null,allowed);
        String cowCoverage=(verifiedPen!=null && penCows[0]<2 && !allowed.contains("herd:cow"))
            ?book.coverage(herePt,c.world.getTime()):"";
        advisor.ranching(verifiedPen!=null,verifiedPen!=null?verifiedPen.center().toShortString():"",
            penCows[0],penCows[1],wheatHeld,ranchActive,stableFieldNow,safeNutrition,cowCoverage);

        // Sync reusable closed-loop objective with unified prerequisite dependency chains (NO old-achievement bypass!):
        // 1. Food recovery stays active whenever actual safe nutrition < 12 — while keeping safe 2-4 tile main-field expansion eligible!
        // 2. Bed setup when no known bed exists in this dimension.
        // 3. Sustainable main field expansion: checkpoint >=8, soft target 18 edge-connected hydrated crops (unloaded = unknown!).
        // 4. Explicit livestock ranching phase: bounded pen + >=2 distinct adult cows + verified calf inside.
        // 5. Otherwise: Non-food gear upgrade (iron armor, diamond pickaxe, etc.).
        int farmTarget=(fieldReport!=null && fieldReport.connectedPlanted()>=PastureRules.FARM_CHECKPOINT_CROPS)
            ?PastureRules.FARM_SOFT_TARGET_CROPS:PastureRules.FARM_CHECKPOINT_CROPS;
        boolean farmTargetComplete=PastureRules.farmTargetMet(farmLoaded,connectedPlanted,PastureRules.FARM_SOFT_TARGET_CROPS)
            || (fieldReport!=null && fieldReport.terrainLimited() && connectedPlanted>=PastureRules.FARM_CHECKPOINT_CROPS);
        int ranchStage=ProjectProgress.ranchStage(verifiedPen!=null,penCows[0],penCows[1]);
        if(safeNutrition<12) {
            var prereqs=new ArrayList<String>();
            if(allowed.contains("smelt:collect")) prereqs.add("smelt:collect");
            var mealOpt=index.meal(bag,allowed);
            if(mealOpt!=null && !prereqs.contains(mealOpt.action())) prereqs.add(mealOpt.action());
            if(allowed.contains("craft:bread") && !prereqs.contains("craft:bread")) prereqs.add("craft:bread");
            if(allowed.contains("farm:harvest")) prereqs.add("farm:harvest");
            // Safe bounded expansion batch during ordinary food recovery (HP>9, food>6, daylight, seeds+hoe near main field)!
            if(safeExpand && seedsHeld>0 && farmDist>=0 && farmDist<=48) {
                if(allowed.contains("farm:plant")) prereqs.add("farm:plant");
                if(hasHoe && allowed.contains("farm:till") && (!farmLoaded || fieldReport==null ||
                   (fieldReport.connectedPlanted()<PastureRules.FARM_SOFT_TARGET_CROPS && fieldReport.expandableAdjacent()>0))) {
                    prereqs.add("farm:till");
                }
            }
            if(liveCrops>0 && matureCrops==0) {
                if(allowed.contains("farm:grow")) prereqs.add("farm:grow");
                else if(allowed.contains("craft:bone_meal") && bag.getOrDefault("bone",0)>0) prereqs.add("craft:bone_meal");
            }
            if(liveCrops>0 && matureCrops==0 && rawFood==0 && mealOpt==null && skills!=null &&
               !skills.compostStep.isEmpty() && allowed.contains(skills.compostStep)) {
                prereqs.add(skills.compostStep);
                advisor.offer(skills.compostStep,111,"recycle surplus seeds for bone meal while crops mature");
            }
            if(rawFood>0) {
                String cookingStep=null;
                boolean hasLocalFurnace=skills!=null && skills.ctx.hasLocalFurnace();
                boolean hasLocalTable=skills!=null && skills.ctx.hasLocalWorkbench();
                BlockPos knownFurnace=rememberedStation(c,"furnace");
                double knownFurnaceDist=knownFurnace!=null?Math.sqrt(c.player.getBlockPos().getSquaredDistance(knownFurnace)):Double.POSITIVE_INFINITY;
                // Reuse an existing remembered furnace (move:furnace) before crafting/placing a new one — zero station spam!
                if(!hasLocalFurnace && allowed.contains("move:furnace") && knownFurnaceDist<=220) {
                    cookingStep="move:furnace";
                    prereqs.add(cookingStep);
                } else {
                    if(!hasLocalFurnace && allowed.contains("place:furnace")) prereqs.add("place:furnace");
                    if(!hasLocalFurnace && bag.getOrDefault("furnace",0)==0 && knownFurnaceDist>180 && allowed.contains("craft:furnace"))
                        prereqs.add("craft:furnace");
                    if(!hasLocalTable && allowed.contains("place:crafting_table")) prereqs.add("place:crafting_table");
                    if(!hasLocalTable && bag.getOrDefault("crafting_table",0)==0 && allowed.contains("craft:crafting_table"))
                        prereqs.add("craft:crafting_table");
                    if(!hasLocalFurnace && knownFurnaceDist>180) {
                        if(allowed.contains("place:furnace")) cookingStep="place:furnace";
                        else if(allowed.contains("craft:furnace")) cookingStep="craft:furnace";
                        else if(bag.getOrDefault("furnace",0)==0) {
                            String material=index.next("furnace",bag,allowed);
                            if(material!=null && material.startsWith("gather:")) cookingStep=material;
                            else if(tier>0 && bag.getOrDefault("cobblestone",0)<8)
                                cookingStep=allowed.contains("gather:stone")?"gather:stone":
                                    allowed.contains("mine:stone")?"mine:stone":null;
                            if(cookingStep==null && !hasLocalTable && allowed.contains("place:crafting_table"))
                                cookingStep="place:crafting_table";
                        }
                    }
                }
                if(cookingStep!=null && !prereqs.contains(cookingStep)) prereqs.add(cookingStep);
                advisor.cookingRoute(rawFood,safeNutrition,cookingStep);
            }
            // Carried cookable food (rawFood * 5 + safeNutrition >= 12) can already close the gap -> pause hunting and run prerequisites!
            boolean carriedCanCloseGap=rawFood>0 && (safeNutrition+rawFood*5>=12);
            String exactNext=prereqs.isEmpty()?"":prereqs.getFirst();
            var viable=new ArrayList<String>();
            if(!exactNext.isEmpty()) viable.add(ProjectProgress.approachOf(exactNext));
            if(!carriedCanCloseGap) {
                if(allowed.stream().anyMatch(a->a.equals("farm:harvest") || a.equals("farm:grow") || a.equals("farm:plant") || a.equals("farm:till") || (farmWorthReturning && a.equals("move:farm"))))
                    viable.add("farm");
                if(allowed.stream().anyMatch(a->a.startsWith("hunt:"))) viable.add("hunt");
                if(allowed.stream().anyMatch(a->a.equals("move:explore") || a.equals("move:north") || a.equals("move:east") ||
                    a.equals("move:south") || a.equals("move:west"))) viable.add("explore");
            } else {
                // Keep fallback approaches behind the direct cooking prerequisite chain in case cooking is blocked!
                if(allowed.stream().anyMatch(a->a.startsWith("hunt:"))) viable.add("hunt");
                if(allowed.stream().anyMatch(a->a.equals("move:explore") || a.equals("move:camp"))) viable.add("explore");
            }
            lastViableApproaches=List.copyOf(viable);
            book.progress.syncObjective("food_recovery","Secure safe food reserve",
                "edibleNutrition>=12 without intervening death",safeNutrition,12,rawFood,foodLvl,book.totalDeaths,day(c),
                viable,carriedCanCloseGap || mealOpt!=null || !prereqs.isEmpty()?exactNext:"",prereqs);
        } else if(book.progress.activeObjective!=null && "food_recovery".equals(book.progress.activeObjective.id)) {
            lastViableApproaches=List.of();
            book.progress.syncObjective("food_recovery","Secure safe food reserve",
                "edibleNutrition>=12 without intervening death",safeNutrition,12,rawFood,foodLvl,book.totalDeaths,day(c),List.of(),"",List.of());
        } else if(!knownBed && (ownsBed || (bedRoute!=null && (bedRoute.woolHeld()>0 || book.totalDeaths>=3)))) {
            int bedMetric=ownsBed?3:(bedRoute!=null?bedRoute.woolHeld():0);
            int bedTarget=4; // 0..2 wool -> 3 bed crafted -> 4 placed locally!
            var prereqs=new ArrayList<String>();
            allowed.stream().filter(a->a.startsWith("place:") && index.beds.contains(a.substring(6))).findFirst().ifPresent(prereqs::add);
            allowed.stream().filter(a->a.startsWith("craft:") && index.beds.contains(a.substring(6))).findFirst().ifPresent(prereqs::add);
            boolean readyToMakeBed=ownsBed || (bedRoute!=null && bedRoute.woolHeld()>=bedRoute.woolRequired());
            if(readyToMakeBed) {
                boolean hasLocalTable=skills!=null && skills.ctx.hasLocalWorkbench();
                if(!hasLocalTable && allowed.contains("place:crafting_table")) prereqs.add("place:crafting_table");
                if(!hasLocalTable && bag.getOrDefault("crafting_table",0)==0 && allowed.contains("craft:crafting_table")) prereqs.add("craft:crafting_table");
            }
            String exactNext=prereqs.isEmpty()?"":prereqs.getFirst();
            var viable=new ArrayList<String>();
            if(!exactNext.isEmpty()) viable.add(ProjectProgress.approachOf(exactNext));
            if(!readyToMakeBed && allowed.contains("hunt:sheep")) viable.add("hunt");
            if(allowed.stream().anyMatch(a->a.equals("move:explore") || a.equals("move:north") || a.equals("move:east") ||
                a.equals("move:south") || a.equals("move:west"))) viable.add("explore");
            lastViableApproaches=List.copyOf(viable);
            String bedTargetAction=prereqs.stream().filter(a->a.startsWith("place:")).findFirst().orElse("place:white_bed");
            book.progress.syncObjective("bed_setup","Craft and place a bed",
                "bed placed at home",bedMetric,bedTarget,0,foodLvl,book.totalDeaths,day(c),viable,readyToMakeBed?exactNext:"",prereqs,
                bedTargetAction,knownBed);
        } else if(knownBed && book.progress.activeObjective!=null && "bed_setup".equals(book.progress.activeObjective.id)) {
            lastViableApproaches=List.of();
            book.progress.syncObjective("bed_setup","Craft and place a bed",
                "bed placed at home",4,4,0,foodLvl,book.totalDeaths,day(c),List.of(),"",List.of(),"place:white_bed",true);
        } else if(!farmTargetComplete && safeExpand && seedsHeld>0 &&
                  // An unloaded field is unknown. Keep its last verified size for planning only.
                  (fieldReport!=null || rememberedConnected<PastureRules.FARM_SOFT_TARGET_CROPS) &&
                  (allowed.contains("farm:plant") || allowed.contains("farm:till") || (farmWorthReturning && allowed.contains("move:farm")))) {
            var prereqs=new ArrayList<String>();
            if(allowed.contains("farm:harvest")) prereqs.add("farm:harvest");
            if(allowed.contains("farm:plant")) prereqs.add("farm:plant");
            if(hasHoe && allowed.contains("farm:till")) prereqs.add("farm:till");
            if(prereqs.isEmpty() && allowed.contains("move:farm")) prereqs.add("move:farm");
            String exactNext=prereqs.getFirst();
            lastViableApproaches=List.of("farm");
            book.progress.syncObjective("farm_setup","Expand main irrigated riverside field",
                "connected hydrated crops>="+farmTarget+" (loaded verified)",connectedPlanted,farmTarget,0,foodLvl,book.totalDeaths,day(c),
                List.of("farm"),exactNext,prereqs,"farm:till",farmTargetComplete);
        } else if(farmTargetComplete && book.progress.activeObjective!=null && "farm_setup".equals(book.progress.activeObjective.id)) {
            lastViableApproaches=List.of();
            book.progress.syncObjective("farm_setup","Expand main irrigated riverside field",
                "connected hydrated crops>="+PastureRules.FARM_SOFT_TARGET_CROPS+" (loaded verified)",
                connectedPlanted,PastureRules.FARM_SOFT_TARGET_CROPS,0,foodLvl,book.totalDeaths,day(c),List.of(),"",List.of(),"farm:till",true);
        } else if(ranchActive && ranchStage<3) {
            var prereqs=new ArrayList<String>();
            if(verifiedPen==null) {
                if(hasPenBlueprint && allowed.contains("build:work")) prereqs.add("build:work");
                else if(!hasPenBlueprint && allowed.contains("ponder")) prereqs.add("ponder");
            }
            if(verifiedPen!=null && penCows[0]>=2 && allowed.contains("breed:cow")) prereqs.add("breed:cow");
            if(verifiedPen!=null && penCows[0]<2 && allowed.contains("herd:cow")) prereqs.add("herd:cow");
            String exactNext=prereqs.isEmpty()?"":prereqs.getFirst();
            var viable=new ArrayList<String>();
            if(!exactNext.isEmpty()) viable.add(ProjectProgress.approachOf(exactNext));
            if(allowed.contains("breed:cow") || allowed.contains("herd:cow")) viable.add("ranch");
            if(hasPenBlueprint && allowed.contains("build:work")) viable.add("build");
            if(allowed.contains("move:explore")) viable.add("explore");
            lastViableApproaches=List.copyOf(viable);
            book.progress.syncObjective("ranch_setup","Establish a bounded cow ranch",
                "verified pen + >=2 adult cows + calf inside",ranchStage,3,0,foodLvl,book.totalDeaths,day(c),
                viable,exactNext,prereqs,"breed:cow",ranchStage>=3);
        } else if(ranchStage>=3 && book.progress.activeObjective!=null && "ranch_setup".equals(book.progress.activeObjective.id)) {
            lastViableApproaches=List.of();
            book.progress.syncObjective("ranch_setup","Establish a bounded cow ranch",
                "verified pen + >=2 adult cows + calf inside",ranchStage,3,0,foodLvl,book.totalDeaths,day(c),List.of(),"",List.of(),"breed:cow",true);
        } else if(goal!=null) {
            int held=goal.reserved().values().stream().mapToInt(Integer::intValue).sum();
            int missing=goal.deficits().values().stream().mapToInt(Integer::intValue).sum();
            int targetTotal=Math.max(1,held+missing);
            boolean needsMining=index.requiresMining(goal.deficits());
            boolean targetOwned=ownsEquipmentOrItem(c,goal.output());
            String targetAction="craft:"+goal.output();
            var prereqs=new ArrayList<String>();
            if(allowed.contains(targetAction)) prereqs.add(targetAction);
            if(missing==0 && goal.table() && !allowed.contains(targetAction)) {
                boolean hasLocalTable=skills!=null && skills.ctx.hasLocalWorkbench();
                if(!hasLocalTable && allowed.contains("place:crafting_table")) prereqs.add("place:crafting_table");
                else if(!hasLocalTable && bag.getOrDefault("crafting_table",0)==0 && allowed.contains("craft:crafting_table")) prereqs.add("craft:crafting_table");
            }
            String nextDep=index.next(goal.output(),bag,allowed);
            boolean skipStaleOre=nextDep!=null && nextDep.startsWith("gather:") && nextDep.endsWith("_ore") &&
                book.progress.activeObjective!=null && ("upgrade:"+goal.output()).equals(book.progress.activeObjective.id) &&
                book.progress.activeObjective.failedApproaches.contains("mine_ore");
            if(nextDep!=null && !skipStaleOre && !prereqs.contains(nextDep)) prereqs.add(nextDep);
            if(needsMining) {
                // Replace a nearly-broken pickaxe BEFORE starting a deep shaft only if NO healthy tier-2+ pickaxe is carried!
                int pickDur=bestPick.map(st->st.isDamageable()?st.getMaxDamage()-st.getDamage():Integer.MAX_VALUE).orElse(0);
                int effectivePickDur=Math.max(pickDur,bestTier2Dur);
                boolean canCraftPickAtTable=bag.getOrDefault("stick",0)>=2 &&
                    (bag.getOrDefault("cobblestone",0)>=3 || bag.getOrDefault("cobbled_deepslate",0)>=3 || bag.getOrDefault("iron_ingot",0)>=3);
                if(prereqs.isEmpty() && effectivePickDur<40 && missing>0) {
                    String wornId=bestPick.map(st->id(st.getItem())).orElse("stone_pickaxe");
                    if(allowed.contains("craft:"+wornId)) prereqs.add("craft:"+wornId);
                    else if(allowed.contains("craft:stone_pickaxe")) prereqs.add("craft:stone_pickaxe");
                    else if(canCraftPickAtTable && allowed.contains("place:crafting_table")) prereqs.add("place:crafting_table");
                }
                // The recipe engine offers a backup only when a single tool would be stretched.
                if(prereqs.isEmpty() && tier>=3 && allowed.contains("craft:stone_pickaxe") &&
                   !allowed.contains("mine:cave") && !allowed.contains("mine:vein") && missing>0)
                    prereqs.add("craft:stone_pickaxe");
                // Only add underground torch prep & deep mining when the missing ingredient actually comes from mining/ores!
                int torches=bag.getOrDefault("torch",0);
                int logsHeld=bag.entrySet().stream().filter(e->index.logs.contains(e.getKey())).mapToInt(Map.Entry::getValue).sum();
                if(prereqs.isEmpty() && torches<4 && missing>0) {
                    if(allowed.contains("craft:torch")) prereqs.add("craft:torch");
                    else if(allowed.contains("gather:coal_ore")) prereqs.add("gather:coal_ore");
                    else if(allowed.contains("smelt:collect")) prereqs.add("smelt:collect");
                    else {
                        allowed.stream().filter(a->a.startsWith("smelt:") && a.endsWith("_log")).findFirst().ifPresent(prereqs::add);
                    }
                    if(prereqs.isEmpty() && logsHeld>=6) {
                        if(allowed.contains("place:furnace")) prereqs.add("place:furnace");
                        else if(allowed.contains("craft:furnace")) prereqs.add("craft:furnace");
                    }
                    if(prereqs.isEmpty() && logsHeld<6 && allowed.contains("gather:logs")) {
                        prereqs.add("gather:logs");
                    }
                }
                if(prereqs.isEmpty()) {
                    if(allowed.contains("mine:vein")) prereqs.add("mine:vein");
                    else if(allowed.contains("mine:cave")) prereqs.add("mine:cave");
                    else if(allowed.contains("mine:descend") && c.player.getBlockY()>prospectLayer) prereqs.add("mine:descend");
                    else if(allowed.contains("mine:branch")) prereqs.add("mine:branch");
                    else if(allowed.contains("mine:descend")) prereqs.add("mine:descend");
                }
            } else {
                // Bind animal-drop acquisition strictly to species known/observed to drop the needed item (cow for leather, NEVER pig!).
                for(String hunt:index.matchingHunts(goal.deficits().keySet(),allowed,book.mobDrops)) {
                    if(!prereqs.contains(hunt)) prereqs.add(hunt);
                }
            }
            String exactNext=prereqs.isEmpty()?"":prereqs.getFirst();
            var viable=new ArrayList<String>();
            if(!exactNext.isEmpty()) viable.add(ProjectProgress.approachOf(exactNext));
            if(allowed.contains(targetAction)) viable.add("craft");
            if(needsMining) {
                if(allowed.stream().anyMatch(a->a.startsWith("smelt:"))) viable.add("smelt");
                if(allowed.stream().anyMatch(a->a.startsWith("gather:") && a.endsWith("_ore"))) viable.add("mine_ore");
                if(allowed.stream().anyMatch(a->a.equals("mine:descend") || a.equals("mine:branch") || a.equals("mine:vein")))
                    viable.add("mine_descend");
            } else {
                if(!index.matchingHunts(goal.deficits().keySet(),allowed,book.mobDrops).isEmpty()) viable.add("hunt");
            }
            if(allowed.contains("move:explore")) viable.add("explore");
            lastViableApproaches=List.copyOf(viable);
            // Completion requires verified target item/equipment in inventory or worn armor — NEVER just holding ingredients!
            book.progress.syncObjective("upgrade:"+goal.output(),"Upgrade to "+goal.output(),
                goal.output()+" crafted",held,targetTotal,0,foodLvl,book.totalDeaths,day(c),viable,exactNext,prereqs,
                targetAction,targetOwned);
        }
        advisor.applyObjective();
    }
    void enrich(MinecraftClient c,Map<String,Object> context,List<String> allowed,Brain b,SkillRunner skills,Mindset mindset) {
        if(!ready(c) || skills==null || !(context.get("self") instanceof Map<?,?> self)) return;
        var here=point(c,c.player.getBlockPos());
        survey(skills.ctx,here);
        observeGame(c,here);
        if(c.world.isSkyVisible(c.player.getBlockPos())) book.surveyed(here,c.world.getTime());
        var site=mindset!=null && mindset.hasScoutedSite && here.dimension().equals("minecraft:overworld")
            ?new ExperienceBook.Point(here.dimension(),mindset.siteX,mindset.siteY,mindset.siteZ):null;
        book.updateCamp(here,site);
        book.bases.observe(book,here,day(c));
        if(mindset!=null) {
            activeMindset=mindset;
            book.track(mindset.projectTitle,mindset.currentPhase(),day(c));
        }
        boolean near=visibleFriend(c);
        if(near && !together) onSocial(c,"visit");
        if(near && b.tagging && !playing) onSocial(c,"game");
        together=near;
        playing=near && b.tagging;
        var s=new ProjectAdvisor.Situation(here,day(c),number(self,"hp",20),number(self,"food",20),
            number(self,"edible",0),number(self,"pickTier",0),number(self,"armor",0),
            Boolean.TRUE.equals(self.get("shield")),Set.of("sunset","night").contains(String.valueOf(self.get("phase"))),
            b.boredom,b.social,b.seconds<b.quietUntil,Boolean.TRUE.equals(context.get("addressed")));
        var advisor=new ProjectAdvisor(book,s,allowed);
        String phaseName=self.get("phase")!=null?String.valueOf(self.get("phase")):"day";
        BlockPos remBed=rememberedBed(c);
        if(remBed==null && skills.ctx.bed!=null && "minecraft:overworld".equals(here.dimension())) remBed=skills.ctx.bed;
        int bedDist=remBed!=null?(int)Math.round(Math.sqrt(c.player.getBlockPos().getSquaredDistance(remBed))):-1;
        advisor.duskSafety(remBed!=null,remBed!=null?remBed.toShortString():"",bedDist);
        dependencies(c,context,advisor,allowed,s.tier(),skills);
        if(mindset!=null && mindset.motivation!=null) {
            var extMetrics=new LinkedHashMap<String,Integer>();
            extMetrics.put("armor_score",s.armor());
            extMetrics.put("pick_tier",s.tier());
            extMetrics.put("deep_mine_y",c.player.getBlockY());
            extMetrics.put("bread_crafted",mindset.motivation.highWaterOf("bread_crafted",book.crafts.containsKey("bread")?1:0));
            var verifiedPen=WorldSkills.HerdSkill.scanVerifiedPen(skills.ctx);
            int[] penCounts=verifiedPen!=null?WorldSkills.HerdSkill.countInsidePen(c.world,verifiedPen,"cow"):new int[]{0,0};
            if(verifiedPen!=null) {
                extMetrics.put("pen_cows",penCounts[0]);
                extMetrics.put("herd_calves",penCounts[1]);
            }
            int bMatched=0, bTotal=0;
            if(mindset.activeBuild!=null) {
                var rep=ArchitectSkill.analyzeBuild(skills.ctx,mindset.activeBuild);
                bMatched=rep.done(); bTotal=rep.total();
                extMetrics.put("build_complete",bMatched);
            }
            mindset.motivation.migrateLegacyIfNeeded(b.boredom,b.joy,s.night()?45:30,b.social,extMetrics);
            boolean survivalDetour=s.food()<=8 || (s.meals()==0 && s.food()<=12) || s.hp()<=10 || s.night();
            if(mindset.motivation.evaluateExternal(extMetrics,survivalDetour,nextMotivationSeq())) {
                Journal.say("Milestone",mindset.motivation.lastAchievedSummary);
                System.out.println(Mind.BOT_NAME+" ASPIRATION ACHIEVED: "+mindset.motivation.lastAchievedSummary);
                mindset.save();
            }
            if(s.meals()>=2 && Combat.totalSafeNutrition(c)>=12) {
                mindset.motivation.onStressRelief("food_reserve:"+day(c),8.0,3.0);
            }
            lastAspirationCandidates=mindset.motivation.eligibleCandidates(extMetrics,verifiedPen!=null,penCounts[0],
                skills.ctx.count(Items.WHEAT),mindset.activeBuild!=null,bMatched,bTotal);
            advisor.applyMotivation(mindset.motivation);
            context.put("motivation",mindset.motivation.toPromptMap(context.containsKey("terrainMap")?lastAspirationCandidates:List.of()));
        }
        boolean newSite=site!=null && site.distance(here)<=16*16;
        if(mindset==null || mindset.activeBuild==null) {
            for(var place:book.nearby(here)) {
                String station=switch(place.type()) {
                    case "table" -> "crafting_table";
                    case "furnace","chest" -> place.type();
                    default -> null;
                };
                if(station==null || here.distance(place.at())>64*64) continue;
                var pos=new BlockPos(place.at().x(),place.at().y(),place.at().z());
                if(skills.ctx.isStationUnreachable(pos) || !c.world.isChunkLoaded(pos)) continue;
                if(newSite && site.distance(place.at())>16*16) continue;
                boolean remote=Math.abs(here.y()-place.at().y())>5 && !c.world.isSkyVisible(c.player.getBlockPos());
                if(!remote) advisor.reuse(station,place.at());
            }
        }
        advisor.deferDuplicates(newSite || mindset!=null && mindset.activeBuild!=null,
            mindset!=null && mindset.tuning!=null && mindset.tuning.stationDiscipline<60);
        advisor.projectReview(book.phase,b.memory.getProperty("goal",""),skills.ctx.countPlantableSeeds(),
            Boolean.TRUE.equals(context.get("hasVerifiedShelter")) && skills.ctx.campDistance()>=0 && skills.ctx.campDistance()<=4);
        if(mindset!=null && mindset.activeBuild!=null)
            advisor.observeBuild(context,Objects.hash(mindset.activeBuild.palette,mindset.activeBuild.layers));
        advisor.reconcileGoal(context);
        boolean isPonder=context.containsKey("terrainMap");
        String activeProj=mindset!=null && mindset.activeBuild!=null?mindset.activeBuild.name:(mindset!=null?mindset.projectTitle:book.project);
        if(skills!=null) advisor.inventoryPressure(skills.ctx.freeInventorySlots(),travelBudget(c));
        advisor.syncCommitment(phaseName,activeProj);
        if(isPonder) distillEpisode(here,phaseName,activeProj,allowed);
        var report=advisor.plan("rxdr",isPonder);
        var memories=book.bases.recall(book,here,day(c),allowed,isPonder);
        if(!memories.isEmpty()) report.put("personalBases",memories);
        var lastTrip=book.bases.lastTrip;
        if(isPonder && lastTrip!=null && here.dimension().equals(lastTrip.from().dimension()))
            report.put("previousTrip","From "+lastTrip.from().coords()+", "+lastTrip.outcome()+" at "+lastTrip.end().coords()+
                " on day "+lastTrip.day()+". Observed range "+lastTrip.farthest()+"m. Project then: "+lastTrip.project());
        if(book.bases.departure!=null && here.dimension().equals(book.bases.departure.dimension()))
            report.put("trip","Started from "+book.bases.departure.coords()+". Project at departure: "+book.bases.purpose);
        if(allowed.contains("move:range") || allowed.stream().anyMatch(a->a.startsWith("move:base_"))) {
            String choice=allowed.contains("move:range")?"move:range continues a long outing one leg at a time (current budget ~"+travelBudget(c)+"m from base). ":"";
            report.put("travel",choice+"Local work keeps nearby crops ticking. Faraway crops may pause. Check actual maturity. Revisit a familiar base for memories or supplies, recheck stock, resume your project.");
        }
        String objText=book.progress.activeObjective!=null?book.progress.activeObjective.label:"";
        String pausedText=book.progress.commitment!=null?book.progress.commitment.pausedProject:"";
        var notes=book.recallEpisodes(here.dimension(),phaseName,activeProj,objText,pausedText,allowed,isPonder);
        if(!notes.isEmpty()) report.put("episodeNotes",notes);
        if(near || s.addressed() || isPonder)
            book.socialRecall(report,"rxdr",near,isPonder);
        if(s.meals()<2 || context.containsKey("terrainMap")) {
            long tick=c.world.getTime();
            var trail=book.foodTrail(here,tick,s.day());
            if(context.containsKey("terrainMap") || s.addressed()) {
                String coverage=book.coverage(site!=null?site:book.camps.get(here.dimension()),tick);
                if(!coverage.isEmpty()) report.put("travelEvidence",coverage);
            }
            if(trail!=null) report.put("lastAnimalSighted",trail.species()+" at "+trail.at().coords()+
                " "+((tick-trail.tick())/20)+"s ago. Check again before hunting.");
        }
        if(mindset!=null && mindset.hasScoutedSite) {
            String siteName=mindset.siteX+","+mindset.siteY+","+mindset.siteZ;
            if(!siteName.equals(book.progress.lastSite)) {
                book.progress.lastSite=siteName;
                book.progress.milestone("scouted "+siteName);
            }
        }
        if(context.containsKey("terrainMap")) {
            var blocks=new HashMap<String,Integer>();
            for(var st:c.player.getInventory().main)
                if(st.getItem() instanceof BlockItem) blocks.merge(id(st.getItem()),st.getCount(),Integer::sum);
            if(!blocks.isEmpty()) report.put("designBudget",ProjectProgress.palette(blocks,planks));
            // Surface grounded next-step ambition opportunities in Ponder (never forcing a single persona or canned score!).
            var horizon=new ArrayList<String>();
            if(book.places.stream().noneMatch(l->"pasture".equals(l.type()) && here.dimension().equals(l.at().dimension()))) {
                horizon.add("Optional ranch project: build a bounded fenced cow pen (1-layer fence + fence_gate on flat grass), lure 2+ cows with wheat (herd:cow), and breed (breed:cow) for renewable steak & leather");
            }
            if(s.armor()<12) horizon.add("Armor gap ("+s.armor()+"/15): deep iron mining -> iron armor reduces skeleton deaths dramatically");
            if(s.tier()>=3) horizon.add("Tier-"+s.tier()+" pickaxe ready: deep descent to Y=-50..-54 unlocks diamonds");
            if(mindset!=null && mindset.ponderCount-mindset.rulesUpdatedPonder>=6 && !mindset.rules.isEmpty() && book.progress.attempts>=25) {
                horizon.add("Your rules have been unchanged for "+(mindset.ponderCount-mindset.rulesUpdatedPonder)+" ponders — feel free to drop or rewrite any habit that no longer fits");
            }
            if(!horizon.isEmpty()) report.put("ambitionHorizon",horizon);
        }
        var inventory=new HashMap<String,Integer>();
        var tools=new ArrayList<String>();
        var picks=new ArrayList<String>();
        for(var st:c.player.getInventory().main) {
            if(st.isEmpty()) continue;
            String name=id(st.getItem());
            inventory.merge(name,st.getCount(),Integer::sum);
            if(st.getItem() instanceof PickaxeItem) picks.add(name+" tier "+RecipeEngine.harvestTier(st)+
                (st.isDamageable()?" durability "+(st.getMaxDamage()-st.getDamage())+"/"+st.getMaxDamage():""));
            else if(st.getItem() instanceof ToolItem) tools.add(name);
        }
        book.ground(context,report,here,inventory,picks,tools);
        var stats=c.player.getStatHandler();
        var custom=net.minecraft.stat.Stats.CUSTOM;
        int played=stats.getStat(custom.getOrCreateStat(net.minecraft.stat.Stats.PLAY_TIME));
        if(played>0) {
            // Cumulative server counters may lag by one refresh. They are evidence
            // for earlier events, never proof of current ownership or stock.
            context.put("serverRecord",Map.of(
                "worldDay",day(c),"minutesPlayed",played/1200,
                "mobKills",stats.getStat(custom.getOrCreateStat(net.minecraft.stat.Stats.MOB_KILLS)),
                "animalsBred",stats.getStat(custom.getOrCreateStat(net.minecraft.stat.Stats.ANIMALS_BRED)),
                "bedSleeps",stats.getStat(custom.getOrCreateStat(net.minecraft.stat.Stats.SLEEP_IN_BED)),
                "wheatBlocksHarvested",stats.getStat(net.minecraft.stat.Stats.MINED.getOrCreateStat(Blocks.WHEAT)),
                "breadCrafted",stats.getStat(net.minecraft.stat.Stats.CRAFTED.getOrCreateStat(net.minecraft.item.Items.BREAD)),
                "recordedTilledTiles",book.tendedTiles.size()));
        }
        String focus=book.phase+" "+b.memory.getProperty("goal","")+" "+context.get("event")+" "+context.get("goal");
        for(var equipped:c.player.getInventory().armor)
            if(!equipped.isEmpty()) inventory.merge(id(equipped.getItem()),equipped.getCount(),Integer::sum);
        book.recall(report,inventory,allowed,focus,context.containsKey("terrainMap"));
        if(focus.toLowerCase(Locale.ROOT).contains("smelt") || allowed.stream().anyMatch(a->a.startsWith("smelt:"))) {
            var inputs=new ArrayList<String>();
            var fuel=new LinkedHashSet<String>();
            for(var st:c.player.getInventory().main)
                if(RecipeEngine.fuelBurnTime(st)>0) fuel.add(id(st.getItem()));
            for(var e:index.smeltInputs.entrySet()) {
                for(String source:e.getValue()) if(inventory.containsKey(source) && inputs.size()<3)
                    inputs.add(source+" -> "+e.getKey());
                if(inputs.size()>=3) break;
            }
            var furnace=new LinkedHashMap<String,Object>();
            furnace.put("carriedFuel",fuel.stream().limit(3).toList());
            furnace.put("recipesUsingBag",inputs);
            if(focus.toLowerCase(Locale.ROOT).contains("coal") &&
               RecipeEngine.fuelBurnTime(Items.COAL.getDefaultStack())>0 &&
               index.smeltInputs.values().stream().noneMatch(list->list.contains("coal")))
                furnace.put("fact","Coal burns directly as fuel. No smelting recipe takes coal as input.");
            report.put("furnace",furnace);
        }
        var effects=book.history.recall(here.dimension(),allowed,context.containsKey("terrainMap"));
        if(!effects.isEmpty()) report.put("lastResults",effects);
        var meanings=ActionHistory.meanings(allowed);
        if(!meanings.isEmpty()) report.put("actionEffects",meanings);
        context.put("playerMemory",report);
        if(b.seconds-lastSave>=30) {
            book.save(file);
            lastSave=b.seconds;
            System.out.println("Steve memory "+report);
        }
    }

    /** Generates one compact, factual rolling episode summary during Ponder strictly from observed outcomes (zero hallucination!). */
    private void distillEpisode(ExperienceBook.Point here,String phase,String project,List<String> allowed) {
        var recent=book.history.recall(here.dimension(),allowed,true);
        var tags=new LinkedHashSet<String>();
        tags.add(phase);
        var sb=new StringBuilder();
        if(book.progress.commitment!=null) {
            book.progress.commitment.ensureStrings();
            if(!book.progress.commitment.pauseReason.isEmpty()) {
                sb.append("Paused ").append(book.progress.commitment.pausedProject)
                  .append(" (").append(book.progress.commitment.pauseReason).append("); ");
                tags.add(book.progress.commitment.pauseReason);
            } else if(!book.progress.commitment.objective.isEmpty()) {
                sb.append("Focus: ").append(book.progress.commitment.objective).append("; ");
            }
        } else if(project!=null && !project.isBlank()) {
            sb.append("Project: ").append(project).append("; ");
        }
        if(!recent.isEmpty()) {
            sb.append("observed ");
            int n=0;
            for(var e:recent.entrySet()) {
                if(n++>=3) break;
                if(n>1) sb.append("; ");
                sb.append(e.getKey()).append(" -> ").append(e.getValue());
                String k=e.getKey();
                int colon=k.indexOf(':');
                tags.add(colon>0?k.substring(0,colon):k);
                if(colon>0) tags.add(k.substring(colon+1));
            }
        }
        if(sb.length()>0) {
            book.recordEpisodeSummary(book.progress.commitment!=null?book.progress.commitment.updatedDay:0,
                phase,here.dimension(),here.coords(),sb.toString(),tags);
            book.save(file);
        }
    }
}
