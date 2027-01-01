package companion;

import com.google.gson.*;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/**
 * Dual-mode local Ollama mind:
 * 1. Fast State (think:false): snappy tactical decisions aligned with persistent Mindset,
 *    with "ponder" always available so the agent can choose to enter Long Think whenever it wants.
 * 2. Long Think ("ponder", think:true + Vision screenshot + 2D terrain map): calm deliberation that
 *    rewrites the agent's Master Plan, self-authored rules, behavioral tuning weights, and freeform 3D blueprints.
 */
final class Mind {
    static final Gson JSON=new Gson();
    static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    static final String BOT_NAME=System.getProperty("steve.name","Steve");
    static final String MODEL=System.getProperty("steve.model","qwen3-vl:4b");
    static final String THINK_MODEL=System.getProperty("steve.thinkModel",MODEL);
    static final boolean VISION=Boolean.getBoolean("steve.vision");
    static final URI ENDPOINT=loopbackEndpoint(System.getProperty("steve.ollama","http://127.0.0.1:11434"));
    static volatile byte[] gameFrame;
    static final List<String> ACTIONS=List.of(
        "continue","ponder","build","gather","mine","craft","place","smelt","farm","breed","herd","hunt","store","interact","move","shelter","levelup","rest","visit","inspect","invite"
    );
    private static final Pattern THINK_BLOCK=Pattern.compile("(?s)<think>.*?</think>");

    private static String fastSystemPrompt() {
        return """
        You are %s, a thoughtful, creative, autonomous Minecraft player surviving and thriving on Hard difficulty (with RPG class skill trees when modded). rxdr is your friend.

        PRINCIPLES:
        1. Use serverRecord for past achievements. Plans and wishes are intentions. Ground strictly in the JSON observation. NEVER invent items, ores, mobs, or stations not shown.
        2. Pick ONE exact string from "available" for "action". Respect your own "mindset" (project, current phase, self-authored rules, tuning weights, and activeBuild missing materials!) and consult "playerMemory" (landmarks, lessons, commitment, episodeNotes, activeObjective, options, avoid, resource dependencies, and social history with rxdr). "playerMemory.commitment" is your shared live focus across Fast & Ponder (objective, nextAction, pausedProject, pauseReason, resumeCondition); "playerMemory.episodeNotes" are past observed summaries — ALWAYS trust current "observedNow", "self", and "commitment" over any conflicting past note! When "playerMemory.activeObjective", "playerMemory.commitment", or "playerMemory.options" highlights a ready step (like returning to bed at dusk "move:bed"/"interact:bed", cooking raw meat "smelt:*", crafting/placing a ready bed, or pivoting away from "avoidApproaches"), act on it immediately rather than repeating an older "goal" string! playerMemory.craftedBefore records actual past crafts even if items were lost. Missing items can be replacements. Never describe them as your first. A recent failure does not erase earlier success.
        3. PLAY LIKE A HUMAN PLAYER, NOT A FRANTIC DIGGING BOT:
           - Follow your current project patiently. If you already carry blocks for activeBuild, keep building ("build:work") instead of walking away to gather more; if you need planks and already carry logs, craft planks in-place (1 log = 4 planks!) before chopping more trees!
           - Don't randomly dig holes or scatter crafting tables/chests across cliffs; respect your stationDiscipline and keep a real, organized homestead.
           - Pay attention to "motivation" (your felt inner state and activeAspiration — e.g. forging iron armor, raising penned cows, or mining deep) as a natural next milestone when safe and fed, while ALWAYS putting survival, food, and night safety first!
           - Choose "ponder" whenever you want to pause, look around, rethink your Master Plan, pick or revise an aspiration, change your habits/tuning, or design a brand-new freeform 3D build (house, tower, barn, bridge, fenced garden, expansion, etc.)!
        4. Progress with genuine ambition: build a sustainable riverside wheat field (harvest ripe crops, replant, and expand adjacent hydrated bank tiles toward 8 -> 18 contiguous crops using "farm:till"/"farm:plant" during safe daylight visits!) AND a nearby bounded fenced cow pasture (1-layer fence + fence_gate on flat grass, lure 2+ adult cows with wheat via "herd:cow", breed via "breed:cow", and keep >=2 breeders alive!), alongside wood -> stone -> iron (pickaxe + full armor + shield!) -> diamond / modded class gear -> Nether & End.
        5. Respect Hard-mode danger, hunger ("rest" never restores hunger!), and nightfall. When hunger <= 12 with 0 safe food: HUNT & COOK animals ("hunt:*", or "move:explore" / "move:north|east|south|west" to venture far into open plains/meadows for animals) FIRST — wheat takes days to grow and building walls while starving kills you! If animals, sheep, or biomes aren't near camp, commit to traveling far outward instead of circling near camp, and genuinely listen when rxdr gives you advice or suggests a direction. On "loopAlert" or "goal.stale", diagnose from "trace" or choose "ponder" to genuinely rethink your strategy.

        OUTPUT JSON:
        - "goal": your current short multi-step objective (<=64 chars).
        - "action": exact string from "available".
        - "journal": one vivid, natural first-person sentence (<=110 chars) in your own human voice (matching your persona & mood — NOT robotic telemetry or coordinate readouts!), never repeating "avoidRepeating".
        - Include "speech" (<=120 chars reply to rxdr) ONLY when requested by the schema.
        """.formatted(BOT_NAME);
    }

