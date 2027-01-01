package companion;

import java.util.*;
import java.util.regex.Pattern;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.CraftingScreen;
import net.minecraft.client.gui.screen.ingame.FurnaceScreen;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.client.gui.screen.SleepingChatScreen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.*;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.text.Text;
import net.minecraft.util.math.*;
import net.minecraft.world.LightType;
import static companion.Brain.Act.*;

public final class Steve implements ClientModInitializer {
    private static final String FRIEND="rxdr";
    private static final Pattern ADDRESS=Pattern.compile("(?i)^@?(?:steve|"+Pattern.quote(Mind.BOT_NAME)+")\\b[ ,:!?-]*(.*)$");
    private final MinecraftClient c=MinecraftClient.getInstance();
    private Brain b;
    private Mindset mindset;
    private Needs needs=new Needs();
    private LoopWatch loopWatch=new LoopWatch();
    private ClassBrain.Archetype archetype=ClassBrain.Archetype.PALADIN;
    private SkillRunner skills;
    private final Walk.Navigator tacticalNav=new Walk.Navigator();
    private Combat.ThreatAssessment combat;
    private int nextStatRequest;
    private boolean killBaseline;
    private PlayerEntity friend;
    private AnimalEntity animal;
    private int nextFoodUse;
    private int ticks, gesture, nextWave, nextSpeech, hurtTicks, evadeUntil, lastDangerLog=-400, previous=-1;
    private float lastHealth=20f;
    private boolean deathLogged;
    private Vec3d destination;
    private Brain.Act last;
    private boolean crouch;
    private CompletableFuture<Mind.Idea> thought;
    private CompletableFuture<Mind.PonderResult> longThought;
    private final Deque<String> conversation=new ArrayDeque<>();
    private final Deque<String> recentCaptions=new ArrayDeque<>();
    private final List<String> nearbyEntities=new ArrayList<>();
    private String sight="";
    private boolean answering, breakingLoop;
    private int nextIdea=3, lastThoughtSec=-10;
    private String memory="";
    private final AdaptiveMemory planner=new AdaptiveMemory();
    private final PlayerMemoryBridge playerMemory=new PlayerMemoryBridge();
    private String currentGoal="";
    private int goalSetSec, lastProgressSec, lastProgressHash;
    private KeyBinding toggle;

    public void onInitializeClient() {
        toggle=KeyBindingHelper.registerKeyBinding(new KeyBinding("Steve: autonomy",InputUtil.Type.KEYSYM,297,"Steve"));
        ClientTickEvents.END_CLIENT_TICK.register(client->tick());
        ClientReceiveMessageEvents.CHAT.register((text,signed,sender,params,time)->{
            if(sender!=null && FRIEND.equalsIgnoreCase(sender.getName()))
                hear(signed!=null?signed.getSignedContent():text.getString().replaceFirst("(?i)^.*?\\brxdr\\b\\W*",""));
        });
        ClientReceiveMessageEvents.GAME.register((text,overlay)->{
            if(overlay || b==null) return;
            var m=Pattern.compile("(?i)^(?:<rxdr> |rxdr whispers to you: |\\[rxdr -> me\\] )(.*)$").matcher(text.getString());
            if(m.matches()) hear(m.group(1));
        });
    }

    void hear(String text) {
        if(b==null) return;
        var m=ADDRESS.matcher(text.strip());
        if(!m.matches()) return;
        playerMemory.onSocial(c,"chat");
        String msg=m.group(1).strip().replaceFirst("[.!?]+$","");
        String low=msg.toLowerCase(Locale.ROOT);
        if(thought!=null) { thought.cancel(false); thought=null; answering=false; }
        if(longThought!=null) { longThought.cancel(false); longThought=null; }
        b.social=0;

        if(low.matches("(?:be|play|switch to|class|build)\\s+(?:a\\s+)?(paladin|warrior|rogue|archer|wizard|mage|priest|healer|tank|knight|ranger|assassin)")) {
            archetype=ClassBrain.Archetype.parse(low);
            b.memory.setProperty("archetype",archetype.id);
            b.remember("I committed to the "+archetype.id+" build.");
            Journal.say("Build","Switched class build to "+archetype.id+".");
            b.line="Got it — I'm building "+archetype.id+" now. I'll prioritize "+archetype.id+" gear and skill nodes.";
            return;
        }
        if(low.matches("build|class|stats")) {
            var tree=ClassBrain.ModBridge.inspectSkillTrees();
            b.line="Build: "+archetype.id+" | Armor "+Combat.totalArmorScore(c.player)+
                " | K/D "+needs.kills+"/"+needs.deaths+" | Skill pts "+tree.totalPointsLeft()+
                " | Goal: "+needs.topWant;
            return;
        }
        if(low.matches("wants?|needs?|goal")) {
            b.line="Goal: "+needs.topWant+" (safety "+needs.safety+", food "+needs.sustenance+", prep "+needs.preparedness+")";
            return;
        }
        if(low.matches("tag|explore|yes|no|sure|ok|yeah|yep|nah|later|stop|wait|come|mood|remember|memory"))
            b.reply(msg);
        else if(!think(msg)) {
            if(low.contains("what did you find")) b.reply("memory");
            else if(low.contains("how are")) b.reply("mood");
            else b.reply(msg);
        }
    }

    private String dayPhase(long timeOfDay) {
        long t=timeOfDay%24000;
        if(t<3000) return "morning";
        if(t<11500) return "day";
        if(t<13000) return "sunset";
        return "night";
    }

    private String terrainKind() {
        var p=c.player;
        var pos=p.getBlockPos();
        if(p.isTouchingWater() && c.world.isSkyVisible(pos)) return "open_water";
        if(!c.world.isSkyVisible(pos)) return "underground";
        if(Skills.EscapeSkill.onOpenSurface(c.world,pos)) return "open_land";
        return "narrow_ledge_or_pit";
    }

    private String campDirection() {
        BlockPos anchor=skills!=null?skills.ctx.campAnchor():null;
        if(anchor==null) return "unknown";
        var p=c.player.getBlockPos();
        return LoopWatch.bearingTo(p.getX(),p.getZ(),anchor.getX(),anchor.getZ());
    }

    private int computeProgressHash() {
        var p=c.player;
        int types=0, totalItems=0;
        for(var s:p.getInventory().main) {
            if(!s.isEmpty()) { types++; totalItems+=s.getCount()/4; }
        }
        int pickTier=skills!=null?skills.ctx.bestPickaxeTier():0;
        int armor=Combat.totalArmorScore(p);
        int stations=skills!=null?skills.ctx.localStationsSummary().size():0;
        int yBand=p.getBlockY()/16;
        return Objects.hash(types,totalItems,pickTier,armor,stations,yBand);
    }

