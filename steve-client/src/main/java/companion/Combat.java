package companion;

import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.ai.RangedAttackMob;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectCategory;
import net.minecraft.entity.mob.CreeperEntity;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.item.*;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Vec3d;

/**
 * Deterministic tactical reflexes for melee, ranged/modded hostiles, shield blocking,
 * weapon selection, and modded-safe food selection.
 */
final class Combat {
    record ThreatAssessment(HostileEntity threat,boolean ranged,boolean projectileIncoming,
                            boolean creeperDanger,boolean hasShield,int weaponSlot,int foodSlot) {
        boolean danger() { return threat!=null || projectileIncoming; }
        boolean shouldEvade(float health) {
            return creeperDanger || health<9.0f || (ranged && !hasShield && health<14.0f);
        }
    }

    static boolean isRanged(HostileEntity h) {
        return h instanceof RangedAttackMob || h.getMainHandStack().getItem() instanceof RangedWeaponItem;
    }

    /** Evaluates melee/ranged hostiles up to 16m, incoming projectiles, best weapon, and safe food. */
    static ThreatAssessment assess(MinecraftClient c,boolean recentlyHurt) {
        var p=c.player;
        HostileEntity bestThreat=null;
        double bestScore=Double.POSITIVE_INFINITY;
        boolean ranged=false;
        boolean projectile=false;

        double meleeRadius=recentlyHurt?14.0:8.5;
        double rangedRadius=16.0;

        for(var e:c.world.getEntities()) {
            if(!e.isAlive() || e==p || e.isInvisibleTo(p)) continue;
            double dist=p.distanceTo(e);
            if(e instanceof ProjectileEntity proj && dist<10.0) {
                var vel=proj.getVelocity();
                if(vel.lengthSquared()>0.04) {
                    var toPlayer=p.getEyePos().subtract(proj.getPos()).normalize();
                    if(vel.normalize().dotProduct(toPlayer)>0.72) projectile=true;
                }
                continue;
            }
            if(!(e instanceof HostileEntity h) || dist>rangedRadius) continue;
            if(!p.canSee(h)) continue;
            boolean isMobRanged=isRanged(h);
            if(!isMobRanged && dist>meleeRadius) continue;
            // Prioritize creepers and close threats.
            double score=dist-(h instanceof CreeperEntity?3.0:0.0)-(isMobRanged?1.5:0.0);
            if(score<bestScore) {
                bestScore=score;
                bestThreat=h;
                ranged=isMobRanged;
            }
        }

        boolean creeperDanger=bestThreat instanceof CreeperEntity && p.distanceTo(bestThreat)<7.5;
        boolean hasShield=p.getOffHandStack().isOf(Items.SHIELD) || findItem(p,Items.SHIELD)>=0;
        int weaponSlot=findBestWeapon(p);
        int foodSlot=findSafeFood(p);
        return new ThreatAssessment(bestThreat,ranged,projectile,creeperDanger,hasShield,weaponSlot,foodSlot);
    }

    static int findItem(PlayerEntity p,Item item) {
        for(int i=0;i<9;i++) if(p.getInventory().getStack(i).isOf(item)) return i;
        return -1;
    }

    /** Picks the highest attack-damage hotbar item (works with vanilla & modded RPG weapons). */
    static int findBestWeapon(PlayerEntity p) {
        int best=-1;
        double bestDmg=1.5; // beat bare fist
        for(int i=0;i<9;i++) {
            var stack=p.getInventory().getStack(i);
            if(stack.isEmpty()) continue;
            double dmg=attackDamage(stack);
            // Slightly prefer swords over tools of equal damage for faster attack speed.
            if(stack.getItem() instanceof SwordItem) dmg+=0.5;
            if(dmg>bestDmg) {
                bestDmg=dmg;
                best=i;
            }
        }
        return best;
    }

    static double attackDamage(ItemStack stack) {
        double dmg=1.0;
        var mods=stack.get(DataComponentTypes.ATTRIBUTE_MODIFIERS);
        if(mods!=null) {
            for(var entry:mods.modifiers()) {
                if(entry.slot().matches(EquipmentSlot.MAINHAND) &&
                   entry.attribute().equals(EntityAttributes.GENERIC_ATTACK_DAMAGE)) {
                    dmg+=entry.modifier().value();
                }
            }
        }
        if(dmg<=1.0 && stack.getItem() instanceof ToolItem tool) {
            dmg=1.0+tool.getMaterial().getAttackDamage();
        }
        return dmg;
    }

    /** Picks the highest-nutrition hotbar food without harmful status effects (supports modded buff foods). */
    static int findSafeFood(PlayerEntity p) {
        int best=-1;
        float bestScore=-1f;
        for(int i=0;i<9;i++) {
            var stack=p.getInventory().getStack(i);
            var food=stack.get(DataComponentTypes.FOOD);
            if(food==null || food.nutrition()<=0) continue;
            boolean harmful=false;
            for(var eff:food.effects()) {
                if(eff.effect().getEffectType().value().getCategory()==StatusEffectCategory.HARMFUL) {
                    harmful=true;
                    break;
                }
            }
            if(harmful) continue;
            float score=food.nutrition()+food.saturation()*0.5f;
            if(score>bestScore) {
                bestScore=score;
                best=i;
            }
        }
        return best;
    }

    /** Executes one combat tick: shield against projectiles/ranged bursts, or close and strike melee. */
    static void engage(MinecraftClient c,ThreatAssessment t,Walk.Navigator nav,int ticks) {
        var p=c.player;
        if(t.projectileIncoming && t.hasShield) {
            raiseShield(c,t.threat);
            return;
        }
        var target=t.threat;
        if(target==null || !target.isAlive()) return;
        double dist=p.distanceTo(target);
        Walk.face(c,target.getEyePos());

        if(t.weaponSlot>=0) p.getInventory().selectedSlot=t.weaponSlot;

        // If facing a ranged attacker at distance with a shield, pulse shield between advances.
        if(t.ranged && dist>3.5 && t.hasShield && (ticks%30)<14) {
            raiseShield(c,target);
            return;
        }

        if(dist<3.1) {
            if((c.targetedEntity==target || dist<2.4) && p.getAttackCooldownProgress(0)>=0.95f) {
                c.interactionManager.attackEntity(p,target);
                p.swingHand(Hand.MAIN_HAND);
            }
            return;
        }

        // Close distance via A* navigator.
        if(!nav.active() || ticks%12==0) {
            nav.plan(c.world,p.getBlockPos(),pos->pos.getSquaredDistance(target.getBlockPos())<=4,target.getBlockPos(),260,18);
        }
        nav.follow(c,true);
    }

    static void raiseShield(MinecraftClient c,Entity lookAt) {
        var p=c.player;
        if(lookAt!=null) Walk.face(c,lookAt.getEyePos());
        if(!p.getOffHandStack().isOf(Items.SHIELD)) {
            int slot=findItem(p,Items.SHIELD);
            if(slot>=0) p.getInventory().selectedSlot=slot;
        }
        c.options.useKey.setPressed(true);
    }

    static Vec3d fleeGoal(PlayerEntity p,Entity threat) {
        var away=p.getPos().subtract(threat.getPos());
        double len=Math.hypot(away.x,away.z);
        if(len<0.01) return p.getPos().add(10,0,0);
        return p.getPos().add(away.x/len*12.0,0,away.z/len*12.0);
    }
}
