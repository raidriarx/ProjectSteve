package companion;

import java.util.*;
import java.util.function.Predicate;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.CropBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.*;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.screen.CraftingScreenHandler;
import net.minecraft.screen.FurnaceScreenHandler;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

/**
 * Shared verified world/inventory state, locality-aware landmarks, universal resource/ore scanner,
 * and universal crafting/smelting/storage screen handlers.
 */
final class SkillContext {
    final MinecraftClient c;
    final Brain b;
    final Walk.Navigator nav=new Walk.Navigator();
    final Map<BlockPos,Integer> rejectedUntil=new HashMap<>();
    final Map<BlockPos,Integer> torchCooldownUntil=new HashMap<>();
    int lastTorchPlaceTick=-999;
    final boolean allowWorldModify;

    boolean isTorchCoolingDown(BlockPos spot) {
        if(torchCooldownUntil.size()>96) torchCooldownUntil.entrySet().removeIf(e->ticks>=e.getValue());
        return CaveRules.torchCooldownActive(ticks,lastTorchPlaceTick,spot==null?null:torchCooldownUntil.get(spot));
    }

    void noteTorchAttempt(BlockPos spot) {
        lastTorchPlaceTick=ticks;
        if(spot!=null) torchCooldownUntil.put(spot.toImmutable(),ticks+CaveRules.TORCH_SPOT_COOLDOWN_TICKS);
    }
    Mindset mindset;

    BlockPos home, table, furnace, bed, chest, mineEntrance, farm, deathPos;
    long deathEpochSec;
    boolean deliberateUnderground;
    boolean bedBound;

    RecipeEngine.RecipePlan pendingRecipe;
    String pendingSmeltTarget="";
    boolean smeltDone, smeltFailed;
    private boolean matchedBatch;
    private net.minecraft.item.Item expectedOutput;

    private boolean takeOutput(FurnaceScreenHandler h) {
        var out=h.getSlot(2).getStack();
        if(out.isEmpty()) return false;
        var item=out.getItem();
        var name=out.getName().getString();
        int before=count(item);
        click(2,0,SlotActionType.QUICK_MOVE);
        int gained=count(item)-before;
        if(gained>0) Journal.say("Smelted","Collected "+gained+"x "+name+" from furnace.");
        return gained>0;
    }
    int nextGalleryNotice;
    private final FurnaceBatches batches=new FurnaceBatches();
    private String batchKey(BlockPos pos) {return stationKey("batch")+"."+pos.toShortString();}
    int furnaceReadyTick() {return furnace==null?0:batches.ready(b.memory,batchKey(furnace));}
    void deferBatch(BlockPos pos) {
        if(pos!=null) batches.defer(b.memory,batchKey(pos),ticks+600);
    }
    private void observedBatch(int deadline) {
        if(furnace!=null) batches.observed(b.memory,batchKey(furnace),deadline);
    }
    void recallBatch() {
        if(c.world==null || c.player==null) return;
        BlockPos best=null;
        var candidates=new LinkedHashSet<>(placedStations(stationKey("furnace")));
        for(String raw:FurnaceBatches.pendingPositions(b.memory,stationKey("batch"))) {
            var pos=parsePos(raw);
            if(pos!=null) candidates.add(pos);
        }
        for(var pos:candidates) {
            int due=batches.ready(b.memory,batchKey(pos));
            if(due<=0 || due>ticks || !isLocallyAccessible(pos,64) || !c.world.isChunkLoaded(pos)) continue;
            if(!c.world.getBlockState(pos).isOf(Blocks.FURNACE)) {
                batches.observed(b.memory,batchKey(pos),0);
                continue;
            }
            if(best==null || c.player.getBlockPos().getSquaredDistance(pos)<c.player.getBlockPos().getSquaredDistance(best))
                best=pos;
        }
        if(best!=null) furnace=best;
    }

    String pendingChestMode="";
    boolean chestDone;
    int benchTicks, furnaceTicks, chestTicks;

    final Map<Integer,Integer> bredUntilTick=new HashMap<>();
    final Map<BlockPos,Map<String,Integer>> chestCache=new HashMap<>();

    int ticks, waitUntil, trips;
    int lastMineTick=-100;
    double lastExploreAngle=Double.NaN;
    int lastExploreTick=-9999;
    int emptyFoodExplores=0;
    String phase="";

    SkillContext(MinecraftClient client,Brain brain,boolean allowWorldModify) {
        this.c=client;
        this.b=brain;
        this.allowWorldModify=allowWorldModify;
        loadLandmarks();
    }

    void loadLandmarks() {
        if(table==null) table=parsePos(b.memory.getProperty("camp"));
        if(home==null) home=parsePos(b.memory.getProperty("shelter"));
        if(furnace==null) furnace=parsePos(b.memory.getProperty("furnace"));
        if(bed==null) bed=parsePos(b.memory.getProperty("bed"));
        if(bed!=null && bed.toShortString().equals(b.memory.getProperty("bedBound",""))) bedBound=true;
        if(chest==null) chest=parsePos(b.memory.getProperty("chest"));
        if(mineEntrance==null) mineEntrance=parsePos(b.memory.getProperty("mine"));
        if(farm==null) farm=parsePos(b.memory.getProperty("farm"));
        if(deathPos==null) {
            deathPos=parsePos(b.memory.getProperty("deathPos"));
            try { deathEpochSec=Long.parseLong(b.memory.getProperty("deathEpoch","0")); }
            catch(NumberFormatException ignored) { deathEpochSec=0; }
        }
    }

    void markBedBound(BlockPos pos) {
        if(pos==null) return;
        bed=pos;
        bedBound=true;
        b.memory.setProperty("bed",pos.toShortString());
        b.memory.setProperty("bedBound",pos.toShortString());
    }

    boolean hasRecentDeathLoot() {
        loadLandmarks();
        if(deathPos==null || c.player==null) return false;
        long age=(System.currentTimeMillis()/1000L)-deathEpochSec;
        if(age<0 || age>240) { clearDeathLoot(); return false; }
        double sq=c.player.getBlockPos().getSquaredDistance(deathPos);
        if(sq<=12) { clearDeathLoot(); return false; }
        return sq<=90*90;
    }

    void clearDeathLoot() {
        deathPos=null;
        deathEpochSec=0;
        b.memory.remove("deathPos");
        b.memory.remove("deathEpoch");
    }

    static BlockPos parsePos(String raw) {
        var cell=AStar.Cell.parse(raw);
        return cell==null?null:new BlockPos(cell.x(),cell.y(),cell.z());
    }

    private final Map<BlockPos,Integer> unreachableUntil=new HashMap<>();

    void reject(BlockPos pos) {
        if(pos==null) return;
        if(rejectedUntil.size()>256) rejectedUntil.entrySet().removeIf(e->ticks>=e.getValue());
        if(rejectedUntil.size()>256) rejectedUntil.clear();
        rejectedUntil.put(pos,ticks+600);
    }

    boolean isRejected(BlockPos pos) {
        if(pos==null) return false;
        Integer until=rejectedUntil.get(pos);
        if(until==null) return false;
        if(ticks>=until) { rejectedUntil.remove(pos); return false; }
        return true;
    }

    /** Temporarily marks a station (table/furnace/bed/chest) unreachable so Steve doesn't loop 30x on a cliff-blocked station. */
    void markStationUnreachable(BlockPos pos,int durationTicks) {
        if(pos==null) return;
        if(unreachableUntil.size()>64) unreachableUntil.clear();
        unreachableUntil.put(pos,ticks+durationTicks);
        if(c.world!=null && pos.equals(furnace))
            FurnaceBatches.failedRoute(b.memory,routeKey(pos),c.world.getTime());
    }

    private String routeKey(BlockPos pos) {return stationKey("furnaceRoute")+"."+pos.toShortString();}
    private boolean failedFurnace(String kind,BlockPos pos) {
        return "furnace".equals(kind) && FurnaceBatches.seekAlternative(b.memory,routeKey(pos),c.world.getTime());
    }

    boolean isStationUnreachable(BlockPos pos) {
        if(pos==null) return false;
        if(c.world!=null && c.world.getTime()<FurnaceBatches.retryAt(b.memory,routeKey(pos))) return true;
        Integer until=unreachableUntil.get(pos);
        if(until==null) return false;
        if(ticks>=until) { unreachableUntil.remove(pos); return false; }
        return true;
    }

    static boolean isStationBlock(BlockState st) {
        if(st==null) return false;
        return st.isOf(Blocks.CRAFTING_TABLE) || st.isOf(Blocks.FURNACE) || st.isOf(Blocks.BLAST_FURNACE) ||
               st.isOf(Blocks.SMOKER) || st.isOf(Blocks.ANVIL) || st.isOf(Blocks.ENCHANTING_TABLE) ||
               st.isOf(Blocks.SMITHING_TABLE) || st.isIn(BlockTags.BEDS) || isStorageBlock(st);
    }

