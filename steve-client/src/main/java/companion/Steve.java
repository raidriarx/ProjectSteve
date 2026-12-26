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
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.*;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.text.Text;
import net.minecraft.util.math.*;
import static companion.Brain.Act.*;

public final class Steve implements ClientModInitializer {
    private static final String FRIEND="rxdr";
    private static final Pattern ADDRESS=Pattern.compile("(?i)^@?steve\\b[ ,:!?-]*(.*)$");
    private final MinecraftClient c=MinecraftClient.getInstance();
    private Brain b;
    private Needs needs=new Needs();
    private LoopWatch loopWatch=new LoopWatch();
    private ClassBrain.Archetype archetype=ClassBrain.Archetype.PALADIN;
    private SkillRunner skills;
    private final Walk.Navigator tacticalNav=new Walk.Navigator();
    private Combat.ThreatAssessment combat;
    private HostileEntity lastEngaged;
    private PlayerEntity friend;
    private AnimalEntity animal;
    private int ticks, gesture, nextWave, nextSpeech, hurtTicks, evadeUntil, lastDangerLog=-400, previous=-1;
    private float lastHealth=20f;
    private boolean deathLogged;
    private Vec3d destination;
    private Brain.Act last;
    private boolean crouch;
    private CompletableFuture<Mind.Idea> thought;
    private final Deque<String> conversation=new ArrayDeque<>();
    private final Deque<String> recentCaptions=new ArrayDeque<>();
    private final List<String> nearbyEntities=new ArrayList<>();
    private String sight="";
    private boolean answering, breakingLoop;
    private int nextIdea=3;
    private String memory="";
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
        String msg=m.group(1).strip().replaceFirst("[.!?]+$","");
        String low=msg.toLowerCase(Locale.ROOT);
        if(thought!=null) { thought.cancel(false); thought=null; answering=false; }
        b.social=0;

