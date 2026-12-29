package companion;

import java.util.*;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.nio.file.*;
import java.io.IOException;
import com.google.gson.Gson;

/** Public game events, survival needs, class build state, and captions for the local spectator viewer. */
final class Journal {
    static final Gson JSON=new Gson();
    static final Path file=Path.of("steve-journal.jsonl");
    static final Deque<Entry> entries=new ArrayDeque<>();
    static final DateTimeFormatter clock=DateTimeFormatter.ofPattern("HH:mm:ss");
    record Entry(String time,String kind,String text) {}
    static String model="Connecting", activity="Spawning", project="Explore";
    static volatile byte[] snapshot="{}".getBytes();
    static int lastSaid=-100;

    static void start() {
        if(!Boolean.getBoolean("steve.live")) return;
        if(entries.isEmpty() && Files.isRegularFile(file)) try(var lines=Files.lines(file)) {
            lines.forEach(s->{
                try { var e=JSON.fromJson(s,Entry.class); if(e!=null) push(e); }
                catch(RuntimeException ignored) {}
            });
        } catch(IOException e) { System.err.println(e); }
    }

    static void push(Entry e) {
        entries.addFirst(e);
        if(entries.size()>60) entries.removeLast();
    }

    static void say(String kind,String text) {
        if(!Boolean.getBoolean("steve.live") || text==null || text.isBlank()) return;
        var prev=entries.peekFirst();
        if(prev!=null && prev.text.equals(text)) return;
        var e=new Entry(LocalTime.now().format(clock),kind,text);
        push(e);
        try { Files.writeString(file,JSON.toJson(e)+System.lineSeparator(),StandardOpenOption.CREATE,StandardOpenOption.APPEND); }
        catch(IOException ex) { System.err.println(ex); }
    }

    static void update(Brain b,Needs needs,ClassBrain.Archetype arch,int skillPoints,boolean hasShield,int armorScore,
                       net.minecraft.client.MinecraftClient c) {
        if(!Boolean.getBoolean("steve.live")) return;
        var p=c.player;
        var inventory=new LinkedHashMap<String,Integer>();
        for(var item:p.getInventory().main)
            if(!item.isEmpty()) inventory.merge(item.getName().getString(),item.getCount(),Integer::sum);
        var data=new LinkedHashMap<String,Object>();
        data.put("name",Mind.BOT_NAME);
        data.put("model",model);
        data.put("modelId",Mind.MODEL);
        data.put("activity",activity);
        data.put("project",project);
        data.put("want",needs.topWant);
        data.put("difficulty",c.world.getDifficulty().getName());
        data.put("archetype",arch.id);
        data.put("skillPoints",skillPoints);
        data.put("armor",armorScore);
        data.put("shield",hasShield);
        data.put("kills",needs.kills);
        data.put("deaths",needs.deaths);
        data.put("caution",needs.caution);
        data.put("safety",needs.safety);
        data.put("sustenance",needs.sustenance);
        data.put("preparedness",needs.preparedness);
        data.put("position",p.getBlockPos().toShortString());
        data.put("health",Math.ceil(p.getHealth()));
        data.put("food",p.getHungerManager().getFoodLevel());
        data.put("edible",Combat.countSafeFood(p));
        data.put("edibleNutrition",Combat.totalSafeNutrition(p));
        data.put("rawFood",RecipeEngine.countSmeltableFood(c));
        data.put("boredom",b.boredom);
        data.put("joy",b.joy);
        data.put("inventory",inventory);
        data.put("entries",entries);
        data.put("day",c.world.getTimeOfDay()/24000+1);
        snapshot=JSON.toJson(data).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
}