    private static boolean isProtectedStationBlock(BlockState st) {
        var b=st.getBlock();
        boolean moddedEntityStation=b instanceof net.minecraft.block.BlockEntityProvider &&
            !st.isReplaceable() &&
            !(b instanceof net.minecraft.block.PlantBlock) &&
            !(b instanceof net.minecraft.block.LeavesBlock) &&
            !(b instanceof net.minecraft.block.BrushableBlock) &&
            !st.isOf(Blocks.BEE_NEST) &&
            !(b instanceof net.minecraft.block.SpawnerBlock) &&
            !(b instanceof net.minecraft.block.SculkCatalystBlock) &&
            !(b instanceof net.minecraft.block.SculkShriekerBlock) &&
            !(b instanceof net.minecraft.block.SculkSensorBlock);
        return moddedEntityStation || st.isOf(Blocks.CRAFTING_TABLE) || b instanceof net.minecraft.block.AbstractFurnaceBlock ||
            isStorageBlock(st) || st.isIn(BlockTags.BEDS) || st.isOf(Blocks.COMPOSTER) ||
            b instanceof net.minecraft.block.AnvilBlock || st.isOf(Blocks.LECTERN) ||
            st.isOf(Blocks.ENCHANTING_TABLE) || st.isOf(Blocks.BREWING_STAND) ||
            st.isOf(Blocks.BELL) || b instanceof net.minecraft.block.DoorBlock;
    }

    private static boolean isStructureMarker(BlockState st) {
        if(isProtectedStationBlock(st)) return true;
        var b=st.getBlock();
        String path=Registries.BLOCK.getId(b).getPath();
        return b instanceof net.minecraft.block.StairsBlock || b instanceof net.minecraft.block.SlabBlock ||
            b instanceof net.minecraft.block.FenceBlock || b instanceof net.minecraft.block.FenceGateBlock ||
            b instanceof net.minecraft.block.WallBlock || b instanceof net.minecraft.block.PaneBlock ||
            st.isIn(BlockTags.PLANKS) || path.startsWith("stripped_") || path.endsWith("_wood") ||
            st.isOf(Blocks.GLASS) || st.isOf(Blocks.HAY_BLOCK) ||
            st.isOf(Blocks.TORCH) || st.isOf(Blocks.WALL_TORCH) || st.isOf(Blocks.LANTERN) ||
            st.isOf(Blocks.SOUL_LANTERN) || st.isOf(Blocks.BOOKSHELF) || st.isOf(Blocks.COBBLESTONE_WALL);
    }

    boolean isProtected(BlockPos q) {
        if(mindset!=null && mindset.activeBuild!=null && mindset.activeBuild.hasAnchor) {
            var bp=mindset.activeBuild;
            if(q.getX()>=bp.anchorX-1 && q.getX()<=bp.anchorX+bp.widthX() &&
               q.getY()>=bp.anchorY-1 && q.getY()<=bp.anchorY+bp.layers.size() &&
               q.getZ()>=bp.anchorZ-1 && q.getZ()<=bp.anchorZ+bp.depthZ()) return true;
        }
        if(home!=null && q.getSquaredDistance(home)<17 ||
           table!=null && q.getSquaredDistance(table)<7 ||
           furnace!=null && q.getSquaredDistance(furnace)<5 ||
           bed!=null && q.getSquaredDistance(bed)<6 ||
           chest!=null && q.getSquaredDistance(chest)<5) return true;
        // Ownership safeguard: never break station floors or village/player/modded structure blocks!
        if(c!=null && c.world!=null && c.world.isChunkLoaded(q)) {
            boolean supportsStation=isProtectedStationBlock(c.world.getBlockState(q)) || isProtectedStationBlock(c.world.getBlockState(q.up()));
            boolean nearMarker=false;
            if(!supportsStation) {
                for(int dx=-2;dx<=2 && !nearMarker;dx++) {
                    for(int dz=-2;dz<=2 && !nearMarker;dz++) {
                        for(int dy=-1;dy<=2 && !nearMarker;dy++) {
                            if(dx==0 && dy==0 && dz==0) continue;
                            var nb=q.add(dx,dy,dz);
                            if(c.world.isChunkLoaded(nb) && isStructureMarker(c.world.getBlockState(nb))) {
                                if(Math.abs(dx)<=1 && Math.abs(dz)<=1 && dy>=0 && isProtectedStationBlock(c.world.getBlockState(nb))) {
                                    supportsStation=true;
                                }
                                nearMarker=true;
                            }
                        }
                    }
                }
            }
            if(PastureRules.isForeignStructureProtected(supportsStation,nearMarker,false)) return true;
        }
        return false;
    }

    // ----------------- Locality-Aware Station Checks -----------------

    boolean isLocallyAccessible(BlockPos station,int radius) {
        if(station==null || isStationUnreachable(station) || c.player==null || c.world==null) return false;
        var p=c.player.getBlockPos();
        if(p.getSquaredDistance(station)>(long)radius*radius) return false;
        // Ignore legacy stations perched on tree canopies (leaves) so Alden stays on real ground!
        if(c.world.isChunkLoaded(station) && c.world.getBlockState(station.down()).isIn(BlockTags.LEAVES)) return false;
        // A station 6+ blocks vertically above/below while underground is not locally reachable without climbing!
        if(!c.world.isSkyVisible(p) && Math.abs(station.getY()-p.getY())>5) {
            // A batch one floor down may be accessible by stairs. Require a real route at interaction time.
            if(Math.abs(station.getY()-p.getY())>12 || batches.ready(b.memory,batchKey(station))<=0) return false;
        }
        return true;
    }

    boolean hasLocalWorkbench() { return hasWorkbenchWithin(64); }
    boolean hasWorkbenchWithin(int radius) {
        loadLandmarks();
        // A table in hand reach wins over an older station remembered across the wall.
        if(table!=null && isLocallyAccessible(table,radius) && c.world.isChunkLoaded(table) &&
           c.world.getBlockState(table).isOf(Blocks.CRAFTING_TABLE) &&
           visibleBlockHitFrom(c.player.getEyePos(),table,3.8)!=null) return true;
        if(playerMemory!=null) {
            var known=playerMemory.workbench(this,radius);
            if(known!=null) {table=known;return true;}
        }
        if(isLocallyAccessible(table,radius)) {
            if(!c.world.isChunkLoaded(table) || c.world.getBlockState(table).isOf(Blocks.CRAFTING_TABLE)) return true;
        }
        var found=findNearestBlock(st->st.isOf(Blocks.CRAFTING_TABLE),Math.min(28,radius));
        if(found!=null && isLocallyAccessible(found,radius)) { table=found; return true; }
        return false;
    }

    // Brain files are per player and server. Retain exact placement receipts by
    // dimension; ordinary observed stations are not evidence of ownership.
    private final Map<String,LinkedHashSet<BlockPos>> stationCache=new HashMap<>();
    private String stationKey(String kind) {
        return "placed."+c.world.getRegistryKey().getValue()+"."+kind;
    }
    private LinkedHashSet<BlockPos> placedStations(String key) {
        return stationCache.computeIfAbsent(key,k->{
            var positions=new LinkedHashSet<BlockPos>();
            for(String entry:b.memory.getProperty(k,"").split(";")){
                if(entry.isBlank()) continue;
                var pos=parsePos(entry);
                if(pos!=null) positions.add(pos);
            }
            return positions;
        });
    }
    private void persistStations(String key,Set<BlockPos> positions) {
        b.memory.setProperty(key,String.join(";",positions.stream().map(BlockPos::toShortString).toList()));
    }
    void placedStation(String kind,BlockPos pos) {
        var key=stationKey(kind);
        var positions=placedStations(key);
        positions.remove(pos);
        positions.add(pos.toImmutable());
        if(positions.size()>64) positions.removeFirst();
        persistStations(key,positions);
        b.memory.setProperty(kind,pos.toShortString());
        if("furnace".equals(kind)) {
            furnace=pos;
            b.memory.remove(routeKey(pos));
        } else chest=pos;
    }
    private BlockPos priorStation(String kind,int radius) {
        if(c.world==null || c.player==null) return null;
        var key=stationKey(kind);
        var positions=placedStations(key);
        var here=c.player.getBlockPos();
        BlockPos best=null;
        boolean changed=false;
        for(var it=positions.iterator();it.hasNext();) {
            var pos=it.next();
            if(!isLocallyAccessible(pos,radius) || !c.world.isChunkLoaded(pos)) continue;
            var state=c.world.getBlockState(pos);
            if(!("furnace".equals(kind)?state.isOf(Blocks.FURNACE):isStorageBlock(state))){
                it.remove(); changed=true; continue;
            }
            if(best==null || here.getSquaredDistance(pos)<here.getSquaredDistance(best)) best=pos;
        }
        if(changed) persistStations(key,positions);
        return best;
    }