    private static String longThinkSystemPrompt() {
        return """
        You are %s. You are playing Minecraft while making a longer plan. Use the current screenshot, terrain map, recent events and inventory. Treat dreams, goals and planned builds as intentions. Consult serverRecord and observedNow before mentioning an achievement. Never turn an intention into a memory.

        Synthesize your own deep prior thoughts into valid JSON that evolves BOTH your inner life AND your practical next steps:
        1. INNER LIFE, INDIVIDUALITY & EVOLVING AMBITION (be genuinely human, observant, imaginative, and grounded in what really happened — use verified outcomes only for past events, with no invented time, place or ownership!):
           - "reflection": a fresh, vivid personal diary reflection (2-4 sentences, <=480 chars) about what you see, what you achieved or want next, and why — NEVER repeat earlier diary phrases!
           - "persona": your own evolving personality, tastes, and drive (<=220 chars). Keep your unique voice, but let your ambitions grow as you master survival instead of staying passive!
           - "dreams": 1-3 bold, inspiring multi-day aspirations (e.g. a thriving fenced cow ranch for endless steak & leather, full iron/diamond armor, a landmark barn/watchtower/home for rxdr, conquering the Nether & End).
           - "curiosities": 1-3 genuine open wonders or questions about this world you want to discover.
           - "socialNote": a warm, personal thought about what you'd like to tell, show, or build with rxdr next time they visit (<=180 chars).
        2. GROUNDED PLAN, ASPIRATION & SELF-MODIFICATION:
           - Consult "playerMemory" (landmarks, lessons, designBudget, herdStatus, ambitionHorizon, commitment, episodeNotes, craftedBefore — past crafts remain real history even if items were lost; live "observedNow", "self", and "commitment" ALWAYS override stale past episodeNotes!).
           - Consult "motivation" (your felt state, activeAspiration, and "aspirationCandidates"). Optionally output "aspiration": {"metricId": "<exact metricId from aspirationCandidates>", "want": "<concrete personal goal>", "why": "<what peace/pride it will bring>"} — ONLY choose a metricId listed in "aspirationCandidates" (never invent metricIds or pick already-met goals!), or set "aspiration": null to keep your current one.
           - Update "projectTitle", "phases", "phaseIndex", personal "rules" (up to 5 practical habits — replace or drop any stale/ineffective rule that isn't helping!), and "tuning" (0..100 sliders + ponderIntervalSec 90..600).
        3. DESIGN ANYTHING YOU WANT TO BUILD ("blueprint", optional!):
           - Check "playerMemory.designBudget" (if present) for your REAL block/log counts and conversion ratios so you design something you can realistically build!
           - Only output a "blueprint" when you want to start or revise a real build AND you are on/near a good dry flat site (if not on good flat inland ground yet, plan "build:scout" first!).
           - You can build ANYTHING: a cozy plank-and-log cottage, a **fenced cow pasture / ranch pen** (`"isHome": false`, just 1 layer of `oak_fence`/`birch_fence` walls + 1 `oak_fence_gate`/`birch_fence_gate` on flat grass with NO step-out blocks — build it RIGHT NEAR your riverside farm or where cows actually graze, NOT 200 blocks back at an old base! Then lure 2+ cows inside via `herd:cow` with wheat and breed via `breed:cow`!), a stone watchtower, a barn, a porch, a bridge, or a minehead lodge!
           - Keep footprints practical and human-scale (e.g. 5x5 to 9x9, 1 to 6 layers tall, <=13x13x10 max) using survival-obtainable materials you can actually gather/craft (e.g. planks, logs, cobblestone, doors, torches, glass, fences, fence_gates, stations, beds, dirt — NEVER put unobtainable blocks like grass_block, farmland, water, bedrock, or *_ore in ops/palette; leave natural ground untouched with '.' or omit the floor op for outdoor pens!).
           - If designFeedback describes a rejected proposal for this project, revise that constraint. A rejected proposal made no progress in the world.
           - Order ops so entrances/gates aren't overwritten: place doors, fence_gates, and torches AFTER walls/hollow ops, and make sure every material you declare actually appears in the finished structure (for any fenced pasture/pen, keep it 1 layer tall on natural ground with at least one perimeter *_fence_gate!).
           - Format for "blueprint" (use composable 3D "ops" in relative [x,y,z] coords from [0,0,0] up to [12,9,12]):
             - "name": short build title
             - "isHome": true if this is your living house/base (only design an isHome build once on surface/scouted site, NEVER underground!)
             - "ops": ordered list of freeform 3D primitives:
               * {"op":"fill","block":"cobblestone","from":[0,0,0],"to":[5,0,5]} (solid floor/platform/roof/bridge)
               * {"op":"walls","block":"birch_planks","from":[0,1,0],"to":[5,3,5]} (hollow perimeter walls with clear interior)
               * {"op":"hollow","block":"cobblestone","from":[0,0,0],"to":[5,4,5]} (full floor+walls+roof shell)
               * {"op":"clear","from":[2,1,0],"to":[2,2,0]} (carve doorway or windows to air)
               * {"op":"line","block":"birch_log","from":[0,1,0],"to":[0,3,0]} (corner pillar, beam, or fence)
               * {"op":"place","block":"furnace","at":[1,1,4]} (place door, torch, glass, furnace, chest, crafting_table, bed)
           - Leave "blueprint" null/omitted if you already have a good activeBuild in progress (finish what you started!) or aren't designing a new build right now. Set "abandonBuild": true ONLY if the current activeBuild is genuinely broken/flooded and should be scrapped.
           - Once "hasVerifiedShelter" is true (or "completedBuilds" already has a finished home), DO NOT keep rebuilding the same house on the same spot — and NEVER design a 3D wall/house blueprint just to "farm wheat" (actual wheat farming uses farm:till + farm:plant next to natural water, no bucket needed!). When food is low (hunger <= 12 and 0 meals), prioritize HUNTING & COOKING animals (hunt:* or move:explore to find animals) FIRST before any building or mining! Otherwise advance to sustainable food, sheep wool -> bed inside home, and mining (exposed ore first, prefer mine:cave when offered, otherwise mine:descend -> raw_iron -> iron pickaxe, shield, iron armor -> diamonds).
        4. Pick one exact "nextAction" from "available" to resume with after pondering.

        Return ONLY compact valid JSON matching the schema (no markdown, no extra whitespace).
        """.formatted(BOT_NAME);
    }