        // Direct classbuilding / wants / survival queries.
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
                " | Want: "+needs.topWant;
            return;
        }
        if(low.matches("wants?|needs?")) {
            b.line="Top want: "+needs.topWant+" (safety "+needs.safety+", food "+needs.sustenance+", prep "+needs.preparedness+")";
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

    private List<String> scanNearbyFeatures() {
        var found=new LinkedHashSet<String>();
        var origin=c.player.getBlockPos();
        for(int dx=-10;dx<=10;dx+=2) {
            for(int dz=-10;dz<=10;dz+=2) {
                for(int dy=-2;dy<=3;dy++) {
                    var q=origin.add(dx,dy,dz);
                    if(!c.world.isChunkLoaded(q)) continue;
                    var st=c.world.getBlockState(q);
                    if(st.isAir()) continue;
                    if(st.isIn(BlockTags.LOGS)) found.add("trees");
                    else if(st.isOf(Blocks.WATER)) found.add("water");
                    else if(st.isOf(Blocks.COAL_ORE) || st.isOf(Blocks.DEEPSLATE_COAL_ORE)) found.add("coal_ore");
                    else if(st.isOf(Blocks.IRON_ORE) || st.isOf(Blocks.DEEPSLATE_IRON_ORE)) found.add("iron_ore");
                    else if(st.isOf(Blocks.STONE) || st.isOf(Blocks.COBBLESTONE)) found.add("stone");
                    else if(st.isOf(Blocks.SAND)) found.add("sand");
                    else if(st.isOf(Blocks.CRAFTING_TABLE)) found.add("workbench");
                    else if(st.isOf(Blocks.FURNACE)) found.add("furnace");
                    else if(st.isIn(BlockTags.FLOWERS)) found.add("flowers");
                    else if(st.isOf(Blocks.CHEST)) found.add("chest");
                }
            }
        }
        return List.copyOf(found);
    }

    private String terrainKind() {
        var p=c.player;
        var pos=p.getBlockPos();
        if(p.isTouchingWater() && c.world.isSkyVisible(pos)) return "open_water";
        if(!c.world.isSkyVisible(pos)) return "underground_or_roofed";
        if(Skills.EscapeToSurfaceSkill.onOpenSurface(c.world,pos)) return "open_land";
        return "narrow_ledge_or_pit";
    }

    private String campDirection() {
        BlockPos anchor=skills!=null?(skills.ctx.home!=null?skills.ctx.home:skills.ctx.table):null;
        if(anchor==null) return "unknown";
        var p=c.player.getBlockPos();
        return LoopWatch.bearingTo(p.getX(),p.getZ(),anchor.getX(),anchor.getZ());
    }

    boolean think(String msg) {
        if(thought!=null) return false;
        boolean isLoop=msg.startsWith("LOOP_ALERT:");
        answering=!msg.isEmpty() && !isLoop;
        breakingLoop=isLoop;
        if(answering) log("rxdr: "+msg);
        var p=c.player;
        var pos=p.getBlockPos();
        String biome=c.world.getBiome(pos).getKey().map(k->k.getValue().getPath()).orElse("unknown");
        String weather=c.world.isThundering()?"thunder":c.world.isRaining()?"rain":"clear";
        int campDist=skills!=null?skills.campDistance():-1;
        var inv=new LinkedHashMap<String,Integer>();
        for(var s:p.getInventory().main)
            if(!s.isEmpty()) inv.merge(s.getName().getString(),s.getCount(),Integer::sum);

        var tree=ClassBrain.ModBridge.inspectSkillTrees();
        var context=new LinkedHashMap<String,Object>();
        context.put("addressed",answering);
        context.put("event",msg.isEmpty()?"autonomous_check":msg);
        if(!loopWatch.activeAlert.isEmpty()) context.put("loopAlert",loopWatch.activeAlert);
        var fails=loopWatch.recentFailureSummary();
        if(!fails.isEmpty()) context.put("recentFailures",fails);
        if(!conversation.isEmpty()) context.put("chat",List.copyOf(conversation));
        context.put("worldMode",c.world.getDifficulty().getName());
        context.put("day",c.world.getTimeOfDay()/24000+1);
        context.put("dayPhase",dayPhase(c.world.getTimeOfDay()));
        context.put("weather",weather);
        context.put("biome",biome);
        context.put("terrain",terrainKind());
        context.put("position",pos.toShortString());
        context.put("campDistance",campDist);
        context.put("campDirection",campDirection());
        context.put("shelter",b.memory.getProperty("shelter","none"));
        context.put("hasFurnace",b.memory.containsKey("furnace"));
        context.put("hasBed",b.memory.containsKey("bed"));
        context.put("woolCount",skills!=null?skills.ctx.bestWoolCount():0);
        context.put("project",Journal.project);
        context.put("currentStep",Journal.activity);
        context.put("activity",b.act.name().toLowerCase(Locale.ROOT));
        context.put("health",(int)Math.ceil(p.getHealth()));
        context.put("food",p.getHungerManager().getFoodLevel());
        context.put("armorScore",Combat.totalArmorScore(p));
        context.put("hasWeapon",combat!=null && combat.hasWeapon());
        context.put("hasShield",combat!=null && combat.hasShield());
        context.put("edibleFoodCount",Combat.countSafeFood(p));
        context.put("needs",needs.toMap());
        context.put("classBuild",archetype.id);
        context.put("skillPoints",tree.totalPointsLeft());
        var craftable=RecipeEngine.craftableNow(c,10);
        if(!craftable.isEmpty()) context.put("craftableNow",craftable);
        if(!tree.affordable().isEmpty()) {
            context.put("affordableNodes",tree.affordable().stream().limit(4).map(ClassBrain.SkillNodeCandidate::summary).toList());
        }
        var spells=ClassBrain.ModBridge.equippedSpells();
        if(!spells.isEmpty()) context.put("equippedSpells",spells);
        context.put("boredom",b.boredom);
        context.put("joy",b.joy);
        context.put("hand",p.getMainHandStack().isEmpty()?"empty":p.getMainHandStack().getName().getString());
        context.put("inventory",inv);
        context.put("nearbyFeatures",scanNearbyFeatures());
        context.put("nearbyEntities",List.copyOf(nearbyEntities));
        context.put("visibleFriend",friend!=null);
        context.put("recentMemories",List.copyOf(b.recent));
        if(!recentCaptions.isEmpty()) context.put("avoidRepeating",List.copyOf(recentCaptions));

        var allowed=new ArrayList<>(skills!=null?skills.availableActions(archetype,needs.caution):List.of("continue","rest","explore"));
        if(friend!=null) allowed.addAll(List.of("visit","invite"));
        if(animal!=null) allowed.add("inspect");
        context.put("available",allowed);
        thought=Mind.ask(context);
        nextIdea=b.seconds+30;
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
            if(!idea.journal().isBlank() && !isDuplicateCaption(idea.journal())) {
                recentCaptions.addLast(idea.journal());
                while(recentCaptions.size()>4) recentCaptions.removeFirst();
                Journal.say("Qwen3-VL 4B",idea.journal());
            }
            if(wasAnswering && !idea.speech().isBlank()) b.line=idea.speech();
            if(wasLoopBreak) loopWatch.clearAlert();
            switch(idea.action()) {
                case "head","mine","camp","craft","hunt","smelt","levelup","sleep" -> {
                    if(skills!=null && skills.direct(idea.action(),idea.target(),archetype,needs.caution,wasLoopBreak))
                        b.choose(SCOUT,18);
                }
                case "explore" -> {
                    if(skills!=null) skills.direct("explore",idea.target(),archetype,needs.caution,wasLoopBreak);
                    b.choose(SCOUT,14);
                }
                case "rest" -> {
                    if(skills!=null) skills.direct("rest","",archetype,needs.caution,wasLoopBreak);
                    b.choose(REST,12);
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
            nextIdea=b.seconds+45;
            if(wasAnswering) b.reply("");
        } finally { thought=null; }
    }

    void notice(String s) { c.inGameHud.getChatHud().addMessage(Text.literal("[Steve] "+s)); }

    void off() {
        if(b==null) return;
        needs.save(b.memory);
        if(skills!=null) { skills.stopActive(); skills=null; }
        tacticalNav.clear();
        Walk.release(c);
        c.options.attackKey.setPressed(false);
        if(previous>=0 && c.player!=null) c.player.getInventory().selectedSlot=previous;
        previous=-1;
        if(thought!=null) thought.cancel(false);
        thought=null; answering=false; b=null; friend=null; animal=null; combat=null; lastEngaged=null;
        destination=null; last=null; conversation.clear(); recentCaptions.clear(); nearbyEntities.clear();
        ticks=gesture=nextWave=nextSpeech=hurtTicks=0;
        notice("Manual control.");
    }

    void tick() {
        if(c.player==null || c.world==null) { off(); return; }
        if(!c.player.isAlive()) {
            if(b!=null && !deathLogged) {
                deathLogged=true;
                needs.onDeath();
                needs.save(b.memory);
                b.remember("I fell in battle (deaths: "+needs.deaths+"). Raising caution to "+needs.caution+".");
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
            b=new Brain(FabricLoader.getInstance().getConfigDir().resolve("steve/"+name+"-"+Integer.toHexString(server.hashCode())+".properties"));
            needs=new Needs();
            needs.load(b.memory);
            loopWatch=new LoopWatch();
            archetype=ClassBrain.Archetype.parse(b.memory.getProperty("archetype","paladin"));
            Journal.start(); nextIdea=3; lastHealth=c.player.getHealth();
            memory=b.memory.getProperty("last","");
            Journal.say("Memory",memory.isEmpty()?"New world. I'll look for a place to settle.":memory);
            boolean allowBuild=(Boolean.getBoolean("steve.live") && server.equals("127.0.0.1:25893"))
                || Boolean.getBoolean("steve.allowBuild");
            skills=new SkillRunner(c,b,allowBuild);
            notice("Autonomous play on ("+archetype.id+"). F8 to stop.");
        }
        if(b==null) return;

        // Detect damage & close calls immediately on every tick.
        float hp=c.player.getHealth();
        if(hp<lastHealth) {
            hurtTicks=80;
            if(hp<=6.0f && lastHealth>6.0f) {
                needs.onCloseCall();
                needs.save(b.memory);
                Journal.say("Danger","Close call! Dropped to "+(int)Math.ceil(hp)+" HP — pulling back.");
            }
        } else if(hurtTicks>0) hurtTicks--;
        lastHealth=hp;

        // Track hostile kills for adaptive confidence.
        if(lastEngaged!=null && (!lastEngaged.isAlive() || lastEngaged.isRemoved())) {
            if(lastEngaged.getHealth()<=0f) {
                needs.onKill();
                needs.save(b.memory);
                String mobName=lastEngaged.getType().getName().getString();
                b.reward(30);
                Journal.say("Victory","Defeated a "+mobName.toLowerCase(Locale.ROOT)+" (kills: "+needs.kills+").");
            }
            lastEngaged=null;
        }

        Walk.release(c);
        c.options.attackKey.setPressed(false);
        if(skills!=null && c.currentScreen instanceof net.minecraft.client.gui.screen.ingame.CraftingScreen) {
            skills.handleCraftingBench(); return;
        }
        if(skills!=null && c.currentScreen instanceof net.minecraft.client.gui.screen.ingame.FurnaceScreen) {
            skills.handleFurnaceScreen(); return;
        }
        if(c.currentScreen instanceof net.minecraft.client.gui.screen.SleepingChatScreen) {
            Journal.activity="Sleeping until morning";
            if(ticks++%20==0) Journal.update(b,needs,archetype,0,combat!=null && combat.hasShield(),Combat.totalArmorScore(c.player),c);
            return;
        }
        if(c.currentScreen!=null || c.isPaused() || c.player.isSpectator()) return;

        // Fast 5Hz combat & hazard polling (or immediate on damage).
        boolean hardMode=c.world.getDifficulty()==net.minecraft.world.Difficulty.HARD;
        if(ticks%4==0 || hurtTicks==79) {
            combat=Combat.assess(c,archetype,hurtTicks>0);
            if(combat.threat()!=null) lastEngaged=combat.threat();
            if(combat.danger() && b.act!=EVADE && b.act!=DEFEND) {
                if(skills!=null) skills.stopActive();
                float retreatHp=needs.retreatHealthThreshold(hardMode,combat.hasShield(),combat.armorScore());
                boolean evade=ticks<evadeUntil || combat.shouldEvade(hp,retreatHp);
                if(evade) evadeUntil=ticks+80;
                b.choose(evade?EVADE:DEFEND,2);
            }
        }
        if(ticks++%20==0) decide();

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
        if(ticks<gesture && friend!=null && !danger) {
            Walk.face(c,friend.getEyePos()); c.options.sneakKey.setPressed(true); return;
        }

        boolean useSkills=skills!=null && !danger && !b.tagging && b.act!=EAT && b.seconds>=b.quietUntil &&
            ((skills.ctx.allowWorldModify && !skills.ctx.hasShelter()) ||
             b.act==SCOUT ||
             ((skills.hasActiveSkill() || skills.isResting()) && b.act==REST));
        if(useSkills) skills.tick(needs,archetype,loopWatch,b.seconds);
        else act();
    }

    void decide() {
        var p=c.player;
        friend=null; animal=null;
        combat=Combat.assess(c,archetype,hurtTicks>0);
        if(combat.threat()!=null) lastEngaged=combat.threat();

        var seenList=new ArrayList<Map.Entry<Double,String>>();
        for(var e:c.world.getEntities()) {
            if(!e.isAlive() || e==p || e.isInvisibleTo(p) || p.squaredDistanceTo(e)>32*32) continue;
            double dist=p.distanceTo(e);
            if(e instanceof PlayerEntity f && f.getGameProfile().getName().equalsIgnoreCase(FRIEND) && p.canSee(f)) {
                friend=f;
                seenList.add(Map.entry(dist,"rxdr ("+Math.round(dist)+"m)"));
            }
            if(e instanceof AnimalEntity a && p.canSee(a)) {
                seenList.add(Map.entry(dist,a.getType().getName().getString()+" ("+Math.round(dist)+"m)"));
                if((animal==null || dist<p.distanceTo(animal)) && !b.memory.containsKey("seen."+a.getType().getName().getString()))
                    animal=a;
            }
        }
        if(combat.threat()!=null) {
            double td=p.distanceTo(combat.threat());
            seenList.add(Map.entry(td,combat.threat().getType().getName().getString()+" ("+Math.round(td)+"m, hostile)"));
        }
        seenList.sort(Comparator.comparingDouble(Map.Entry::getKey));
        nearbyEntities.clear();
        for(int i=0;i<Math.min(5,seenList.size());i++) nearbyEntities.add(seenList.get(i).getValue());

        // Evaluate player Needs & Wants for Hard-mode adaptation and classbuilding.
        boolean hardMode=c.world.getDifficulty()==net.minecraft.world.Difficulty.HARD;
        String phase=dayPhase(c.world.getTimeOfDay());
        boolean nightOrSunset="night".equals(phase) || "sunset".equals(phase);
        var tree=ClassBrain.ModBridge.inspectSkillTrees();
        int rawMeat=skills!=null?skills.ctx.countRawMeat():0;
        int bestWool=skills!=null?skills.ctx.bestWoolCount():0;
        needs.evaluate(new Needs.Snapshot(
            p.getHealth(), p.getHungerManager().getFoodLevel(), hardMode, nightOrSunset, combat.danger(),
            combat.edibleCount(), rawMeat, p.getInventory().count(Items.RAW_IRON), p.getInventory().count(Items.IRON_INGOT),
            p.getInventory().count(Items.COAL)+p.getInventory().count(Items.CHARCOAL),
            p.getInventory().count(Items.COBBLESTONE), bestWool,
            b.memory.containsKey("shelter"), b.memory.containsKey("furnace"), b.memory.containsKey("bed"),
            combat.hasWeapon(), combat.hasShield(), combat.armorScore(),
            p.getInventory().count(Items.TORCH),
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

        // Self-monitoring: sample position & state into LoopWatch every second; immediately wake Qwen if stuck in a loop!
        boolean idleExpected=b.act==REST || b.act==EAT || p.isSleeping() || (skills!=null && skills.isIdleExpected());
        loopWatch.recordPosition(b.seconds,p.getX(),p.getY(),p.getZ(),p.isTouchingWater(),idleExpected);
        if(b.act==EVADE || b.act==DEFEND) loopWatch.recordAction(b.seconds,b.act.name().toLowerCase(Locale.ROOT));
        String alert=loopWatch.check(b.seconds,terrainKind(),campDirection());

        finishThought();
        if(!alert.isEmpty() && thought==null && !b.tagging && b.seconds>=b.quietUntil) {
            Journal.say("Self-Check","Loop detected — asking Qwen to pick a new approach.");
            think("LOOP_ALERT: "+alert);
        } else if(b.seconds>=nextIdea && !combat.danger() && !b.tagging && b.seconds>=b.quietUntil) {
            think("");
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
                log("Steve: "+b.line);
                nextSpeech=b.seconds+3;
            }
            b.line="";
        }
        c.inGameHud.setOverlayMessage(Text.literal("Steve ["+archetype.id+"]  "+b.act+"   HP "+(int)Math.ceil(p.getHealth())+"   Want: "+needs.topWant),false);
    }

    void act() {
        var p=c.player;
        if(last!=b.act) { destination=null; tacticalNav.clear(); last=b.act; }
        if(b.act!=EAT && b.act!=DEFEND && previous>=0) { p.getInventory().selectedSlot=previous; previous=-1; }
        if(p.isTouchingWater()) c.options.jumpKey.setPressed(true);

        if(b.act==EAT && combat!=null && combat.foodSlot()>=0) {
            if(previous<0) previous=p.getInventory().selectedSlot;
            p.getInventory().selectedSlot=combat.foodSlot();
            if(p.getMainHandStack().contains(DataComponentTypes.FOOD)) c.options.useKey.setPressed(true);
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
                if(combat!=null && (combat.creeperDanger() || combat.projectileIncoming())) {
                    if(combat.hasShield() && combat.projectileIncoming()) { Combat.raiseShield(c,combat.threat()); return; }
                    ClassBrain.ModBridge.tryDodgeRoll(c);
                }
                var homePos=skills!=null?skills.ctx.home:null;
                if(combat!=null && combat.threat()!=null) goal=Combat.fleeGoal(p,combat.threat(),homePos);
                // Slight zig-zag weave while fleeing a ranged mob without a shield.
                if(combat!=null && combat.ranged() && !combat.hasShield()) {
                    if((ticks/10)%2==0) c.options.leftKey.setPressed(true);
                    else c.options.rightKey.setPressed(true);
                }
            }
            case SCOUT -> {
                if(destination==null || p.getPos().distanceTo(destination)<2 || ticks%100==0) {
                    double a=Math.random()*Math.PI*2;
                    destination=p.getPos().add(Math.cos(a)*14,0,Math.sin(a)*14);
                }
                goal=destination; range=1.2;
            }
            case VISIT -> { if(friend!=null) goal=friend.getPos(); }
            case INSPECT -> { if(animal!=null) { goal=animal.getPos(); look=animal; } }
        }
        if(goal==null || p.getPos().distanceTo(goal)<=range) {
            if(look!=null) Walk.face(c,look.getEyePos());
            return;
        }
        var targetPos=BlockPos.ofFloored(goal);
        if(!tacticalNav.active() || ticks%15==0) {
            tacticalNav.plan(c.world,p.getBlockPos(),pos->pos.getSquaredDistance(targetPos)<=4,targetPos,400,24);
        }
        var stepRes=tacticalNav.follow(c,b.act==EVADE || b.act==TAG);
        if(stepRes==Walk.Navigator.StepResult.STUCK && b.act==SCOUT) {
            destination=null;
        }
    }
}