    /**
     * Deduplication check for station crafting (separate from active interaction reachability!):
     * True if an owned/known station of {@code kind} exists within {@code radius}, IGNORING temporary
     * unreachable cooldowns or an active furnaceReadyTick batch so transient obstacles never trigger station spam!
     */
    boolean hasKnownStationForDedup(String kind,int radius) {
        loadLandmarks();
        if(c.player==null || c.world==null) return false;
        var pos=c.player.getBlockPos();
        double r2=(double)radius*radius;
        BlockPos primary=switch(kind) {
            case "table" -> table;
            case "furnace" -> furnace;
            case "chest" -> chest;
            case "bed" -> bed;
            default -> null;
        };
        if(primary!=null && !failedFurnace(kind,primary) && pos.getSquaredDistance(primary)<=r2) {
            boolean matches=!c.world.isChunkLoaded(primary) || switch(kind) {
                case "table" -> c.world.getBlockState(primary).isOf(Blocks.CRAFTING_TABLE);
                case "furnace" -> c.world.getBlockState(primary).isOf(Blocks.FURNACE);
                case "chest" -> isStorageBlock(c.world.getBlockState(primary));
                case "bed" -> c.world.getBlockState(primary).isIn(BlockTags.BEDS);
                default -> false;
            };
            if(matches) return true;
        }
        if(playerMemory!=null) {
            var mem=playerMemory.rememberedStation(c,kind);
            if(mem!=null && !failedFurnace(kind,mem) && pos.getSquaredDistance(mem)<=r2) return true;
        }
        if("furnace".equals(kind) || "chest".equals(kind)) {
            var list=placedStations(stationKey(kind));
            if(list!=null) {
                for(var cand:list) {
                    if(cand==null || failedFurnace(kind,cand) || pos.getSquaredDistance(cand)>r2 || !c.world.isChunkLoaded(cand)) continue;
                    var state=c.world.getBlockState(cand);
                    if("furnace".equals(kind)?state.isOf(Blocks.FURNACE):isStorageBlock(state)) return true;
                }
            }
        }
        return switch(kind) {
            case "table" -> hasWorkbenchWithin(radius);
            case "furnace" -> hasFurnaceWithin(radius);
            case "chest" -> hasChestWithin(radius);
            case "bed" -> hasBedWithin(radius);
            default -> false;
        };
    }

    boolean hasLocalFurnace() { return hasFurnaceWithin(64); }
    boolean hasFurnaceWithin(int radius) {
        loadLandmarks();
        // Ownership safeguard: only interact with furnaces placed/owned by this bot — never hijack unknown village/player furnaces!
        if(isLocallyAccessible(furnace,radius)) {
            if(!c.world.isChunkLoaded(furnace) || c.world.getBlockState(furnace).isOf(Blocks.FURNACE)) return true;
        }
        // A short-range proximity query must not redirect an active batch.
        if(furnaceReadyTick()>0 && isLocallyAccessible(furnace,64) && c.world.isChunkLoaded(furnace) &&
           c.world.getBlockState(furnace).isOf(Blocks.FURNACE)) return false;
        var alternative=priorStation("furnace",radius);
        if(alternative==null) return false;
        furnace=alternative;
        return true;
    }

    // Temporary use only. Do not overwrite the personal bed, home or station memory.
    boolean freeBed(BlockPos pos) {
        if(pos==null || !c.world.getDimension().bedWorks() || !c.world.isChunkLoaded(pos)) return false;
        var st=c.world.getBlockState(pos);
        return st.isIn(BlockTags.BEDS) && st.contains(net.minecraft.block.BedBlock.OCCUPIED) &&
            !st.get(net.minecraft.block.BedBlock.OCCUPIED);
    }
    BlockPos sleepTarget() {
        if(hasLocalBed() && freeBed(bed)) return bed;
        long time=c.world.getTimeOfDay();
        if(!c.world.getDimension().bedWorks() || !PastureRules.villageBedAvailable(time,false,true,true)) return null;
        var villagers=c.world.getEntitiesByClass(net.minecraft.entity.passive.VillagerEntity.class,
            c.player.getBoundingBox().expand(36,10,36),v->v.isAlive());
        if(villagers.isEmpty()) return null;
        return findNearestBlockPos((q,st)->st.isIn(BlockTags.BEDS) && freeBed(q) &&
            st.get(net.minecraft.block.BedBlock.PART)==net.minecraft.block.enums.BedPart.HEAD &&
            PastureRules.villageBedAvailable(time,false,
                villagers.stream().anyMatch(v->v.getBlockPos().getSquaredDistance(q)<=16*16),
                isLocallyAccessible(q,20) && Math.abs(q.getY()-c.player.getBlockY())<=3),20);
    }
    boolean hasLocalBed() { return hasBedWithin(85); }
    boolean hasBedWithin(int radius) {
        loadLandmarks();
        // Ownership safeguard: only use beds placed/bound by this bot — never auto-adopt foreign village or player beds!
        if(isLocallyAccessible(bed,radius)) {
            if(!c.world.isChunkLoaded(bed) || c.world.getBlockState(bed).isIn(BlockTags.BEDS)) return true;
        }
        return false;
    }

    boolean hasLocalChest() { return hasChestWithin(64); }
    boolean hasChestWithin(int radius) {
        loadLandmarks();
        // Ownership safeguard: ONLY interact with chests placed/owned by this bot — never loot unknown village or player containers!
        if(isLocallyAccessible(chest,radius)) {
            if(!c.world.isChunkLoaded(chest) || isStorageBlock(c.world.getBlockState(chest))) return true;
        }
        var alternative=priorStation("chest",radius);
        if(alternative==null) return false;
        chest=alternative;
        return true;
    }

    static boolean isStorageBlock(BlockState st) {
        return st.getBlock() instanceof ChestBlock || st.isOf(Blocks.BARREL);
    }

    boolean hasLocalShelter() {
        loadLandmarks();
        if(home==null || c.player==null || c.player.getBlockPos().getSquaredDistance(home)>96*96) return false;
        if(!ArchitectSkill.verifyShelterIntegrity(c.world,home)) {
            home=null;
            b.memory.remove("shelter");
            return false;
        }
        return true;
    }

    List<String> localStationsSummary() {
        var list=new ArrayList<String>();
        var p=c.player.getBlockPos();
        if(hasLocalWorkbench() && table!=null) list.add("crafting_table ("+(int)Math.round(Math.sqrt(p.getSquaredDistance(table)))+"m)");
        if(hasLocalFurnace() && furnace!=null) list.add("furnace ("+(int)Math.round(Math.sqrt(p.getSquaredDistance(furnace)))+"m)");
        if(hasLocalChest() && chest!=null) list.add("chest ("+(int)Math.round(Math.sqrt(p.getSquaredDistance(chest)))+"m)");
        if(hasLocalBed() && bed!=null) list.add("bed ("+(int)Math.round(Math.sqrt(p.getSquaredDistance(bed)))+"m)");
        if(hasLocalShelter() && home!=null) list.add("shelter ("+(int)Math.round(Math.sqrt(p.getSquaredDistance(home)))+"m)");
        if(farm!=null && p.getSquaredDistance(farm)<=96*96) list.add("farm ("+(int)Math.round(Math.sqrt(p.getSquaredDistance(farm)))+"m)");
        return list;
    }

    PlayerMemoryBridge playerMemory;

    // A recent harvest may update farm to a satellite patch. Navigate to the same
    // persistent main field used by the planner and the tilling scan.
    BlockPos mainFarmTarget() {
        var main=playerMemory==null?null:playerMemory.rememberedFarm(c);
        return main!=null?main:farm;
    }

    /**
     * Distinguishes a genuine underground cave/mine shaft from standing under a forest tree canopy (birch/oak/dark oak)
     * or inside a small surface structure! Prevents false mine:surface calls at Y=63..76 under trees.
     */
    boolean isTrulyUnderground() {
        if(c.world==null || c.player==null) return false;
        var w=c.world;
        var pos=c.player.getBlockPos();
        if(w.isSkyVisible(pos)) {
            // Even when a narrow staircase skylight opens overhead, being down inside a quarry pit (Y<=58, not on open surface)
            // IS underground so mine:descend can continue deeper and mine:surface can climb back out!
            return pos.getY()<=58 && !Skills.EscapeSkill.onOpenSurface(w,pos);
        }
        int skyLight=w.getLightLevel(net.minecraft.world.LightType.SKY,pos);
        if(skyLight>=7 && pos.getY()>=60) return false;
        for(int dy=1;dy<=12;dy++) {
            var q=pos.up(dy);
            if(!w.isChunkLoaded(q)) break;
            var st=w.getBlockState(q);
            if(st.isAir() || st.isReplaceable()) continue;
            if(st.isIn(BlockTags.LEAVES) || st.isIn(BlockTags.LOGS)) return false;
            if(pos.getY()>=60 && (w.isSkyVisible(q.up()) || w.isSkyVisible(q.up(2)))) return false;
            break;
        }
        if(pos.getY()>=60) {
            for(int r=2;r<=5;r+=3) {
                if(w.isSkyVisible(pos.north(r)) || w.isSkyVisible(pos.south(r)) ||
                   w.isSkyVisible(pos.east(r)) || w.isSkyVisible(pos.west(r))) return false;
            }
        }
        return true;
    }