    private Map<String,Integer> compactInventory(int maxEntries) {
        var counts=new LinkedHashMap<String,Integer>();
        for(var s:c.player.getInventory().main) {
            if(!s.isEmpty()) {
                var id=Registries.ITEM.getId(s.getItem());
                counts.merge(id.getNamespace().equals("minecraft")?id.getPath():id.toString(),s.getCount(),Integer::sum);
            }
        }
        if(counts.size()<=maxEntries) return counts;
        var out=new LinkedHashMap<String,Integer>();
        counts.entrySet().stream()
            .sorted((a,b)->Integer.compare(b.getValue(),a.getValue()))
            .limit(maxEntries)
            .forEach(e->out.put(e.getKey(),e.getValue()));
        return out;
    }

    private Map<String,Object> buildProgressMap() {
        if(mindset==null || mindset.activeBuild==null || skills==null) return Map.of();
        var rep=ArchitectSkill.analyzeBuild(skills.ctx,mindset.activeBuild);
        return rep.toMap(mindset.activeBuild);
    }

    private final MotionWindow motion=new MotionWindow();
    private java.util.concurrent.atomic.AtomicReference<Map<String,Object>> observation;
    private net.minecraft.util.math.BlockPos surveyOrigin;
    private int lastBlockedSurvey=-100, routineBudget;
    private Map<String,Object> latestMotion=Map.of();

    private void observeMovement() {
        if(skills==null) return;
        var p=c.player;
        var pos=p.getBlockPos();
        boolean insideBarrier=Walk.tallObstacle(c.world,pos);
        boolean walking=(skills.ctx.nav.active() || (insideBarrier && skills.hasActiveSkill() && !skills.isResting())) &&
            !skills.isIdleExpected() && !p.isSleeping();
        var update=new LinkedHashMap<>(motion.sample(b.seconds,p.getX(),p.getY(),p.getZ(),
            walking,p.horizontalCollision,skills.observedAction()));
        update.put("pos",pos.toShortString());
        update.put("hp",Math.ceil(p.getHealth()));
        update.put("food",p.getHungerManager().getFoodLevel());
        update.put("phase",dayPhase(c.world.getTimeOfDay()));
        update.put("feetBlock",net.minecraft.registry.Registries.BLOCK.getId(c.world.getBlockState(pos).getBlock()).toString());
        if(insideBarrier) update.put("nearestWalkableStart",Walk.resolveStart(c.world,pos).toShortString());
        var edges=new ArrayList<String>();
        for(var dir:net.minecraft.util.math.Direction.Type.HORIZONTAL){
            var q=pos.offset(dir);
            if(Walk.tallObstacle(c.world,q) || !Walk.safe(c.world,q))
                edges.add(dir+"="+net.minecraft.registry.Registries.BLOCK.getId(c.world.getBlockState(q).getBlock()));
        }
        update.put("unsafeSides",edges);
        if(motion.stuck) {
            var blocked=new ArrayList<String>();
            for(var dir:net.minecraft.util.math.Direction.Type.HORIZONTAL) {
                var q=pos.offset(dir);
                for(var cell:List.of(q.down(),q,q.up())) {
                    var state=c.world.getBlockState(cell);
                    if(Walk.tallObstacle(c.world,cell) || (!state.isAir() && cell.getY()>=pos.getY() &&
                        !state.getCollisionShape(c.world,cell).isEmpty()))
                        blocked.add(dir+" dy="+(cell.getY()-pos.getY())+" "+net.minecraft.registry.Registries.BLOCK.getId(state.getBlock()));
                }
            }
            update.put("nearbyCollisionBlocks",blocked);
        }
        update.put("current",skills.observedAction());
        update.put("lastResult",skills.lastOutcome);
        latestMotion=Map.copyOf(update);
        if(longThought!=null && observation!=null){
            update.put("inventory",compactInventory(16));
            observation.set(Map.copyOf(update));
        }
    }

    private void continueRoutine(List<String> allowed,boolean night) {
        if(skills==null || skills.hasActiveSkill() || routineBudget<=0 || b.tagging || b.act==EAT ||
           c.player.currentScreenHandler!=c.player.playerScreenHandler || c.player.getHealth()<=9 ||
           c.player.isTouchingWater() || combat==null || combat.danger()) return;
        routineBudget--;
        String committed=playerMemory.committedStep();
        for(String full:allowed) {
            if(!MotionWindow.routine(full,night,motion.stuck) &&
               !(committed.equals(full) && MotionWindow.followCommitment(full,night,motion.stuck,skills.lastOutcome))) continue;
            int sep=full.indexOf(':');
            if(skills.direct(full.substring(0,sep),full.substring(sep+1),archetype,needs.caution,loopWatch,b.seconds,false)){
                planner.chosen(full);
                b.choose(SCOUT,20);
                Journal.say("Working","Continuing "+full+" while reviewing my surroundings.");
                return;
            }
        }
    }

    boolean startLongThink(String reason) {
        if(longThought!=null || b==null || c.player==null || c.world==null) return false;
        if(c.player.isTouchingWater() || (combat!=null && combat.danger())) return false;
        if(thought!=null) { thought.cancel(false); thought=null; answering=false; }
        var p=c.player;
        var pos=p.getBlockPos();
        String phase=dayPhase(c.world.getTimeOfDay());
        boolean nightOrSunset="night".equals(phase) || "sunset".equals(phase);
        var self=new LinkedHashMap<String,Object>();
        self.put("hp",(int)Math.ceil(p.getHealth()));
        self.put("food",p.getHungerManager().getFoodLevel());
        self.put("pos",pos.toShortString());
        self.put("y",pos.getY());
        self.put("sky",c.world.isSkyVisible(pos));
        self.put("pickTier",skills!=null?skills.ctx.bestPickaxeTier():0);
        self.put("armor",Combat.totalArmorScore(p));
        self.put("shield",combat!=null && combat.hasShield());
        self.put("edible",Combat.countSafeFood(c));
        self.put("edibleNutrition",Combat.totalSafeNutrition(c));
        self.put("rawFood",RecipeEngine.countSmeltableFood(c));
        self.put("phase",phase);
        self.put("biome",c.world.getBiome(pos).getKey().map(k->k.getValue().getPath()).orElse("unknown"));
        self.put("terrain",terrainKind());

        var allowed=new ArrayList<>(skills!=null
            ?skills.availableActions(archetype,needs.caution,loopWatch,b.seconds,nightOrSunset)
            :List.of("move:explore","rest"));
        allowed.remove("ponder");
        if(allowed.isEmpty()) allowed.add("rest");

        var context=new LinkedHashMap<String,Object>();
        context.put("reason",reason);
        context.put("self",self);
        context.put("mood",Map.of("joy",b.joy,"boredom",b.boredom,"atHomeSec",b.homeSeconds));
        context.put("mindset",mindset!=null?mindset.toLongThinkMap(buildProgressMap()):Map.of());
        context.put("localStations",skills!=null?skills.ctx.localStationsSummary():List.of());
        context.put("hasVerifiedShelter",skills!=null && skills.ctx.hasLocalShelter());
        context.put("inv",compactInventory(24));
        context.put("nearbyBlocks",skills!=null?skills.ctx.scanNearbyBlocks(44):List.of());
        if(!nearbyEntities.isEmpty()) context.put("nearbyEntities",List.copyOf(nearbyEntities));
        if(skills!=null && !skills.recentTrace.isEmpty()) context.put("recentTrace",List.copyOf(skills.recentTrace));
        if(!b.recent.isEmpty()) context.put("recentMemories",List.copyOf(b.recent));
        context.put("terrainMap",ArchitectSkill.buildAsciiTerrainMap(c.world,pos,skills!=null?skills.ctx:null));
        playerMemory.enrich(c,context,allowed,b,skills,mindset);
        context.put("available",allowed);

        surveyOrigin=pos;
        observation=new java.util.concurrent.atomic.AtomicReference<>(latestMotion);
        context.put("movement",latestMotion);
        context.put("navigationRule","Use actual displacement and feetBlock to detect a blocked path. Jumping in place is not travel. Never break a fence to escape.");
        Journal.say("Long Think","Reviewing the surroundings in the background ("+reason+").");
        longThought=Mind.askLongThink(context,observation);
        routineBudget=1;
        continueRoutine(allowed,nightOrSunset);
        if(mindset!=null) mindset.lastPonderSec=b.seconds;
        return true;
    }