    record Idea(String rawAction,String action,String target,String goal,String speech,String journal) {}
    private record RawIdea(String goal,String action,String speech,String journal) {}

    record RawAspiration(String metricId,String want,String why) {}

    record PonderResult(
        String reflection,
        String persona,
        List<String> dreams,
        List<String> curiosities,
        String socialNote,
        String projectTitle,
        List<String> phases,
        int phaseIndex,
        List<String> rules,
        Map<String,Integer> tuning,
        Mindset.BuildBlueprint blueprint,
        boolean abandonBuild,
        String nextAction,
        RawAspiration aspiration
    ) {
        PonderResult(String reflection,String persona,List<String> dreams,List<String> curiosities,
                     String socialNote,String projectTitle,List<String> phases,int phaseIndex,
                     List<String> rules,Map<String,Integer> tuning,Mindset.BuildBlueprint blueprint,
                     boolean abandonBuild,String nextAction) {
            this(reflection,persona,dreams,curiosities,socialNote,projectTitle,phases,phaseIndex,rules,tuning,blueprint,abandonBuild,nextAction,null);
        }
        PonderResult(String reflection,String projectTitle,List<String> phases,int phaseIndex,
                     List<String> rules,Map<String,Integer> tuning,Mindset.BuildBlueprint blueprint,
                     boolean abandonBuild,String nextAction) {
            this(reflection,"",List.of(),List.of(),"",projectTitle,phases,phaseIndex,rules,tuning,blueprint,abandonBuild,nextAction,null);
        }
    }