    BlockPos campAnchor() {
        loadLandmarks();
        // Prefer active operational cluster (remembered farm with nearby bed/furnace/table) over a stale faraway scouted site!
        BlockPos activeFarm=playerMemory!=null?playerMemory.rememberedFarm(c):farm;
        if(activeFarm!=null) {
            BlockPos activeStation=null;
            if(bed!=null && bed.getSquaredDistance(activeFarm)<=64*64) activeStation=bed;
            else if(furnace!=null && furnace.getSquaredDistance(activeFarm)<=64*64) activeStation=furnace;
            else if(table!=null && table.getSquaredDistance(activeFarm)<=64*64) activeStation=table;
            if(activeStation!=null) {
                boolean siteFar=mindset==null || !mindset.hasScoutedSite ||
                    activeFarm.getSquaredDistance(mindset.siteX,mindset.siteY,mindset.siteZ)>96*96;
                if(siteFar) return activeStation;
            }
        }
        // If the player has moved to a newer scouted homestead with stations/builds >20m away from an old starter box, anchor camp there!
        if(mindset!=null && mindset.hasScoutedSite && mindset.siteY>=55) {
            var site=new BlockPos(mindset.siteX,mindset.siteY,mindset.siteZ);
            boolean hasSiteActivity=(mindset.activeBuild!=null && mindset.activeBuild.isHome) ||
                (furnace!=null && furnace.getSquaredDistance(site)<=24*24) ||
                (chest!=null && chest.getSquaredDistance(site)<=24*24) ||
                (table!=null && table.getSquaredDistance(site)<=24*24);
            if(hasSiteActivity && (home==null || home.getSquaredDistance(site)>20*20)) return site;
        }
        if(home!=null) return home;
        var base=playerMemory==null?null:playerMemory.camp(c);
        if(base!=null) return base;
        if(table!=null && c.world!=null && c.world.isChunkLoaded(table) &&
           c.world.getBlockState(table.down()).isIn(BlockTags.LEAVES)) return null;
        return table;
    }

    int campDistance() {
        BlockPos anchor=campAnchor();
        if(anchor==null || c.player==null) return -1;
        return (int)Math.round(Math.sqrt(c.player.getBlockPos().getSquaredDistance(anchor)));
    }

    // ----------------- Universal Block & Ore Classification (Vanilla + Modded!) -----------------

    static String classifyResource(BlockState st) {
        if(st==null || st.isAir() || Walk.hazard(st)) return null;
        String path=Registries.BLOCK.getId(st.getBlock()).getPath();
        if(st.isIn(BlockTags.LOGS)) {
            // Exclude stripped logs & bark-all-sides *_wood/*_hyphae (finished structure timbers, never natural trees!).
            if(path.startsWith("stripped_") || path.endsWith("_wood") || path.endsWith("_hyphae")) return null;
            return "logs";
        }
        if(st.isIn(BlockTags.DIAMOND_ORES)) return "diamond_ore";
        if(st.isIn(BlockTags.IRON_ORES)) return "iron_ore";
        if(st.isIn(BlockTags.COAL_ORES)) return "coal_ore";
        if(st.isIn(BlockTags.GOLD_ORES)) return "gold_ore";
        if(st.isIn(BlockTags.COPPER_ORES)) return "copper_ore";
        if(st.isIn(BlockTags.REDSTONE_ORES)) return "redstone_ore";
        if(st.isIn(BlockTags.LAPIS_ORES)) return "lapis_ore";
        if(st.isIn(BlockTags.EMERALD_ORES)) return "emerald_ore";
        if(st.isOf(Blocks.STONE) || st.isOf(Blocks.COBBLESTONE) || st.isOf(Blocks.DEEPSLATE)) return "stone";
        if(path.endsWith("_ore")) return path.startsWith("deepslate_")?path.substring("deepslate_".length()):path;
        return null;
    }

    static boolean isOre(BlockState st) {
        String label=classifyResource(st);
        return label!=null && label.endsWith("_ore");
    }

    BlockPos findNearestBlock(Predicate<BlockState> pred,int radius) {
        return findNearestBlockPos((pos,st)->pred.test(st),radius);
    }

    BlockPos findNearestBlockPos(java.util.function.BiPredicate<BlockPos,BlockState> pred,int radius) {
        if(c.world==null || c.player==null) return null;
        var origin=c.player.getBlockPos();
        BlockPos best=null;
        double bestSq=Double.POSITIVE_INFINITY;
        for(int dx=-radius;dx<=radius;dx++) {
            for(int dz=-radius;dz<=radius;dz++) {
                int dist2=dx*dx+dz*dz;
                if(dist2>radius*radius || dist2>bestSq) continue;
                for(int dy=-6;dy<=8;dy++) {
                    var q=origin.add(dx,dy,dz);
                    if(isRejected(q) || !c.world.isChunkLoaded(q)) continue;
                    var st=c.world.getBlockState(q);
                    if(st.isAir()) continue;
                    if(pred.test(q,st)) {
                        double sq=origin.getSquaredDistance(q);
                        if(sq<bestSq) { bestSq=sq; best=q; }
                    }
                }
            }
        }
        return best;
    }

    static boolean isBlockExposed(net.minecraft.world.World w,BlockPos q) {
        for(var d:net.minecraft.util.math.Direction.values()) {
            var nb=q.offset(d);
            if(!w.isChunkLoaded(nb)) continue;
            var st=w.getBlockState(nb);
            if(st.isAir() || (st.isReplaceable() && st.getFluidState().isEmpty())) return true;
        }
        return false;
    }

    /** Matches GatherSkill exposure: exposed on top or a horizontal side (never a cave-ceiling block only open underneath!). */
    static boolean isBlockGatherExposed(net.minecraft.world.World w,BlockPos q) {
        var up=q.up();
        if(w.isChunkLoaded(up)) {
            var ust=w.getBlockState(up);
            if(ust.isAir() || (ust.isReplaceable() && ust.getFluidState().isEmpty())) return true;
        }
        for(var d:net.minecraft.util.math.Direction.Type.HORIZONTAL) {
            var nb=q.offset(d);
            if(!w.isChunkLoaded(nb)) continue;
            var st=w.getBlockState(nb);
            if(st.isAir() || (st.isReplaceable() && st.getFluidState().isEmpty())) return true;
        }
        return false;
    }

    /** Scans loaded area and returns nearest distances to survival blocks, ores, crops, and stations. */
    List<String> scanNearbyBlocks(int radius) {
        if(c.world==null || c.player==null) return List.of();
        var origin=c.player.getBlockPos();
        boolean under=!c.world.isSkyVisible(origin);
        int effRad=under?Math.min(radius,20):radius;
        int step=under?1:2;
        int dyMin=under?-8:-5, dyMax=under?10:8;
        var nearest=new LinkedHashMap<String,Integer>();
        for(int dx=-effRad;dx<=effRad;dx+=step) {
            for(int dz=-effRad;dz<=effRad;dz+=step) {
                for(int dy=dyMin;dy<=dyMax;dy++) {
                    var q=origin.add(dx,dy,dz);
                    if(!c.world.isChunkLoaded(q)) continue;
                    var st=c.world.getBlockState(q);
                    if(st.isAir()) continue;
                    String label=classifyResource(st);
                    if(label==null) {
                        if(st.getBlock() instanceof CropBlock crop) label=crop.isMature(st)?"mature_crops":"crops";
                        else if(st.isOf(Blocks.FARMLAND)) label="farmland";
                        else if(st.isOf(Blocks.CRAFTING_TABLE)) label="crafting_table";
                        else if(st.isOf(Blocks.FURNACE)) label="furnace";
                        else if(st.isIn(BlockTags.BEDS)) label="bed";
                        else if(isStorageBlock(st)) label="chest";
                        else if(st.isOf(Blocks.WATER)) label="water";
                    }
                    if(label!=null) {
                        if(st.isToolRequired() && !hasSuitableToolFor(st)) label=label+"[locked]";
                        int d=(int)Math.round(Math.sqrt(origin.getSquaredDistance(q)));
                        nearest.merge(label,d,Math::min);
                    }
                }
            }
        }
        var out=new ArrayList<String>();
        nearest.entrySet().stream().sorted(Map.Entry.comparingByValue()).limit(8)
            .forEach(e->out.add(e.getKey()+" ("+e.getValue()+"m)"));
        return out;
    }

    /** True when Steve already holds abundant reserves of a common bulk resource (fuel coal/torches, stone, or logs). */
    private int oreBagTick=Integer.MIN_VALUE, oreFreeSlots;
    private final Map<String,Integer> oreBag=new HashMap<>();

    boolean isResourceSaturated(String label) {
        if("coal_ore".equals(label)) return count(Items.COAL)+count(Items.CHARCOAL)>=48 || count(Items.TORCH)>=24;
        if(label!=null && label.endsWith("_ore")) {
            // Shared by the many candidate blocks in a scan.
            if(oreBagTick!=ticks) {
                oreBagTick=ticks;
                oreBag.clear();
                oreFreeSlots=0;
                for(var stack:c.player.getInventory().main) {
                    if(stack.isEmpty()) oreFreeSlots++;
                    else oreBag.merge(Registries.ITEM.getId(stack.getItem()).getPath(),stack.getCount(),Integer::sum);
                }
            }
            return ProjectProgress.oreReserveMet(label,oreBag,oreFreeSlots);
        }
        if("stone".equals(label)) return count(Items.COBBLESTONE)+count(Items.COBBLED_DEEPSLATE)>=64;
        if("logs".equals(label)) {
            int logs=countTag(ItemTags.LOGS), planks=countTag(ItemTags.PLANKS);
            return logs>=32 || (logs>=12 && logs*4+planks>=96);
        }
        return false;
    }

