package companion;

import net.minecraft.block.Blocks;
import net.minecraft.block.ComposterBlock;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.RaycastContext;

/** Recycle spare seed at our own field. A level increase alone is not a meal or a successful pickup. */
final class CompostSkill implements Skill {
    private BlockPos bin;
    private int started, initialMeal, sentAt, beforeSeed=-1, beforeLevel, retries;
    private boolean collecting;
    public String id(){ return "farm"; }
    public String project(){ return "Compost surplus wheat seeds for bone meal"; }
    public boolean worldModifying(){ return true; }

    static String key(SkillContext ctx){
        return "composter."+ctx.c.world.getRegistryKey().getValue();
    }
    private static BlockPos known(SkillContext ctx){
        return SkillContext.parsePos(ctx.b.memory.getProperty(key(ctx)));
    }
    static String next(SkillContext ctx){
        if(!ctx.allowWorldModify || ctx.count(Items.BONE_MEAL)>0 || ctx.count(Items.BONE)>0 ||
           ctx.count(Items.WHEAT)>=3 || ctx.c.player.getInventory().getEmptySlot()<0) return "";
        BlockPos field=ctx.mainFarmTarget();
        if(field==null || ctx.c.player.getBlockPos().getSquaredDistance(field)>12*12) return "";
        BlockPos pos=known(ctx);
        if(pos!=null){
            if(!ctx.c.world.isChunkLoaded(pos)) return "";
            var state=ctx.c.world.getBlockState(pos);
            if(state.isOf(Blocks.COMPOSTER)){
                if(pos.getSquaredDistance(field)>20*20) return "";
                return PastureRules.canCompost(ctx.count(Items.WHEAT_SEEDS),state.get(ComposterBlock.LEVEL))?"farm:compost":"";
            }
        }
        if(!PastureRules.canCompost(ctx.count(Items.WHEAT_SEEDS),-1)) return "";
        if(ctx.count(Items.COMPOSTER)>0) return "place:composter";
        var plan=RecipeEngine.findNextCraftStep(ctx.c,Items.COMPOSTER);
        if(plan==null) return "";
        if(!plan.fits2x2() && !ctx.hasLocalWorkbench())
            return ctx.count(Items.CRAFTING_TABLE)>0?"place:crafting_table":"";
        var id=Registries.ITEM.getId(plan.output());
        return "craft:"+(id.getNamespace().equals("minecraft")?id.getPath():id.toString());
    }
    public boolean canRun(SkillContext ctx){
        bin=known(ctx);
        return bin!=null && next(ctx).equals("farm:compost");
    }
    public void onStart(SkillContext ctx){
        started=ctx.ticks;
        initialMeal=ctx.count(Items.BONE_MEAL);
        ctx.nav.clear();
        ctx.intent(project(),"Saving seeds for the next planting.");
    }
    public boolean isSatisfied(SkillContext ctx){
        return collecting && ctx.count(Items.BONE_MEAL)>initialMeal;
    }
    public Status tick(SkillContext ctx){
        if(isSatisfied(ctx)) return Status.SUCCEEDED;
        var p=ctx.c.player;
        var w=ctx.c.world;
        var state=w.getBlockState(bin);
        if(!state.isOf(Blocks.COMPOSTER) || ctx.ticks-started>440 || !ctx.allowWorldModify)
            return Status.FAILED;
        int level=state.get(ComposterBlock.LEVEL);
        int seeds=ctx.count(Items.WHEAT_SEEDS);
        if(beforeSeed>=0){
            // Wait for inventory acknowledgement even on a failed random compost roll.
            if(beforeLevel==8 ? level==8 : seeds>=beforeSeed){
                return ctx.ticks-sentAt>40?Status.FAILED:Status.RUNNING;
            }
            collecting=beforeLevel==8;
            beforeSeed=-1;
        }
        var hit=bin.toCenterPos().add(0,0.45,0);
        var ray=w.raycast(new RaycastContext(p.getEyePos(),bin.toCenterPos().add(0,-0.48,0),
            RaycastContext.ShapeType.OUTLINE,RaycastContext.FluidHandling.NONE,p));
        if(collecting || p.getEyePos().distanceTo(hit)>3.6 || !ray.getBlockPos().equals(bin)){
            if(collecting && ctx.ticks-sentAt>65) return Status.FAILED;
            if(collecting && p.getPos().distanceTo(hit)<1.5) return Status.RUNNING;
            if(!ctx.nav.active()){
                if(++retries>6 || !ctx.nav.plan(w,p.getBlockPos(),
                    q->q.getSquaredDistance(bin)<=1 && !w.getBlockState(q.down()).isOf(Blocks.FARMLAND),bin,3000,48))
                    return Status.FAILED;
            }
            if(ctx.nav.follow(ctx.c,false)==Walk.Navigator.StepResult.STUCK) return Status.FAILED;
            return Status.RUNNING;
        }
        ctx.nav.clear();
        if(level==7 || ctx.ticks<ctx.waitUntil) return Status.RUNNING;
        if(!PastureRules.canCompost(seeds,level)) return Status.FAILED;
        if(level<7 && !ctx.selectMatching(s->s.isOf(Items.WHEAT_SEEDS))) return Status.FAILED;
        Walk.face(ctx.c,ray.getPos());
        beforeSeed=seeds;
        beforeLevel=level;
        sentAt=ctx.ticks;
        ctx.c.interactionManager.interactBlock(p,Hand.MAIN_HAND,ray);
        p.swingHand(Hand.MAIN_HAND);
        ctx.waitUntil=ctx.ticks+4;
        return Status.RUNNING;
    }
    public void onStop(SkillContext ctx){ ctx.nav.clear(); }
}