    void finishLongThink() {
        if(longThought==null || !longThought.isDone()) return;
        try {
            var res=longThought.join();
            Journal.model="Online";
            var pos=c.player.getBlockPos();
            boolean stale=surveyOrigin!=null && pos.getSquaredDistance(surveyOrigin)>16*16;
            if(stale && (res.blueprint()!=null || res.abandonBuild())) {
                Journal.say("Long Think","The site changed while I was moving. I need a fresh survey.");
                nextIdea=b.seconds+1;
                return;
            }
            var prevBuild=mindset!=null?mindset.activeBuild:null;
            if(mindset!=null) {
                String priorFeedback=mindset.designFeedback;
                mindset.applyPonder(res,b.seconds,surveyOrigin.getX(),surveyOrigin.getY(),surveyOrigin.getZ(),
                    playerMemory.lastAspirationCandidates(),playerMemory.nextMotivationSeq());
                if(mindset.designFeedback!=null && !mindset.designFeedback.isBlank() && !mindset.designFeedback.equals(priorFeedback))
                    Journal.say("Architect",mindset.designFeedback);
                currentGoal=mindset.currentPhase();
                goalSetSec=b.seconds;
                needs.topWant=currentGoal;
                b.memory.setProperty("goal",currentGoal);
            }
            if(!res.reflection().isBlank()) {
                Journal.say("Long Think",res.reflection());
            }
            if(!res.dreams().isEmpty()) {
                Journal.say("Dream",res.dreams().get(0)+(res.curiosities().isEmpty()?"":"  |  Wondering: "+res.curiosities().get(0)));
            }
            if(mindset!=null && mindset.activeBuild!=null && mindset.activeBuild!=prevBuild) {
                Journal.say("Architect","Designed new build: "+mindset.activeBuild.name+" at ("+
                    mindset.activeBuild.anchorX+","+mindset.activeBuild.anchorY+","+mindset.activeBuild.anchorZ+").");
            }
            boolean danger=combat!=null && combat.danger();
            if(skills!=null && skills.isPondering()) skills.stopActive();
            if(!danger && !stale && !b.tagging && b.act!=EAT && b.seconds>=b.quietUntil && skills!=null && !skills.hasActiveSkill() &&
               skills.availableActions(archetype,needs.caution,loopWatch,b.seconds,
                   Set.of("sunset","night").contains(dayPhase(c.world.getTimeOfDay()))).contains(res.nextAction()) &&
               !res.nextAction().isBlank() && !"continue".equals(res.nextAction()) && !"ponder".equals(res.nextAction())) {
                String full=res.nextAction();
                int colon=full.indexOf(':');
                String act=colon>0?full.substring(0,colon):full;
                String tgt=colon>0?full.substring(colon+1):"";
                if(skills!=null && skills.direct(act,tgt,archetype,needs.caution,loopWatch,b.seconds,true)) {
                    planner.chosen(full);
                    b.choose(SCOUT,20);
                }
            }
            nextIdea=b.seconds+12;
        } catch(Exception ex) {
            System.err.println(Mind.BOT_NAME+" long think failed: "+ex.getClass().getSimpleName()+" / "+
                (ex.getCause()==null?ex.getMessage():ex.getCause().getMessage()));
            if(skills!=null && skills.isPondering()) skills.stopActive();
            nextIdea=b.seconds+10;
        } finally {
            longThought=null;
            // Reset blocked-survey cooldown AFTER LongThink finishes (since LongThink itself takes ~50s,
            // resetting only at start causes an infinite back-to-back LongThink loop!).
            if(b!=null) lastBlockedSurvey=b.seconds;
        }
    }

