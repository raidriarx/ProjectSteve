package companion;

import java.util.*;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.*;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.*;
import net.minecraft.world.Heightmap;

/**
 * Universal freeform 3D building engine + inland homestead site scout + real shelter integrity check
 * + top-down 2D ASCII terrain map for Long Think mode (zero hard-coded house blueprints!).
 */
final class ArchitectSkill implements Skill {
    private final String mode; // "scout" | "work"
    private BlockPos scoutGoal;
    private BlockPos currentCell;
    private boolean currentIsClear;
    private Item currentItem;
    private int actionsDone, maxActions, retries, clearTicks, replans;
    private final Set<BlockPos> passSkipped=new HashSet<>();

    ArchitectSkill(String mode) {
        String m=Objects.toString(mode,"work").toLowerCase(Locale.ROOT).strip();
        this.mode="scout".equals(m)?"scout":"work";
    }

    public String id() { return "build"; }
    public String project() { return "scout".equals(mode)?"Scout homestead site":"Work on custom build"; }
    public boolean worldModifying() { return "work".equals(mode); }

    public boolean canRun(SkillContext ctx) {
        if("scout".equals(mode)) return ctx.c.player!=null && ctx.c.world!=null && ctx.c.world.isSkyVisible(ctx.c.player.getBlockPos());
        if(!ctx.allowWorldModify || ctx.mindset==null || ctx.mindset.activeBuild==null) return false;
        var report=analyzeBuild(ctx,ctx.mindset.activeBuild);
        return report.total()>0 && (report.canActNow() || report.remaining()==0);
    }

    public boolean isSatisfied(SkillContext ctx) {
        if("scout".equals(mode)) return scoutGoal!=null && ctx.c.player.getBlockPos().getSquaredDistance(scoutGoal)<=9;
        if(ctx.mindset==null || ctx.mindset.activeBuild==null) return true;
        return actionsDone>=maxActions;
    }

    public void onStart(SkillContext ctx) {
        scoutGoal=null; currentCell=null; currentItem=null; currentIsClear=false;
        boolean lowFood=ctx.c.player!=null && Combat.countSafeFood(ctx.c.player)==0 && ctx.c.player.getHungerManager().getFoodLevel()<=12;
        actionsDone=0; maxActions=lowFood?6:40; retries=0; clearTicks=0; replans=0;
        passSkipped.clear();
        ctx.nav.clear();
        if("scout".equals(mode)) {
            scoutGoal=findBestReachableInlandSite(ctx);
            ctx.intent(project(),"Searching for flat, dry inland ground for a real base.");
        } else {
            String nm=ctx.mindset!=null && ctx.mindset.activeBuild!=null?ctx.mindset.activeBuild.name:"custom build";
            ctx.intent("Build: "+nm,"Working patiently on "+nm+".");
        }
    }

    public void onStop(SkillContext ctx) {
        ctx.c.options.attackKey.setPressed(false);
        ctx.c.options.jumpKey.setPressed(false);
    }

    public Status tick(SkillContext ctx) {
        if("scout".equals(mode) || scoutGoal!=null) return tickScout(ctx);
        return tickWork(ctx);
    }