    /** Returns gatherable resource names (logs, stone, ALL vanilla + modded ores) that Steve has a suitable tool for right now! */
    List<String> scanGatherableResources(int radius) {
        if(c.world==null || c.player==null) return List.of();
        var origin=c.player.getBlockPos();
        boolean under=!c.world.isSkyVisible(origin);
        int effRad=under?Math.min(radius,18):radius;
        int step=under?1:2;
        int dyMin=under?-6:-5, dyMax=under?8:8;
        var nearest=new LinkedHashMap<String,Integer>();
        for(int dx=-effRad;dx<=effRad;dx+=step) {
            for(int dz=-effRad;dz<=effRad;dz+=step) {
                for(int dy=dyMin;dy<=dyMax;dy++) {
                    var q=origin.add(dx,dy,dz);
                    if(isRejected(q) || isProtected(q) || !c.world.isChunkLoaded(q)) continue;
                    var st=c.world.getBlockState(q);
                    if(st.isAir() || Walk.hazard(st) || st.getHardness(c.world,q)<0) continue;
                    String label=classifyResource(st);
                    if(label==null || isResourceSaturated(label)) continue;
                    if(st.isToolRequired() && !hasSuitableToolFor(st)) continue;
                    if(isOre(st)) {
                        if(!isBlockGatherExposed(c.world,q) || !RecipeEngine.isUsefulOreResource(c,label)) continue;
                        // On open surface, skip buried cave-pocket ores far away (only advertise surface-visible or <=16m ores!).
                        if(!under && !c.world.isSkyVisible(q.up()) && origin.getSquaredDistance(q)>16*16) continue;
                    }
                    int d=(int)Math.round(Math.sqrt(origin.getSquaredDistance(q)));
                    nearest.merge(label,d,Math::min);
                }
            }
        }
        // Rank rare ores ahead of plain stone when underground.
        return nearest.entrySet().stream()
            .sorted((a,b)->{
                int pa=resourcePriority(a.getKey()), pb=resourcePriority(b.getKey());
                if(pa!=pb) return Integer.compare(pb,pa);
                return Integer.compare(a.getValue(),b.getValue());
            })
            .map(Map.Entry::getKey)
            .toList();
    }

    private static int resourcePriority(String res) {
        if("diamond_ore".equals(res) || "emerald_ore".equals(res)) return 100;
        if("iron_ore".equals(res) || "gold_ore".equals(res)) return 90;
        if("coal_ore".equals(res) || "redstone_ore".equals(res) || "lapis_ore".equals(res)) return 80;
        if("copper_ore".equals(res)) return 30;
        if(res.endsWith("_ore")) return 85;
        if("logs".equals(res)) return 70;
        return 50;
    }

    boolean hasSuitableToolFor(BlockState st) {
        if(!st.isToolRequired()) return true;
        for(var s:c.player.getInventory().main) if(s.isSuitableFor(st)) return true;
        return false;
    }

    void label(String activity) {
        Journal.activity=activity;
        if(!phase.equals(activity)) {
            phase=activity;
            System.out.println("OUTING "+phase+" at "+c.player.getBlockPos().toShortString());
        }
        if(ticks%10==1) c.inGameHud.setOverlayMessage(Text.literal(Mind.BOT_NAME+"  |  "+phase),false);
    }

    /** Camera-independent eye raycast toward a block (100% immune to ShoulderSurfing / third-person crosshair shift!). */
    net.minecraft.util.hit.BlockHitResult eyeRaycast(BlockPos target) {
        if(c.player==null || c.world==null || target==null) return null;
        return eyeRaycast(target.toCenterPos());
    }

    net.minecraft.util.hit.BlockHitResult eyeRaycast(net.minecraft.util.math.Vec3d dst) {
        if(c.player==null || c.world==null || dst==null) return null;
        var eye=c.player.getEyePos();
        var hit=c.world.raycast(new net.minecraft.world.RaycastContext(
            eye, dst, net.minecraft.world.RaycastContext.ShapeType.OUTLINE,
            net.minecraft.world.RaycastContext.FluidHandling.NONE, c.player));
        return hit.getType()==net.minecraft.util.hit.HitResult.Type.BLOCK?hit:null;
    }

    /**
     * Returns an unobstructed BlockHitResult hitting {@code target} from eye position {@code eye} within {@code maxDist}.
     * Probes block center plus visible top/side faces facing {@code eye} so stations behind solid walls never pass arrival checks!
     */
    net.minecraft.util.hit.BlockHitResult visibleBlockHitFrom(net.minecraft.util.math.Vec3d eye,BlockPos target,double maxDist) {
        if(c.player==null || c.world==null || eye==null || target==null) return null;
        var center=target.toCenterPos();
        if(eye.distanceTo(center)>maxDist+0.55) return null;
        net.minecraft.util.math.Vec3d[] probes={
            center,
            center.add(0,0.42,0),
            center.add(eye.x>=center.x?0.45:-0.45,0,0),
            center.add(0,0,eye.z>=center.z?0.45:-0.45)
        };
        for(var pt:probes) {
            if(eye.distanceTo(pt)>maxDist) continue;
            var hit=c.world.raycast(new net.minecraft.world.RaycastContext(
                eye, pt, net.minecraft.world.RaycastContext.ShapeType.OUTLINE,
                net.minecraft.world.RaycastContext.FluidHandling.NONE, c.player));
            if(hit.getType()==net.minecraft.util.hit.HitResult.Type.BLOCK && hit.getBlockPos().equals(target)) {
                return hit;
            }
        }
        return null;
    }

    boolean canReachBlockFrom(BlockPos standPos,BlockPos target,double maxEyeDist) {
        if(standPos==null || target==null) return false;
        return visibleBlockHitFrom(net.minecraft.util.math.Vec3d.ofBottomCenter(standPos).add(0,1.62,0),target,maxEyeDist)!=null;
    }

    boolean isActivelyMining() { return ticks-lastMineTick<=4; }

    /** Camera-independent survival block breaking via interactionManager (respects tool speed & mining time, immune to ShoulderSurfing!). */
    boolean mineBlock(BlockPos pos,net.minecraft.util.math.Direction side) {
        if(c.player==null || c.interactionManager==null || pos==null) return false;
        var s=side!=null?side:net.minecraft.util.math.Direction.UP;
        boolean ok=c.interactionManager.updateBlockBreakingProgress(pos,s);
        if(!ok) ok=c.interactionManager.attackBlock(pos,s);
        c.player.swingHand(net.minecraft.util.Hand.MAIN_HAND);
        lastMineTick=ticks;
        return ok;
    }

    void intent(String task,String caption) {
        if(!Journal.project.equals(task)) {
            Journal.project=task;
            Journal.say("Plan",caption);
        }
    }

    // ----------------- Universal Tool & Inventory Helpers -----------------

    int count(Item item) { return c.player.getInventory().count(item); }

    int countTag(TagKey<Item> tag) {
        int total=0;
        for(var s:c.player.getInventory().main) if(s.isIn(tag)) total+=s.getCount();
        return total;
    }

    int freeInventorySlots() {
        int free=0;
        for(var s:c.player.getInventory().main) if(s.isEmpty()) free++;
        return free;
    }

    private int lastBulkDropTick=-200;