    boolean think(String msg) {
        if(thought!=null || longThought!=null) return false;
        boolean isLoop=msg.startsWith("LOOP_ALERT:");
        boolean isTaskEvent=msg.startsWith("TASK_");
        answering=!msg.isEmpty() && !isLoop && !isTaskEvent;
        breakingLoop=isLoop;
        if(answering) log("rxdr: "+msg);
        var p=c.player;
        var pos=p.getBlockPos();
        String phase=dayPhase(c.world.getTimeOfDay());
        boolean nightOrSunset="night".equals(phase) || "sunset".equals(phase);
        var tree=ClassBrain.ModBridge.inspectSkillTrees();

        var self=new LinkedHashMap<String,Object>();
        self.put("hp",(int)Math.ceil(p.getHealth()));
        self.put("food",p.getHungerManager().getFoodLevel());
        self.put("y",pos.getY());
        self.put("sky",c.world.isSkyVisible(pos));
        self.put("light",c.world.getLightLevel(LightType.BLOCK,pos));
        self.put("freeSlots",skills!=null?skills.ctx.freeInventorySlots():0);
        self.put("pickTier",skills!=null?skills.ctx.bestPickaxeTier():0);
        self.put("hasWeapon",combat!=null && combat.hasWeapon());
        self.put("armor",Combat.totalArmorScore(p));
        self.put("shield",combat!=null && combat.hasShield());
        self.put("edible",Combat.countSafeFood(c));
        self.put("edibleNutrition",Combat.totalSafeNutrition(c));
        self.put("rawFood",RecipeEngine.countSmeltableFood(c));
        self.put("phase",phase);
        self.put("diff",c.world.getDifficulty().getName());
        self.put("biome",c.world.getBiome(pos).getKey().map(k->k.getValue().getPath()).orElse("unknown"));
        self.put("terrain",terrainKind());

        var goalMap=new LinkedHashMap<String,Object>();
        goalMap.put("text",currentGoal.isEmpty()?"Establish survival tools, gear, and food":currentGoal);
        goalMap.put("ageSec",Math.max(0,b.seconds-goalSetSec));
        goalMap.put("stale",b.seconds-lastProgressSec>=180);

        var mood=new LinkedHashMap<String,Object>();
        mood.put("joy",b.joy);
        mood.put("boredom",b.boredom);
        mood.put("atHomeSec",b.homeSeconds);

        var context=new LinkedHashMap<String,Object>();
        context.put("addressed",answering);
        context.put("event",msg.isEmpty()?"periodic_check":msg);
        context.put("self",self);
        context.put("mood",mood);
        context.put("goal",goalMap);
        context.put("needs",needs.toMap());
        if(mindset!=null) context.put("mindset",mindset.toFastMap(buildProgressMap()));
        if(skills!=null && !skills.recentTrace.isEmpty()) context.put("trace",List.copyOf(skills.recentTrace));
        if(!loopWatch.activeAlert.isEmpty()) context.put("loopAlert",loopWatch.activeAlert);
        if(!conversation.isEmpty()) context.put("chat",List.copyOf(conversation));
        context.put("localStations",skills!=null?skills.ctx.localStationsSummary():List.of());
        context.put("campDir",campDirection());
        context.put("active",skills!=null?skills.activeSkillId():"idle");
        context.put("inv",compactInventory(16));
        context.put("nearbyBlocks",skills!=null?skills.ctx.scanNearbyBlocks(44):List.of());
        if(!nearbyEntities.isEmpty()) context.put("nearbyEntities",List.copyOf(nearbyEntities));
        context.put("classBuild",archetype.id);
        var modFeats=ClassBrain.ModBridge.activeModFeatures();
        if(!modFeats.isEmpty()) context.put("combatMods",modFeats);
        if(tree.totalPointsLeft()>0) {
            context.put("skillPoints",tree.totalPointsLeft());
            context.put("affordableNodes",tree.affordable().stream().limit(3).map(ClassBrain.SkillNodeCandidate::summary).toList());
        }
        if(!recentCaptions.isEmpty()) context.put("avoidRepeating",List.copyOf(recentCaptions));

        var allowed=new ArrayList<>(skills!=null
            ?skills.availableActions(archetype,needs.caution,loopWatch,b.seconds,nightOrSunset)
            :List.of("move:explore","rest"));
        if(friend!=null) allowed.addAll(List.of("visit","invite"));
        if(answering && c.world.isSkyVisible(pos)) {
            for(String dir:List.of("move:north","move:east","move:south","move:west")) {
                if(!allowed.contains(dir) && allowed.size()<18) allowed.add(dir);
            }
        }
        if(animal!=null && allowed.size()<18) allowed.add("inspect");
        context.put("area",c.world.getRegistryKey().getValue()+"/"+(pos.getX()>>4)+"/"+(pos.getY()>>4)+"/"+(pos.getZ()>>4));
        var visible=context.put("inv",compactInventory(Integer.MAX_VALUE));
        if(skills!=null) skills.planner=planner;
        planner.observe(context,allowed,b.memory,b.seconds);
        context.put("inv",visible);
        playerMemory.enrich(c,context,allowed,b,skills,mindset);
        System.out.println("Steve adaptive "+context.get("strategy"));
        context.put("available",allowed);

        thought=Mind.ask(context);
        lastThoughtSec=b.seconds;
        nextIdea=b.seconds+25;
        return true;
    }

    void log(String line) {
        conversation.addLast(line);
        if(conversation.size()>8) conversation.removeFirst();
    }

    private boolean isDuplicateCaption(String caption) {
        for(String prev:recentCaptions)
            if(Mind.similar(caption,prev)) return true;
        return false;
    }

    void finishThought() {
        if(thought==null || !thought.isDone()) return;
        boolean wasAnswering=answering;
        boolean wasLoopBreak=breakingLoop;
        answering=false;
        breakingLoop=false;
        try {
            var idea=thought.join();
            Journal.model="Online";
            boolean danger=combat!=null && combat.danger();
            if(danger && !wasLoopBreak || b.tagging || b.seconds<b.quietUntil || b.act==EAT) return;
            if(!idea.goal().isBlank() && !idea.goal().equals(currentGoal)) {
                currentGoal=idea.goal();
                goalSetSec=b.seconds;
                needs.topWant=currentGoal;
                b.memory.setProperty("goal",currentGoal);
            }
            if(!idea.journal().isBlank() && !isDuplicateCaption(idea.journal())) {
                recentCaptions.addLast(idea.journal());
                while(recentCaptions.size()>4) recentCaptions.removeFirst();
                Journal.say(Mind.BOT_NAME+" ("+Mind.MODEL+")",idea.journal());
            }
            if(wasAnswering && !idea.speech().isBlank()) b.line=idea.speech();
            if(wasLoopBreak) loopWatch.clearAlert();
            switch(idea.action()) {
                case "ponder" -> startLongThink("self_initiated");
                case "build","gather","mine","craft","place","smelt","farm","breed","hunt","store","interact","move","shelter","levelup" -> {
                    if(!wasLoopBreak && planner.underway(idea.rawAction()) && skills!=null && !skills.activeSkillId().equals("idle")) return;
                    if(skills!=null && skills.direct(idea.action(),idea.target(),archetype,needs.caution,loopWatch,b.seconds,wasLoopBreak)) {
                        planner.chosen(idea.rawAction());
                        b.choose(SCOUT,20);
                    } else if(skills!=null && skills.activeSkillId().equals("idle")) {
                        planner.chosen(idea.rawAction());
                        planner.completed(false);
                    }
                }
                case "rest" -> {
                    if(skills!=null) skills.direct("rest","",archetype,needs.caution,loopWatch,b.seconds,wasLoopBreak);
                    b.choose(REST,10);
                }
                case "visit" -> { if(friend!=null) { if(skills!=null) skills.stopActive(); b.choose(VISIT,8); } }
                case "inspect" -> { if(animal!=null) { if(skills!=null) skills.stopActive(); b.choose(INSPECT,8); } }
                case "invite" -> {
                    if(friend!=null && b.seconds>=b.nextInvite) {
                        b.invitation="tag"; b.inviteUntil=b.seconds+30; b.nextInvite=b.seconds+120;
                        b.line="Want to play tag?";
                    }
                }
            }
        } catch(Exception ex) {
            System.err.println("Steve model request failed: "+ex.getClass().getSimpleName()+" / "+(ex.getCause()==null?ex.getMessage():ex.getCause().getMessage()));
            Journal.model="Offline";
            nextIdea=b.seconds+10;
            if(wasAnswering) b.reply("");
        } finally { thought=null; }
    }

    void notice(String s) { c.inGameHud.getChatHud().addMessage(Text.literal("["+Mind.BOT_NAME+"] "+s)); }

