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

/** Optional loopback model with self-authored persistent goal memory and grounded affordance enum. */
final class Mind {
    static final Gson JSON=new Gson();
    static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    static final String MODEL=System.getProperty("steve.model","qwen3-vl:4b");
    static final boolean VISION=Boolean.getBoolean("steve.vision");
    static final URI ENDPOINT=loopbackEndpoint(System.getProperty("steve.ollama","http://127.0.0.1:11434"));
    static volatile byte[] gameFrame;
    static final List<String> ACTIONS=List.of(
        "continue","gather","mine","craft","place","smelt","farm","breed","hunt","store","interact","move","shelter","levelup","rest","visit","inspect","invite"
    );
    private static final Pattern THINK_BLOCK=Pattern.compile("(?s)<think>.*?</think>");
    private static final String SYSTEM_PROMPT="""
        You are Steve, an autonomous Minecraft player surviving and thriving on Hard difficulty (with RPG class skill trees when modded). rxdr is your friend.

        PRINCIPLES:
        1. Ground strictly in the JSON observation. NEVER invent items, ores, mobs, or stations not shown.
        2. Pick ONE exact string from "available" for "action". These are attempts, not guaranteed results.
        Use strategy.effects and inv as evidence. Never claim imaginary loot. Recover lost capability, then resume your project. Consider strategy.opportunity when relevant. Prefer continue while the current step is useful.
        3. Maintain a concise self-authored "goal" (<=64 chars) across steps so multi-step plans cohere (update it when achieved or when goal.stale is true).
        4. Progress naturally by tier, home & sustainability:
           - Upgrade tools, weapons, shield, and armor through tiers (wood -> stone -> iron -> diamond / modded class gear). NEVER try to mine stone/ore without a pickaxe; craft a pickaxe first!
           - Build and KEEP using one lasting home base (shelter, crafting_table, furnace, bed, chests, nearby crop farm & livestock). Take satisfaction in using your home & stations at night or when hurt; when daytime mood.boredom rises, head out purposefully to gather, mine, farm, and bring upgrades back home.
           - Mine deeper underground ("mine:descend" & "mine:branch" with torches & food) to find iron (Y~16) and diamonds (Y~-54); use "mine:vein" on spotted ores and "mine:surface" when stocked or low on supplies.
           - Build sustainable food: till near water ("farm:till"), gather/plant/harvest crops, and breed livestock ("breed:<animal>"). Smelt raw ores & meat, store overflow in chests, and spend skillPoints with "levelup".
        5. Respect Hard-mode danger, low light, hunger, and nightfall (sleep via "interact:bed"). Note: "rest" NEVER restores hunger (only hunting, harvesting/farming, crafting, or smelting food does!). On "loopAlert" (including MACRO_CABIN_FEVER / MACRO_CYCLE / MACRO_STAGNATION) or "goal.stale", diagnose from "trace" and pick a genuinely different strategy.

        OUTPUT JSON:
        - "goal": your current short multi-step objective (<=64 chars).
        - "action": exact string from "available".
        - "journal": one concrete first-person sentence (<=110 chars), never repeating "avoidRepeating".
        - Include "speech" (<=120 chars reply to rxdr) ONLY when requested by the schema.
        """;

    record Idea(String rawAction,String action,String target,String goal,String speech,String journal) {}
    private record RawIdea(String goal,String action,String speech,String journal) {}

    static URI loopbackEndpoint(String base) {
        URI uri=URI.create(base.endsWith("/")?base+"api/chat":base+"/api/chat");
        String host=uri.getHost();
        if(!"127.0.0.1".equals(host) && !"localhost".equalsIgnoreCase(host))
            return URI.create("http://127.0.0.1:11434/api/chat");
        return uri;
    }

    static String clean(String value) {
        String s=Objects.toString(value,"")
            .replace('\u2018','\'').replace('\u2019','\'')
            .replace('\u201C','"').replace('\u201D','"')
            .replace('\u2014','-').replace('\u2013','-')
            .replaceAll("[\\p{Cntrl}§]"," ").replaceAll("\\s+"," ").strip();
        return s.startsWith("/") || s.length()>150?"":s;
    }

    static boolean similar(String a,String b) {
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
        return union>0 && (double)inter/union>=0.65;
    }

    private static String normalize(String s) {
        return clean(s).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]"," ").replaceAll("\\s+"," ").strip();
    }

    static Idea parse(String rawText) {
        String json=THINK_BLOCK.matcher(Objects.toString(rawText,"")).replaceAll("").strip();
        int start=json.indexOf('{'), end=json.lastIndexOf('}');
        if(start>=0 && end>start) json=json.substring(start,end+1);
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
        return new Idea(full,verb,tgt,goal,clean(raw.speech),clean(raw.journal));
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
                System.out.println("Steve "+MODEL+" action="+idea.rawAction()+" goal=["+idea.goal()+"] ms="+ms);
                return idea;
            });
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
        var system=Map.of("role","system","content",SYSTEM_PROMPT);
        Map<String,Object> user=new LinkedHashMap<>(Map.of("role","user","content",JSON.toJson(context)));
        if(frame!=null) user.put("images",List.of(Base64.getEncoder().encodeToString(frame)));
        var prefix=Map.of("role","assistant","content","<think>\n\n</think>\n\n");
        var options=new LinkedHashMap<String,Object>();
        options.put("num_ctx",3072);
        options.put("num_predict",380);
        options.put("temperature",0.35);
        options.put("repeat_penalty",1.15);
        var body=new LinkedHashMap<String,Object>();
        body.put("model",MODEL);
        body.put("stream",false);
        body.put("think",false);
        body.put("format",schema);
        body.put("messages",List.of(system,user,prefix));
        body.put("options",options);
        return HttpRequest.newBuilder(ENDPOINT)
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(JSON.toJson(body)))
            .build();
    }
}