    /**
     * Universal backpack hygiene: keeps free slots open so Steve can always pick up ores, food, and crafted tools.
     * Priority ladder: (1) surplus bulk terrain >=128, (2) junk clutter + dominated obsolete wooden tools,
     * (3) emergency bulk terrain >=64 or duplicate hoes at 0 free slots. Never drops best tools, ores, ingots, food, or stations.
     */
    boolean dropExcessBulkIfFull(int minFreeSlots) {
        if(c.player==null || c.currentScreen!=null || c.player.currentScreenHandler!=c.player.playerScreenHandler) return false;
        if(freeInventorySlots()>=minFreeSlots) return false;
        if(ticks-lastBulkDropTick<40) return false;
        var h=c.player.playerScreenHandler;
        var inv=c.player.getInventory();
        int dropSlot=-1;
        // 1. Prefer dropping surplus stacks of bulk terrain blocks when already carrying >= 128 of that exact block!
        for(int i=9;i<=44;i++) {
            var s=h.getSlot(i).getStack();
            if(s.isEmpty()) continue;
            var item=s.getItem();
            boolean bulkTerrain=item==Items.COBBLESTONE || item==Items.COBBLED_DEEPSLATE || item==Items.DIRT ||
                item==Items.SAND || item==Items.GRAVEL || item==Items.DIORITE || item==Items.GRANITE ||
                item==Items.ANDESITE || item==Items.TUFF || item==Items.NETHERRACK || item==Items.SANDSTONE;
            if(bulkTerrain && inv.count(item)>=128) { dropSlot=i; break; }
        }
        // Never sacrifice an edible crop, rare seed variant or named stack to free an output slot.
        if(dropSlot<0 && freeInventorySlots()<=1) {
            for(int i=9;i<=44;i++) {
                var s=h.getSlot(i).getStack();
                if(!s.isOf(Items.WHEAT_SEEDS) || s.contains(DataComponentTypes.CUSTOM_NAME) ||
                    s.contains(DataComponentTypes.FOOD)) continue;
                if(RecipePriorities.excessSeedStack(freeInventorySlots(),inv.count(s.getItem()),s.getCount(),s.getMaxCount())) {
                    dropSlot=i;
                    break;
                }
            }
        }
        // 2. When <=1 free slot, drop junk clutter or obsolete lower-tier tools (e.g. wooden_hoe when carrying stone_hoe)!
        if(dropSlot<0 && freeInventorySlots()<=1) {
            boolean hasBetterPick=bestPickaxeTier()>=2;
            boolean hasBetterSword=false, hasBetterAxe=false, hasBetterHoe=false;
            int hoeCount=0;
            for(var s:inv.main) {
                var it=s.getItem();
                if(it instanceof SwordItem && it!=Items.WOODEN_SWORD) hasBetterSword=true;
                if(it instanceof AxeItem && it!=Items.WOODEN_AXE) hasBetterAxe=true;
                if(it instanceof HoeItem) { hoeCount++; if(it!=Items.WOODEN_HOE) hasBetterHoe=true; }
            }
            for(int i=9;i<=44;i++) {
                var s=h.getSlot(i).getStack();
                if(s.isEmpty()) continue;
                var item=s.getItem();
                boolean junk=item==Items.ROTTEN_FLESH || item==Items.POISONOUS_POTATO || item==Items.SPIDER_EYE ||
                    item==Items.DIORITE || item==Items.GRANITE || item==Items.ANDESITE || item==Items.TUFF ||
                    item==Items.GRAVEL || item==Items.CLAY_BALL || item==Items.INK_SAC || item==Items.GLOW_INK_SAC ||
                    item==Items.LEATHER_HORSE_ARMOR || s.isIn(ItemTags.SAPLINGS) || s.isIn(ItemTags.SMALL_FLOWERS);
                boolean obsoleteTool=(item==Items.WOODEN_PICKAXE && hasBetterPick) ||
                    (item==Items.WOODEN_SWORD && hasBetterSword) ||
                    (item==Items.WOODEN_AXE && hasBetterAxe) ||
                    (item==Items.WOODEN_HOE && hasBetterHoe) ||
                    (item==Items.STONE_HOE && hoeCount>=2);
                if(junk || obsoleteTool) { dropSlot=i; break; }
            }
        }
        // 3. Emergency 0 free slots: drop one stack of excess dirt/sand/cobblestone (only when keeping >=32 remaining).
        if(dropSlot<0 && freeInventorySlots()==0) {
            for(int i=9;i<=44;i++) {
                var s=h.getSlot(i).getStack();
                if(s.isEmpty()) continue;
                var item=s.getItem();
                if((item==Items.DIRT || item==Items.SAND || item==Items.COBBLESTONE) && inv.count(item)-s.getCount()>=32) {
                    dropSlot=i; break;
                }
            }
        }
        // Mixed terrain stacks serve the same emergency bridging role. Under pressure
        // release the smallest spare dirt stack first, preserving tools and stone for crafting.
        if(dropSlot<0 && freeInventorySlots()==0) {
            int reserve=inv.count(Items.COBBLESTONE)+inv.count(Items.COBBLED_DEEPSLATE)+
                inv.count(Items.DIRT)+inv.count(Items.COARSE_DIRT);
            int smallest=Integer.MAX_VALUE;
            for(int i=9;i<=44;i++) {
                var stack=h.getSlot(i).getStack();
                if(!(stack.isOf(Items.DIRT) || stack.isOf(Items.COARSE_DIRT)) ||
                    stack.contains(DataComponentTypes.CUSTOM_NAME) || stack.getCount()>=smallest ||
                    reserve-stack.getCount()<32 || ArchitectSkill.projectMaterial(this,stack.getItem(),null)) continue;
                smallest=stack.getCount();
                dropSlot=i;
            }
        }
        if(dropSlot>=9) {
            lastBulkDropTick=ticks;
            // Pitch slightly up so thrown junk clears Alden's feet instead of getting picked right back up!
            c.player.setPitch(-25f);
            click(dropSlot,1,SlotActionType.THROW);
            return true;
        }
        return false;
    }

    int bestWoolCount() {
        var counts=new HashMap<Item,Integer>();
        for(var s:c.player.getInventory().main)
            if(s.isIn(ItemTags.WOOL)) counts.merge(s.getItem(),s.getCount(),Integer::sum);
        int best=0;
        for(int v:counts.values()) if(v>best) best=v;
        return best;
    }

    boolean hasPickaxe() { return bestPickaxeTier()>0; }

    int bestPickaxeTier() {
        int best=0;
        for(var s:c.player.getInventory().main)
            if(s.getItem() instanceof PickaxeItem || s.isIn(ItemTags.PICKAXES))
                best=Math.max(best,RecipeEngine.harvestTier(s));
        return best;
    }

    boolean hasHoe() {
        for(var s:c.player.getInventory().main) if(s.getItem() instanceof HoeItem) return true;
        return false;
    }

    boolean hasPlantableSeeds() {
        return countPlantableSeeds()>0;
    }

    int countPlantableSeeds() {
        int total=0;
        for(var s:c.player.getInventory().main) if(isCropSeed(s)) total+=s.getCount();
        return total;
    }

    static boolean isCropSeed(ItemStack stack) {
        return !stack.isEmpty() && stack.getItem() instanceof BlockItem bi && bi.getBlock() instanceof CropBlock;
    }

    int findSlot(Item item) {
        var h=c.player.currentScreenHandler;
        int start=h instanceof CraftingScreenHandler?10:h instanceof FurnaceScreenHandler?3:9;
        for(int i=start;i<h.slots.size();i++)
            if(h.getSlot(i).getStack().isOf(item)) return i;
        return -1;
    }

    boolean select(Item item) {
        int i=findSlot(item);
        if(i<0) return false;
        if(i<36) { click(i,7,SlotActionType.SWAP); i=43; }
        c.player.getInventory().selectedSlot=i-36;
        return true;
    }

    boolean selectMatching(Predicate<ItemStack> pred) {
        var inv=c.player.getInventory();
        for(int i=0;i<9;i++) if(pred.test(inv.getStack(i))) { inv.selectedSlot=i; return true; }
        if(c.player.currentScreenHandler!=c.player.playerScreenHandler) return false;
        for(int i=9;i<36;i++) {
            if(pred.test(inv.getStack(i))) {
                click(i,7,SlotActionType.SWAP);
                inv.selectedSlot=7;
                return true;
            }
        }
        return false;
    }

    /** Automatically selects the fastest/suitable tool in inventory for ANY block state (vanilla or modded!), preserving critically worn tier-3+ picks when a lower-tier pick also suffices. */
    boolean selectBestToolFor(BlockState state) {
        var inv=c.player.getInventory();
        int curSlot=inv.selectedSlot;
        var curStack=inv.getStack(curSlot);
        boolean hasLowerSuitable=false;
        for(int i=0;i<36;i++) {
            var s=inv.getStack(i);
            if(!s.isEmpty() && s.getItem() instanceof net.minecraft.item.PickaxeItem &&
               RecipeEngine.harvestTier(s)<3 && s.isSuitableFor(state)) {
                hasLowerSuitable=true;
                break;
            }
        }
        // Armor cannot replace a broken harvest-tier tool. Save scarce metal when a
        // cheaper suitable pick is available and there is no urgent need for speed.
        boolean conserve=hasLowerSuitable && state.isIn(BlockTags.BASE_STONE_OVERWORLD) &&
            c.player.getHealth()>=15 && inv.count(Items.IRON_INGOT)<6;
        float curScore=toolScoreFor(curStack,state,hasLowerSuitable,conserve);
        int bestSlot=curScore>1.0f?curSlot:-1;
        float bestSpeed=curScore;
        for(int i=0;i<36;i++) {
            var stack=inv.getStack(i);
            if(stack.isEmpty()) continue;
            float speed=toolScoreFor(stack,state,hasLowerSuitable,conserve);
            if(speed>bestSpeed+0.01f) { bestSpeed=speed; bestSlot=i; }
        }
        if(bestSlot<0) return false;
        if(bestSlot==curSlot) return true;
        if(bestSlot<9) { inv.selectedSlot=bestSlot; return true; }
        if(c.player.currentScreenHandler==c.player.playerScreenHandler) {
            click(bestSlot,7,SlotActionType.SWAP);
            inv.selectedSlot=7;
            return true;
        }
        return false;
    }

    private static float toolScoreFor(ItemStack stack,BlockState state,boolean hasLowerSuitable,boolean conserve) {
        if(stack.isEmpty()) return 1.0f;
        float speed=stack.getMiningSpeedMultiplier(state);
        if(stack.isSuitableFor(state)) speed+=10.0f;
        // Preserve enough durability for a deep trip, including the ore vein itself.
        // Use the cheaper tool only on blocks it can successfully harvest.
        if(hasLowerSuitable && stack.getItem() instanceof net.minecraft.item.PickaxeItem &&
           RecipeEngine.harvestTier(stack)>=3 && stack.isDamageable() &&
           (conserve || (stack.getMaxDamage()-stack.getDamage())<=80)) {
            speed-=5.0f;
        }
        return speed;
    }

    boolean isFlat3x3(BlockPos center) {
        for(var q:BlockPos.iterate(center.add(-1,0,-1),center.add(1,0,1)))
            if(!Walk.safe(c.world,q) || !c.world.getBlockState(q).isReplaceable() || !c.world.isAir(q.up()) || !c.world.isAir(q.up(2))) return false;
        return true;
    }

    void click(int slot,int button,SlotActionType action) {
        c.interactionManager.clickSlot(c.player.currentScreenHandler.syncId,slot,button,action,c.player);
    }