    void off() {
        if(b==null) return;
        needs.save(b.memory);
        if(mindset!=null) mindset.save();
        playerMemory.close();
        if(skills!=null) { skills.stopActive(); skills=null; }
        tacticalNav.clear();
        Walk.release(c);
        c.options.attackKey.setPressed(false);
        if(previous>=0 && c.player!=null) c.player.getInventory().selectedSlot=previous;
        previous=-1;
        nextFoodUse=0;
        if(thought!=null) thought.cancel(false);
        if(longThought!=null) longThought.cancel(false);
        motion.clear(); latestMotion=Map.of(); lastBlockedSurvey=-100; observation=null;
        thought=null; longThought=null; answering=false; b=null; mindset=null; friend=null; animal=null; combat=null;
        destination=null; last=null; conversation.clear(); recentCaptions.clear(); nearbyEntities.clear();
        ticks=gesture=nextWave=nextSpeech=hurtTicks=0;
        notice("Manual control.");
    }

    private boolean surfacingForAir;

    private boolean recoverAir() {
        var p=c.player;
        if(!p.isSubmergedInWater()) {
            if(surfacingForAir) System.out.println("AIR surfaced y="+p.getBlockY()+" air="+p.getAir());
            surfacingForAir=false;
            return false;
        }
        if(!surfacingForAir && p.getAir()>p.getMaxAir()*4/5) return false;
        // Follow the actual body column. Under a solid ceiling, leave lateral escape in control.
        var eye=net.minecraft.util.math.BlockPos.ofFloored(p.getEyePos());
        var bounds=p.getBoundingBox();
        for(int dy=0;dy<=32;dy++) {
            var q=eye.up(dy);
            if(!c.world.isInBuildLimit(q) || !c.world.isChunkLoaded(q)) break;
            var swept=new net.minecraft.util.math.Box(bounds.minX,q.getY(),bounds.minZ,
                bounds.maxX,q.getY()+1.0,bounds.maxZ);
            if(!c.world.isSpaceEmpty(p,swept)) break;
            var state=c.world.getBlockState(q);
            if(state.getFluidState().isIn(net.minecraft.registry.tag.FluidTags.WATER)) continue;
            if(Walk.hazard(state)) break;
            if(!surfacingForAir) {
                System.out.println("AIR ascend y="+p.getBlockY()+" air="+p.getAir()+" surface="+q.getY());
                if(longThought!=null) { longThought.cancel(false); longThought=null; }
                if(skills!=null) skills.stopActive();
                planner.interrupted();
                surfacingForAir=true;
            }
            if(c.currentScreen instanceof CraftingScreen || c.currentScreen instanceof FurnaceScreen ||
               c.currentScreen instanceof GenericContainerScreen) p.closeHandledScreen();
            c.options.sneakKey.setPressed(false);
            c.options.jumpKey.setPressed(true);
            Journal.activity="Swimming up for air";
            return true;
        }
        surfacingForAir=false;
        return false;
    }

