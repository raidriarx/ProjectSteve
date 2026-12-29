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
        book=null;
    }
    private static ExperienceBook.Point point(MinecraftClient c,BlockPos pos) {
        return new ExperienceBook.Point(c.world.getRegistryKey().getValue().toString(),pos.getX(),pos.getY(),pos.getZ());
    }
    private static long day(MinecraftClient c) {return c.world.getTimeOfDay()/24000L;}
    private boolean ready(MinecraftClient c){return book!=null && c!=null && c.player!=null && c.world!=null;}
    void onDeath(MinecraftClient c) {
        if(!ready(c)) return;
        book.death(point(c,c.player.getBlockPos()),day(c));
        book.save(file);
    }
    void onSocial(MinecraftClient c,String event) {
        if(ready(c)) book.social("rxdr",event,day(c));
    }
    void onOutcome(MinecraftClient c,String key,boolean success) {
        if(ready(c)) book.result(point(c,c.player.getBlockPos()),key,success,day(c));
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
    private void see(SkillContext ctx,String type,BlockPos pos) {
        if(pos==null || !ctx.c.world.isChunkLoaded(pos)) return;
        if(!matches(type,ctx.c.world.getBlockState(pos))) return;
        Map<String,Integer> stock=null;
        if(type.equals("chest")) {
            var snap=ctx.chestCache.get(pos);
            if(snap!=null && snapshots.put(pos,snap)!=snap) stock=snap;
        }
        book.see(type,point(ctx.c,pos),day(ctx.c),stock);
    }
    private void survey(SkillContext ctx,ExperienceBook.Point here) {
        var c=ctx.c;
        if(!dimension.equals(here.dimension())) {
            dimension=here.dimension();
            snapshots.clear();
        }
        // Only invalidate a memory when the block is observable. Unloaded chunks are unknown.
        for(var l:book.nearby(here)) {
            var p=l.at();
            if(here.distance(p)>48*48) continue;
            var pos=new BlockPos(p.x(),p.y(),p.z());
            if(!c.world.isChunkLoaded(pos)) continue;
            if(l.type().equals("home")) {
                if(here.distance(p)<=12*12 && !ArchitectSkill.verifyShelterIntegrity(c.world,pos)) book.places.remove(l);
            } else if(!matches(l.type(),c.world.getBlockState(pos))) book.places.remove(l);
        }
        see(ctx,"table",ctx.table);
        see(ctx,"furnace",ctx.furnace);
        see(ctx,"chest",ctx.chest);
        see(ctx,"bed",ctx.bed);
        see(ctx,"farm",ctx.farm);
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
    private static void materials(MinecraftClient c,Map<String,Object> context,ProjectAdvisor advisor,List<String> allowed) {
        if(!(context.get("mindset") instanceof Map<?,?> m) || !(m.get("activeBuild") instanceof Map<?,?> build) ||
           !(build.get("missingMaterials") instanceof Map<?,?> missing)) return;
        int checked=0;
        for(var e:missing.entrySet()) {
            if(!(e.getValue() instanceof Number n) || n.intValue()<=0) continue;
            String need=e.getKey().toString();
            String next=null;
            if(!allowed.contains("craft:"+need) && checked++<2) {
                var item=RecipeEngine.resolveItem(c,need);
                if(item!=null && id(item).equals(need)) {
                    var sub=RecipeEngine.findNextCraftStep(c,item);
                    if(sub!=null) next="craft:"+id(sub.output());
                }
            }
            advisor.material(need,n.intValue(),next);
        }
    }
    private static void equipment(MinecraftClient c,List<String> allowed,ProjectAdvisor advisor,int tier) {
        for(String action:allowed) {
            if(!action.startsWith("craft:")) continue;
            var item=RecipeEngine.resolveItem(c,action.substring(6));
            if(item==null) continue;
            var stack=item.getDefaultStack();
            advisor.gear(action,item instanceof PickaxeItem?RecipeEngine.harvestTier(stack):0,
                item instanceof ArmorItem armor?armor.getProtection():0,RecipeEngine.isDominatedEquipment(c.player,stack));
        }
        // Only reserve iron if the current pack actually uses it in this upgrade.
        if(tier>=3) return;
        int iron=c.player.getInventory().count(Items.IRON_INGOT);
        if(iron==0 && !allowed.contains("smelt:raw_iron")) return;
        for(var entry:c.world.getRecipeManager().listAllOfType(net.minecraft.recipe.RecipeType.CRAFTING)) {
            var recipe=entry.value();
            if(!recipe.getResult(c.world.getRegistryManager()).isOf(Items.IRON_PICKAXE)) continue;
            int cost=(int)recipe.getIngredients().stream().filter(i->i.test(Items.IRON_INGOT.getDefaultStack())).count();
            if(cost==0) continue;
            advisor.reserve("iron_ingot",iron,cost,"iron_pickaxe");
            if(iron<cost) advisor.offer("smelt:raw_iron",88,"prepare harvest upgrade");
            else if(!allowed.contains("craft:iron_pickaxe")) {
                var next=RecipeEngine.findNextCraftStep(c,Items.IRON_PICKAXE);
                if(next!=null) advisor.offer("craft:"+id(next.output()),89,"prepare harvest upgrade");
            }
            break;
        }
    }
    void enrich(MinecraftClient c,Map<String,Object> context,List<String> allowed,Brain b,SkillRunner skills,Mindset mindset) {
        if(!ready(c) || skills==null || !(context.get("self") instanceof Map<?,?> self)) return;
        var here=point(c,c.player.getBlockPos());
        survey(skills.ctx,here);
        if(mindset!=null) book.track(mindset.projectTitle,mindset.currentPhase(),day(c));
        boolean near=c.world.getPlayers().stream().anyMatch(p->p.getGameProfile().getName().equalsIgnoreCase("rxdr")
            && c.player.squaredDistanceTo(p)<144 && c.player.canSee(p));
        if(near && !together) onSocial(c,"visit");
        if(near && b.tagging && !playing) onSocial(c,"game");
        together=near;
        playing=near && b.tagging;
        var s=new ProjectAdvisor.Situation(here,day(c),number(self,"hp",20),number(self,"food",20),
            number(self,"edible",0),number(self,"pickTier",0),number(self,"armor",0),
            Boolean.TRUE.equals(self.get("shield")),Set.of("sunset","night").contains(String.valueOf(self.get("phase"))),
            b.boredom,b.social,b.seconds<b.quietUntil,Boolean.TRUE.equals(context.get("addressed")));
        var advisor=new ProjectAdvisor(book,s,allowed);
        materials(c,context,advisor,allowed);
        equipment(c,allowed,advisor,s.tier());
        var report=advisor.plan("rxdr",context.containsKey("terrainMap"));
        context.put("playerMemory",report);
        if(b.seconds-lastSave>=30) {
            book.save(file);
            lastSave=b.seconds;
            System.out.println("Steve memory "+report);
        }
    }
}