    private Status tickScout(SkillContext ctx) {
        if(scoutGoal==null) {
            var plan=ctx.mindset==null?null:ctx.mindset.activeBuild;
            if(plan!=null && needsNewSite(ctx,plan) && !hasStarted(ctx.c.world,plan))
                return failBuildWithObstacle(ctx,plan,"no_local_site_fits");
            return Status.FAILED;
        }
        var p=ctx.c.player;
        if(p.getBlockPos().getSquaredDistance(scoutGoal)<=9) {
            if(ctx.mindset!=null) {
                var plan=ctx.mindset.activeBuild;
                if(plan!=null && needsNewSite(ctx,plan)) {
                    int x=scoutGoal.getX()-plan.widthX()/2, z=scoutGoal.getZ()-plan.depthZ()/2;
                    if(siteState(ctx.c.world,plan,x,scoutGoal.getY(),z,true)!=SiteState.READY) return Status.FAILED;
                    plan.clearObstacle();
                    plan.anchorX=x; plan.anchorY=scoutGoal.getY(); plan.anchorZ=z; plan.hasAnchor=true;
                    Journal.say("Homestead","Moved the plan onto a dry, level footprint.");
                }
                ctx.mindset.hasScoutedSite=true;
                ctx.mindset.siteX=scoutGoal.getX();
                ctx.mindset.siteY=scoutGoal.getY();
                ctx.mindset.siteZ=scoutGoal.getZ();
                ctx.mindset.save();
            }
            ctx.b.remember("Scouted a flat, dry inland homestead site at "+scoutGoal.toShortString()+".");
            Journal.say("Homestead","Found a great flat inland building site at "+scoutGoal.toShortString()+"!");
            ctx.b.reward(30);
            return Status.SUCCEEDED;
        }
        if(!ctx.nav.active()) {
            boolean planned=ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(scoutGoal)<=9,scoutGoal,3500,64);
            if(!planned) {
                // Step toward an intermediate waypoint 18m in the direction of the site so dense trees/hills don't fail scouting!
                Vec3d dir=Vec3d.ofBottomCenter(scoutGoal).subtract(p.getPos());
                double len=dir.horizontalLength();
                if(len>16.0) {
                    var mid=p.getBlockPos().add((int)Math.round(dir.x/len*16.0),0,(int)Math.round(dir.z/len*16.0));
                    planned=ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(mid)<=16,mid,2400,32);
                }
            }
            if(!planned && ++replans>3) return Status.FAILED;
        }
        ctx.label("Scouting flat inland site  |  "+ctx.nav.remaining()+" steps");
        var res=ctx.nav.follow(ctx.c,true);
        if(res==Walk.Navigator.StepResult.STUCK) {
            ctx.nav.clear();
            if(++replans>4) return Status.FAILED;
        }
        return Status.RUNNING;
    }

    private Status failBuildWithObstacle(SkillContext ctx,Mindset.BuildBlueprint bp,String reason) {
        if(actionsDone>0) {
            bp.clearObstacle();
            if(ctx.mindset!=null) ctx.mindset.save();
            return Status.SUCCEEDED;
        }
        if(bp.recordObstacle(reason)) {
            System.out.println("ARCHITECT invalidated '"+bp.name+"' after "+bp.obstacleStreak+" consecutive '"+reason+"' failures (releasing build lock)");
            Journal.say("Architect","Scrapped stalled plan '"+bp.name+"' after repeated "+reason.replace('_',' ')+" obstacles.");
            if(ctx.mindset!=null) {
                ctx.mindset.designFeedback="Stopped "+bp.name+" ("+bp.widthX()+" by "+bp.depthZ()+") after repeated "+
                    reason.replace('_',' ')+". Revise the site, materials or footprint before retrying.";
                ctx.mindset.activeBuild=null;
                if(ctx.mindset.motivation!=null && ctx.mindset.motivation.activeAspiration!=null &&
                   "build_complete".equals(ctx.mindset.motivation.activeAspiration.metricId) &&
                   ctx.mindset.motivation.activeAspiration.highestObserved<=0) {
                    ctx.mindset.motivation.activeAspiration=null;
                }
                ctx.mindset.save();
            }
        } else if(ctx.mindset!=null) {
            ctx.mindset.save();
        }
        return Status.FAILED;
    }

    private Status tickWork(SkillContext ctx) {
        if(ctx.mindset==null || ctx.mindset.activeBuild==null) return Status.SUCCEEDED;
        var bp=ctx.mindset.activeBuild;
        var p=ctx.c.player;
        var w=ctx.c.world;

        // First walk close to build site if far away.
        var center=new BlockPos(bp.anchorX+bp.widthX()/2,bp.anchorY,bp.anchorZ+bp.depthZ()/2);
        if(p.getBlockPos().getSquaredDistance(center)>22*22) {
            if(!ctx.nav.active()) {
                if(++replans>4 || !ctx.nav.plan(w,p.getBlockPos(),q->q.getSquaredDistance(center)<=100,center,3500,80))
                    return failBuildWithObstacle(ctx,bp,"unreachable_site");
            }
            ctx.label("Heading to "+bp.name+"  |  "+ctx.nav.remaining()+" steps");
            if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK && ++replans>4)
                return failBuildWithObstacle(ctx,bp,"unreachable_site");
            return Status.RUNNING;
        }

        if(currentCell==null) {
            var state=siteState(w,bp,bp.anchorX,bp.anchorY,bp.anchorZ,false);
            // An unloaded edge of the site says nothing about its suitability.
            if(state==SiteState.UNKNOWN) return ++replans>80?Status.FAILED:Status.RUNNING;
            if(state==SiteState.UNSUITABLE) {
                if(actionsDone==0 && !hasStarted(w,bp) && !ctx.isTrulyUnderground()) {
                    scoutGoal=findBestReachableInlandSite(ctx);
                    if(scoutGoal!=null) {
                        ctx.nav.clear();
                        replans=0;
                        ctx.intent(project(),"Looking for level ground that fits "+bp.name+".");
                        return tickScout(ctx);
                    }
                }
                return failBuildWithObstacle(ctx,bp,"unsuitable_site");
            }
        }
        if(actionsDone>=maxActions) { bp.clearObstacle(); ctx.mindset.save(); return Status.SUCCEEDED; }

        if(currentCell==null) {
            var next=pickNextStep(ctx,bp,passSkipped);
            if(next==null) {
                var report=analyzeBuild(ctx,bp);
                if(report.total()<8) {
                    // Invalid or unresolvable palette blocks — drop cleanly without falsely celebrating completion!
                    ctx.mindset.activeBuild=null;
                    ctx.mindset.save();
                    return Status.FAILED;
                }
                if(report.remaining()==0 || (report.done()*100/report.total()>=95 && passSkipped.size()>=report.remaining())) {
                    var interior=center.up();
                    boolean habitable=bp.isHome && w.isChunkLoaded(interior) && verifyShelterIntegrity(w,interior);
                    if(!ProjectProgress.canConfirm(report.done(),report.total(),bp.isHome,habitable)) {
                        Journal.say("Architect","Unfinished "+bp.name+" ("+report.done()+"/"+report.total()+
                            (report.remaining()>0?"). Some blocks still need placement.":"). Recheck shelter walls and roof."));
                        return failBuildWithObstacle(ctx,bp,"incomplete_integrity");
                    }
                    if(ctx.playerMemory!=null) ctx.playerMemory.onBuild(ctx.c,bp.name,interior,
                        report.done(),report.total(),bp.isHome,habitable);
                    completeBuild(ctx,bp);
                    return Status.SUCCEEDED;
                }
                return failBuildWithObstacle(ctx,bp,"no_actionable_cells");
            }
            currentCell=next.pos;
            currentIsClear=next.clear;
            currentItem=next.item;
            retries=0;
            clearTicks=0;
            ctx.nav.clear();
        }

        // Verify cell still needs action.
        var st=w.getBlockState(currentCell);
        if(currentIsClear) {
            if(st.isAir() || st.isReplaceable()) {
                actionsDone++;
                bp.clearObstacle();
                currentCell=null;
                return Status.RUNNING;
            }
        } else {
            if(matchesDesiredBlock(st,currentItem)) {
                registerPlacedLandmark(ctx,currentCell,st);
                actionsDone++;
                bp.clearObstacle();
                currentCell=null;
                return Status.RUNNING;
            }
        }

        // Step aside if standing inside the exact block we want to place!
        if(!currentIsClear && (p.getBlockPos().equals(currentCell) || p.getBlockPos().up().equals(currentCell))) {
            var away=p.getPos().subtract(currentCell.toCenterPos());
            Vec3d escape=away.horizontalLengthSquared()<0.01
                ? Vec3d.ofBottomCenter(currentCell.east(2))
                : p.getPos().add(away.normalize().multiply(2.0));
            ctx.label("Stepping clear for "+bp.name);
            Walk.moveToward(ctx.c,escape,false);
            if(++retries>30) { passSkipped.add(currentCell); currentCell=null; }
            return Status.RUNNING;
        }

        // Navigate within comfortable survival reach (<=4.4m; supports reaching roof layers dy=3..4 from floor!).
        double dist=p.getEyePos().distanceTo(currentCell.toCenterPos());
        if(dist>4.4) {
            if(!ctx.nav.active()) {
                final BlockPos target=currentCell;
                boolean planned=ctx.nav.plan(w,p.getBlockPos(),
                    q->q.toCenterPos().distanceTo(target.toCenterPos())<=4.1 && !q.equals(target) && !q.up().equals(target),
                    target,1800,28);
                // Reject useless partial paths (e.g. stranded on a canopy or ledge) that don't actually reach the cell!
                BlockPos endCell=planned?ctx.nav.route.peekLast():null;
                boolean reaches=endCell!=null && (endCell.toCenterPos().distanceTo(target.toCenterPos())<=4.6 ||
                    endCell.getSquaredDistance(target)<p.getBlockPos().getSquaredDistance(target)-9);
                if(!planned || !reaches) {
                    ctx.nav.clear();
                    passSkipped.add(currentCell);
                    currentCell=null;
                    if(++replans>5 && actionsDone==0) return failBuildWithObstacle(ctx,bp,"unreachable_cells");
                    return Status.RUNNING;
                }
            }
            ctx.label("Building "+bp.name+"  |  "+ctx.nav.remaining()+" steps");
            var step=ctx.nav.follow(ctx.c,false);
            if(step==Walk.Navigator.StepResult.STUCK) {
                ctx.nav.clear();
                passSkipped.add(currentCell);
                currentCell=null;
                if(++replans>5 && actionsDone==0) return failBuildWithObstacle(ctx,bp,"unreachable_cells");
            }
            return Status.RUNNING;
        }

        ctx.nav.clear();
        if(currentIsClear) {
            if(st.getHardness(w,currentCell)<0 || !canClearTerrain(st)) {
                passSkipped.add(currentCell);
                currentCell=null;
                return Status.RUNNING;
            }
            if(++clearTicks>90) {
                passSkipped.add(currentCell);
                currentCell=null;
                return Status.RUNNING;
            }
            ctx.selectBestToolFor(st);
            ctx.label("Clearing site for "+bp.name);
            Walk.face(ctx.c,currentCell.toCenterPos());
            var hit=ctx.eyeRaycast(currentCell);
            if(hit!=null && hit.getBlockPos().equals(currentCell)) {
                ctx.mineBlock(currentCell,hit.getSide());
                retries=0;
            } else if(++retries>45) {
                passSkipped.add(currentCell);
                currentCell=null;
            }
            return Status.RUNNING;
        }

        // If a non-replaceable unwanted block occupies the target cell, break it first!
        if(!st.isAir() && !st.isReplaceable()) {
            if(st.getHardness(w,currentCell)<0 || !canClearTerrain(st)) {
                passSkipped.add(currentCell);
                currentCell=null;
                return Status.RUNNING;
            }
            ctx.selectBestToolFor(st);
            ctx.label("Clearing block for "+bp.name);
            Walk.face(ctx.c,currentCell.toCenterPos());
            var hit=ctx.eyeRaycast(currentCell);
            ctx.mineBlock(currentCell,hit!=null?hit.getSide():Direction.UP);
            if(++retries>60) { passSkipped.add(currentCell); currentCell=null; }
            return Status.RUNNING;
        }

        // Find a solid adjacent support face to click against.
        var support=findSupportFace(w,currentCell);
        if(support==null) {
            passSkipped.add(currentCell);
            currentCell=null;
            return Status.RUNNING;
        }

        Item heldItem=findInventoryBlockItem(ctx,currentItem);
        if(heldItem==null || !ctx.select(heldItem)) {
            currentCell=null;
            return failBuildWithObstacle(ctx,bp,"missing_materials");
        }

        var report=analyzeBuild(ctx,bp);
        ctx.label("Building "+bp.name+" ("+report.done()+"/"+report.total()+")");
        if(currentCell.getY()>=p.getBlockY()+3 && p.isOnGround()) ctx.c.options.jumpKey.setPressed(true);
        Vec3d aim=support.anchor.toCenterPos().offset(support.side,0.5);
        Walk.face(ctx.c,aim);
        var hit=ctx.eyeRaycast(aim);
        if(hit!=null && hit.getBlockPos().equals(support.anchor) && hit.getSide()==support.side) {
            ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
            p.swingHand(Hand.MAIN_HAND);
            ctx.waitUntil=ctx.ticks+6;
            retries=0;
        } else if(++retries>6) {
            // Try direct interactBlock fallback when crosshair is grazed by an adjacent roof/wall corner
            var fallbackHit=new BlockHitResult(aim,support.side,support.anchor,false);
            ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,fallbackHit);
            p.swingHand(Hand.MAIN_HAND);
            ctx.waitUntil=ctx.ticks+6;
            if(retries>30) {
                passSkipped.add(currentCell);
                currentCell=null;
            }
        }
        return Status.RUNNING;
    }

    private void completeBuild(SkillContext ctx,Mindset.BuildBlueprint bp) {
        if(bp.isHome) {
            var center=new BlockPos(bp.anchorX+bp.widthX()/2,bp.anchorY+1,bp.anchorZ+bp.depthZ()/2);
            ctx.home=center;
            ctx.b.memory.setProperty("shelter",center.toShortString());
        }
        ctx.mindset.completedBuilds.add(bp.name);
        ctx.mindset.activeBuild=null;
        if(ctx.mindset.phaseIndex+1<ctx.mindset.phases.size()) ctx.mindset.phaseIndex++;
        ctx.mindset.save();
        ctx.b.remember("Finished building "+bp.name+"!");
        Journal.say("Architect","Finished building "+bp.name+"!");
        ctx.b.reward(85);
    }

    private static void registerPlacedLandmark(SkillContext ctx,BlockPos q,BlockState st) {
        if(st.isOf(Blocks.CRAFTING_TABLE)) { ctx.table=q; ctx.b.memory.setProperty("camp",q.toShortString()); }
        else if(st.isOf(Blocks.FURNACE)) { ctx.placedStation("furnace",q); }
        else if(SkillContext.isStorageBlock(st)) { ctx.placedStation("chest",q); }
        else if(st.isIn(BlockTags.BEDS)) { ctx.bed=q; ctx.b.memory.setProperty("bed",q.toShortString()); }
        else if((st.getBlock() instanceof FenceGateBlock || st.getBlock() instanceof FenceBlock) &&
                ctx.c.world!=null && ctx.playerMemory!=null) {
            // Immediately verify & persist a newly completed cow pen wherever Alden built it (near cows/farm — doesn't have to be at old base!).
            BlockPos gate=st.getBlock() instanceof FenceGateBlock?q:null;
            if(gate==null) {
                for(int dx=-8;dx<=8 && gate==null;dx++) for(int dz=-8;dz<=8 && gate==null;dz++) {
                    var cand=q.add(dx,0,dz);
                    if(ctx.c.world.isChunkLoaded(cand) && ctx.c.world.getBlockState(cand).getBlock() instanceof FenceGateBlock) gate=cand;
                }
            }
            if(gate!=null) {
                var pen=WorldSkills.HerdSkill.verifyPenFromGate(ctx.c.world,gate);
                if(pen!=null) {
                    int[] cnt=WorldSkills.HerdSkill.countInsidePen(ctx.c.world,pen,"cow");
                    ctx.playerMemory.onPastureVerified(ctx.c,pen.center(),cnt[0],cnt[1],pen.interiorArea());
                }
            }
        }
    }

    private record SupportFace(BlockPos anchor,Direction side) {}

    private static SupportFace findSupportFace(ClientWorld w,BlockPos q) {
        // Prefer placing on top of block below, then cardinal walls, then underside of ceiling.
        Direction[] order={Direction.DOWN,Direction.NORTH,Direction.SOUTH,Direction.EAST,Direction.WEST,Direction.UP};
        for(var d:order) {
            var nb=q.offset(d);
            var st=w.getBlockState(nb);
            if(!st.isAir() && !st.isReplaceable() && !st.getCollisionShape(w,nb).isEmpty()) {
                return new SupportFace(nb,d.getOpposite());
            }
        }
        return null;
    }

    // ----------------- Blueprint Analysis & Material Accounting -----------------

    record BuildReport(int done,int total,int remaining,boolean canActNow,Map<String,Integer> missingMaterials,String craftableNote) {
        Map<String,Object> toMap(Mindset.BuildBlueprint bp) {
            var m=new LinkedHashMap<String,Object>();
            m.put("name",bp.name);
            m.put("anchor",bp.anchorX+","+bp.anchorY+","+bp.anchorZ);
            m.put("progress",done+"/"+total+" ("+(total>0?done*100/total:100)+"%)");
            m.put("canPlaceRightNow",canActNow);
            if(!missingMaterials.isEmpty()) m.put("missingMaterials",missingMaterials);
            if(!craftableNote.isEmpty()) m.put("craftableFromBag",craftableNote);
            return m;
        }
    }

    private record NextStep(BlockPos pos,boolean clear,Item item) {}

    /** Resolves common LLM block aliases (planks, wood, door, bed, stone_brick) cleanly before falling back to Registry lookup. */
    private static Item resolveBlueprintItem(MinecraftClient c,String rawId) {
        if(rawId==null || rawId.isBlank()) return null;
        String k=rawId.toLowerCase(Locale.ROOT).strip().replace(' ','_');
        if(k.equals("wood_planks") || k.equals("planks") || k.equals("wood") || k.equals("wall") || k.equals("floor") || k.equals("roof"))
            return Items.OAK_PLANKS;
        if(k.equals("log") || k.equals("logs") || k.equals("wood_log") || k.equals("pillar")) return Items.OAK_LOG;
        if(k.equals("door") || k.equals("wooden_door")) return Items.OAK_DOOR;
        if(k.equals("bed")) return Items.WHITE_BED;
        if(k.equals("gate") || k.equals("fence_gate") || k.equals("wooden_fence_gate")) return Items.OAK_FENCE_GATE;
        if(k.equals("fence") || k.equals("wooden_fence")) return Items.OAK_FENCE;
        if(k.equals("stone_brick")) return Items.STONE_BRICKS;
        if(k.equals("cobble")) return Items.COBBLESTONE;
        return RecipeEngine.resolveItem(c,k);
    }

    private static boolean hasStarted(ClientWorld w,Mindset.BuildBlueprint bp) {
        for(int dy=0;dy<bp.layers.size();dy++) {
            var rows=bp.layers.get(dy);
            for(int dz=0;dz<rows.size();dz++) for(int dx=0;dx<rows.get(dz).length();dx++) {
                String raw=bp.palette.get(String.valueOf(rows.get(dz).charAt(dx)));
                if(raw==null || "air".equalsIgnoreCase(raw)) continue;
                var pos=new BlockPos(bp.anchorX+dx,bp.anchorY+dy,bp.anchorZ+dz);
                if(!w.isChunkLoaded(pos) || matchesDesiredBlock(w.getBlockState(pos),
                    resolveBlueprintItem(MinecraftClient.getInstance(),raw))) return true;
            }
        }
        return false;
    }

    private static boolean canClearTerrain(BlockState st) {
        if(st.hasBlockEntity() || SkillContext.isStationBlock(st) || st.getBlock() instanceof CropBlock ||
            st.isOf(Blocks.FARMLAND) || st.isOf(Blocks.DIRT_PATH) || !st.getFluidState().isEmpty()) return false;
        return st.isAir() || st.isReplaceable() || st.isIn(BlockTags.DIRT) || st.isIn(BlockTags.LEAVES) ||
               st.isIn(BlockTags.BASE_STONE_OVERWORLD) || st.isOf(Blocks.SAND) || st.isOf(Blocks.GRAVEL);
    }

    // Check the actual construction plane first. Tree cover and building roofs can
    // obscure terrain height, but a chest or existing floor is already decisive.
    private static boolean occupiedPlane(ClientWorld w,Mindset.BuildBlueprint bp,int x,int y,int z) {
        for(int dx=0;dx<bp.widthX();dx++) for(int dz=0;dz<bp.depthZ();dz++) {
            var pos=new BlockPos(x+dx,y,z+dz);
            if(!w.isChunkLoaded(pos)) continue;
            if(!canClearTerrain(w.getBlockState(pos)) || !canClearTerrain(w.getBlockState(pos.down()))) return true;
        }
        return false;
    }

    private enum SiteState { READY, UNKNOWN, UNSUITABLE }
    private static SiteState siteState(ClientWorld w,Mindset.BuildBlueprint bp,int x,int y,int z,boolean fresh) {
        if(!fresh && occupiedPlane(w,bp,x,y,z) && !hasStarted(w,bp)) return SiteState.UNSUITABLE;
        int low=0, high=0, wet=0, grading=0, cells=0;
        for(int dx=0;dx<bp.widthX();dx++) for(int dz=0;dz<bp.depthZ();dz++) {
            int wx=x+dx,wz=z+dz;
            var base=new BlockPos(wx,y,wz);
            if(!w.isChunkLoaded(base)) return SiteState.UNKNOWN;
            if(fresh) {
                if(!canClearTerrain(w.getBlockState(base.down()))) return SiteState.UNSUITABLE;
                for(int dy=0;dy<Math.max(2,bp.layers.size());dy++)
                    if(!canClearTerrain(w.getBlockState(base.up(dy)))) return SiteState.UNSUITABLE;
            }
            int surface=w.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,wx,wz);
            if(surface<=w.getBottomY()) return SiteState.UNKNOWN;
            if(!w.getFluidState(new BlockPos(wx,surface-1,wz)).isEmpty()) return SiteState.UNSUITABLE;
            int ground=terrainGroundY(w,wx,wz);
            if(ground<w.getBottomY()) return SiteState.UNKNOWN;
            int delta=ground-y;
            // Existing roof/walls must not be interpreted as rising terrain. For a
            // previously started site count the natural surface under matching layers.
            if(!fresh && delta>0 && delta<=bp.layers.size()) {
                for(int layer=delta-1;layer>=0;layer--) {
                    var rows=bp.layers.get(layer);
                    if(dz>=rows.size() || dx>=rows.get(dz).length()) break;
                    String raw=bp.palette.get(String.valueOf(rows.get(dz).charAt(dx)));
                    if(raw==null || !matchesDesiredBlock(w.getBlockState(base.up(layer)),
                        resolveBlueprintItem(MinecraftClient.getInstance(),raw))) break;
                    delta--;
                }
            }
            if(!w.getFluidState(new BlockPos(wx,ground-1,wz)).isEmpty() || !w.getFluidState(base).isEmpty()) wet++;
            low=Math.min(low,delta); high=Math.max(high,delta);
            if(delta!=0) grading++;
            if(fresh && !PastureRules.usableFootprint(bp.widthX()*bp.depthZ(),low,high,wet,grading))
                return SiteState.UNSUITABLE;
            cells++;
        }
        return PastureRules.usableFootprint(cells,low,high,wet,grading)?SiteState.READY:SiteState.UNSUITABLE;
    }

    static boolean needsNewSite(SkillContext ctx,Mindset.BuildBlueprint bp) {
        return bp!=null && bp.valid() && siteState(ctx.c.world,bp,bp.anchorX,bp.anchorY,bp.anchorZ,false)==SiteState.UNSUITABLE;
    }

    static BuildReport analyzeBuild(SkillContext ctx,Mindset.BuildBlueprint bp) {
        if(ctx==null || ctx.c.world==null || bp==null || !bp.valid())
            return new BuildReport(0,0,0,false,Map.of(),"");
        var w=ctx.c.world;
        // Snap unstarted floating OR corrupted (<55, e.g. -64) blueprints onto real loaded terrain ground!
        int midX=bp.anchorX+bp.widthX()/2, midZ=bp.anchorZ+bp.depthZ()/2;
        if(bp.hasAnchor && w.isChunkLoaded(new BlockPos(midX,64,midZ))) {
            int groundY=terrainGroundY(w,midX,midZ);
            if(groundY>=55 && groundY<=140 && (bp.anchorY>groundY+1 || bp.anchorY<55)) {
                boolean anyPlaced=false;
                if(bp.anchorY>=55) {
                    for(int dx=0;dx<bp.widthX() && !anyPlaced;dx++) {
                        for(int dz=0;dz<bp.depthZ() && !anyPlaced;dz++) {
                            var st=w.getBlockState(new BlockPos(bp.anchorX+dx,bp.anchorY,bp.anchorZ+dz));
                            if(!st.isAir() && !st.isReplaceable() && !st.isIn(BlockTags.LEAVES)) anyPlaced=true;
                        }
                    }
                }
                if(!anyPlaced) {
                    bp.anchorY=groundY;
                    if(ctx.mindset!=null && ctx.mindset.hasScoutedSite && (ctx.mindset.siteY>groundY+1 || ctx.mindset.siteY<55)) {
                        ctx.mindset.siteY=groundY;
                    }
                    if(ctx.mindset!=null) ctx.mindset.save();
                }
            }
        }
        int total=0, done=0;
        boolean canAct=false;
        if(needsNewSite(ctx,bp))
            return new BuildReport(0,1,1,false,Map.of(),"Unsuitable terrain across footprint. Scout a dry level site before clearing.");
        var needed=new LinkedHashMap<Item,Integer>();
        for(int dy=0;dy<bp.layers.size();dy++) {
            var rows=bp.layers.get(dy);
            for(int dz=0;dz<rows.size();dz++) {
                String row=rows.get(dz);
                for(int dx=0;dx<row.length();dx++) {
                    char ch=row.charAt(dx);
                    if(ch==' ') continue;
                    var q=new BlockPos(bp.anchorX+dx,bp.anchorY+dy,bp.anchorZ+dz);
                    var st=w.getBlockState(q);
                    String rawId=ch=='.'?"air":bp.palette.get(String.valueOf(ch));
                    if(rawId==null) continue;
                    if("air".equalsIgnoreCase(rawId)) {
                        if(!st.isAir() && !st.isReplaceable() && st.getHardness(w,q)>=0 && !SkillContext.isStationBlock(st)) {
                            total++;
                            canAct=true;
                        }
                        continue;
                    }
                    Item item=resolveBlueprintItem(ctx.c,rawId);
                    if(!(item instanceof BlockItem)) continue;
                    total++;
                    if(matchesDesiredBlock(st,item)) {
                        done++;
                    } else {
                        needed.merge(item,1,Integer::sum);
                        if(!canAct && findInventoryBlockItem(ctx,item)!=null && findSupportFace(w,q)!=null) canAct=true;
                    }
                }
            }
        }
        // Subtract what Steve already carries from missingMaterials and reconcile wood families with real carried wood!
        int logsInBag=0;
        var woodWeights=new LinkedHashMap<String,Integer>();
        for(var s:ctx.c.player.getInventory().main) {
            if(s.isEmpty()) continue;
            if(s.isIn(ItemTags.LOGS)) {
                logsInBag+=s.getCount();
                String wf=Mindset.BuildBlueprint.woodFamilyPrefix(Registries.ITEM.getId(s.getItem()).getPath());
                if(!wf.isEmpty()) woodWeights.merge(wf,s.getCount()*4,Integer::sum);
            } else if(s.isIn(ItemTags.PLANKS)) {
                String wf=Mindset.BuildBlueprint.woodFamilyPrefix(Registries.ITEM.getId(s.getItem()).getPath());
                if(!wf.isEmpty()) woodWeights.merge(wf,s.getCount(),Integer::sum);
            }
        }
        String dominantWood=woodWeights.entrySet().stream()
            .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
        var missing=new LinkedHashMap<String,Integer>();
        boolean needsWoodCraft=false;
        var stock=new LinkedHashMap<Item,Integer>();
        for(var stack:ctx.c.player.getInventory().main)
            if(!stack.isEmpty() && stack.getItem() instanceof BlockItem)
                stock.merge(stack.getItem(),stack.getCount(),Integer::sum);
        var deficits=RecipePriorities.buildDeficits(needed,stock,ArchitectSkill::compatibleItem);
        for(var e:deficits.entrySet()) {
            var item=e.getKey();
            var id=Registries.ITEM.getId(item);
            String key=id.getNamespace().equals("minecraft")?id.getPath():id.toString();
            String reqWood=Mindset.BuildBlueprint.woodFamilyPrefix(id.getPath());
            if(!reqWood.isEmpty() && !dominantWood.isEmpty() && woodWeights.getOrDefault(reqWood,0)==0) {
                String reconciled=Mindset.BuildBlueprint.reconcileWoodBlockId(key,dominantWood);
                var recId=net.minecraft.util.Identifier.tryParse(reconciled.contains(":")?reconciled:"minecraft:"+reconciled);
                if(recId!=null && Registries.ITEM.containsId(recId)) key=reconciled;
            }
            missing.merge(key,e.getValue(),Integer::sum);
            var stItem=new ItemStack(item);
            if(stItem.isIn(ItemTags.PLANKS) || stItem.isIn(ItemTags.FENCES) || stItem.isIn(ItemTags.FENCE_GATES))
                needsWoodCraft=true;
        }
        String craftNote=(needsWoodCraft && logsInBag>0)?(logsInBag+" "+dominantWood+" logs in bag = "+(logsInBag*4)+" planks (craft matching planks/fences in-place!)"):"";
        return new BuildReport(done,total,Math.max(0,total-done),canAct,missing,craftNote);
    }

    private static NextStep pickNextStep(SkillContext ctx,Mindset.BuildBlueprint bp,Set<BlockPos> skipped) {
        var w=ctx.c.world;
        var playerPos=ctx.c.player.getBlockPos();
        // Bottom-up layer scan: finish lower layers first so walls support upper walls & roof!
        for(int dy=0;dy<bp.layers.size();dy++) {
            var rows=bp.layers.get(dy);
            NextStep bestInLayer=null;
            double bestSq=Double.POSITIVE_INFINITY;
            for(int dz=0;dz<rows.size();dz++) {
                String row=rows.get(dz);
                for(int dx=0;dx<row.length();dx++) {
                    char ch=row.charAt(dx);
                    if(ch==' ') continue;
                    var q=new BlockPos(bp.anchorX+dx,bp.anchorY+dy,bp.anchorZ+dz);
                    if(skipped.contains(q) || !w.isChunkLoaded(q)) continue;
                    var st=w.getBlockState(q);
                    String rawId=ch=='.'?"air":bp.palette.get(String.valueOf(ch));
                    if(rawId==null) continue;
                    if("air".equalsIgnoreCase(rawId)) {
                        if(!st.isAir() && !st.isReplaceable() && st.getHardness(w,q)>=0 && !SkillContext.isStationBlock(st)) {
                            double sq=playerPos.getSquaredDistance(q);
                            if(sq<bestSq) { bestSq=sq; bestInLayer=new NextStep(q,true,null); }
                        }
                        continue;
                    }
                    Item item=resolveBlueprintItem(ctx.c,rawId);
                    if(!(item instanceof BlockItem)) continue;
                    if(matchesDesiredBlock(st,item)) continue;
                    if(findInventoryBlockItem(ctx,item)==null) continue;
                    if(findSupportFace(w,q)==null) continue;
                    double sq=playerPos.getSquaredDistance(q);
                    if(sq<bestSq) { bestSq=sq; bestInLayer=new NextStep(q,false,item); }
                }
            }
            if(bestInLayer!=null) return bestInLayer;
        }
        return null;
    }

    /** Matches exact block OR same structural wood/stone/bed/door family so a birch forest still builds an oak blueprint! */
    static boolean matchesDesiredBlock(BlockState st,Item desired) {
        if(st==null || desired==null) return false;
        if(desired instanceof BlockItem bi && st.isOf(bi.getBlock())) return true;
        var ds=new ItemStack(desired);
        if(ds.isIn(ItemTags.PLANKS) && st.isIn(BlockTags.PLANKS)) return true;
        if(ds.isIn(ItemTags.LOGS) && st.isIn(BlockTags.LOGS)) return true;
        if(ds.isIn(ItemTags.DOORS) && st.isIn(BlockTags.DOORS)) return true;
        if(ds.isIn(ItemTags.FENCE_GATES)) return st.isIn(BlockTags.FENCE_GATES);
        if(ds.isIn(ItemTags.FENCES) && st.isIn(BlockTags.FENCES)) return true;
        if(ds.isIn(ItemTags.BEDS) && st.isIn(BlockTags.BEDS)) return true;
        if(ds.isIn(ItemTags.STAIRS) && st.isIn(BlockTags.STAIRS)) return true;
        if(ds.isIn(ItemTags.SLABS) && st.isIn(BlockTags.SLABS)) return true;
        if((desired==Items.COBBLESTONE || desired==Items.STONE) && (st.isOf(Blocks.COBBLESTONE) || st.isOf(Blocks.STONE) || st.isOf(Blocks.COBBLED_DEEPSLATE))) return true;
        return false;
    }

    private static boolean compatibleItem(Item desired,Item candidate) {
        return candidate instanceof BlockItem block && matchesDesiredBlock(block.getBlock().getDefaultState(),desired);
    }

    static boolean projectMaterial(SkillContext ctx,Item candidate,java.util.Collection<String> materials) {
        var plan=ctx.mindset==null?null:ctx.mindset.activeBuild;
        if(plan==null || plan.palette==null || !(candidate instanceof BlockItem)) return false;
        for(String raw:materials==null?plan.palette.values():materials) {
            if(raw==null || "air".equalsIgnoreCase(raw)) continue;
            Item desired=resolveBlueprintItem(ctx.c,raw);
            if(desired!=null && compatibleItem(desired,candidate)) return true;
        }
        return false;
    }

    static Item findInventoryBlockItem(SkillContext ctx,Item desired) {
        if(ctx==null || desired==null) return null;
        if(ctx.count(desired)>0) return desired;
        for(var stack:ctx.c.player.getInventory().main)
            if(!stack.isEmpty() && compatibleItem(desired,stack.getItem())) return stack.getItem();
        return null;
    }

    // ----------------- Real Shelter Integrity & Inland Homestead Site Scoring -----------------

    /** True ONLY when a genuine roofed, dry, wall-enclosed shelter exists at home (not 5 leftover cobble blocks!). */
    static boolean verifyShelterIntegrity(ClientWorld w,BlockPos home) {
        if(w==null || home==null) return false;
        if(!w.isChunkLoaded(home)) return true; // trust saved home when unloaded
        if(w.isSkyVisible(home)) return false;
        if(!w.getFluidState(home).isEmpty() || !w.getFluidState(home.down()).isEmpty()) return false;
        int walledSides=0;
        for(var d:Direction.Type.HORIZONTAL) {
            boolean hasWall=false;
            for(int r=1;r<=4;r++) {
                var q=home.offset(d,r);
                if(!w.getBlockState(q).getCollisionShape(w,q).isEmpty() &&
                   !w.getBlockState(q.up()).getCollisionShape(w,q.up()).isEmpty()) {
                    hasWall=true; break;
                }
            }
            if(hasWall) walledSides++;
        }
        return walledSides>=3;
    }

    /** Finds true terrain ground Y under tree trunks/leaves; returns -999 if client chunk heightmap isn't populated yet! */
    private static int terrainGroundY(ClientWorld w,int x,int z) {
        int y=w.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,x,z);
        if(y<55) {
            // Fallback direct downward column scan when heightmap hasn't initialized yet
            for(int cy=135;cy>=55;cy--) {
                var st=w.getBlockState(new BlockPos(x,cy,z));
                if(!st.isAir() && !st.isReplaceable() && !st.isIn(BlockTags.LOGS) && !st.isIn(BlockTags.LEAVES)) {
                    return cy+1;
                }
            }
            return -999;
        }
        for(int i=0;i<24 && y>55;i++) {
            var below=w.getBlockState(new BlockPos(x,y-1,z));
            if(below.isAir() || below.isReplaceable() || below.isIn(BlockTags.LOGS) || below.isIn(BlockTags.LEAVES)) y--;
            else break;
        }
        var floor=w.getBlockState(new BlockPos(x,y-1,z));
        if(floor.isAir() || floor.isReplaceable() || floor.isIn(BlockTags.LOGS) || floor.isIn(BlockTags.LEAVES)) return -999;
        return y;
    }

    /** Picks the highest-scoring dry inland site that A* can actually walk to (or current dry inland spot as fallback!). */
    static BlockPos findBestReachableInlandSite(SkillContext ctx) {
        var w=ctx.c.world;
        var origin=ctx.c.player.getBlockPos();
        var plan=ctx.mindset!=null?ctx.mindset.activeBuild:null;
        if(plan!=null && needsNewSite(ctx,plan)) {
            if(hasStarted(w,plan)) return null;
            int tries=0;
            // A dry riverbank can fit a pen even if the surrounding biome is unsuitable for a home.
            var candidates=new LinkedHashSet<BlockPos>();
            if(!plan.isHome) {
                for(var offset:PastureRules.LOCAL_PLOTS) {
                    int x=origin.getX()+offset.x(), z=origin.getZ()+offset.z();
                    if(!w.isChunkLoaded(new BlockPos(x,origin.getY(),z))) continue;
                    int y=terrainGroundY(w,x,z);
                    if(y<62 || y>135 || Math.abs(y-origin.getY())>5) continue;
                    var center=new BlockPos(x,y,z);
                    if(w.getBlockState(center.down()).isIn(BlockTags.DIRT) && Walk.safe(w,center))
                        candidates.add(center);
                }
            }
            candidates.addAll(rankInlandSites(w,origin,3,1,1));
            for(var cand:candidates) {
                if(siteState(w,plan,cand.getX()-plan.widthX()/2,cand.getY(),cand.getZ()-plan.depthZ()/2,true)!=SiteState.READY) continue;
                if(origin.getSquaredDistance(cand)<=9) return cand;
                var route=Walk.findPath(w,origin,q->q.getSquaredDistance(cand)<=9,cand,ctx.nav.activeBlocked(),2600,56);
                if(!route.isEmpty() && route.getLast().getSquaredDistance(cand)<=9) return cand;
                if(++tries>=6) break;
            }
            return null;
        }
        var ranked=rankInlandSites(w,origin,3,1,1);
        if(ranked.isEmpty()) ranked=rankInlandSites(w,origin,6,3,3);
        if(ranked.isEmpty()) ranked=rankInlandSites(w,origin,10,5,6);
        for(int i=0;i<Math.min(6,ranked.size());i++) {
            var cand=ranked.get(i);
            if(origin.getSquaredDistance(cand)<=9) return cand;
            var path=Walk.findPath(w,origin,q->q.getSquaredDistance(cand)<=9,cand,ctx.nav.activeBlocked(),2600,56);
            if(!path.isEmpty()) return cand;
        }
        if(!ranked.isEmpty()) return ranked.get(0);
        // Ultimate dry inland fallback: if standing on real solid ground (NEVER leaves or tree logs!), accept current clearing!
        var under=w!=null?w.getBlockState(origin.down()):null;
        if(w!=null && under!=null && Walk.safe(w,origin) && w.isSkyVisible(origin) &&
           !under.isOf(Blocks.WATER) && !under.isIn(BlockTags.LEAVES) && !under.isIn(BlockTags.LOGS)) {
            return origin;
        }
        return null;
    }

    /** Scores surrounding terrain to find the best flat, dry, inland building site away from ocean cliffs & ravines! */
    static BlockPos findBestInlandSite(ClientWorld w,BlockPos origin) {
        if(w==null || origin==null) return null;
        var strict=rankInlandSites(w,origin,3,1,1);
        if(!strict.isEmpty()) return strict.get(0);
        var relaxed=rankInlandSites(w,origin,6,3,3);
        if(!relaxed.isEmpty()) return relaxed.get(0);
        var anyDry=rankInlandSites(w,origin,10,5,6);
        return anyDry.isEmpty()?null:anyDry.get(0);
    }

    private static List<BlockPos> rankInlandSites(ClientWorld w,BlockPos origin,int maxSpread,int maxWater,int maxCliff) {
        record Scored(BlockPos pos,double score) {}
        var list=new ArrayList<Scored>();
        for(int dx=-48;dx<=48;dx+=6) {
            for(int dz=-48;dz<=48;dz+=6) {
                int x=origin.getX()+dx, z=origin.getZ()+dz;
                if(!w.isChunkLoaded(new BlockPos(x,64,z))) continue;
                int y=terrainGroundY(w,x,z);
                if(y<62 || y>135) continue;
                var cand=new BlockPos(x,y,z);
                if(!Walk.safe(w,cand)) continue;
                var ground=w.getBlockState(cand.down());
                if(ground.isOf(Blocks.WATER) || ground.isOf(Blocks.SAND) || ground.isOf(Blocks.GRAVEL) ||
                   ground.isOf(Blocks.ICE) || ground.isIn(BlockTags.LEAVES) || ground.isIn(BlockTags.LOGS)) continue;

                String biome=w.getBiome(cand).getKey().map(k->k.getValue().getPath()).orElse("");
                if(biome.contains("ocean") || biome.contains("river") || biome.contains("beach")) continue;

                int minY=y, maxY=y, waterCount=0, grassCount=0, cliffCount=0;
                for(int sx=-4;sx<=4;sx+=2) {
                    for(int sz=-4;sz<=4;sz+=2) {
                        int sy=terrainGroundY(w,x+sx,z+sz);
                        var g=w.getBlockState(new BlockPos(x+sx,sy-1,z+sz));
                        if(g.isOf(Blocks.WATER) || !w.getFluidState(new BlockPos(x+sx,sy,z+sz)).isEmpty()) waterCount++;
                        if(Math.abs(sx)<=3 && Math.abs(sz)<=3) {
                            minY=Math.min(minY,sy);
                            maxY=Math.max(maxY,sy);
                            if(g.isOf(Blocks.GRASS_BLOCK) || g.isOf(Blocks.DIRT)) grassCount++;
                        }
                        if(y-sy>=4) cliffCount++;
                    }
                }
                int spread=maxY-minY;
                if(spread>maxSpread || waterCount>maxWater || cliffCount>maxCliff) continue;

                double dist=Math.sqrt(dx*dx+dz*dz);
                double score=100.0 - spread*22.0 - waterCount*35.0 - cliffCount*30.0 + grassCount*2.5 - dist*0.35;
                if(biome.contains("plains") || biome.contains("meadow") || biome.contains("forest") || biome.contains("birch")) score+=20.0;
                list.add(new Scored(cand,score));
            }
        }
        list.sort((a,b)->Double.compare(b.score(),a.score()));
        return list.stream().map(Scored::pos).toList();
    }

    /** Generates a compact 11x11 top-down ASCII map (4-block stride = 44x44m, N=top, W=left) for Long Think spatial awareness! */
    static List<String> buildAsciiTerrainMap(ClientWorld w,BlockPos center,SkillContext ctx) {
        if(w==null || center==null) return List.of();
        var lines=new ArrayList<String>();
        lines.add("Legend: @=you H=home/site W=water T=trees ^=hill v=pit .=flat dry (N=up, 4m/cell)");
        int baseY=center.getY();
        for(int gz=-5;gz<=5;gz++) {
            var sb=new StringBuilder();
            for(int gx=-5;gx<=5;gx++) {
                if(gx==0 && gz==0) { sb.append('@'); continue; }
                int wx=center.getX()+gx*4, wz=center.getZ()+gz*4;
                if(ctx!=null && ((ctx.home!=null && Math.abs(ctx.home.getX()-wx)<=2 && Math.abs(ctx.home.getZ()-wz)<=2) ||
                   (ctx.mindset!=null && ctx.mindset.hasScoutedSite && Math.abs(ctx.mindset.siteX-wx)<=2 && Math.abs(ctx.mindset.siteZ-wz)<=2))) {
                    sb.append('H'); continue;
                }
                if(!w.isChunkLoaded(new BlockPos(wx,64,wz))) { sb.append('?'); continue; }
                int topNoLeaves=w.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,wx,wz);
                int topAll=w.getTopY(Heightmap.Type.MOTION_BLOCKING,wx,wz);
                var g=w.getBlockState(new BlockPos(wx,topNoLeaves-1,wz));
                if(g.isOf(Blocks.WATER) || !w.getFluidState(new BlockPos(wx,topNoLeaves,wz)).isEmpty()) sb.append('W');
                else if(topAll>topNoLeaves+1) sb.append('T');
                else if(topNoLeaves>=baseY+4) sb.append('^');
                else if(topNoLeaves<=baseY-4) sb.append('v');
                else sb.append('.');
            }
            lines.add(sb.toString());
        }
        return lines;
    }
}
