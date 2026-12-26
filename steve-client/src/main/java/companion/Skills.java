package companion;

import java.util.*;
import net.minecraft.block.Blocks;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.passive.*;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.*;

/**
 * Concrete reusable survival, progression, combat-prep, and RPG classbuilding skills.
 * Every skill has explicit preconditions (canRun), bounded execution, and verified postconditions (isSatisfied).
 */
final class Skills {

    // -------------------------------------------------------------------------
    // 1. Safe (Non-world-modifying) Skills — runnable on any server
    // -------------------------------------------------------------------------

    /**
     * Universal directional travel & open-ocean swim recovery skill.
     * Supports targets: "land", "camp", "north", "south", "east", "west", "ne", "nw", "se", "sw".
     * Works across arbitrarily wide oceans (no 48-block A* limit!) and smoothly steps ashore onto dry land.
     */
    static final class HeadDirectionSkill implements Skill {
        private final String targetDir;
        private int travelTicks;
        private Vec3d heading;
        private BlockPos landSpot;
        HeadDirectionSkill(String targetDir) {
            this.targetDir=(targetDir==null || targetDir.isBlank())?"land":targetDir.toLowerCase(Locale.ROOT).strip();
        }
        public String id() { return "head"; }
        public String project() { return "Head toward "+targetDir; }
        public boolean worldModifying() { return false; }
        public boolean canRun(SkillContext ctx) { return true; }
        public boolean isSatisfied(SkillContext ctx) {
            var p=ctx.c.player;
            if("land".equals(targetDir)) return !p.isTouchingWater() && EscapeToSurfaceSkill.onOpenSurface(ctx.c.world,p.getBlockPos());
            if("camp".equals(targetDir)) return ctx.campDistance()>=0 && ctx.campDistance()<=6;
            return travelTicks>=260;
        }

        /** Scans 8 compass rays up to 72 blocks to find the nearest dry Walk.safe() shore block. */
        static BlockPos scanNearestLand(net.minecraft.client.world.ClientWorld w,BlockPos origin) {
            double[][] dirs={{1,0},{-1,0},{0,1},{0,-1},{0.707,0.707},{-0.707,0.707},{0.707,-0.707},{-0.707,-0.707}};
            BlockPos best=null;
            double bestDist=Double.POSITIVE_INFINITY;
            for(double[] d:dirs) {
                for(int r=4;r<=72;r+=3) {
                    int x=origin.getX()+(int)Math.round(d[0]*r);
                    int z=origin.getZ()+(int)Math.round(d[1]*r);
                    if(!w.isChunkLoaded(new BlockPos(x,64,z))) break;
                    int topY=w.getTopY(net.minecraft.world.Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,x,z);
                    var cand=new BlockPos(x,topY,z);
                    if(Walk.safe(w,cand) && !w.getBlockState(cand.down()).isOf(Blocks.WATER)) {
                        double dist=origin.getSquaredDistance(cand);
                        if(dist<bestDist) { bestDist=dist; best=cand; }
                        break;
                    }
                }
            }
            return best;
        }