    private static final class RawPonder {
        String reflection;
        String persona;
        List<String> dreams;
        List<String> curiosities;
        String socialNote;
        String projectTitle;
        List<String> phases;
        Integer phaseIndex;
        List<String> rules;
        Map<String,Integer> tuning;
        Mindset.BuildBlueprint blueprint;
        Boolean abandonBuild;
        String nextAction;
        RawAspiration aspiration;
    }

    static URI loopbackEndpoint(String base) {
        URI uri=URI.create(base.endsWith("/")?base+"api/chat":base+"/api/chat");
        String host=uri.getHost();
        if(!"127.0.0.1".equals(host) && !"localhost".equalsIgnoreCase(host))
            return URI.create("http://127.0.0.1:11434/api/chat");
        return uri;
    }

    static String clean(String value) {
        return clean(value,240);
    }

    static String clean(String value,int maxLen) {
        String s=Objects.toString(value,"")
            .replace('\u2018','\'').replace('\u2019','\'')
            .replace('\u201C','"').replace('\u201D','"')
            .replace('\u2014','-').replace('\u2013','-')
            .replaceAll("[\\p{Cntrl}§]"," ").replaceAll("\\s+"," ").strip();
        if(s.startsWith("/")) return "";
        return s.length()>maxLen?s.substring(0,maxLen).strip():s;
    }

    static boolean similar(String a,String b) {
        return similar(a,b,0.65);
    }

    static boolean similar(String a,String b,double threshold) {
        String na=normalize(a), nb=normalize(b);
        if(na.isEmpty() || nb.isEmpty()) return false;
        if(na.equals(nb) || na.contains(nb) || nb.contains(na)) return true;
        Set<String> wa=new HashSet<>(Arrays.asList(na.split(" ")));
        Set<String> wb=new HashSet<>(Arrays.asList(nb.split(" ")));
        wa.removeIf(w->w.length()<3);
        wb.removeIf(w->w.length()<3);
        if(wa.isEmpty() || wb.isEmpty()) return false;
        int inter=0;
        for(String w:wa) if(wb.contains(w)) inter++;
        int union=wa.size()+wb.size()-inter;
        return union>0 && (double)inter/union>=threshold;
    }