    void tick() {
        if(c.player==null || c.world==null) { off(); return; }
        if(!c.player.isAlive()) {
            surfacingForAir=false;
            if(b!=null && !deathLogged) {
                deathLogged=true;
                playerMemory.onDeath(c);
                needs.onDeath();
                if(mindset!=null && mindset.motivation!=null) {
                    mindset.motivation.onDeath(needs.deaths);
                    mindset.save();
                }
                needs.save(b.memory);
                b.memory.setProperty("deathPos",c.player.getBlockPos().toShortString());
                b.memory.setProperty("deathEpoch",String.valueOf(System.currentTimeMillis()/1000L));
                b.remember("I fell in battle at "+c.player.getBlockPos().toShortString()+" (deaths: "+needs.deaths+"). Raising caution to "+needs.caution+".");
                Journal.say("Death","I died! Caution raised to "+needs.caution+" — I'll gear up and fight smarter.");
            }
            off();
            return;
        }
        deathLogged=false;

        while(toggle.wasPressed()) {
            if(b!=null) { off(); return; }
            String name=c.player.getGameProfile().getName();
            if(FRIEND.equalsIgnoreCase(name)) { notice("Use a separate account for Steve."); return; }
            String server=c.getCurrentServerEntry()==null?"local":c.getCurrentServerEntry().address;
            String hash=Integer.toHexString(server.hashCode());
            var cfgDir=FabricLoader.getInstance().getConfigDir().resolve("steve");
            b=new Brain(cfgDir.resolve(name+"-"+hash+".properties"));
            mindset=Mindset.load(cfgDir.resolve(name+"-"+hash+"-mindset.json"));
            needs=new Needs();
            needs.load(b.memory);
            // Local counters from older builds included nearby deaths by unrelated players or golems.
            needs.kills=0;
            killBaseline=false;
            nextStatRequest=0;
            currentGoal=b.memory.getProperty("goal",mindset.currentPhase());
            goalSetSec=0; lastProgressSec=0; lastProgressHash=0;
            loopWatch=new LoopWatch();
            archetype=ClassBrain.Archetype.parse(b.memory.getProperty("archetype","paladin"));
            Journal.start(); nextIdea=3; lastHealth=c.player.getHealth();
            memory=b.memory.getProperty("last","");
            Journal.say("Memory",memory.isEmpty()?"New world! I'll look around, find a great inland site, and plan my homestead.":ProjectProgress.recalled(memory));
            boolean allowBuild=(Boolean.getBoolean("steve.live") && server.equals("127.0.0.1:25893"))
                || Boolean.getBoolean("steve.allowBuild");
            skills=new SkillRunner(c,b,allowBuild);
            skills.ctx.mindset=mindset;
            playerMemory.open(b);
            skills.playerMemory=playerMemory;
            skills.ctx.playerMemory=playerMemory;
            notice("Autonomous play on ("+archetype.id+"). F8 to stop.");
        }
        if(b==null) return;

        float hp=c.player.getHealth();
        if(hp<lastHealth) {
            float dmg=lastHealth-hp;
            hurtTicks=80;
            if(dmg>=5.0f && playerMemory.book()!=null && c.world!=null) {
                LivingEntity attacker=combat!=null && combat.threat()!=null?combat.threat():null;
                if(attacker!=null && attacker.isAlive() && attacker.distanceTo(c.player)<=18.0) {
                    String eid=net.minecraft.registry.Registries.ENTITY_TYPE.getId(attacker.getType()).toString();
                    boolean wasHeavy=playerMemory.book().mobHitsHard(eid);
                    playerMemory.book().noteMobTrait(eid,false,dmg,c.world.getTimeOfDay()/24000L);
                    if(!wasHeavy) Journal.say("Memory","Noted: "+attacker.getType().getName().getString()+" hits hard ("+Math.round(dmg)+" dmg) — keeping extra caution.");
                }
            }
            if(hp<=6.0f && lastHealth>6.0f) {
                needs.onCloseCall();
                needs.save(b.memory);
                Journal.say("Danger","Close call! Dropped to "+(int)Math.ceil(hp)+" HP — pulling back.");
            }
        } else if(hurtTicks>0) hurtTicks--;
        lastHealth=hp;

        // Use the same server statistics as the vanilla Statistics screen. The death
        // of an observed threat alone says nothing about who landed the killing blow.
        if(--nextStatRequest<=0) {
            c.player.networkHandler.sendPacket(new net.minecraft.network.packet.c2s.play.ClientStatusC2SPacket(
                net.minecraft.network.packet.c2s.play.ClientStatusC2SPacket.Mode.REQUEST_STATS));
            nextStatRequest=200;
        }
        var stats=c.player.getStatHandler();
        if(stats.getStat(net.minecraft.stat.Stats.CUSTOM.getOrCreateStat(net.minecraft.stat.Stats.PLAY_TIME))>0) {
            int confirmed=stats.getStat(net.minecraft.stat.Stats.CUSTOM.getOrCreateStat(net.minecraft.stat.Stats.MOB_KILLS));
            if(!killBaseline || confirmed<needs.kills) {
                needs.kills=confirmed;
                killBaseline=true;
                needs.save(b.memory);
            } else if(confirmed>needs.kills) {
                int delta=confirmed-needs.kills;
                needs.kills=confirmed-1;
                needs.onKill();
                needs.save(b.memory);
                if(mindset!=null && mindset.motivation!=null)
                    mindset.motivation.onStressRelief("kill:"+confirmed,4.0,5.0);
                else b.reward(30);
                Journal.say("Victory","Server confirmed "+delta+" mob kill(s). Total "+confirmed+".");
            }
        }

        Walk.release(c);
        c.options.attackKey.setPressed(false);
        if(!c.isPaused() && !c.player.isSpectator() && recoverAir()) return;
        if(skills!=null && c.currentScreen instanceof CraftingScreen) { skills.handleCraftingBench(); return; }
        if(skills!=null && c.currentScreen instanceof FurnaceScreen) { skills.handleFurnaceScreen(); return; }
        if(skills!=null && c.currentScreen instanceof GenericContainerScreen) { skills.handleChestScreen(); return; }
        if(c.currentScreen instanceof SleepingChatScreen) {
            Journal.activity="Sleeping until morning";
            if(ticks++%20==0) Journal.update(b,needs,archetype,0,combat!=null && combat.hasShield(),Combat.totalArmorScore(c.player),c);
            return;
        }
        if(c.currentScreen!=null || c.isPaused() || c.player.isSpectator()) return;

        boolean hasKnownFurnace=skills!=null && (skills.ctx.hasLocalFurnace() || playerMemory.rememberedStation(c,"furnace")!=null);
        boolean hardMode=c.world.getDifficulty()==net.minecraft.world.Difficulty.HARD;
        if(ticks%4==0 || hurtTicks==79) {
            combat=Combat.assess(c,archetype,hurtTicks>0,hasKnownFurnace,playerMemory.book());
            if(combat.danger() && b.act!=EVADE && b.act!=DEFEND) {
                if(longThought!=null) { longThought.cancel(false); longThought=null; }
                if(skills!=null) skills.stopActive();
                planner.interrupted();
                float retreatHp=needs.retreatHealthThreshold(hardMode,combat.hasShield(),combat.armorScore());
                boolean evade=ticks<evadeUntil || combat.shouldEvade(hp,retreatHp);
                if(evade) evadeUntil=ticks+80;
                b.choose(evade?EVADE:DEFEND,2);
            }
        }
        boolean fastThreatScan=hurtTicks>0 || (combat!=null && combat.danger()) || (c.world.getTimeOfDay()%24000)>=12500;
        if(ticks++%20==0) decide();
        else if(fastThreatScan && ticks%5==0) {
            combat=Combat.assess(c,archetype,hurtTicks>0,hasKnownFurnace,playerMemory.book());
        }

        if(friend!=null && (friend.isRemoved() || !c.player.canSee(friend))) friend=null;
        if(friend!=null && friend.distanceTo(c.player)<5) {
            boolean now=friend.isSneaking();
            boolean danger=combat!=null && combat.danger();
            if(now && !crouch && ticks>=nextWave && !danger && friend.getRotationVec(1).dotProduct(
                c.player.getPos().subtract(friend.getPos()).normalize())>.6) {
                nextWave=ticks+400; gesture=ticks+14; b.reward(15); b.social=0;
                var held=friend.getMainHandStack();
                if(!held.isEmpty()) b.line="Is that "+held.getName().getString()+" for me?";
                else b.line="Hey, good to see you!";
            }
            crouch=now;
        }
        boolean danger=combat!=null && combat.danger();
        // Suspend slow Ponder calls immediately if a hostile threat appears OR if submerged in water so Eine never drowns pondering!
        if((danger || c.player.isSubmergedInWater() || c.player.isTouchingWater()) && longThought!=null) {
            longThought.cancel(true);
            longThought=null;
            if(skills!=null && skills.isPondering()) skills.stopActive();
        }
        if(ticks<gesture && friend!=null && !danger) {
            Walk.face(c,friend.getEyePos()); c.options.sneakKey.setPressed(true); return;
        }

        boolean useSkills=skills!=null && !danger && !b.tagging && b.act!=EAT && b.act!=VISIT && b.act!=INSPECT && b.seconds>=b.quietUntil;
        if(useSkills) skills.tick(needs,archetype,loopWatch,b.seconds,!"Offline".equals(Journal.model));
        else act();
    }