        public void onStart(SkillContext ctx) {
            travelTicks=0; landSpot=null;
            ctx.nav.clear();
            var p=ctx.c.player.getBlockPos();
            if("land".equals(targetDir)) {
                landSpot=scanNearestLand(ctx.c.world,p);
            }
            if(landSpot!=null) {
                heading=Vec3d.ofBottomCenter(landSpot).subtract(ctx.c.player.getPos()).normalize();
            } else if("camp".equals(targetDir) || ("land".equals(targetDir) && (ctx.home!=null || ctx.table!=null))) {
                BlockPos anchor=ctx.home!=null?ctx.home:ctx.table;
                if(anchor!=null) heading=Vec3d.ofBottomCenter(anchor).subtract(ctx.c.player.getPos()).normalize();
            }
            if(heading==null) {
                heading=switch(targetDir) {
                    case "north","n" -> new Vec3d(0,0,-1);
                    case "south","s" -> new Vec3d(0,0,1);
                    case "east","e" -> new Vec3d(1,0,0);
                    case "west","w" -> new Vec3d(-1,0,0);
                    case "ne","northeast" -> new Vec3d(0.707,0,-0.707);
                    case "nw","northwest" -> new Vec3d(-0.707,0,-0.707);
                    case "se","southeast" -> new Vec3d(0.707,0,0.707);
                    case "sw","southwest" -> new Vec3d(-0.707,0,0.707);
                    default -> new Vec3d(1,0,0);
                };
            }
            ctx.intent(project(),"Heading "+targetDir+(landSpot!=null?" (spotted dry land at "+landSpot.toShortString()+")":"")+".");
        }

        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) return Status.SUCCEEDED;
            if(++travelTicks>480) return Status.SUCCEEDED;
            var p=ctx.c.player;
            // While in open water, periodically check if dry shore came into range!
            if(p.isTouchingWater()) {
                if(travelTicks%30==0) {
                    var spotted=scanNearestLand(ctx.c.world,p.getBlockPos());
                    if(spotted!=null) {
                        landSpot=spotted;
                        heading=Vec3d.ofBottomCenter(landSpot).subtract(p.getPos()).normalize();
                    }
                }
                Vec3d steerTarget=landSpot!=null?Vec3d.ofBottomCenter(landSpot):p.getPos().add(heading.x*24,0,heading.z*24);
                ctx.label("Swimming toward "+(landSpot!=null?"shore ("+Math.round(p.getPos().distanceTo(steerTarget))+"m)":targetDir));
                Walk.moveToward(ctx.c,steerTarget,true);
                // Keep afloat smoothly on ocean surface!
                ctx.c.options.jumpKey.setPressed(true);
                return Status.RUNNING;
            }
            // On dry land: use A* along our chosen heading!
            if(!ctx.nav.active()) {
                BlockPos goalPos=landSpot!=null?landSpot:
                    ("camp".equals(targetDir) && (ctx.home!=null || ctx.table!=null))?(ctx.home!=null?ctx.home:ctx.table):
                    p.getBlockPos().add((int)Math.round(heading.x*26),0,(int)Math.round(heading.z*26));
                if(!ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(goalPos)<=16,goalPos,2200,48)) {
                    return Status.FAILED;
                }
            }
            ctx.label("Heading "+targetDir+"  |  "+ctx.nav.remaining()+" steps");
            var res=ctx.nav.follow(ctx.c,true);
            if(res==Walk.Navigator.StepResult.STUCK) return Status.FAILED;
            if(res==Walk.Navigator.StepResult.ARRIVED) {
                landSpot=null;
                if(isSatisfied(ctx)) return Status.SUCCEEDED;
            }
            return Status.RUNNING;
        }
    }

    /**
     * Escapes flooded caves, ravines, or enclosed pits to open sky.
     * - If in OPEN WATER (sky visible): NEVER digs! Delegates cleanly to open-ocean swim-to-shore.
     * - If underground/trench: swim-capable A* to open surface, or carves 1x2 staircase upward.
     */
    static final class EscapeToSurfaceSkill implements Skill {
        private int replans, digTicks;
        private boolean diggingOut, openWaterSwim;
        private HeadDirectionSkill swimHelper;
        private Direction stairDir=Direction.EAST;
        private BlockPos digTarget, stepGoal;
        public String id() { return "escape"; }
        public String project() { return "Escape to surface"; }
        public boolean worldModifying() { return false; }
        /** True if pos is connected to genuine open surface terrain (>=15 sky-visible dry blocks), not a narrow trench or pit. */
        static boolean onOpenSurface(net.minecraft.client.world.ClientWorld w,BlockPos start) {
            if(!Walk.safe(w,start) || !w.isSkyVisible(start)) return false;
            var q=new ArrayDeque<BlockPos>();
            var seen=new HashSet<BlockPos>();
            int openSky=0;
            q.add(start);
            seen.add(start);
            while(!q.isEmpty() && seen.size()<60) {
                var cur=q.remove();
                if(w.isSkyVisible(cur) && cur.getY()>=start.getY()-1) {
                    if(++openSky>=16) return true;
                }
                for(var d:Direction.Type.HORIZONTAL) {
                    var adj=cur.offset(d);
                    for(int dy:new int[]{0,1,-1}) {
                        var n=adj.up(dy);
                        if(seen.contains(n) || !Walk.safe(w,n)) continue;
                        if(dy==1 && !Walk.clear(w,cur.up(2))) continue;
                        if(dy==-1 && !Walk.clear(w,adj.up(1))) continue;
                        seen.add(n);
                        q.add(n);
                        break;
                    }
                }
            }
            return false;
        }

        public boolean canRun(SkillContext ctx) {
            var pos=ctx.c.player.getBlockPos();
            return ctx.c.player.isTouchingWater() || !onOpenSurface(ctx.c.world,pos);
        }
        public boolean isSatisfied(SkillContext ctx) {
            var pos=ctx.c.player.getBlockPos();
            return !ctx.c.player.isTouchingWater() && onOpenSurface(ctx.c.world,pos);
        }
        public void onStart(SkillContext ctx) {
            replans=0; digTicks=0; diggingOut=false; openWaterSwim=false; swimHelper=null; digTarget=null; stepGoal=null;
            ctx.nav.clear();
            if(ctx.home!=null) {
                int dx=ctx.home.getX()-ctx.c.player.getBlockX();
                int dz=ctx.home.getZ()-ctx.c.player.getBlockZ();
                stairDir=Math.abs(dx)>=Math.abs(dz)?(dx>=0?Direction.EAST:Direction.WEST):(dz>=0?Direction.SOUTH:Direction.NORTH);
            }
            ctx.intent(project(),"Finding a way out to open land.");
            planExit(ctx);
        }
        public void onStop(SkillContext ctx) { ctx.c.options.attackKey.setPressed(false); }

        private boolean planExit(SkillContext ctx) {
            var w=ctx.c.world;
            var start=ctx.c.player.getBlockPos();
            // CRITICAL: In open sky water (ocean/river/lake), NEVER dig stairs — swim straight to nearest dry land/camp!
            if(ctx.c.player.isTouchingWater() && w.isSkyVisible(start)) {
                openWaterSwim=true;
                swimHelper=new HeadDirectionSkill("land");
                swimHelper.onStart(ctx);
                return true;
            }
            var path=Walk.findPath(w,start,p->onOpenSurface(w,p),null,ctx.nav.activeBlocked(),3500,40,true);
            if(!path.isEmpty() && onOpenSurface(w,path.get(path.size()-1))) {
                ctx.nav.route.clear();
                ctx.nav.route.addAll(path);
                return true;
            }
            // Truly sealed inside an underground cave/trench/pit: carve ascending stairs to open terrain!
            if(ctx.allowWorldModify) {
                diggingOut=true;
                ctx.nav.clear();
                var drySteps=Walk.findPath(w,start,p->false,null,ctx.nav.activeBlocked(),200,16,false);
                BlockPos highest=start;
                for(var bp:drySteps) if(bp.getY()>highest.getY()) highest=bp;
                final BlockPos top=highest;
                if(top.getY()>start.getY()) {
                    var upPath=Walk.findPath(w,start,p->p.equals(top),top,ctx.nav.activeBlocked(),300,18,false);
                    ctx.nav.route.addAll(upPath);
                } else if(ctx.c.player.isTouchingWater()) {
                    var shore=Walk.findShore(w,start,10);
                    if(shore!=null) ctx.nav.route.add(shore);
                }
                Journal.say("Plan","Boxed in at Y="+start.getY()+" — carving stairs up to open terrain.");
                return true;
            }
            return false;
        }

        private boolean clearable(SkillContext ctx,BlockPos q) {
            var w=ctx.c.world;
            if(!w.isChunkLoaded(q)) return false;
            var st=w.getBlockState(q);
            return !st.isAir() && !st.getCollisionShape(w,q).isEmpty() &&
                st.getHardness(w,q)>=0 && !Walk.hazard(st) && !ctx.isProtected(q);
        }

        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) {
                Journal.say("Memory","Reached open ground at "+ctx.c.player.getBlockPos().toShortString()+".");
                return Status.SUCCEEDED;
            }
            if(openWaterSwim && swimHelper!=null) {
                return swimHelper.tick(ctx);
            }
            if(!diggingOut) {
                if(!ctx.nav.active()) {
                    if(++replans>2 || !planExit(ctx)) return Status.FAILED;
                    if(diggingOut) return Status.RUNNING;
                }
                ctx.label("Escaping to surface  |  "+ctx.nav.remaining()+" steps");
                var res=ctx.nav.follow(ctx.c,true);
                if(res==Walk.Navigator.StepResult.STUCK) {
                    if(++replans>2 || !planExit(ctx)) return Status.FAILED;
                } else if(res==Walk.Navigator.StepResult.ARRIVED) {
                    if(isSatisfied(ctx)) return Status.SUCCEEDED;
                    if(!planExit(ctx)) return Status.FAILED;
                }
                return Status.RUNNING;
            }

            // Staircase digging phase!
            var p=ctx.c.player;
            var w=ctx.c.world;
            if(ctx.nav.active()) {
                ctx.label("Moving to dry ledge to dig out");
                ctx.nav.follow(ctx.c,false);
                return Status.RUNNING;
            }
            var cur=p.getBlockPos();
            if(stepGoal!=null) {
                if(cur.equals(stepGoal) || p.getPos().distanceTo(Vec3d.ofBottomCenter(stepGoal))<0.55) {
                    stepGoal=null;
                    digTicks=0;
                    if(isSatisfied(ctx)) return Status.SUCCEEDED;
                } else if(++digTicks<50) {
                    ctx.label("Climbing escape stairs");
                    Walk.moveToward(ctx.c,Vec3d.ofBottomCenter(stepGoal),false);
                    if(p.isOnGround() && stepGoal.getY()>cur.getY()) ctx.c.options.jumpKey.setPressed(true);
                    return Status.RUNNING;
                } else {
                    stepGoal=null;
                    digTicks=0;
                }
            }

            // Pick a safe staircase direction (rotate if fluid is ahead).
            for(int attempt=0;attempt<4;attempt++) {
                var ahead=cur.offset(stairDir);
                boolean wet=Walk.hazard(w.getBlockState(ahead.up(1))) || Walk.hazard(w.getBlockState(ahead.up(2))) ||
                    Walk.hazard(w.getBlockState(ahead.up(3))) || Walk.hazard(w.getBlockState(cur.up(2)));
                if(!wet) break;
                stairDir=stairDir.rotateYClockwise();
            }

            var ahead=cur.offset(stairDir);
            // Carve in order: overhead headroom (cur+2y), ahead+1y, ahead+2y, and if ahead+0y is air/empty walk forward instead!
            BlockPos nextBlock=null;
            if(clearable(ctx,cur.up(2))) nextBlock=cur.up(2);
            else if(clearable(ctx,ahead.up(1))) nextBlock=ahead.up(1);
            else if(clearable(ctx,ahead.up(2))) nextBlock=ahead.up(2);
            else if(Walk.safe(w,ahead.up(1))) {
                stepGoal=ahead.up(1);
                digTicks=0;
                return Status.RUNNING;
            } else if(Walk.safe(w,ahead)) {
                stepGoal=ahead;
                digTicks=0;
                return Status.RUNNING;
            } else if(clearable(ctx,ahead)) {
                nextBlock=ahead;
            } else {
                // Dead-end (e.g. pit drop ahead): rotate staircase direction.
                stairDir=stairDir.rotateYClockwise();
                if(++replans>8) return Status.FAILED;
                return Status.RUNNING;
            }

            ctx.label("Digging stairs to surface (Y="+cur.getY()+")");
            ctx.selectBestPickaxe();
            if(!nextBlock.equals(digTarget)) { digTarget=nextBlock; digTicks=0; }
            Walk.face(ctx.c,digTarget.toCenterPos());
            if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(digTarget)) {
                ctx.c.options.attackKey.setPressed(true);
                digTicks=0;
            } else if(++digTicks>45) {
                // Step slightly toward center of current block for clean line-of-sight.
                Walk.moveToward(ctx.c,Vec3d.ofBottomCenter(cur),false);
                if(digTicks>90) { stairDir=stairDir.rotateYClockwise(); digTarget=null; digTicks=0; if(++replans>12) return Status.FAILED; }
            }
            return Status.RUNNING;
        }
    }

    /** Walks to Steve's placed bed at sunset/night or thunderstorm and sleeps to skip the night! */
    static final class SleepSkill implements Skill {
        private int retries, replans, sleepAttempts;
        public String id() { return "sleep"; }
        public String project() { return "Sleep through the night"; }
        public boolean worldModifying() { return false; }
        private boolean isSleepTime(SkillContext ctx) {
            long tod=ctx.c.world.getTimeOfDay()%24000;
            return tod>=12542 || ctx.c.world.isThundering();
        }
        public boolean canRun(SkillContext ctx) {
            return ctx.hasBed() && ctx.bed!=null && isSleepTime(ctx);
        }
        public boolean isSatisfied(SkillContext ctx) {
            return !isSleepTime(ctx) && !ctx.c.player.isSleeping();
        }
        public void onStart(SkillContext ctx) {
            retries=0; replans=0; sleepAttempts=0;
            ctx.nav.clear();
            ctx.intent(project(),"Heading to my bed at "+ctx.bed.toShortString()+" to skip the night.");
        }
        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            if(p.isSleeping()) {
                ctx.label("Sleeping until morning");
                return Status.RUNNING;
            }
            if(isSatisfied(ctx)) {
                Journal.say("Memory","Slept through the night — fresh morning at camp!");
                ctx.b.reward(40);
                return Status.SUCCEEDED;
            }
            if(ctx.bed==null || (ctx.c.world.isChunkLoaded(ctx.bed) && !ctx.c.world.getBlockState(ctx.bed).isIn(BlockTags.BEDS)))
                return Status.FAILED;
            if(ctx.nav.active()) {
                ctx.label("Walking to bed  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK && ++replans>3) return Status.FAILED;
                return Status.RUNNING;
            }
            if(p.getEyePos().distanceTo(ctx.bed.toCenterPos())>3.8) {
                if(++replans>4 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(ctx.bed)<=4,ctx.bed,3500,72))
                    return Status.FAILED;
                return Status.RUNNING;
            }
            ctx.label("Getting into bed");
            Walk.face(ctx.c,ctx.bed.toCenterPos());
            if(ctx.c.crosshairTarget instanceof BlockHitResult hit && ctx.c.world.getBlockState(hit.getBlockPos()).isIn(BlockTags.BEDS)) {
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                p.swingHand(Hand.MAIN_HAND);
                ctx.waitUntil=ctx.ticks+25;
                if(++sleepAttempts>5) return Status.FAILED; // e.g., monsters too close to bed
            } else if(++retries>40) {
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    static final class RestSkill implements Skill {
        private int endTick;
        private final int durationTicks;
        RestSkill(int durationTicks) { this.durationTicks=durationTicks; }
        public String id() { return "rest"; }
        public String project() { return "Take a breather"; }
        public boolean worldModifying() { return false; }
        public boolean canRun(SkillContext ctx) { return true; }
        public boolean isSatisfied(SkillContext ctx) { return ctx.ticks>=endTick; }
        public void onStart(SkillContext ctx) {
            ctx.nav.clear();
            endTick=ctx.ticks+durationTicks;
            ctx.intent(project(),"Catching my breath and keeping watch.");
            ctx.label("Resting");
        }
        public Status tick(SkillContext ctx) {
            ctx.label("Resting");
            return isSatisfied(ctx)?Status.SUCCEEDED:Status.RUNNING;
        }
    }

    static final class ReturnToCampSkill implements Skill {
        private int replans;
        public String id() { return "camp"; }
        public String project() { return "Return to camp"; }
        public boolean worldModifying() { return false; }
        public boolean canRun(SkillContext ctx) { return ctx.campDistance()>3; }
        public boolean isSatisfied(SkillContext ctx) {
            int d=ctx.campDistance();
            return d>=0 && d<=2;
        }
        public void onStart(SkillContext ctx) {
            replans=0;
            ctx.nav.clear();
            BlockPos anchor=ctx.home!=null?ctx.home:ctx.table;
            ctx.intent(project(),"Heading back into camp at "+anchor.toShortString()+".");
            planHome(ctx);
        }
        private boolean planHome(SkillContext ctx) {
            BlockPos anchor=ctx.home!=null?ctx.home:ctx.table;
            return ctx.nav.plan(ctx.c.world,ctx.c.player.getBlockPos(),
                q->q.getSquaredDistance(anchor)<=3,anchor,3500,72);
        }
        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) return Status.SUCCEEDED;
            if(!ctx.nav.active()) {
                if(++replans>3 || !planHome(ctx)) return Status.FAILED;
            }
            ctx.label("Returning to camp  |  "+ctx.nav.remaining()+" steps");
            var res=ctx.nav.follow(ctx.c,true);
            if(res==Walk.Navigator.StepResult.STUCK) {
                if(++replans>3) return Status.FAILED;
                planHome(ctx);
            } else if(res==Walk.Navigator.StepResult.ARRIVED) {
                return isSatisfied(ctx)?Status.SUCCEEDED:Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    static final class ExploreAreaSkill implements Skill {
        private BlockPos target, startPos;
        private int replans;
        public String id() { return "explore"; }
        public String project() { return "Explore area"; }
        public boolean worldModifying() { return false; }
        public boolean canRun(SkillContext ctx) { return true; }
        public boolean isSatisfied(SkillContext ctx) {
            return target!=null && ctx.c.player.getBlockPos().getSquaredDistance(target)<=25;
        }
        public void onStart(SkillContext ctx) {
            replans=0;
            ctx.nav.clear();
            startPos=ctx.c.player.getBlockPos();
            BlockPos origin=ctx.home!=null?ctx.home:startPos;
            double angle=Math.random()*Math.PI*2;
            int radius=ctx.home!=null?30:22;
            target=origin.add((int)(Math.cos(angle)*radius),0,(int)(Math.sin(angle)*radius));
            ctx.trips++;
            ctx.intent("Explore near camp",switch(ctx.trips%3) {
                case 1 -> "Scouting toward "+target.toShortString()+" for ore and wildlife.";
                case 2 -> "Checking the "+(target.getX()<origin.getX()?"west":"east")+" side of camp.";
                default -> "Exploring around "+target.toShortString()+".";
            });
            planScout(ctx);
        }
        private boolean planScout(SkillContext ctx) {
            return ctx.nav.plan(ctx.c.world,ctx.c.player.getBlockPos(),
                q->q.getSquaredDistance(target)<36,target,2200,48);
        }
        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) return Status.SUCCEEDED;
            if(!ctx.nav.active()) {
                if(ctx.c.player.getBlockPos().getSquaredDistance(startPos)>=16*16) return Status.SUCCEEDED;
                if(++replans>2 || !planScout(ctx)) return Status.FAILED;
            }
            ctx.label("Exploring  |  "+ctx.nav.remaining()+" steps");
            var res=ctx.nav.follow(ctx.c,true);
            if(res==Walk.Navigator.StepResult.STUCK) {
                if(++replans>2) return Status.FAILED;
                planScout(ctx);
            } else if(res==Walk.Navigator.StepResult.ARRIVED) {
                return Status.SUCCEEDED;
            }
            return Status.RUNNING;
        }
    }

    /** Spends Puffish Skills / RPG Series class skill points autonomously for Steve's chosen archetype. */
    static final class LevelUpSkill implements Skill {
        private final ClassBrain.Archetype arch;
        private final int caution;
        private boolean done;
        LevelUpSkill(ClassBrain.Archetype arch,int caution) { this.arch=arch; this.caution=caution; }
        public String id() { return "levelup"; }
        public String project() { return "Upgrade "+arch.id+" build"; }
        public boolean worldModifying() { return false; }
        public boolean canRun(SkillContext ctx) {
            var tree=ClassBrain.ModBridge.inspectSkillTrees();
            return tree.totalPointsLeft()>0 && !tree.affordable().isEmpty();
        }
        public boolean isSatisfied(SkillContext ctx) { return done; }
        public void onStart(SkillContext ctx) { done=false; ctx.nav.clear(); }
        public Status tick(SkillContext ctx) {
            var tree=ClassBrain.ModBridge.inspectSkillTrees();
            var pick=ClassBrain.pickBestNode(arch,tree.affordable(),caution);
            if(pick==null) return Status.FAILED;
            if(ClassBrain.ModBridge.unlockSkillNode(pick.categoryId(),pick.skillId())) {
                done=true;
                String msg="Unlocked "+pick.title()+" ("+pick.categoryTitle()+") for my "+arch.id+" build.";
                ctx.b.remember(msg);
                Journal.say("Build",msg);
                ctx.b.reward(35);
                return Status.SUCCEEDED;
            }
            return Status.FAILED;
        }
    }

    /** Hunts a nearby passive food animal when Steve needs food and collects its drops. */
    static final class HuntFoodSkill implements Skill {
        private final ClassBrain.Archetype arch;
        private AnimalEntity prey;
        private int startMeat, chaseTicks, pickupTicks;
        HuntFoodSkill(ClassBrain.Archetype arch) { this.arch=arch; }
        public String id() { return "hunt"; }
        public String project() { return "Hunt for food"; }
        public boolean worldModifying() { return false; }
        public boolean canRun(SkillContext ctx) {
            return findPrey(ctx)!=null;
        }
        public boolean isSatisfied(SkillContext ctx) {
            return ctx.countRawMeat()>startMeat && pickupTicks>12;
        }
        private AnimalEntity findPrey(SkillContext ctx) {
            var p=ctx.c.player;
            boolean wantWool=!ctx.hasBed() && ctx.bestWoolCount()<3;
            AnimalEntity best=null;
            double bestScore=30.0;
            for(var e:ctx.c.world.getEntities()) {
                if(!(e instanceof AnimalEntity a) || !a.isAlive() || a.isBaby()) continue;
                boolean foodMob=a instanceof CowEntity || a instanceof PigEntity || a instanceof SheepEntity ||
                    a instanceof ChickenEntity || a instanceof RabbitEntity;
                if(!foodMob) continue;
                double d=p.distanceTo(a);
                if(d>28.0 || !p.canSee(a)) continue;
                // Strongly prefer sheep when Steve still needs 3 wool to craft a bed!
                double score=d-(wantWool && a instanceof SheepEntity?14.0:0.0);
                if(score<bestScore) { bestScore=score; best=a; }
            }
            return best;
        }
        public void onStart(SkillContext ctx) {
            prey=findPrey(ctx);
            startMeat=ctx.countRawMeat();
            chaseTicks=0; pickupTicks=0;
            ctx.nav.clear();
            ctx.intent(project(),"Low on food — hunting nearby wildlife for meat.");
        }
        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            if(prey==null || !prey.isAlive()) {
                // Collect dropped meat/leather/wool.
                pickupTicks++;
                for(var item:ctx.c.world.getEntitiesByClass(ItemEntity.class,p.getBoundingBox().expand(6),e->true)) {
                    if(item.distanceTo(p)>0.6) Walk.moveToward(ctx.c,item.getPos(),true);
                    return Status.RUNNING;
                }
                return ctx.countRawMeat()>startMeat?Status.SUCCEEDED:Status.FAILED;
            }
            if(++chaseTicks>320) return Status.FAILED;
            ctx.label("Hunting "+prey.getType().getName().getString().toLowerCase(Locale.ROOT));
            int w=Combat.findBestWeapon(p,arch);
            if(w>=0) p.getInventory().selectedSlot=w;
            Walk.face(ctx.c,prey.getEyePos());
            if(p.distanceTo(prey)<3.1) {
                if(p.getAttackCooldownProgress(0)>=0.95f) {
                    ctx.c.interactionManager.attackEntity(p,prey);
                    p.swingHand(Hand.MAIN_HAND);
                }
                return Status.RUNNING;
            }
            if(!ctx.nav.active() || chaseTicks%12==0) {
                ctx.nav.plan(ctx.c.world,p.getBlockPos(),pos->pos.getSquaredDistance(prey.getBlockPos())<=4,prey.getBlockPos(),450,28);
            }
            ctx.nav.follow(ctx.c,true);
            return Status.RUNNING;
        }
    }

    // -------------------------------------------------------------------------
    // 2. World-Modifying Survival & Thriving Skills (gated by ctx.allowWorldModify)
    // -------------------------------------------------------------------------

    static final class HarvestWoodSkill implements Skill {
        private BlockPos trunk;
        private int startLogs, aimTicks, replans;
        public String id() { return "wood"; }
        public String project() { return "Gather timber"; }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) { return ctx.allowWorldModify; }
        public boolean isSatisfied(SkillContext ctx) { return ctx.countTag(ItemTags.LOGS)>startLogs && trunk==null; }
        public void onStart(SkillContext ctx) {
            trunk=null; aimTicks=0; replans=0;
            startLogs=ctx.countTag(ItemTags.LOGS);
            ctx.nav.clear();
            ctx.intent(project(),"Looking for a nearby tree to chop.");
        }
        public void onStop(SkillContext ctx) { ctx.c.options.attackKey.setPressed(false); }
        private boolean searchTree(SkillContext ctx) {
            var p=ctx.c.player.getBlockPos();
            var w=ctx.c.world;
            final BlockPos[] foundTrunk={null};
            boolean ok=ctx.nav.plan(w,p,pos->{
                for(var d:Direction.Type.HORIZONTAL) {
                    var q=pos.offset(d);
                    if(w.isChunkLoaded(q) && ctx.isLog(q) && ctx.isLog(q.up()) && !ctx.rejected.contains(q)) {
                        foundTrunk[0]=q;
                        return true;
                    }
                }
                return false;
            },null,6500,64);
            trunk=foundTrunk[0];
            if(trunk==null) while(ctx.nav.route.size()>26) ctx.nav.route.removeLast();
            return ok;
        }
        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) { ctx.b.reward(25); return Status.SUCCEEDED; }
            var p=ctx.c.player;
            if(ctx.nav.active()) {
                ctx.label("Walking to timber  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK) {
                    trunk=null;
                    if(++replans>4) return Status.FAILED;
                }
                return Status.RUNNING;
            }
            if(trunk==null) {
                ctx.label("Looking for timber");
                if(++replans>6 || !searchTree(ctx)) return Status.FAILED;
                aimTicks=0;
                return Status.RUNNING;
            }
            if(++aimTicks>600) { ctx.reject(trunk); trunk=null; return Status.FAILED; }
            for(int dy:new int[]{1,0,2,3,4,5}) {
                var q=trunk.up(dy);
                if(!ctx.isLog(q) || p.getEyePos().distanceTo(q.toCenterPos())>4.45) continue;
                ctx.label("Chopping wood");
                Walk.face(ctx.c,q.toCenterPos());
                if(ctx.c.crosshairTarget instanceof BlockHitResult hit &&
                   (hit.getBlockPos().equals(q) || ctx.c.world.getBlockState(hit.getBlockPos()).isIn(BlockTags.LEAVES))) {
                    ctx.c.options.attackKey.setPressed(true);
                }
                return Status.RUNNING;
            }
            ctx.label("Picking up logs");
            for(var item:ctx.c.world.getEntitiesByClass(ItemEntity.class,p.getBoundingBox().expand(4),e->e.getStack().isIn(ItemTags.LOGS))) {
                if(item.distanceTo(p)>0.55) Walk.moveToward(ctx.c,item.getPos(),false);
                return Status.RUNNING;
            }
            if(ctx.countTag(ItemTags.LOGS)>startLogs) { trunk=null; ctx.b.reward(25); return Status.SUCCEEDED; }
            if(p.getPos().distanceTo(Vec3d.ofBottomCenter(trunk))>0.7) Walk.moveToward(ctx.c,Vec3d.ofBottomCenter(trunk),false);
            else trunk=null;
            return Status.RUNNING;
        }
    }

    static final class SetupCampSkill implements Skill {
        private int recipeStart, placeRetries;
        private boolean craftingTable;
        public String id() { return "workbench"; }
        public String project() { return "Set up workbench"; }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) {
            return ctx.allowWorldModify && !ctx.hasWorkbench() &&
                (ctx.count(Items.CRAFTING_TABLE)>0 || ctx.countTag(ItemTags.PLANKS)>=4 || ctx.countTag(ItemTags.LOGS)>=1);
        }
        public boolean isSatisfied(SkillContext ctx) { return ctx.hasWorkbench() && ctx.b.memory.containsKey("camp"); }
        public void onStart(SkillContext ctx) {
            recipeStart=0; placeRetries=0; craftingTable=false;
            ctx.nav.clear();
            ctx.intent(project(),"Turning logs into a workbench.");
        }
        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            var h=p.playerScreenHandler;
            if(ctx.table!=null && ctx.c.world.getBlockState(ctx.table).isOf(Blocks.CRAFTING_TABLE)) {
                if(!ctx.b.memory.containsKey("camp")) {
                    ctx.b.memory.setProperty("camp",ctx.table.toShortString());
                    ctx.b.remember("I built my workbench at "+ctx.table.toShortString());
                    ctx.b.reward(45);
                }
                ctx.label("Workbench built!");
                return Status.SUCCEEDED;
            }
            if(recipeStart>0) {
                ctx.label(craftingTable?"Crafting a workbench":"Crafting planks");
                if(ctx.ticks-recipeStart<10) return Status.RUNNING;
                var out=h.getSlot(0).getStack();
                if(craftingTable?out.isOf(Items.CRAFTING_TABLE):out.isIn(ItemTags.PLANKS)) {
                    ctx.click(0,0,SlotActionType.QUICK_MOVE);
                    recipeStart=0;
                    ctx.waitUntil=ctx.ticks+10;
                    return Status.RUNNING;
                }
                if(ctx.ticks-recipeStart>60) {
                    for(int i=1;i<=4;i++) if(h.getSlot(i).hasStack()) ctx.click(i,0,SlotActionType.QUICK_MOVE);
                    recipeStart=0;
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            if(ctx.count(Items.CRAFTING_TABLE)>0) {
                ctx.label("Setting up camp");
                if(!ctx.select(Items.CRAFTING_TABLE)) return Status.FAILED;
                for(var dir:Direction.Type.HORIZONTAL) {
                    var q=p.getBlockPos().offset(dir);
                    if(!ctx.c.world.isAir(q) || !Walk.safe(ctx.c.world,q) || ctx.rejected.contains(q)) continue;
                    Walk.face(ctx.c,Vec3d.ofBottomCenter(q));
                    if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(q.down()) && hit.getSide()==Direction.UP) {
                        ctx.table=q;
                        ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                        p.swingHand(Hand.MAIN_HAND);
                        ctx.waitUntil=ctx.ticks+15;
                        return Status.RUNNING;
                    }
                    if(++placeRetries>50) { ctx.reject(q); placeRetries=0; }
                    return Status.RUNNING;
                }
                return Status.FAILED;
            }
            int planks=ctx.findTagSlot(ItemTags.PLANKS,4);
            if(planks>=0) { startInventoryCraft(ctx,planks,true); return Status.RUNNING; }
            int wood=ctx.findTagSlot(ItemTags.LOGS,1);
            if(wood>=0) { startInventoryCraft(ctx,wood,false); return Status.RUNNING; }
            return Status.FAILED;
        }
        private void startInventoryCraft(SkillContext ctx,int source,boolean bench) {
            var h=ctx.c.player.playerScreenHandler;
            if(!h.getCursorStack().isEmpty()) return;
            for(int i=1;i<=4;i++) if(h.getSlot(i).hasStack()) return;
            craftingTable=bench;
            ctx.click(source,0,SlotActionType.PICKUP);
            for(int i=1;i<=(bench?4:1);i++) ctx.click(i,1,SlotActionType.PICKUP);
            if(!h.getCursorStack().isEmpty()) ctx.click(source,0,SlotActionType.PICKUP);
            recipeStart=ctx.ticks;
        }
    }

    static final class MineStoneSkill implements Skill {
        private final int targetQuota;
        private BlockPos ore, pillar;
        private int miningTicks, replans, minedBlocks;
        MineStoneSkill(int targetQuota) { this.targetQuota=targetQuota; }
        public String id() { return "mine"; }
        public String project() { return "Mine stone and ore"; }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) {
            return ctx.allowWorldModify && ctx.hasPickaxe() && ctx.count(Items.COBBLESTONE)<targetQuota;
        }
        public boolean isSatisfied(SkillContext ctx) {
            return pillar==null && ctx.count(Items.COBBLESTONE)>=targetQuota;
        }
        public void onStart(SkillContext ctx) {
            ore=null; pillar=null; miningTicks=0; replans=0; minedBlocks=0;
            ctx.nav.clear();
            ctx.intent(project(),"Prospecting for stone, coal, and iron ("+ctx.count(Items.COBBLESTONE)+" / "+targetQuota+").");
        }
        public void onStop(SkillContext ctx) { ctx.c.options.attackKey.setPressed(false); }

        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            int count=ctx.count(Items.COBBLESTONE);
            int refY=ctx.table!=null?ctx.table.getY():(ctx.home!=null?ctx.home.getY():p.getBlockY());

            if(pillar!=null || p.getBlockY()<refY-1 && count>0) {
                ctx.label("Climbing out of the quarry");
                if(pillar==null) {
                    if(!p.isOnGround()) return Status.RUNNING;
                    pillar=p.getBlockPos();
                }
                if(!ctx.c.world.isAir(pillar)) { pillar=null; ctx.waitUntil=ctx.ticks+12; return Status.RUNNING; }
                Vec3d base=Vec3d.ofBottomCenter(pillar);
                if(p.getPos().subtract(base).horizontalLength()>0.21) { Walk.moveToward(ctx.c,base,false); return Status.RUNNING; }
                if(!ctx.select(Items.COBBLESTONE)) { pillar=null; return Status.FAILED; }
                Walk.face(ctx.c,base);
                if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(pillar.down()) && hit.getSide()==Direction.UP) {
                    if(p.isOnGround()) ctx.c.options.jumpKey.setPressed(true);
                    if(p.getY()-pillar.getY()>1.02) {
                        ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                        p.swingHand(Hand.MAIN_HAND);
                    }
                }
                return Status.RUNNING;
            }

            if(isSatisfied(ctx) || minedBlocks>=12) return Status.SUCCEEDED;
            if(!ctx.selectBestPickaxe()) return Status.FAILED;

            if(ctx.nav.active()) {
                ctx.label("Prospecting for stone/ore  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK) {
                    if(++replans>4) return Status.FAILED;
                }
                return Status.RUNNING;
            }

            ctx.label("Mining  |  "+count+" / "+targetQuota+" cobble");
            if(ore!=null && ctx.c.world.isAir(ore)) {
                if(++miningTicks<8) return Status.RUNNING;
                if(Walk.safe(ctx.c.world,ore) && p.getPos().distanceTo(Vec3d.ofBottomCenter(ore))>0.6 && miningTicks<36) {
                    Walk.moveToward(ctx.c,Vec3d.ofBottomCenter(ore),false);
                    return Status.RUNNING;
                }
                minedBlocks++;
                ore=null; miningTicks=0;
            }
            if(ore==null) {
                // Prioritize adjacent coal/iron ore first, then stone.
                for(var d:Direction.Type.HORIZONTAL) {
                    var q=p.getBlockPos().offset(d);
                    if(ctx.isValuableOre(q)) { ore=q; break; }
                    if(ctx.isValuableOre(q.up())) { ore=q.up(); break; }
                }
                if(ore==null) {
                    for(var d:Direction.Type.HORIZONTAL) {
                        var q=p.getBlockPos().offset(d);
                        if(ctx.isMineableBlock(q)) { ore=q; break; }
                        if(q.getY()>=refY && ctx.isMineableBlock(q.down())) { ore=q.down(); break; }
                    }
                }
                if(ore==null) {
                    boolean found=ctx.nav.plan(ctx.c.world,p.getBlockPos(),pos->{
                        for(var d:Direction.Type.HORIZONTAL)
                            if(ctx.isMineableBlock(pos.offset(d)) || pos.getY()>=refY && ctx.isMineableBlock(pos.offset(d).down()))
                                return true;
                        return false;
                    },null,4500,48);
                    if(!found || ++replans>5) return Status.FAILED;
                    return Status.RUNNING;
                }
            }
            Walk.face(ctx.c,ore.toCenterPos());
            if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(ore)) {
                ctx.c.options.attackKey.setPressed(true);
                miningTicks=0;
            } else if(++miningTicks>35) {
                ctx.reject(ore);
                ore=null; miningTicks=0;
            }
            return Status.RUNNING;
        }
    }

    static final class BuildShelterSkill implements Skill {
        private BlockPos site;
        private int retries, replans;
        public String id() { return "shelter"; }
        public String project() { return "Build a shelter"; }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) {
            return ctx.allowWorldModify && !ctx.hasShelter() && ctx.count(Items.COBBLESTONE)>=16;
        }
        public boolean isSatisfied(SkillContext ctx) { return ctx.hasShelter(); }
        public void onStart(SkillContext ctx) {
            site=null; retries=0; replans=0;
            ctx.nav.clear();
            ctx.intent(project(),"I have enough cobblestone to put up a shelter.");
        }
        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) return Status.SUCCEEDED;
            var p=ctx.c.player;
            if(ctx.nav.active()) {
                ctx.label("Finding shelter site  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK) {
                    if(++replans>4) return Status.FAILED;
                }
                return Status.RUNNING;
            }
            if(site==null) {
                if(!ctx.isFlat3x3(p.getBlockPos())) {
                    if(++replans>4 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),ctx::isFlat3x3,null,3500,40))
                        return Status.FAILED;
                    return Status.RUNNING;
                }
                site=p.getBlockPos();
            }
            Vec3d center=Vec3d.ofBottomCenter(site);
            if(p.getPos().subtract(center).horizontalLength()>0.19) { Walk.moveToward(ctx.c,center,false); return Status.RUNNING; }
            List<BlockPos> shell=new ArrayList<>(16);
            for(int y=0;y<2;y++) {
                for(int x:new int[]{-1,1}) for(int z:new int[]{-1,1}) shell.add(site.add(x,y,z));
                for(var d:List.of(Direction.NORTH,Direction.WEST,Direction.EAST)) shell.add(site.offset(d).up(y));
            }
            shell.add(site.north().up(2));
            shell.add(site.up(2));
            for(int i=0;i<shell.size();i++) {
                var q=shell.get(i);
                if(ctx.c.world.getBlockState(q).isOf(Blocks.COBBLESTONE)) continue;
                ctx.label("Building a shelter  |  "+i+" / 16");
                if(!ctx.select(Items.COBBLESTONE)) return Status.FAILED;
                var anchor=i==15?q.north():q.down();
                var side=i==15?Direction.SOUTH:Direction.UP;
                if(i==14 && p.isOnGround()) ctx.c.options.jumpKey.setPressed(true);
                Walk.face(ctx.c,anchor.toCenterPos().offset(side,0.5));
                if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(anchor) && hit.getSide()==side) {
                    ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                    p.swingHand(Hand.MAIN_HAND);
                    ctx.waitUntil=ctx.ticks+7;
                    retries=0;
                } else if(++retries>80) {
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            ctx.home=site;
            ctx.b.memory.setProperty("shelter",site.toShortString());
            ctx.b.remember("I built a stone shelter at "+site.toShortString());
            ctx.b.reward(70);
            ctx.label("Shelter complete");
            return Status.SUCCEEDED;
        }
    }

    /** Cooks raw meat or smelts raw iron at the camp furnace. */
    static final class SmeltSkill implements Skill {
        private int retries, replans, startOutputs;
        public String id() { return "smelt"; }
        public String project() { return "Smelt at furnace"; }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) {
            return ctx.allowWorldModify && ctx.hasFurnace() && ctx.furnace!=null &&
                (ctx.countRawMeat()>0 || ctx.count(Items.RAW_IRON)>0) && ctx.countFuel()>0;
        }
        public boolean isSatisfied(SkillContext ctx) { return currentOutputs(ctx)>startOutputs; }
        private int currentOutputs(SkillContext ctx) {
            return ctx.count(Items.IRON_INGOT)+Combat.countSafeFood(ctx.c.player);
        }
        public void onStart(SkillContext ctx) {
            retries=0; replans=0;
            startOutputs=currentOutputs(ctx);
            ctx.nav.clear();
            ctx.intent(project(),"Heading to the furnace to cook food and smelt iron.");
        }
        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) { ctx.b.reward(30); return Status.SUCCEEDED; }
            var p=ctx.c.player;
            if(ctx.furnace==null || (ctx.c.world.isChunkLoaded(ctx.furnace) && !ctx.c.world.getBlockState(ctx.furnace).isOf(Blocks.FURNACE)))
                return Status.FAILED;
            if(ctx.nav.active()) {
                ctx.label("Walking to furnace  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK && ++replans>3) return Status.FAILED;
                return Status.RUNNING;
            }
            if(p.getEyePos().distanceTo(ctx.furnace.toCenterPos())>3.8) {
                if(++replans>4 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(ctx.furnace)<=4,ctx.furnace,3000,64))
                    return Status.FAILED;
                return Status.RUNNING;
            }
            ctx.label("Using the furnace");
            Walk.face(ctx.c,ctx.furnace.toCenterPos());
            if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(ctx.furnace)) {
                ctx.furnaceTicks=0;
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                ctx.waitUntil=ctx.ticks+15;
            } else if(++retries>40) {
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    /** Universal dynamic crafting skill: crafts ANY vanilla or modded RecipeManager item requested by Qwen! */
    static final class DynamicCraftSkill implements Skill {
        private final RecipeEngine.RecipePlan plan;
        private int startCount, retries, replans;
        DynamicCraftSkill(RecipeEngine.RecipePlan plan) { this.plan=plan; }
        public String id() { return "craft"; }
        public String project() { return "Craft "+plan.output().getName().getString().toLowerCase(Locale.ROOT); }
        public boolean worldModifying() { return true; }
        public boolean canRun(SkillContext ctx) {
            return ctx.allowWorldModify && ctx.hasWorkbench() && RecipeEngine.hasAllIngredients(ctx.c,plan);
        }
        public boolean isSatisfied(SkillContext ctx) { return ctx.count(plan.output())>startCount; }
        public void onStart(SkillContext ctx) {
            retries=0; replans=0;
            startCount=ctx.count(plan.output());
            ctx.nav.clear();
            ctx.pendingDynamicRecipe=plan;
            ctx.intent(project(),"Heading to the workbench to craft "+plan.output().getName().getString().toLowerCase(Locale.ROOT)+".");
        }
        public Status tick(SkillContext ctx) {
            if(isSatisfied(ctx)) { ctx.b.reward(30); return Status.SUCCEEDED; }
            var p=ctx.c.player;
            if(ctx.nav.active()) {
                ctx.label("Walking to workbench  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK && ++replans>4) return Status.FAILED;
                return Status.RUNNING;
            }
            if(p.getEyePos().distanceTo(ctx.table.toCenterPos())>3.7) {
                if(++replans>4 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(ctx.table)<=3,ctx.table,3500,64))
                    return Status.FAILED;
                return Status.RUNNING;
            }
            ctx.label("Crafting "+plan.output().getName().getString().toLowerCase(Locale.ROOT));
            ctx.pendingDynamicRecipe=plan;
            Walk.face(ctx.c,ctx.table.toCenterPos());
            if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(ctx.table)) {
                ctx.benchTicks=0; retries=0;
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                ctx.waitUntil=ctx.ticks+12;
            } else if(++retries>35) {
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    /** Crafts tools, melee weapons, shield, bed, iron armor, furnace, and torches at the workbench. */
    static final class CraftGearSkill implements Skill {
        private final Item product;
        private int recipeStart, retries, replans, startCount;
        private BlockPos placingFurnace, placingBed;

        CraftGearSkill(Item product) { this.product=product; }
        public String id() { return "craft"; }
        public String project() {
            if(product==Items.WHITE_BED) return "Craft and place a bed";
            return "Craft "+product.getName().getString().toLowerCase(Locale.ROOT);
        }
        public boolean worldModifying() { return true; }

        private boolean canMakeSticks(SkillContext ctx,int needed) {
            return ctx.count(Items.STICK)>=needed || ctx.countTag(ItemTags.PLANKS)>=2 || ctx.countTag(ItemTags.LOGS)>=1;
        }
        private boolean canHavePlanks(SkillContext ctx,int needed) {
            return ctx.countTag(ItemTags.PLANKS)>=needed || ctx.countTag(ItemTags.PLANKS)+ctx.countTag(ItemTags.LOGS)*4>=needed;
        }

        public boolean canRun(SkillContext ctx) {
            if(!ctx.allowWorldModify || !ctx.hasWorkbench()) return false;
            if(product==Items.WHITE_BED) return !ctx.hasBed() && (ctx.findBedSlot()>=0 || (ctx.matchingWoolForBed()!=null && canHavePlanks(ctx,3)));
            if(product==Items.WOODEN_PICKAXE) return !ctx.hasPickaxe() && canHavePlanks(ctx,3) && canMakeSticks(ctx,2);
            if(product==Items.STONE_PICKAXE) return !ctx.hasStoneTierPickaxe() && ctx.count(Items.COBBLESTONE)>=3 && canMakeSticks(ctx,2);
            if(product==Items.STONE_SWORD) return ctx.count(Items.STONE_SWORD)==0 && ctx.count(Items.IRON_SWORD)==0 && ctx.count(Items.COBBLESTONE)>=2 && canMakeSticks(ctx,1);
            if(product==Items.IRON_SWORD) return ctx.count(Items.IRON_SWORD)==0 && ctx.count(Items.IRON_INGOT)>=2 && canMakeSticks(ctx,1);
            if(product==Items.IRON_PICKAXE) return ctx.count(Items.IRON_PICKAXE)==0 && ctx.count(Items.IRON_INGOT)>=3 && canMakeSticks(ctx,2);
            if(product==Items.SHIELD) return !Combat.isShield(ctx.c.player.getOffHandStack()) && ctx.count(Items.SHIELD)==0 && ctx.count(Items.IRON_INGOT)>=1 && canHavePlanks(ctx,6);
            if(product==Items.FURNACE) return !ctx.hasFurnace() && (ctx.count(Items.FURNACE)>0 || ctx.count(Items.COBBLESTONE)>=8);
            if(product==Items.TORCH) return ctx.count(Items.TORCH)<4 && (ctx.count(Items.COAL)>0 || ctx.count(Items.CHARCOAL)>0) && canMakeSticks(ctx,1);
            if(product==Items.IRON_CHESTPLATE) return ctx.count(Items.IRON_INGOT)>=8 && !ctx.c.player.getInventory().getArmorStack(2).isOf(Items.IRON_CHESTPLATE);
            if(product==Items.IRON_LEGGINGS) return ctx.count(Items.IRON_INGOT)>=7 && !ctx.c.player.getInventory().getArmorStack(1).isOf(Items.IRON_LEGGINGS);
            if(product==Items.IRON_HELMET) return ctx.count(Items.IRON_INGOT)>=5 && !ctx.c.player.getInventory().getArmorStack(3).isOf(Items.IRON_HELMET);
            if(product==Items.IRON_BOOTS) return ctx.count(Items.IRON_INGOT)>=4 && !ctx.c.player.getInventory().getArmorStack(0).isOf(Items.IRON_BOOTS);
            return false;
        }

        public boolean isSatisfied(SkillContext ctx) {
            if(product==Items.FURNACE) return ctx.hasFurnace();
            if(product==Items.WHITE_BED) return ctx.hasBed();
            return ctx.count(product)>startCount;
        }

        public void onStart(SkillContext ctx) {
            recipeStart=0; retries=0; replans=0; placingFurnace=null; placingBed=null;
            startCount=ctx.count(product);
            ctx.nav.clear();
            ctx.pendingBenchProduct=product;
            ctx.intent(project(),"Heading to the workbench to "+project().toLowerCase(Locale.ROOT)+".");
        }

        public Status tick(SkillContext ctx) {
            var p=ctx.c.player;
            var h=p.playerScreenHandler;
            if(placingBed!=null && ctx.c.world.getBlockState(placingBed).isIn(BlockTags.BEDS)) {
                ctx.bed=placingBed;
                ctx.b.memory.setProperty("bed",placingBed.toShortString());
                ctx.b.remember("I set up a bed at camp ("+placingBed.toShortString()+") to skip Hard nights.");
                ctx.b.reward(55);
                // Right-click once to bind respawn point right away!
                Walk.face(ctx.c,placingBed.toCenterPos());
                if(ctx.c.crosshairTarget instanceof BlockHitResult hit && ctx.c.world.getBlockState(hit.getBlockPos()).isIn(BlockTags.BEDS)) {
                    ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                }
                return Status.SUCCEEDED;
            }
            if(placingFurnace!=null && ctx.c.world.getBlockState(placingFurnace).isOf(Blocks.FURNACE)) {
                ctx.furnace=placingFurnace;
                ctx.b.memory.setProperty("furnace",placingFurnace.toShortString());
                ctx.b.remember("I put a furnace beside camp at "+placingFurnace.toShortString()+".");
                ctx.b.reward(45);
                return Status.SUCCEEDED;
            }
            if(isSatisfied(ctx)) {
                ctx.b.reward(25);
                return Status.SUCCEEDED;
            }

            if(recipeStart>0) {
                ctx.label("Crafting materials");
                if(ctx.ticks-recipeStart<10) return Status.RUNNING;
                var out=h.getSlot(0).getStack();
                if(!out.isEmpty()) {
                    ctx.click(0,0,SlotActionType.QUICK_MOVE);
                    recipeStart=0;
                    ctx.waitUntil=ctx.ticks+10;
                    return Status.RUNNING;
                }
                if(ctx.ticks-recipeStart>60) {
                    for(int i=1;i<=4;i++) if(h.getSlot(i).hasStack()) ctx.click(i,0,SlotActionType.QUICK_MOVE);
                    recipeStart=0;
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            // Prepare sticks/planks in player inventory before opening bench.
            int sticksNeeded=(product==Items.WOODEN_PICKAXE || product==Items.STONE_PICKAXE || product==Items.IRON_PICKAXE)?2
                :(product==Items.STONE_SWORD || product==Items.IRON_SWORD || product==Items.TORCH)?1:0;
            if(sticksNeeded>0 && ctx.count(Items.STICK)<sticksNeeded) {
                int planks=ctx.findTagSlot(ItemTags.PLANKS,2);
                if(planks>=0) { craftInInv(ctx,planks,true); return Status.RUNNING; }
                int logs=ctx.findTagSlot(ItemTags.LOGS,1);
                if(logs>=0) { craftInInv(ctx,logs,false); return Status.RUNNING; }
                return Status.FAILED;
            }
            int planksNeeded=product==Items.SHIELD?6:(product==Items.WOODEN_PICKAXE || product==Items.WHITE_BED)?3:0;
            if(planksNeeded>0 && ctx.countTag(ItemTags.PLANKS)<planksNeeded) {
                int logs=ctx.findTagSlot(ItemTags.LOGS,1);
                if(logs>=0) { craftInInv(ctx,logs,false); return Status.RUNNING; }
                return Status.FAILED;
            }

            if(ctx.nav.active()) {
                ctx.label("Walking to workbench  |  "+ctx.nav.remaining()+" steps");
                if(ctx.nav.follow(ctx.c,true)==Walk.Navigator.StepResult.STUCK && ++replans>4) return Status.FAILED;
                return Status.RUNNING;
            }

            // Place crafted bed at a clear 2-block flat spot near camp!
            if(product==Items.WHITE_BED && ctx.findBedSlot()>=0) {
                ctx.selectBed();
                ctx.label("Placing bed at camp");
                var center=Vec3d.ofBottomCenter(p.getBlockPos());
                if(center.subtract(p.getPos()).horizontalLength()>0.18) { Walk.moveToward(ctx.c,center,false); return Status.RUNNING; }
                for(var d:Direction.Type.HORIZONTAL) {
                    var foot=p.getBlockPos().offset(d);
                    var head=foot.offset(d);
                    if(!Walk.safe(ctx.c.world,foot) || !ctx.c.world.isAir(foot) ||
                       !Walk.safe(ctx.c.world,head) || !ctx.c.world.isAir(head) ||
                       ctx.rejected.contains(foot) || p.getBoundingBox().intersects(new Box(foot))) continue;
                    Walk.face(ctx.c,Vec3d.ofBottomCenter(foot));
                    if(++retries>60) { retries=0; ctx.reject(foot); return Status.RUNNING; }
                    if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(foot.down()) && hit.getSide()==Direction.UP) {
                        placingBed=foot;
                        ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                        p.swingHand(Hand.MAIN_HAND);
                        ctx.waitUntil=ctx.ticks+15;
                    }
                    return Status.RUNNING;
                }
                if(++replans>4 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),
                    q->q.getSquaredDistance(ctx.table)<16 && !q.equals(p.getBlockPos()),
                    ctx.table,1500,24)) return Status.FAILED;
                return Status.RUNNING;
            }

            if(product==Items.FURNACE && ctx.count(Items.FURNACE)>0) {
                ctx.select(Items.FURNACE);
                ctx.label("Placing furnace");
                var center=Vec3d.ofBottomCenter(p.getBlockPos());
                if(center.subtract(p.getPos()).horizontalLength()>0.17) { Walk.moveToward(ctx.c,center,false); return Status.RUNNING; }
                for(var d:Direction.Type.HORIZONTAL) {
                    var q=p.getBlockPos().offset(d);
                    if(!Walk.safe(ctx.c.world,q) || !ctx.c.world.isAir(q) ||
                       ctx.home!=null && q.getSquaredDistance(ctx.home)<6 ||
                       ctx.rejected.contains(q) || p.getBoundingBox().intersects(new Box(q))) continue;
                    Walk.face(ctx.c,Vec3d.ofBottomCenter(q));
                    if(++retries>60) { retries=0; ctx.reject(q); return Status.RUNNING; }
                    if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(q.down()) && hit.getSide()==Direction.UP) {
                        placingFurnace=q;
                        ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                        p.swingHand(Hand.MAIN_HAND);
                        ctx.waitUntil=ctx.ticks+15;
                    }
                    return Status.RUNNING;
                }
                if(++replans>4 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),
                    q->q.getSquaredDistance(ctx.table)<7 && (ctx.home==null || q.getSquaredDistance(ctx.home)>12) && !q.equals(p.getBlockPos()),
                    ctx.table,1500,24)) return Status.FAILED;
                return Status.RUNNING;
            }

            if(p.getEyePos().distanceTo(ctx.table.toCenterPos())>3.7) {
                if(++replans>4 || !ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(ctx.table)<=3,ctx.table,3500,64))
                    return Status.FAILED;
                return Status.RUNNING;
            }

            ctx.label("Crafting "+product.getName().getString().toLowerCase(Locale.ROOT));
            ctx.pendingBenchProduct=product;
            Walk.face(ctx.c,ctx.table.toCenterPos());
            if(ctx.c.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(ctx.table)) {
                ctx.benchTicks=0; retries=0;
                ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,hit);
                ctx.waitUntil=ctx.ticks+12;
            } else if(++retries>30) {
                retries=0;
                if(++replans>3) return Status.FAILED;
                ctx.nav.plan(ctx.c.world,p.getBlockPos(),q->q.getSquaredDistance(ctx.table)<=1 && !q.equals(p.getBlockPos()),ctx.table,600,12);
            }
            return Status.RUNNING;
        }

        private void craftInInv(SkillContext ctx,int source,boolean sticks) {
            var h=ctx.c.player.playerScreenHandler;
            if(!h.getCursorStack().isEmpty()) return;
            for(int i=1;i<=4;i++) if(h.getSlot(i).hasStack()) return;
            ctx.click(source,0,SlotActionType.PICKUP);
            ctx.click(1,1,SlotActionType.PICKUP);
            if(sticks) ctx.click(3,1,SlotActionType.PICKUP);
            if(!h.getCursorStack().isEmpty()) ctx.click(source,0,SlotActionType.PICKUP);
            recipeStart=ctx.ticks;
        }
    }
}