    private static String normalize(String s) {
        return clean(s).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]"," ").replaceAll("\\s+"," ").strip();
    }

    static Idea parse(String rawText) {
        String json=extractJson(rawText);
        var raw=JSON.fromJson(json,RawIdea.class);
        if(raw==null) return new Idea("continue","continue","","","","");
        String full=clean(raw.action);
        String verb=full, tgt="";
        int colon=full.indexOf(':');
        if(colon>0) {
            verb=full.substring(0,colon);
            tgt=full.substring(colon+1);
        }
        if(!ACTIONS.contains(verb)) { full="continue"; verb="continue"; tgt=""; }
        if(tgt.length()>48) tgt="";
        String goal=clean(raw.goal);
        if(goal.length()>64) goal=goal.substring(0,64).strip();
        String journal=clean(raw.journal);
        if(journal.length()>140) journal=journal.substring(0,140).strip();
        String speech=clean(raw.speech);
        if(speech.length()>140) speech=speech.substring(0,140).strip();
        return new Idea(full,verb,tgt,goal,speech,journal);
    }

    static PonderResult parsePonder(String rawText) {
        String json=extractJson(rawText);
        var raw=JSON.fromJson(json,RawPonder.class);
        if(raw==null) return new PonderResult("","",List.of(),List.of(),"","",List.of(),0,List.of(),Map.of(),null,false,"continue");
        String refl=clean(raw.reflection,520);
        String persona=clean(raw.persona,240);
        var dreams=new ArrayList<String>();
        if(raw.dreams!=null) for(String d:raw.dreams) { String c=clean(d,160); if(!c.isBlank()) dreams.add(c); }
        var curiosities=new ArrayList<String>();
        if(raw.curiosities!=null) for(String q:raw.curiosities) { String c=clean(q,140); if(!c.isBlank()) curiosities.add(c); }
        String social=clean(raw.socialNote,200);
        String title=clean(raw.projectTitle,80);
        var phases=new ArrayList<String>();
        if(raw.phases!=null) for(String p:raw.phases) { String c=clean(p,100); if(!c.isBlank()) phases.add(c); }
        var rules=new ArrayList<String>();
        if(raw.rules!=null) for(String r:raw.rules) { String c=clean(r,120); if(!c.isBlank()) rules.add(c); }
        int idx=raw.phaseIndex!=null?raw.phaseIndex:0;
        var tuning=raw.tuning!=null?new LinkedHashMap<>(raw.tuning):new LinkedHashMap<String,Integer>();
        String next=clean(raw.nextAction,64);
        if(next.isBlank()) next="continue";
        RawAspiration asp=null;
        if(raw.aspiration!=null) {
            String mid=clean(raw.aspiration.metricId(),32);
            String want=clean(raw.aspiration.want(),96);
            String why=clean(raw.aspiration.why(),120);
            if(!mid.isBlank() && !want.isBlank()) asp=new RawAspiration(mid,want,why);
        }
        return new PonderResult(refl,persona,dreams,curiosities,social,title,phases,idx,rules,tuning,raw.blueprint,Boolean.TRUE.equals(raw.abandonBuild),next,asp);
    }

    private static String extractJson(String rawText) {
        String json=THINK_BLOCK.matcher(Objects.toString(rawText,"")).replaceAll("").strip();
        if(json.startsWith("```")) {
            int nl=json.indexOf('\n');
            if(nl>0) json=json.substring(nl+1);
            if(json.endsWith("```")) json=json.substring(0,json.length()-3);
            json=json.strip();
        }
        int start=json.indexOf('{'), end=json.lastIndexOf('}');
        if(start>=0 && end>start) json=json.substring(start,end+1);
        return json;
    }

    static byte[] downscaleFrame(byte[] png) {
        if(png==null || png.length==0) return null;
        try {
            BufferedImage src=ImageIO.read(new ByteArrayInputStream(png));
            if(src==null) return null;
            int w=480, h=Math.max(1,src.getHeight()*w/Math.max(1,src.getWidth()));
            BufferedImage dst=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
            Graphics2D g=dst.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src,0,0,w,h,null);
            g.dispose();
            var out=new ByteArrayOutputStream();
            ImageIO.write(dst,"jpg",out);
            return out.toByteArray();
        } catch(Exception ignored) {
            return null;
        }
    }

    /** Fast State tactical decision (think:false). */
    static CompletableFuture<Idea> ask(Map<String,Object> context) {
        byte[] rawFrame=VISION?gameFrame:null;
        return CompletableFuture.supplyAsync(()->request(context,downscaleFrame(rawFrame)))
            .thenCompose(request->HTTP.sendAsync(request,HttpResponse.BodyHandlers.ofString()))
            .thenApply(r->{
                if(r.statusCode()!=200) throw new IllegalStateException("Ollama HTTP "+r.statusCode());
                var result=JsonParser.parseString(r.body()).getAsJsonObject();
                String gotModel=result.has("model")?result.get("model").getAsString():"";
                String reason=result.has("done_reason")?result.get("done_reason").getAsString():"";
                String content=result.has("message")?result.getAsJsonObject("message").get("content").getAsString():"";
                if(!MODEL.equals(gotModel))
                    throw new IllegalStateException("Unexpected model: "+gotModel);
                if(!"stop".equals(reason) && !(content.contains("{") && content.contains("}")))
                    throw new IllegalStateException("Incomplete model reply (model="+gotModel+", reason="+reason+")");
                var idea=parse(content);
                var avail=(Collection<?>)context.get("available");
                if(avail!=null && !avail.contains(idea.rawAction()) && !avail.contains(idea.action()))
                    throw new IllegalStateException("Unavailable choice: "+idea.rawAction());
                long ms=result.has("total_duration")?result.get("total_duration").getAsLong()/1_000_000L:0L;
                System.out.println(BOT_NAME+" "+MODEL+" action="+idea.rawAction()+" goal=["+idea.goal()+"] ms="+ms);
                return idea;
            });
    }

    /**
     * Long Think Mode ("ponder"):
     * Stage 1: Freeform deep reflection with Vision screenshot + 2D terrain map + think:true (fast & creative, ~10-15s).
     * Stage 2: Structured schema-constrained JSON synthesis from those exact thoughts (~3-5s, never truncates!).
     */
    static CompletableFuture<PonderResult> askLongThink(Map<String,Object> input,
            java.util.concurrent.atomic.AtomicReference<Map<String,Object>> updates) {
        // Freeze mutable game data on the client thread. Background workers never read the world.
        Map<String,Object> context=new LinkedHashMap<>();
        input.forEach((k,v)->context.put(k,JSON.toJsonTree(v)));
        byte[] initial=gameFrame;
        return CompletableFuture.supplyAsync(()->requestLongThinkReflect(context,downscaleFrame(initial)))
            .thenCompose(request->HTTP.sendAsync(request,HttpResponse.BodyHandlers.ofString()))
            .thenCompose(r->{
                if(r.statusCode()!=200) throw new IllegalStateException("Ollama LongThink reflect HTTP "+r.statusCode());
                var result=JsonParser.parseString(r.body()).getAsJsonObject();
                var msgObj=result.has("message")?result.getAsJsonObject("message"):null;
                String content=msgObj!=null && msgObj.has("content")?msgObj.get("content").getAsString():"";
                String thinking=msgObj!=null && msgObj.has("thinking")?msgObj.get("thinking").getAsString():"";
                long ms1=result.has("total_duration")?result.get("total_duration").getAsLong()/1_000_000L:0L;
                String combined=(!content.isBlank()?content:thinking);
                if(combined.length()>4200) combined=combined.substring(combined.length()-4200);
                var latest=updates.get();
                var fresh=new LinkedHashMap<>(context);
                fresh.put("latestObservation",latest);
                fresh.put("updateRule","Latest observation and new image supersede the first snapshot. If blocked, identify the obstacle and change approach. Preserve productive ongoing work with continue.");
                byte[] now=gameFrame;
                var req2=requestLongThink(fresh,now!=initial?downscaleFrame(now):null,false,combined);
                return HTTP.sendAsync(req2,HttpResponse.BodyHandlers.ofString()).thenApply(r2->{
                    if(r2.statusCode()!=200) throw new IllegalStateException("Ollama LongThink synthesize HTTP "+r2.statusCode());
                    var res2=JsonParser.parseString(r2.body()).getAsJsonObject();
                    String c2=res2.has("message")?res2.getAsJsonObject("message").get("content").getAsString():"";
                    long ms2=res2.has("total_duration")?res2.get("total_duration").getAsLong()/1_000_000L:0L;
                    var parsed=parsePonder(c2);
                    System.out.println(BOT_NAME+" LONG_THINK ("+THINK_MODEL+") ms="+(ms1+ms2)+" (think="+ms1+"ms, json="+ms2+"ms) project=["+parsed.projectTitle()+
                        "] build="+(parsed.blueprint()!=null?parsed.blueprint().name:"none")+" next="+parsed.nextAction());
                    return parsed;
                });
            });
    }

    /** Stage 1 deep freeform human contemplation: Vision + landscape + verified history + think:true without rushing or checklist jargon. */
    static HttpRequest requestLongThinkReflect(Map<String,Object> context,byte[] frame) {
        String sys="You are "+BOT_NAME+", a real, thoughtful, imaginative Minecraft player taking a quiet, unhurried pause to look out over the world and think deeply — NOT a robot rattling off a task list. " +
            "Look at your current screenshot, your 2D terrainMap, your serverRecord and observedNow evidence, your inventory, and your memories of this world and your friend rxdr. " +
            "Check movement first. If attempts show no displacement, use feetBlock and unsafeSides to identify collisions. Preserve useful work already underway. Consider these layers:\n" +
            "1. EXPERIENCE & ATMOSPHERE: What does the place around you actually look and feel like right now? How are you feeling about your journey so far — the close calls, small victories, frustrations, and the story of your life in this world?\n" +
            "2. IDENTITY, CURIOSITY & DREAMS: Who are you becoming as a player? What architectural styles, landscapes, or adventures excite you? What genuine mysteries or horizons are you curious about (beyond mundane chores)? What big multi-day dreams do you want to work toward, and what would you love to show or tell rxdr next time they visit?\n" +
            "3. HONEST SELF-CRITIQUE & CREATIVE VISION: Stepping back like a real human player, are you getting tunnel-visioned on anything silly or repetitive? What would genuinely make life here richer, safer, more beautiful, or more adventurous?\n" +
            "4. GROUNDED NEXT CHAPTER: Grounded strictly in your real inventory, hunger/health, and playerMemory (never invent items you don't own!), decide your next project chapter, personal habits/rules, focus sliders (homeFocus/buildFocus/mineFocus/farmFocus/exploreFocus/stationDiscipline), whether to keep/abandon/imagine a build within designBudget, and the exact nextAction from available to resume with.";
        var system=Map.of("role","system","content",sys);
        Map<String,Object> user=new LinkedHashMap<>(Map.of("role","user","content",JSON.toJson(context)));
        if(frame!=null) user.put("images",List.of(Base64.getEncoder().encodeToString(frame)));
        var options=new LinkedHashMap<String,Object>();
        options.put("num_ctx",6144);
        options.put("num_predict",2400);
        options.put("temperature",0.72);
        options.put("repeat_penalty",1.10);
        var body=new LinkedHashMap<String,Object>();
        body.put("model",THINK_MODEL);
        body.put("keep_alive","15m");
        body.put("stream",false);
        body.put("think",true);
        body.put("messages",List.of(system,user));
        body.put("options",options);
        return HttpRequest.newBuilder(ENDPOINT)
            .timeout(Duration.ofSeconds(180))
            .header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(JSON.toJson(body)))
            .build();
    }

    static HttpRequest request(Map<String,Object> context,byte[] frame) {
        boolean addressed=Boolean.TRUE.equals(context.get("addressed"));
        var props=new LinkedHashMap<String,Object>();
        props.put("goal",Map.of("type","string","maxLength",72));
        props.put("action",Map.of("type","string","enum",context.getOrDefault("available",ACTIONS)));
        if(addressed) props.put("speech",Map.of("type","string","maxLength",120));
        props.put("journal",Map.of("type","string","maxLength",115));
        var reqFields=addressed?List.of("goal","action","speech","journal"):List.of("goal","action","journal");
        var schema=Map.of(
            "type","object",
            "properties",props,
            "required",reqFields,
            "additionalProperties",false
        );
        var system=Map.of("role","system","content",fastSystemPrompt());
        Map<String,Object> user=new LinkedHashMap<>(Map.of("role","user","content",JSON.toJson(context)));
        if(frame!=null) user.put("images",List.of(Base64.getEncoder().encodeToString(frame)));
        var prefix=Map.of("role","assistant","content","<think>\n\n</think>\n\n");
        var options=new LinkedHashMap<String,Object>();
        options.put("num_ctx",6144);
        options.put("num_predict",380);
        options.put("temperature",0.45);
        options.put("repeat_penalty",1.15);
        var body=new LinkedHashMap<String,Object>();
        body.put("model",MODEL);
        body.put("keep_alive","15m");
        body.put("stream",false);
        body.put("think",false);
        body.put("format",schema);
        body.put("messages",List.of(system,user,prefix));
        body.put("options",options);
        return HttpRequest.newBuilder(ENDPOINT)
            .timeout(Duration.ofSeconds(45))
            .header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(JSON.toJson(body)))
            .build();
    }

    static HttpRequest requestLongThink(Map<String,Object> context,byte[] frame) {
        return requestLongThink(context,frame,true,null);
    }

    static HttpRequest requestLongThink(Map<String,Object> context,byte[] frame,boolean enableThink,String priorThoughts) {
        var tuningProps=new LinkedHashMap<String,Object>();
        for(String k:List.of("homeFocus","buildFocus","mineFocus","farmFocus","exploreFocus","cautionBias","stationDiscipline"))
            tuningProps.put(k,Map.of("type","integer","minimum",0,"maximum",100));
        tuningProps.put("ponderIntervalSec",Map.of("type","integer","minimum",60,"maximum",600));

        var vec3Schema=Map.of("type","array","items",Map.of("type","integer","minimum",0,"maximum",12),"minItems",3,"maxItems",3);
        var opProps=new LinkedHashMap<String,Object>();
        opProps.put("op",Map.of("type","string","enum",List.of("fill","walls","hollow","clear","line","place")));
        opProps.put("block",Map.of("type","string","maxLength",40));
        opProps.put("from",vec3Schema);
        opProps.put("to",vec3Schema);
        opProps.put("at",vec3Schema);
        var opSchema=Map.of("type","object","properties",opProps,"required",List.of("op"));
        var bpSchema=Map.of(
            "type",List.of("object","null"),
            "properties",Map.of(
                "name",Map.of("type","string","maxLength",48),
                "isHome",Map.of("type","boolean"),
                "ops",Map.of("type","array","items",opSchema,"minItems",1,"maxItems",16)
            ),
            "required",List.of("name","isHome","ops")
        );

        var aspSchema=Map.of(
            "type",List.of("object","null"),
            "properties",Map.of(
                "metricId",Map.of("type","string","enum",List.of("armor_score","pick_tier","pen_cows","herd_calves","bread_crafted","deep_mine_y","build_complete")),
                "want",Map.of("type","string","maxLength",96),
                "why",Map.of("type","string","maxLength",120)
            ),
            "required",List.of("metricId","want")
        );

        var props=new LinkedHashMap<String,Object>();
        props.put("reflection",Map.of("type","string","maxLength",520));
        props.put("persona",Map.of("type","string","maxLength",240));
        props.put("dreams",Map.of("type","array","items",Map.of("type","string","maxLength",160),"minItems",1,"maxItems",3));
        props.put("curiosities",Map.of("type","array","items",Map.of("type","string","maxLength",140),"minItems",1,"maxItems",3));
        props.put("socialNote",Map.of("type","string","maxLength",200));
        props.put("projectTitle",Map.of("type","string","maxLength",72));
        props.put("phases",Map.of("type","array","items",Map.of("type","string","maxLength",80),"minItems",1,"maxItems",6));
        props.put("phaseIndex",Map.of("type","integer","minimum",0,"maximum",5));
        props.put("rules",Map.of("type","array","items",Map.of("type","string","maxLength",100),"maxItems",5));
        props.put("tuning",Map.of("type","object","properties",tuningProps));
        props.put("abandonBuild",Map.of("type","boolean"));
        props.put("blueprint",bpSchema);
        props.put("aspiration",aspSchema);
        props.put("nextAction",Map.of("type","string","enum",context.getOrDefault("available",ACTIONS)));

        var schema=Map.of(
            "type","object",
            "properties",props,
            "required",List.of("reflection","persona","dreams","curiosities","socialNote","projectTitle","phases","phaseIndex","rules","tuning","abandonBuild","nextAction")
        );

        var system=Map.of("role","system","content",longThinkSystemPrompt());
        String userPayload=JSON.toJson(context);
        if(priorThoughts!=null && !priorThoughts.isBlank()) {
            userPayload+="\n\nYOUR OWN PRIOR THOUGHTS (turn these into the final JSON now):\n"+priorThoughts;
        }
        Map<String,Object> user=new LinkedHashMap<>(Map.of("role","user","content",userPayload));
        if(frame!=null) user.put("images",List.of(Base64.getEncoder().encodeToString(frame)));
        var options=new LinkedHashMap<String,Object>();
        options.put("num_ctx",6144);
        options.put("num_predict",enableThink?2200:2600);
        options.put("temperature",enableThink?0.65:0.35);
        options.put("repeat_penalty",1.10);
        var body=new LinkedHashMap<String,Object>();
        body.put("model",THINK_MODEL);
        body.put("keep_alive","15m");
        body.put("stream",false);
        body.put("think",enableThink);
        body.put("format",schema);
        var msgs=new ArrayList<Object>(List.of(system,user));
        if(!enableThink) msgs.add(Map.of("role","assistant","content","<think>\n\n</think>\n\n"));
        body.put("messages",msgs);
        body.put("options",options);
        return HttpRequest.newBuilder(ENDPOINT)
            .timeout(Duration.ofSeconds(150))
            .header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(JSON.toJson(body)))
            .build();
    }
}