    void decide() {
        var p=c.player;
        friend=null; animal=null;
        boolean hasKnownFurnace=skills!=null && (skills.ctx.hasLocalFurnace() || playerMemory.rememberedStation(c,"furnace")!=null);
        combat=Combat.assess(c,archetype,hurtTicks>0,hasKnownFurnace);

        int progHash=computeProgressHash();
        if(progHash!=lastProgressHash) {
            lastProgressHash=progHash;
            lastProgressSec=b.seconds;
        }

        // Summarize visible species with counts + breedable hints so Qwen avoids wiping out herds!
        var animalCounts=new LinkedHashMap<String,Integer>();
        var animalMinDist=new HashMap<String,Double>();
        var seenList=new ArrayList<String>();
        for(var e:c.world.getEntities()) {
            if(!e.isAlive() || e==p || e.isInvisibleTo(p) || p.squaredDistanceTo(e)>32*32) continue;
            double dist=p.distanceTo(e);
            if(e instanceof PlayerEntity f && f.getGameProfile().getName().equalsIgnoreCase(FRIEND) && p.canSee(f)) {
                friend=f;
                seenList.add("rxdr ("+Math.round(dist)+"m)");
            }
            if(e instanceof AnimalEntity a && p.canSee(a)) {
                String nm=a.getType().getName().getString().toLowerCase(Locale.ROOT);
                animalCounts.merge(nm,1,Integer::sum);
                animalMinDist.merge(nm,dist,Math::min);
                if((animal==null || dist<p.distanceTo(animal)) && !b.memory.containsKey("seen."+a.getType().getName().getString()))
                    animal=a;
            }
        }
        for(var entry:animalCounts.entrySet()) {
            String nm=entry.getKey();
            int cnt=entry.getValue();
            int md=(int)Math.round(animalMinDist.getOrDefault(nm,0.0));
            seenList.add(nm+" x"+cnt+" ("+md+"m"+(cnt>=2?", breedable":"")+")");
        }
        if(combat.threat()!=null) {
            double td=p.distanceTo(combat.threat());
            seenList.add(combat.threat().getType().getName().getString()+" ("+Math.round(td)+"m, hostile)");
        }
        nearbyEntities.clear();
        for(int i=0;i<Math.min(6,seenList.size());i++) nearbyEntities.add(seenList.get(i));

        boolean hardMode=c.world.getDifficulty()==net.minecraft.world.Difficulty.HARD;
        String phase=dayPhase(c.world.getTimeOfDay());
        boolean nightOrSunset="night".equals(phase) || "sunset".equals(phase);
        var tree=ClassBrain.ModBridge.inspectSkillTrees();
        int rawFood=RecipeEngine.countSmeltableFood(c);
        needs.evaluate(new Needs.Snapshot(
            p.getHealth(), p.getHungerManager().getFoodLevel(), hardMode, nightOrSunset, combat.danger(),
            combat.edibleCount(), rawFood,
            skills!=null?skills.ctx.bestPickaxeTier():0, combat.armorScore(),
            combat.hasWeapon(), combat.hasShield(),
            skills!=null && skills.ctx.hasLocalShelter(),
            skills!=null && skills.ctx.hasLocalFurnace(),
            skills!=null && skills.ctx.hasLocalBed(),
            skills!=null?skills.campDistance():-1,
            tree.totalPointsLeft(), archetype.id, b.boredom, b.social
        ));

        sight=animal==null?"":animal.getType().getName().getString()+" at "+animal.getBlockPos().toShortString();
        double d=friend==null?Double.POSITIVE_INFINITY:p.distanceTo(friend);
        float retreatHp=needs.retreatHealthThreshold(hardMode,combat.hasShield(),combat.armorScore());
        boolean hungryOrHeal=p.getHungerManager().getFoodLevel()<16 || (p.getHealth()<16 && p.getHungerManager().getFoodLevel()<20);
        boolean shouldEvade=ticks<evadeUntil || combat.shouldEvade(p.getHealth(),retreatHp);
        if(combat.danger() && shouldEvade) evadeUntil=Math.max(evadeUntil,ticks+80);
        b.tick(new Brain.Scene(d,combat.danger(),shouldEvade,
            hungryOrHeal,combat.foodSlot()>=0,sight,d<8,animal!=null && p.distanceTo(animal)<5));

        boolean atHome=skills!=null && skills.campDistance()>=0 && skills.campDistance()<=12;
        boolean healthy=p.getHealth()>=18f && p.getHungerManager().getFoodLevel()>=16;
        if(mindset!=null && mindset.motivation!=null) {
            // Single writer: active-elapsed-time update for all 4 bounded motivational families + derived Brain/Needs views.
            mindset.motivation.tickActive(1,combat.danger(),p.getHealth(),p.getHungerManager().getFoodLevel(),
                atHome,nightOrSunset,friend!=null && d<12);
            b.homeSeconds=atHome?b.homeSeconds+1:0;
            b.boredom=mindset.motivation.derivedBoredom(b.homeSeconds,nightOrSunset);
            b.joy=mindset.motivation.derivedJoy();
            needs.caution=mindset.motivation.derivedCaution();
            if(b.seconds%60==0) mindset.save();
        } else {
            b.updateHomeMood(atHome,nightOrSunset,healthy);
            if(atHome && !combat.danger() && healthy && b.homeSeconds>0 && b.homeSeconds%15==0) {
                int calmFloor=Math.max(15,hardMode?25:15);
                needs.calmAtHome(calmFloor);
            }
        }

        boolean idleExpected=b.act==REST || b.act==EAT || p.isSleeping() || (skills!=null && skills.isIdleExpected());
        loopWatch.recordPosition(b.seconds,p.getX(),p.getY(),p.getZ(),p.isTouchingWater(),idleExpected);
        loopWatch.recordMacro(b.seconds,p.getX(),p.getY(),p.getZ(),lastProgressHash,atHome,nightOrSunset,
            skills!=null?skills.activeSkillId():"idle");
        if(b.act==EVADE || b.act==DEFEND) loopWatch.recordAction(b.seconds,b.act.name().toLowerCase(Locale.ROOT));
        String alert=loopWatch.check(b.seconds,terrainKind(),campDirection(),skills!=null?skills.activeSkillId():"idle");
        if(alert.isEmpty() && !p.isSleeping()) {
            alert=loopWatch.checkMacro(b.seconds,nightOrSunset,b.boredom,campDirection());
        }

        observeMovement();
        finishLongThink();
        finishThought();
        if(longThought!=null && routineBudget>0 && skills!=null && !skills.hasActiveSkill() && b.seconds>=b.quietUntil){
            var work=new ArrayList<>(skills.availableActions(archetype,needs.caution,loopWatch,b.seconds,nightOrSunset));
            // Do not kick off arbitrary new work after a setback. Use the last approved route.
            work.removeIf(a->!a.equals(playerMemory.committedStep()) && !a.equals("interact:bed"));
            continueRoutine(work,nightOrSunset);
        }
        boolean blockedReview=motion.stuck && skills!=null && skills.hasActiveSkill() && b.seconds-lastBlockedSurvey>=45;
        // Background Long Think triggers: only on dry ground when safe (never while swimming/drowning in water!).
        boolean naturalPonder=mindset!=null && longThought==null && thought==null && !combat.danger() && !p.isTouchingWater() && !b.tagging && b.seconds>=b.quietUntil && (
            blockedReview || (mindset.ponderCount==0 && b.seconds>=12) ||
            (skills!=null && skills.lastOutcome.startsWith("Scout homestead site -> OK") && b.seconds-mindset.lastPonderSec>=15) ||
            (skills!=null && skills.lastOutcome.startsWith("Build:") && skills.lastOutcome.endsWith("-> OK") && mindset.activeBuild==null && b.seconds-mindset.lastPonderSec>=20) ||
            (skills!=null && b.seconds-mindset.lastPonderSec>=mindset.tuning.ponderIntervalSec)
        );
        if(naturalPonder) {
            if(blockedReview) lastBlockedSurvey=b.seconds;
            startLongThink(blockedReview?"movement blocked: "+latestMotion.get("feetBlock"):mindset.ponderCount==0?"first_survey":skills!=null && !skills.lastOutcome.isEmpty()?skills.lastOutcome:"periodic_reflection");
        } else if(!alert.isEmpty() && thought==null && longThought==null && !b.tagging && b.seconds>=b.quietUntil) {
            Journal.say("Self-Check","Loop detected — asking "+Mind.BOT_NAME+" to adapt.");
            think("LOOP_ALERT: "+alert);
        } else if(thought==null && longThought==null && !combat.danger() && !b.tagging && b.seconds>=b.quietUntil) {
            if(skills!=null && skills.readyForNextDecision && b.seconds>=lastThoughtSec+2) {
                skills.readyForNextDecision=false;
                think(skills.lastOutcome.isEmpty()?"TASK_READY":"TASK_DONE: "+skills.lastOutcome);
            } else if(b.seconds>=nextIdea) {
                think("");
            }
        }

        String latest=b.memory.getProperty("last","");
        if(!memory.equals(latest)) { Journal.say("Memory",latest); memory=latest; }
        if(b.act!=last && (b.act==EVADE || b.act==DEFEND) && ticks-lastDangerLog>=300) {
            lastDangerLog=ticks;
            Journal.say("Danger",b.act==EVADE?"Heavy threat nearby — retreating to regroup!":"Hostile spotted — moving to engage!");
        }
        if(b.act!=SCOUT && (skills==null || (!skills.hasActiveSkill() && !skills.isResting()) || b.act!=REST))
            Journal.activity=b.act.name().toLowerCase(Locale.ROOT);
        Journal.update(b,needs,archetype,tree.totalPointsLeft(),combat.hasShield(),combat.armorScore(),c);
        if(!b.line.isEmpty() && b.seconds>=nextSpeech) {
            if(c.world.getPlayers().stream().anyMatch(f->FRIEND.equalsIgnoreCase(f.getGameProfile().getName())) ||
               c.getNetworkHandler().getPlayerListEntry(FRIEND)!=null) {
                c.getNetworkHandler().sendChatCommand("msg "+FRIEND+" "+b.line);
                Journal.say("To rxdr",b.line);
                log(Mind.BOT_NAME+": "+b.line);
                nextSpeech=b.seconds+3;
            }
            b.line="";
        }
        c.inGameHud.setOverlayMessage(Text.literal(Mind.BOT_NAME+" ["+archetype.id+"]  "+b.act+"   HP "+(int)Math.ceil(p.getHealth())+"   Goal: "+needs.topWant),false);
    }

