package companion;

import java.util.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.*;
import net.minecraft.block.*;
import net.minecraft.registry.tag.BlockTags;

/** Short searches over loaded ground. Never dig, place, swim or jump a gap. */
final class Walk {
    private record Step(BlockPos pos, BlockPos first, int cost) {}
    static boolean safe(ClientWorld w, BlockPos p) {
        if (!w.isChunkLoaded(p) || !w.getWorldBorder().contains(p)) return false;
        for(int i=-1;i<=1;i++) {
            var q=p.up(i);
            var b=w.getBlockState(q);
            if (!b.getFluidState().isEmpty() || b.isIn(BlockTags.FIRE) ||
                b.isOf(Blocks.MAGMA_BLOCK) || b.isOf(Blocks.CACTUS) ||
                b.isOf(Blocks.POWDER_SNOW) || b.isOf(Blocks.SWEET_BERRY_BUSH) ||
                b.isIn(BlockTags.CAMPFIRES) || b.isOf(Blocks.WITHER_ROSE)) return false;
            if(i<0 ? !b.isSideSolidFullSquare(w,q,Direction.UP) : !b.getCollisionShape(w,q).isEmpty()) return false;
        }
        return true;
    }
    static BlockPos step(ClientWorld w,BlockPos start,Vec3d goal) {
        var frontier=new ArrayDeque<Step>();
        var seen=new HashSet<BlockPos>();
        frontier.add(new Step(start,null,0));
        seen.add(start);
        double best=Vec3d.ofBottomCenter(start).distanceTo(goal);
        BlockPos result=null;
        while(!frontier.isEmpty() && seen.size()<180) {
            Step s=frontier.remove();
            double score=Vec3d.ofBottomCenter(s.pos).distanceTo(goal)+s.cost*.12;
            if(s.first!=null && score<best) { best=score; result=s.first; }
            if(score<1 || s.cost>=10) continue;
            for(Direction dir:Direction.Type.HORIZONTAL) {
                var q=s.pos.offset(dir);
                for(int dy:new int[]{0,1,-1}) {
                    var next=q.up(dy);
                    if(seen.contains(next)) break;
                    if(!safe(w,next)) continue;
                    if(dy>0 && !w.isAir(s.pos.up(2)) || dy<0 && !w.isAir(q.up())) continue;
                    seen.add(next);
                    frontier.add(new Step(next,s.first==null?next:s.first,s.cost+1));
                    break;
                }
            }
        }
        return result;
    }
    static void face(MinecraftClient c, Vec3d point) {
        var p=c.player;
        var delta=point.subtract(p.getEyePos());
        float yaw=(float)Math.toDegrees(Math.atan2(-delta.x,delta.z));
        float pitch=(float)-Math.toDegrees(Math.atan2(delta.y,delta.horizontalLength()));
        p.setYaw(MathHelper.stepUnwrappedAngleTowards(p.getYaw(),yaw,24));
        p.setPitch(MathHelper.stepTowards(p.getPitch(),pitch,18));
    }
    static void release(MinecraftClient c) {
        c.options.forwardKey.setPressed(false);
        c.options.jumpKey.setPressed(false);
        c.options.sneakKey.setPressed(false);
        c.options.useKey.setPressed(false);
    }
}