    // ----------------- Universal Screen Handlers -----------------

    /** Universal 3x3 CraftingScreen handler driven purely by RecipeEngine (zero hard-coded item grids!). */
    void handleCraftingBench() {
        if(!(c.player.currentScreenHandler instanceof CraftingScreenHandler h)) return;
        benchTicks++;
        if(pendingRecipe==null) {
            if(benchTicks>=10) c.player.closeHandledScreen();
            return;
        }
        if(benchTicks==10) {
            if(!RecipeEngine.fillGrid(this,pendingRecipe)) {
                pendingRecipe=null;
                c.player.closeHandledScreen();
                return;
            }
        }
        if(benchTicks>=24 && !h.getSlot(0).getStack().isEmpty()) {
            var outItem=h.getSlot(0).getStack().getItem();
            var craftedName=h.getSlot(0).getStack().getName().getString().toLowerCase(Locale.ROOT);
            int before=count(outItem);
            click(0,0,SlotActionType.QUICK_MOVE);
            if(count(outItem)>before || h.getSlot(0).getStack().isEmpty()) {
                System.out.println("OUTING crafted "+craftedName);
                Journal.say("Crafted","Crafted "+craftedName+".");
            }
            pendingRecipe=null;
            c.player.closeHandledScreen();
            return;
        }
        if(benchTicks>=48) {
            pendingRecipe=null;
            c.player.closeHandledScreen();
        }
    }

    /** Universal FurnaceScreen handler using RecipeType.SMELTING + FuelRegistry + non-blocking batch smelting! */
    void handleFurnaceScreen() {
        if(!(c.player.currentScreenHandler instanceof FurnaceScreenHandler h)) return;
        furnaceTicks++;
        if(furnaceTicks==1 && furnace!=null) b.memory.remove(routeKey(furnace));
        if(furnaceTicks==1) { matchedBatch=false; expectedOutput=null; }
        if(furnaceTicks==8 && !h.getSlot(2).getStack().isEmpty()) {
            boolean gained=takeOutput(h);
            if("collect".equals(pendingSmeltTarget) || !h.getSlot(2).getStack().isEmpty()) {
                smeltDone="collect".equals(pendingSmeltTarget) && gained;
                smeltFailed=!smeltDone;
                observedBatch(h.getSlot(0).getStack().isEmpty() && h.getSlot(2).getStack().isEmpty()?0:ticks+180);
                c.player.closeHandledScreen();
                return;
            }
        }
        if("collect".equals(pendingSmeltTarget)) {
            if(furnaceTicks>=20) {
                observedBatch(h.isBurning() && !h.getSlot(0).getStack().isEmpty()?ticks+180:0);
                smeltFailed=true;
                c.player.closeHandledScreen();
            }
            return;
        }
        // Step 1b: If slot 0 holds a stale unburning item different from our target, reclaim it to inventory first!
        if(furnaceTicks==11 && !h.getSlot(0).getStack().isEmpty() &&
           !matchesPendingSmelt(h.getSlot(0).getStack()) && !h.isBurning() && freeInventorySlots()>0) {
            click(0,0,SlotActionType.QUICK_MOVE);
        }
        // Step 2: Load target smeltable stack into slot 0.
        if(furnaceTicks==14 && h.getSlot(0).getStack().isEmpty()) {
            int raw=findSmeltableSlot(h);
            if(raw>=0) click(raw,0,SlotActionType.QUICK_MOVE);
        }
        if(furnaceTicks==22) {
            var input=h.getSlot(0).getStack();
            matchedBatch=!input.isEmpty() && matchesPendingSmelt(input);
            if(matchedBatch) {
                for(var entry:c.world.getRecipeManager().listAllOfType(net.minecraft.recipe.RecipeType.SMELTING)) {
                    if(entry.value().getIngredients().stream().anyMatch(ing->ing.test(input))) {
                        expectedOutput=entry.value().getResult(c.world.getRegistryManager()).getItem();
                        break;
                    }
                }
            }
            if(!matchedBatch || expectedOutput==null) {
                System.out.println("SMELT screen fail target="+pendingSmeltTarget+" reason=no_match slot0="+(input.isEmpty()?"empty":input.getItem()));
                observedBatch(h.isBurning() && !input.isEmpty()?ticks+180:0);
                smeltFailed=true;
                c.player.closeHandledScreen();
                return;
            }
        }
        // Step 3: Load proportional fuel via FuelRegistry into slot 1.
        if(furnaceTicks==22 && !h.getSlot(0).getStack().isEmpty() && h.getSlot(1).getStack().isEmpty()) {
            int fuel=findBestFuelSlot(h);
            if(fuel>=0) {
                var fuelStack=h.getSlot(fuel).getStack();
                int burn=Math.max(100,RecipeEngine.fuelBurnTime(fuelStack));
                int itemsToCook=h.getSlot(0).getStack().getCount();
                int needed=Math.max(1,Math.min(fuelStack.getCount(),(int)Math.ceil(itemsToCook*200.0/burn)));
                click(fuel,0,SlotActionType.PICKUP);
                for(int k=0;k<needed;k++) click(1,1,SlotActionType.PICKUP);
                if(!h.getCursorStack().isEmpty()) click(fuel,0,SlotActionType.PICKUP);
            } else if(!h.isBurning()) {
                System.out.println("SMELT screen fail target="+pendingSmeltTarget+" reason=no_fuel");
                smeltFailed=true;
                c.player.closeHandledScreen();
                return;
            }
        }
        // A long batch is only queued. A separate collection must prove output in inventory.
        var input=h.getSlot(0).getStack();
        if(furnaceTicks==36 && h.isBurning() && input.getCount()>2 && matchedBatch && matchesPendingSmelt(input)) {
            observedBatch(ticks+Math.min(400,input.getCount()*180));
            smeltDone=true;
            System.out.println("SMELT screen queued target="+pendingSmeltTarget+" count="+input.getCount());
            Journal.say("Smelting","Queued "+input.getCount()+"x "+input.getName().getString()+".");
            c.player.closeHandledScreen();
            return;
        }
        if(furnaceTicks>=60 && !h.getSlot(2).getStack().isEmpty()) {
            boolean correct=matchedBatch && h.getSlot(2).getStack().isOf(expectedOutput);
            smeltDone=correct && takeOutput(h);
            smeltFailed=!smeltDone;
            observedBatch(input.isEmpty() && h.getSlot(2).getStack().isEmpty()?0:ticks+200);
            c.player.closeHandledScreen();
            return;
        }
        if(furnaceTicks>=260) {
            System.out.println("SMELT screen fail target="+pendingSmeltTarget+" reason=timeout burning="+h.isBurning()+" slot0="+(input.isEmpty()?"empty":input.getCount()+"x"+input.getItem()));
            observedBatch(h.isBurning() && !input.isEmpty()?ticks+180:0);
            smeltFailed=true;
            c.player.closeHandledScreen();
        }
    }

    private boolean matchesPendingSmelt(ItemStack st) {
        if(pendingSmeltTarget.isEmpty() || "collect".equals(pendingSmeltTarget)) return true;
        var id=Registries.ITEM.getId(st.getItem());
        return RecipePriorities.matchesSmeltInput(pendingSmeltTarget,id.getNamespace(),id.getPath());
    }

    private int findSmeltableSlot(FurnaceScreenHandler h) {
        if(!pendingSmeltTarget.isEmpty() && !"collect".equals(pendingSmeltTarget)) {
            for(int i=3;i<h.slots.size();i++) {
                var st=h.getSlot(i).getStack();
                if(st.isEmpty() || !RecipeEngine.isSmeltable(c,st)) continue;
                if(matchesPendingSmelt(st)) return i;
            }
            return -1;
        }
        int coal=count(Items.COAL)+count(Items.CHARCOAL);
        int logs=countTag(ItemTags.LOGS);
        for(int i=3;i<h.slots.size();i++) {
            var st=h.getSlot(i).getStack();
            if(st.isEmpty() || !RecipeEngine.isSmeltable(c,st)) continue;
            if(st.isIn(ItemTags.LOGS) && (coal>0 || logs<4)) continue;
            return i;
        }
        return -1;
    }

    private int findBestFuelSlot(FurnaceScreenHandler h) {
        int best=-1, bestPri=-1;
        for(int i=3;i<h.slots.size();i++) {
            var st=h.getSlot(i).getStack();
            int pri=RecipeEngine.fuelPriority(st);
            if(pri>bestPri) { bestPri=pri; best=i; }
        }
        return best;
    }

    // A full chest or an all-essential loadout cannot be fixed by opening the same GUI again.
    private record TransferKey(String dimension,BlockPos at,String mode) {}
    private record NoTransfer(int until,int bag,Map<String,Integer> stock) {}
    private final Map<TransferKey,NoTransfer> blockedTransfers=new HashMap<>();
    private TransferKey transferKey(String mode) {
        return new TransferKey(c.world.getRegistryKey().getValue().toString(),chest.toImmutable(),mode);
    }
    private int bagSignature() {
        int hash=1;
        for(var stack:c.player.getInventory().main)
            hash=31*hash+31*stack.getItem().hashCode()+stack.getCount();
        return hash;
    }
    boolean canTransfer(String mode) {
        if(chest==null || c.player==null || c.world==null) return false;
        var block=blockedTransfers.get(transferKey(mode));
        return block==null || ticks>=block.until || block.bag!=bagSignature() ||
            !java.util.Objects.equals(block.stock,chestCache.get(chest));
    }
    private void noTransfer() {
        if(chest!=null) {
            blockedTransfers.values().removeIf(b->ticks>=b.until);
            blockedTransfers.put(transferKey(pendingChestMode),new NoTransfer(ticks+2400,bagSignature(),chestCache.get(chest)));
        }
        pendingChestMode="";
    }