    void act() {
        var p=c.player;
        if(last!=b.act) { destination=null; tacticalNav.clear(); last=b.act; }
        if(b.act!=EAT && b.act!=DEFEND && previous>=0) { p.getInventory().selectedSlot=previous; previous=-1; }
        if(p.isTouchingWater()) c.options.jumpKey.setPressed(true);

        if(b.act==EAT && combat!=null && combat.foodSlot()>=0) {
            if(previous<0) previous=p.getInventory().selectedSlot;
            p.getInventory().selectedSlot=combat.foodSlot();
            // Target the held item explicitly. A synthetic right-click can reopen the furnace
            // under the crosshair every tick, preventing the eating animation from completing.
            if(Combat.isSafeFood(p.getMainHandStack())) {
                if(!p.isUsingItem() && ticks>=nextFoodUse && c.interactionManager!=null) {
                    nextFoodUse=ticks+6;
                    c.interactionManager.interactItem(p,net.minecraft.util.Hand.MAIN_HAND);
                }
                if(p.isUsingItem() && p.getActiveHand()==net.minecraft.util.Hand.MAIN_HAND)
                    c.options.useKey.setPressed(true);
            }
            return;
        }
        if(b.act==DEFEND && combat!=null) {
            if(previous<0) previous=p.getInventory().selectedSlot;
            Combat.engage(c,combat,tacticalNav,ticks);
            return;
        }

        Vec3d goal=null;
        Entity look=friend;
        double range=2.6;
        switch(b.act) {
            case TAG -> {
                if(friend!=null) goal=Combat.fleeGoal(p,friend,null);
            }
            case EVADE -> {
                if(combat!=null && (combat.creeperDanger() || combat.projectileIncoming() ||
                    (combat.threat()!=null && combat.threat().distanceTo(p)<4.5 && (combat.heavyHitter() || hurtTicks>0)))) {
                    if(combat.projectileIncoming()) {
                        if(combat.threat()!=null) Walk.face(c,combat.threat().getEyePos());
                        if(ClassBrain.ModBridge.tryParry(c)) return;
                        if(combat.hasShield()) { Combat.raiseShield(c,combat.threat()); return; }
                    }
                    ClassBrain.ModBridge.tryDodgeRoll(c);
                }
                // Underground combat retreat biases toward the lit mine entrance instead of cave walls!
                var retreatAnchor=skills!=null && skills.ctx.deliberateUnderground && skills.ctx.mineEntrance!=null
                    ?skills.ctx.mineEntrance
                    :(skills!=null?skills.ctx.home:null);
                if(combat!=null && combat.ranged() && !combat.hasShield()) {
                    if((ticks/10)%2==0) c.options.leftKey.setPressed(true);
                    else c.options.rightKey.setPressed(true);
                }
                boolean planned=tacticalNav.active();
                if(!planned || ticks%20==0) {
                    planned=Combat.planFlee(c,tacticalNav,combat,retreatAnchor);
                }
                var stepRes=tacticalNav.follow(c,true);
                if(Combat.tickEvadeUnreachable(c,combat,hurtTicks>0,planned,stepRes,playerMemory.book())) {
                    evadeUntil=0;
                    tacticalNav.clear();
                    b.choose(REST,0);
                }
                return;
            }
            case SCOUT -> {
                Combat.resetEvadeTracker();
                if(destination==null || p.getPos().distanceTo(destination)<2 || ticks%100==0) {
                    double a=Math.random()*Math.PI*2;
                    destination=p.getPos().add(Math.cos(a)*14,0,Math.sin(a)*14);
                }
                goal=destination; range=1.2;
            }
            case VISIT -> { Combat.resetEvadeTracker(); if(friend!=null) goal=friend.getPos(); }
            case INSPECT -> { Combat.resetEvadeTracker(); if(animal!=null) { goal=animal.getPos(); look=animal; } }
        }
        if(goal==null || p.getPos().distanceTo(goal)<=range) {
            if(look!=null) Walk.face(c,look.getEyePos());
            return;
        }
        var targetPos=BlockPos.ofFloored(goal);
        if(!tacticalNav.active() || ticks%15==0) {
            tacticalNav.plan(c.world,p.getBlockPos(),pos->{
                int hdx=pos.getX()-targetPos.getX(), hdz=pos.getZ()-targetPos.getZ();
                return (hdx*hdx+hdz*hdz)<=9;
            },targetPos,400,24);
        }
        var stepRes=tacticalNav.follow(c,b.act==TAG);
        if(stepRes==Walk.Navigator.StepResult.STUCK && b.act==SCOUT) {
            destination=null;
        }
    }
}
