package companion;

import java.util.*;
import java.util.regex.Pattern;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.*;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.mob.CreeperEntity;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.math.*;
import static companion.Brain.Act.*;

public final class Steve implements ClientModInitializer {
    private static final String FRIEND="rxdr";
    private static final Pattern ADDRESS=Pattern.compile("(?i)^@?steve\\b[ ,:!?-]*(.*)$");
    private final MinecraftClient c=MinecraftClient.getInstance();
    private Brain b;
    private Outing outing;
    private PlayerEntity friend;
    private HostileEntity threat;
    private AnimalEntity animal;
    private int ticks, gesture, nextWave, nextSpeech, foodSlot, previous=-1;
    private Vec3d destination;
    private BlockPos waypoint;
    private Brain.Act last;
    private boolean crouch;
    private CompletableFuture<Mind.Idea> thought;
    private final Deque<String> conversation=new ArrayDeque<>();
    private String sight="";
    private boolean answering;
    private int nextIdea=3;
    private String memory="", previousCaption="";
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
        if(thought!=null) { thought.cancel(false); thought=null; }
        b.social=0;
        if(msg.toLowerCase(Locale.ROOT).matches("tag|explore|yes|no|sure|ok|yeah|yep|nah|later|stop|wait|come|mood|remember|memory"))
            b.reply(msg);
        else if(!think(msg)) {
            if(msg.toLowerCase(Locale.ROOT).contains("what did you find")) b.reply("memory");
            else if(msg.toLowerCase(Locale.ROOT).contains("how are")) b.reply("mood");
            else b.reply(msg);
        }
    }
    boolean think(String msg) {
        if(thought!=null) return false;
        answering=!msg.isEmpty();
        if(!msg.isEmpty()) log("rxdr: "+msg);
        var context=new LinkedHashMap<String,Object>(Map.of("chat",List.copyOf(conversation),"event",msg.isEmpty()?"your own turn":msg,
            "activity",b.act,"visibleFriend",friend!=null,"sight",sight,"boredom",b.boredom,
            "joy",b.joy,"last",b.memory.getProperty("last",""),"health",c.player.getHealth(),
            "hand",c.player.getMainHandStack().getName().getString()));
        context.put("worldMode",c.world.getDifficulty().getName()); context.put("project",Journal.project);
        context.put("currentStep",Journal.activity);
        context.put("shelter",b.memory.getProperty("shelter","unknown"));
        context.put("time",c.world.getTimeOfDay()%24000);
        context.put("previousCaption",previousCaption);
        context.put("position",c.player.getBlockPos().toShortString());
        context.put("inventory",c.player.getInventory().main.stream().filter(s->!s.isEmpty()).map(s->s.getCount()+" "+s.getName().getString()).toList());
        var allowed=new ArrayList<>(List.of("continue","rest","explore"));
        if(friend!=null) allowed.addAll(List.of("visit","invite"));
        if(animal!=null) allowed.add("inspect");
        if(outing!=null && b.memory.containsKey("shelter")) {
            allowed.add("camp");
            if(!b.memory.containsKey("furnace")) allowed.add("craft");
            if(c.player.getInventory().count(net.minecraft.item.Items.COBBLESTONE)<8) allowed.add("mine");
        }
        context.put("available",allowed);
        thought=Mind.ask(context);
        nextIdea=b.seconds+30;
        return true;
    }
    void log(String line) {
        conversation.addLast(line);
        if(conversation.size()>8) conversation.removeFirst();
    }
    void finishThought() {
        if(thought==null || !thought.isDone()) return;
        try {
            var idea=thought.join();
            Journal.model="Online";
            if(threat!=null || b.tagging || b.seconds<b.quietUntil || b.act==EAT) return;
            if(!idea.journal().isBlank() && !idea.journal().equals(previousCaption)) {
                previousCaption=idea.journal();
                Journal.say("Qwen3-VL 4B",previousCaption);
            }
            if(answering && !idea.speech().isBlank()) b.line=idea.speech();
            switch(idea.action()) {
                case "mine","camp","craft" -> {
                    if(outing!=null && b.memory.containsKey("shelter")) {
                        outing.request(idea.action()); b.choose(SCOUT,12);
                    }
                }
                case "explore" -> b.choose(SCOUT,10);
                case "rest" -> b.choose(REST,6);
                case "visit" -> { if(friend!=null) b.choose(VISIT,8); }
                case "inspect" -> { if(animal!=null) b.choose(INSPECT,8); }
                case "invite" -> {
                    if(friend!=null && b.seconds>=b.nextInvite) {
                        b.invitation="tag"; b.inviteUntil=b.seconds+30; b.nextInvite=b.seconds+120;
                        b.line="Want to play tag?";
                    }
                }
            }
        } catch(Exception ex) {
            System.err.println("Steve model request failed: "+ex.getClass().getSimpleName()+" / "+(ex.getCause()==null?"No reply":ex.getCause().getMessage()));
            Journal.model="Offline";
            if(answering) b.reply("");
        } finally { thought=null; }
    }
    void notice(String s) { c.inGameHud.getChatHud().addMessage(Text.literal("[Steve] "+s)); }
    void off() {
        if(b==null) return;
        if(outing!=null) { c.options.attackKey.setPressed(false); outing=null; }
        Walk.release(c);
        if(previous>=0 && c.player!=null) c.player.getInventory().selectedSlot=previous;
        previous=-1;
        if(thought!=null) thought.cancel(false);
        thought=null; b=null; friend=null; animal=null; threat=null;
        destination=null; waypoint=null; last=null; conversation.clear();
        ticks=gesture=nextWave=nextSpeech=0;
        notice("Manual control.");
    }
    void tick() {
        if(c.player==null || c.world==null || !c.player.isAlive()) { off(); return; }
        while(toggle.wasPressed()) {
            if(b!=null) { off(); return; }
            String name=c.player.getGameProfile().getName();
            if(FRIEND.equalsIgnoreCase(name)) { notice("Use a separate account for Steve."); return; }
            String server=c.getCurrentServerEntry()==null?"local":c.getCurrentServerEntry().address;
            b=new Brain(FabricLoader.getInstance().getConfigDir().resolve("steve/"+name+"-"+Integer.toHexString(server.hashCode())+".properties"));
            Journal.start(); nextIdea=3;
            memory=b.memory.getProperty("last","");
            Journal.say("Memory",memory.isEmpty()?"New world. I'll look for a place to settle.":memory);
            if(Boolean.getBoolean("steve.live") && server.equals("127.0.0.1:25893"))
                outing=new Outing(c);
            notice("Autonomous play on. F8 to stop.");
        }
        if(b==null) return;
        Walk.release(c);
        if(outing!=null) c.options.attackKey.setPressed(false);
        if(outing!=null && c.currentScreen instanceof net.minecraft.client.gui.screen.ingame.CraftingScreen) {
            outing.bench(); return;
        }
        if(c.currentScreen!=null || c.isPaused() || c.player.isSpectator()) return;
        if(ticks++%20==0) decide();
        if(friend!=null && (friend.isRemoved() || !c.player.canSee(friend))) friend=null;
        if(friend!=null && friend.distanceTo(c.player)<5) {
            boolean now=friend.isSneaking();
            if(now && !crouch && ticks>=nextWave && threat==null && friend.getRotationVec(1).dotProduct(
                c.player.getPos().subtract(friend.getPos()).normalize())>.6) {
                nextWave=ticks+400; gesture=ticks+14; b.reward(15); b.social=0;
                var held=friend.getMainHandStack();
                if(!held.isEmpty()) b.line="Is that "+held.getName().getString()+" for me?";
                else b.line="Hey, good to see you!";
            }
            crouch=now;
        }
        if(ticks<gesture && friend!=null && threat==null) {
            Walk.face(c,friend.getEyePos()); c.options.sneakKey.setPressed(true); return;
        }
        if(outing!=null && threat==null && !b.tagging && b.act!=EAT && b.seconds>=b.quietUntil &&
            (!b.memory.containsKey("shelter") || b.act==SCOUT || outing.working() && b.act==REST)) outing.act(b);
        else act();
    }
    void decide() {
        var p=c.player;
        friend=null; threat=null; animal=null;
        for(var e:c.world.getEntities()) {
            if(!e.isAlive() || e.isInvisibleTo(p) || p.squaredDistanceTo(e)>32*32) continue;
            if(e instanceof PlayerEntity f && f.getGameProfile().getName().equalsIgnoreCase(FRIEND) && p.canSee(f)) friend=f;
            if(e instanceof HostileEntity h && p.distanceTo(h)<6 && (threat==null || p.distanceTo(h)<p.distanceTo(threat)) && p.canSee(h)) threat=h;
            if(e instanceof AnimalEntity a && (animal==null || p.distanceTo(a)<p.distanceTo(animal)) &&
                !b.memory.containsKey("seen."+a.getType().getName().getString()) && p.canSee(a)) animal=a;
        }
        sight=animal==null?"":animal.getType().getName().getString()+" at "+animal.getBlockPos().toShortString();
        foodSlot=-1;
        for(int i=0;i<9;i++) {
            var food=p.getInventory().getStack(i).get(DataComponentTypes.FOOD);
            if(food!=null && food.effects().isEmpty() && food.nutrition()>0) { foodSlot=i; break; }
        }
        double d=friend==null?Double.POSITIVE_INFINITY:p.distanceTo(friend);
        b.tick(new Brain.Scene(d,threat!=null,p.getHealth()<9 || threat instanceof CreeperEntity,
            p.getHungerManager().getFoodLevel()<15,foodSlot>=0,sight,d<8,animal!=null && p.distanceTo(animal)<5));
        finishThought();
        if(b.seconds>=nextIdea && threat==null && !b.tagging && b.seconds>=b.quietUntil) think("");
        String latest=b.memory.getProperty("last","");
        if(!memory.equals(latest)) { Journal.say("Memory",latest); memory=latest; }
        if(b.act!=last && (b.act==EVADE || b.act==DEFEND)) Journal.say("Danger","Trouble nearby. I'm dropping what I was doing.");
        if(b.act!=SCOUT && (outing==null || !outing.working() || b.act!=REST)) Journal.activity=b.act.name().toLowerCase(Locale.ROOT);
        Journal.update(b,c);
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
        c.inGameHud.setOverlayMessage(Text.literal("Steve  "+b.act+"   Boredom "+b.boredom+"   Joy "+b.joy+"   F8 stop"),false);
    }
    void act() {
        var p=c.player;
        if(last!=b.act) { destination=null; waypoint=null; last=b.act; }
        if(b.act!=EAT && previous>=0) { p.getInventory().selectedSlot=previous; previous=-1; }
        if(p.isTouchingWater()) c.options.jumpKey.setPressed(true);
        if(b.act==EAT && foodSlot>=0) {
            if(previous<0) previous=p.getInventory().selectedSlot;
            p.getInventory().selectedSlot=foodSlot;
            if(p.getMainHandStack().contains(DataComponentTypes.FOOD)) c.options.useKey.setPressed(true);
            return;
        }
        Vec3d goal=null;
        Entity look=friend;
        double range=2.6;
        switch(b.act) {
            case DEFEND -> {
                if(threat==null || !threat.isAlive()) return;
                look=threat;
                if(c.targetedEntity==threat && p.distanceTo(threat)<3 && p.getAttackCooldownProgress(0)>=.95) {
                    c.interactionManager.attackEntity(p,threat); p.swingHand(Hand.MAIN_HAND);
                }
            }
            case TAG, EVADE -> {
                Entity from=b.act==TAG?friend:threat;
                if(from!=null) goal=p.getPos().add(p.getPos().subtract(from.getPos()).normalize().multiply(9));
            }
            case SCOUT -> {
                if(destination==null || p.getPos().distanceTo(destination)<2 || ticks%100==0) {
                    double a=Math.random()*Math.PI*2;
                    destination=p.getPos().add(Math.cos(a)*12,0,Math.sin(a)*12);
                }
                goal=destination; range=1;
            }
            case VISIT -> { if(friend!=null) goal=friend.getPos(); }
            case INSPECT -> { if(animal!=null) { goal=animal.getPos(); look=animal; } }
        }
        if(goal==null || p.getPos().distanceTo(goal)<=range) {
            if(look!=null) Walk.face(c,look.getEyePos());
            return;
        }
        if(ticks%5==0 || waypoint==null && ticks%3==0)
            waypoint=Walk.step(c.world,p.getBlockPos(),goal);
        if(waypoint==null || !Walk.safe(c.world,waypoint)) {
            if(b.act==SCOUT && ticks%5==0) destination=null;
            return;
        }
        var target=Vec3d.ofBottomCenter(waypoint);
        var delta=target.subtract(p.getPos());
        if(delta.horizontalLength()<.18) { waypoint=null; return; }
        Walk.face(c,new Vec3d(target.x,p.getEyeY()-.09,target.z));
        if(p.getRotationVec(1).dotProduct(new Vec3d(delta.x,0,delta.z).normalize())>.85) {
            c.options.forwardKey.setPressed(true);
            if(delta.y>.45 && p.isOnGround()) c.options.jumpKey.setPressed(true);
        }
    }
}