    private java.util.Set<String> midBuildDeficits() {
        if(mindset==null || mindset.activeBuild==null) return java.util.Set.of();
        return ArchitectSkill.analyzeBuild(this,mindset.activeBuild).missingMaterials().keySet();
    }

    private boolean canRestock(Item item) {
        if(item==null || item==Items.AIR) return false;
        int carried=count(item);
        return carried==0 || (item.getMaxCount()>1 && carried<item.getMaxCount() && freeInventorySlots()>=5);
    }

    boolean hasWithdrawableInChest(Map<String,Integer> missing) {
        if(chest==null || freeInventorySlots()<=2) return false;
        // A legacy empty snapshot may predate the deposit. Inspect an owned chest once
        // when a project needs materials. An observed empty inventory then suppresses retries.
        if(!chestCache.containsKey(chest)) return !missing.isEmpty();
        var snap=chestCache.get(chest);
        if(snap==null || snap.isEmpty()) return false;
        boolean needFood=Combat.countSafeFood(c.player)<6;
        boolean needTorches=count(Items.TORCH)<12;
        boolean needLogs=countTag(ItemTags.LOGS)<8;
        for(String path:snap.keySet()) {
            if((isUpgradeMaterialPath(path) || path.endsWith("_wool")) && canRestock(RecipeEngine.resolveItem(c,path))) return true;
            if(mindset!=null && mindset.activeBuild!=null && ArchitectSkill.projectMaterial(this,RecipeEngine.resolveItem(c,path),missing.keySet())) return true;
            if(needTorches && (path.equals("torch") || path.equals("coal") || path.equals("charcoal"))) return true;
            if(needLogs && path.endsWith("_log")) return true;
            if(needFood && (path.equals("bread") || path.startsWith("cooked_") || path.equals("apple") || path.equals("carrot") || path.equals("baked_potato"))) return true;
        }
        return false;
    }

    /** Universal GenericContainerScreen (Chest / Barrel) handler with paced clicks & keep-loadout invariant! */
    void handleChestScreen() {
        if(!(c.player.currentScreenHandler instanceof GenericContainerScreenHandler h)) return;
        chestTicks++;
        int containerSlots=h.getRows()*9;

        // Read the visible container again after paced transfers, including the final
        // settled frame. Never infer stock from requested clicks.
        if(chest!=null && (chestTicks==4 || (chestTicks>=6 && chestTicks%3==0))) {
            var snap=new LinkedHashMap<String,Integer>();
            for(int i=0;i<containerSlots;i++) {
                var s=h.getSlot(i).getStack();
                if(!s.isEmpty()) snap.merge(Registries.ITEM.getId(s.getItem()).getPath(),s.getCount(),Integer::sum);
            }
            if(!snap.equals(chestCache.get(chest))) {
                chestCache.put(chest,Map.copyOf(snap));
                if(playerMemory!=null) playerMemory.observedChest(this);
            }
        }

        if(chestTicks<6 || chestTicks%3!=0) return;

        if("deposit".equals(pendingChestMode)) {
            if(chestTicks>=65) { c.player.closeHandledScreen(); return; }
            int moved=0;
            for(int i=containerSlots;i<h.slots.size();i++) {
                var stack=h.getSlot(i).getStack();
                if(stack.isEmpty() || shouldKeepInLoadout(stack,i,containerSlots,h)) continue;
                if(hasRoomInContainer(h,containerSlots,stack)) {
                    click(i,0,SlotActionType.QUICK_MOVE);
                    chestDone=true;
                    moved=1;
                    break;
                }
            }
            if(moved==0) {
                // Only mark succeeded if at least one stack was actually deposited; otherwise signal StoreSkill to exit cleanly!
                if(!chestDone) noTransfer();
                c.player.closeHandledScreen();
            }
            return;
        }

        if("withdraw".equals(pendingChestMode)) {
            if(chestTicks>=45) { c.player.closeHandledScreen(); return; }
            int moved=0;
            var missing=midBuildDeficits();
            boolean needFood=Combat.countSafeFood(c.player)<6;
            boolean needTorches=count(Items.TORCH)<12;
            for(int i=0;i<containerSlots;i++) {
                var stack=h.getSlot(i).getStack();
                if(stack.isEmpty() || freeInventorySlots()<=2) continue;
                String path=Registries.ITEM.getId(stack.getItem()).getPath();
                boolean want=ArchitectSkill.projectMaterial(this,stack.getItem(),missing) || (needFood && stack.contains(DataComponentTypes.FOOD)) ||
                    (needTorches && (stack.isOf(Items.TORCH) || stack.isOf(Items.COAL) || stack.isOf(Items.CHARCOAL))) ||
                    (canRestock(stack.getItem()) && (isUpgradeMaterialPath(path) ||
                        (stack.isIn(ItemTags.LOGS) && countTag(ItemTags.LOGS)<8) || stack.isIn(ItemTags.WOOL)));
                if(want) {
                    click(i,0,SlotActionType.QUICK_MOVE);
                    chestDone=true;
                    moved=1;
                    break;
                }
            }
            if(moved==0) {
                if(!chestDone) noTransfer();
                c.player.closeHandledScreen();
            }
            return;
        }

        if(chestTicks>=20) c.player.closeHandledScreen();
    }

    /** True for ores, raw metals, ingots, nuggets, gems, and leather needed for tool/armor upgrades (vanilla + modded!). */
    static boolean isUpgradeMaterialPath(String path) {
        if(path==null || path.isBlank()) return false;
        return path.equals("diamond") || path.equals("emerald") || path.equals("lapis_lazuli") || path.equals("leather") ||
            path.equals("iron_ingot") || path.equals("raw_iron") || path.equals("iron_nugget") ||
            path.equals("copper_ingot") || path.equals("raw_copper") ||
            path.equals("gold_ingot") || path.equals("raw_gold") || path.equals("netherite_ingot") || path.equals("netherite_scrap") ||
            path.endsWith("_ingot") || path.startsWith("raw_") || path.endsWith("_ore");
    }

    private boolean hasRoomInContainer(GenericContainerScreenHandler h,int containerSlots,ItemStack stack) {
        for(int i=0;i<containerSlots;i++) {
            var s=h.getSlot(i).getStack();
            if(s.isEmpty()) return true;
            if(ItemStack.areItemsAndComponentsEqual(s,stack) && s.getCount()<s.getMaxCount()) return true;
        }
        return false;
    }

    /** Universal keep-loadout invariant: keep tools, weapons, shield, food, torches, seeds, active crafting/smelting materials, and 1 stack of cobble. */
    private boolean shouldKeepInLoadout(ItemStack stack,int slotIdx,int containerSlots,GenericContainerScreenHandler h) {
        Item item=stack.getItem();
        if(item instanceof PickaxeItem || item instanceof SwordItem || item instanceof AxeItem ||
           item instanceof ShovelItem || item instanceof HoeItem || item instanceof ShieldItem ||
           item instanceof BowItem || item instanceof CrossbowItem || item instanceof ArmorItem) return true;
        if(item==Items.TORCH || item==Items.WATER_BUCKET || item==Items.BUCKET || item==Items.ARROW) return true;
        if(isCropSeed(stack)) {
            // Carry at least a full stack's worth if available. Store the surplus after a large harvest.
            int kept=0;
            for(int i=containerSlots;i<slotIdx;i++) {
                var other=h.getSlot(i).getStack();
                if(other.isOf(item)) kept+=other.getCount();
            }
            return kept<stack.getMaxCount();
        }
        if(stack.contains(DataComponentTypes.FOOD)) return true;

        // Keep active crafting & gear-progression materials (ores, raw metals, ingots, nuggets, gems, leather)
        // so store:deposit never stashes upgrade materials or ping-pongs with store:withdraw!
        String path=Registries.ITEM.getId(item).getPath();
        if(item==Items.COAL || item==Items.CHARCOAL || item==Items.STICK || item==Items.WHEAT ||
           isUpgradeMaterialPath(path) || ArchitectSkill.projectMaterial(this,item,null) ||
           stack.isIn(ItemTags.LOGS) || stack.isIn(ItemTags.PLANKS) || stack.isIn(ItemTags.WOOL)) {
            // Keep first stack of each progression material; deposit surplus stacks beyond 1 stack!
            for(int i=containerSlots;i<slotIdx;i++)
                if(h.getSlot(i).getStack().isOf(item)) return false;
            return true;
        }
        // Keep 1 stack of cobblestone for bridging/plugging lava/building shelter, deposit overflow stacks!
        if(item==Items.COBBLESTONE) {
            for(int i=containerSlots;i<slotIdx;i++)
                if(h.getSlot(i).getStack().isOf(Items.COBBLESTONE)) return false;
            return true;
        }
        return false;
    }
}
