package companion;

import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ai.RangedAttackMob;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectCategory;
import net.minecraft.entity.mob.CreeperEntity;
import net.minecraft.entity.mob.FlyingEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.item.*;
import net.minecraft.registry.Registries;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Vec3d;

/**
 * Hard-difficulty tactical combat reflexes:
 * - Multi-threat melee, ranged/modded mob, creeper fuse, and projectile awareness up to 16m
 * - Class-aware weapon selection (vanilla + modded RPG weapons) & auto armor/offhand shield equip
 * - Shield timing, strafing/spacing, jump-crits, BetterCombat, Spell Engine casting, and Combat Roll
 */
final class Combat {
    private record IgnoredMob(long untilTick,double dist,double y,String entityId) {}
    private static final java.util.Map<Integer,IgnoredMob> IGNORED_UNTIL=new java.util.HashMap<>();
    private static int trackedTargetId=-1;
    private static int unreachableTicks=0;
    private static int evadeStuckTicks=0;
    private static Vec3d lastEvadePos=null;

    record ThreatAssessment(
        LivingEntity threat, int hostileCount, boolean ranged, boolean projectileIncoming,
        boolean creeperDanger, boolean heavyHitter, boolean hasShield, boolean hasWeapon, int armorScore,
        int weaponSlot, int foodSlot, int edibleCount
    ) {
        boolean danger() { return threat!=null || projectileIncoming; }
        boolean shouldEvade(float health,float retreatHp) {
            return creeperDanger || health<=retreatHp ||
                !hasWeapon ||
                (heavyHitter && armorScore<8 && health<16.0f) ||
                (hostileCount>=2 && armorScore<6) ||
                (hostileCount>=3 && health<15.0f && armorScore<8) ||
                (ranged && !hasShield && health<14.0f);
        }
    }

    static boolean isRanged(LivingEntity h) {
        return h instanceof RangedAttackMob || h.getMainHandStack().getItem() instanceof RangedWeaponItem;
    }

    static boolean isAerial(LivingEntity h) {
        return h instanceof FlyingEntity;
    }

    /** Evaluates ALL Monsters (melee, ranged, flying phantoms/ghasts, slimes, modded bosses) up to 20m + projectiles. */
    static ThreatAssessment assess(MinecraftClient c,ClassBrain.Archetype arch,boolean recentlyHurt) {
        return assess(c,arch,recentlyHurt,false,null);
    }

    static ThreatAssessment assess(MinecraftClient c,ClassBrain.Archetype arch,boolean recentlyHurt,boolean hasKnownFurnace) {
        return assess(c,arch,recentlyHurt,hasKnownFurnace,null);
    }

    static ThreatAssessment assess(MinecraftClient c,ClassBrain.Archetype arch,boolean recentlyHurt,boolean hasKnownFurnace,ExperienceBook book) {
        var p=c.player;
        LivingEntity bestThreat=null;
        double bestScore=Double.POSITIVE_INFINITY;
        int hostileCount=0;
        boolean ranged=false;
        boolean projectile=false;
        boolean heavyHitter=false;

        long nowTick=c.world.getTime();
        long day=c.world.getTimeOfDay()/24000L;
        if(recentlyHurt && !IGNORED_UNTIL.isEmpty()) IGNORED_UNTIL.clear();
        if(IGNORED_UNTIL.size()>64) IGNORED_UNTIL.values().removeIf(m->nowTick>=m.untilTick());
        long tod=c.world.getTimeOfDay()%24000;
        boolean night=tod>=12500;
        double meleeRadius=recentlyHurt?15.0:(night?13.0:10.0);
        double rangedRadius=night?18.0:16.5;
        double aerialRadius=20.0;

        for(var e:c.world.getEntities()) {
            if(!e.isAlive() || e==p || e.isInvisibleTo(p)) continue;
            double dist=p.distanceTo(e);
            if(e instanceof ProjectileEntity proj && dist<11.0) {
                var vel=proj.getVelocity();
                if(vel.lengthSquared()>0.04) {
                    var toPlayer=p.getEyePos().subtract(proj.getPos()).normalize();
                    if(vel.normalize().dotProduct(toPlayer)>0.70) projectile=true;
                }
                continue;
            }
            if(!(e instanceof LivingEntity h) || !(e instanceof Monster)) continue;
            boolean aerial=isAerial(h);
            boolean isMobRanged=isRanged(h);
            String entityId=Registries.ENTITY_TYPE.getId(h.getType()).toString();
            boolean knownBreacher=book!=null && book.mobCanBreach(entityId);
            boolean knownHeavy=book!=null && book.mobHitsHard(entityId);
            double maxRad=(aerial?aerialRadius:(isMobRanged?rangedRadius:meleeRadius))+(knownBreacher?3.0:0.0);
            if(dist>maxRad) continue;
            // Ignore ground mobs proven unreachable behind barriers, EXCEPT auto-wake if they close >=2m, climb to our Y, or hurt us!
            IgnoredMob ignored=IGNORED_UNTIL.get(h.getId());
            if(!aerial && !knownBreacher && ignored!=null && nowTick<ignored.untilTick()) {
                if(ExperienceBook.shouldWakeFromIgnore(dist,h.getY(),ignored.dist(),ignored.y(),p.getY(),recentlyHurt)) {
                    IGNORED_UNTIL.remove(h.getId());
                    boolean breached=(ignored.dist()-dist>=2.0) || (ignored.y()<p.getY()-1.5 && h.getY()>=p.getY()-0.8);
                    if(breached && book!=null && book.noteMobTrait(entityId,true,0.0,day)) {
                        Journal.say("Memory","Noted: "+h.getType().getName().getString()+" got past barriers — won't assume fences stop it.");
                    }
                } else {
                    continue;
                }
            }
            if(!p.canSee(h)) continue;
            hostileCount++;
            if(knownHeavy) heavyHitter=true;
            double score=dist-(h instanceof CreeperEntity?3.5:0.0)-(isMobRanged?1.5:0.0)-(aerial && dist<12.0?2.5:0.0)-(knownHeavy?2.0:0.0);
            if(score<bestScore) {
                bestScore=score;
                bestThreat=h;
                ranged=isMobRanged;
            }
        }

        boolean creeperDanger=false;
        if(bestThreat instanceof CreeperEntity cr) {
            double cd=p.distanceTo(cr);
            creeperDanger=cd<7.5 || cr.isIgnited() || cr.getFuseSpeed()>0;
        }
        boolean hasShield=isShield(p.getOffHandStack()) || findShieldSlot(p)>=0;
        int weaponSlot=findBestWeapon(p,arch);
        boolean hasWeapon=weaponSlot>=0 && attackDamage(p.getInventory().getStack(weaponSlot))>=4.0;
        int armorScore=totalArmorScore(p);
        boolean dangerNow=bestThreat!=null || projectile;
        int readySlot=findSafeFood(c,false);
        boolean canCook=RecipeEngine.canCookNowOrAtKnownStation(c,hasKnownFurnace);
        boolean allowRaw=RecipePriorities.shouldAutoEatRaw(
            p.getHungerManager().getFoodLevel(),p.getHealth(),dangerNow,readySlot>=0,canCook);
        int foodSlot=readySlot>=0?readySlot:(allowRaw?findSafeFood(c,true):-1);
        int edibleCount=countSafeFood(c);
        return new ThreatAssessment(bestThreat,hostileCount,ranged,projectile,creeperDanger,heavyHitter,
            hasShield,hasWeapon,armorScore,weaponSlot,foodSlot,edibleCount);
    }

    static boolean isShield(ItemStack stack) {
        if(stack.isEmpty()) return false;
        if(stack.isOf(Items.SHIELD) || stack.getItem() instanceof ShieldItem) return true;
        return Registries.ITEM.getId(stack.getItem()).getPath().contains("shield");
    }

    static int findShieldSlot(PlayerEntity p) {
        for(int i=0;i<9;i++) if(isShield(p.getInventory().getStack(i))) return i;
        return -1;
    }

    static int totalArmorScore(PlayerEntity p) {
        int score=0;
        for(var stack:p.getInventory().armor) {
            if(stack.getItem() instanceof ArmorItem a) score+=a.getProtection()+(int)a.getToughness();
            else if(!stack.isEmpty()) score+=2;
        }
        return score;
    }

    /** Auto-equips armor upgrades and offhand shield when player inventory screen handler is active. */
    static boolean autoEquipGear(MinecraftClient c,ClassBrain.Archetype arch) {
        var p=c.player;
        if(p==null || c.currentScreen!=null || p.currentScreenHandler!=p.playerScreenHandler) return false;
        var h=p.playerScreenHandler;
        // 1. Equip shield into offhand (slot 45) if offhand is empty.
        if(p.getOffHandStack().isEmpty()) {
            for(int i=9;i<=44;i++) {
                if(isShield(h.getSlot(i).getStack())) {
                    c.interactionManager.clickSlot(h.syncId,i,0,SlotActionType.PICKUP,p);
                    c.interactionManager.clickSlot(h.syncId,45,0,SlotActionType.PICKUP,p);
                    if(!h.getCursorStack().isEmpty()) c.interactionManager.clickSlot(h.syncId,i,0,SlotActionType.PICKUP,p);
                    return true;
                }
            }
        }
        // 2. Equip strictly better armor pieces into slots 5(head),6(chest),7(legs),8(feet).
        for(int i=9;i<=44;i++) {
            var stack=h.getSlot(i).getStack();
            if(!(stack.getItem() instanceof ArmorItem armor)) continue;
            int armorSlot=switch(armor.getSlotType()) {
                case HEAD -> 5;
                case CHEST -> 6;
                case LEGS -> 7;
                case FEET -> 8;
                default -> -1;
            };
            if(armorSlot<0) continue;
            var equipped=h.getSlot(armorSlot).getStack();
            double curVal=armorValue(equipped,arch);
            double newVal=armorValue(stack,arch);
            if(newVal>curVal+0.2) {
                var intendedArmor=stack.getItem();
                c.interactionManager.clickSlot(h.syncId,i,0,SlotActionType.PICKUP,p);
                c.interactionManager.clickSlot(h.syncId,armorSlot,0,SlotActionType.PICKUP,p);
                if(!h.getCursorStack().isEmpty()) c.interactionManager.clickSlot(h.syncId,i,0,SlotActionType.PICKUP,p);
                var worn=h.getSlot(armorSlot).getStack();
                if(worn.isOf(intendedArmor)) Journal.say("Gear","Equipped "+worn.getName().getString()+".");
                return true;
            }
        }
        // 3. Keep best ready-to-eat safe food (or raw/starvation food ONLY during emergencies!) accessible on hotbar slot 8!
        boolean allowRawSwap=RecipePriorities.shouldAutoEatRaw(
            p.getHungerManager().getFoodLevel(),p.getHealth(),false,false,RecipeEngine.canCookNowOrAtKnownStation(c,true));
        if(findSafeFood(c,false)<0) {
            int bestFoodSlot=-1;
            float bestFoodScore=-1f;
            boolean starving=p.getHungerManager().getFoodLevel()<=5;
            for(int i=9;i<=35;i++) {
                var stack=h.getSlot(i).getStack();
                boolean ready=isReadySafeFood(c,stack);
                boolean rawOk=allowRawSwap && isSafeFood(stack);
                boolean emergOk=starving && stack.contains(DataComponentTypes.FOOD) &&
                    stack.get(DataComponentTypes.FOOD).nutrition()>0 && !stack.isOf(Items.SPIDER_EYE) && !stack.isOf(Items.PUFFERFISH);
                if(!ready && !rawOk && !emergOk) continue;
                var food=stack.get(DataComponentTypes.FOOD);
                float score=food.nutrition()+food.saturation()*0.5f+(ready?40f:(rawOk?15f:0f));
                if(score>bestFoodScore) { bestFoodScore=score; bestFoodSlot=i; }
            }
            if(bestFoodSlot>=9) {
                c.interactionManager.clickSlot(h.syncId,bestFoodSlot,8,SlotActionType.SWAP,p);
                return true;
            }
        }
        // 4. Keep best weapon accessible on hotbar slot 0 if a strictly better weapon is sitting in the backpack!
        int hotbarWep=findBestWeapon(p,arch);
        double hotbarWepScore=hotbarWep<0?1.5:weaponScore(p.getInventory().getStack(hotbarWep),arch);
        int bestBagWep=-1;
        double bestBagScore=hotbarWepScore+0.5;
        for(int i=9;i<=35;i++) {
            var stack=h.getSlot(i).getStack();
            double sc=weaponScore(stack,arch);
            if(sc>bestBagScore) { bestBagScore=sc; bestBagWep=i; }
        }
        if(bestBagWep>=9) {
            c.interactionManager.clickSlot(h.syncId,bestBagWep,0,SlotActionType.SWAP,p);
            return true;
        }
        return false;
    }

    private static double weaponScore(ItemStack stack,ClassBrain.Archetype arch) {
        if(stack.isEmpty()) return 0.0;
        double dmg=attackDamage(stack);
        if(dmg<=1.0) return 0.0;
        if(stack.getItem() instanceof SwordItem) dmg+=0.6;
        return ClassBrain.scoreEquipment(arch,Registries.ITEM.getId(stack.getItem()).toString(),dmg);
    }

    private static double armorValue(ItemStack stack,ClassBrain.Archetype arch) {
        if(stack.isEmpty()) return -1.0;
        double base=stack.getItem() instanceof ArmorItem a?(a.getProtection()+a.getToughness()*0.6):1.0;
        String id=Registries.ITEM.getId(stack.getItem()).toString();
        return ClassBrain.scoreEquipment(arch,id,base);
    }

    /** Picks the highest-scoring weapon on the hotbar (prefers class-affinity weapons + high attack damage). */
    static int findBestWeapon(PlayerEntity p,ClassBrain.Archetype arch) {
        int best=-1;
        double bestScore=1.5;
        for(int i=0;i<9;i++) {
            var stack=p.getInventory().getStack(i);
            if(stack.isEmpty()) continue;
            double dmg=attackDamage(stack);
            if(dmg<=1.0) continue;
            if(stack.getItem() instanceof SwordItem) dmg+=0.6;
            String id=Registries.ITEM.getId(stack.getItem()).toString();
            double score=ClassBrain.scoreEquipment(arch,id,dmg);
            if(score>bestScore) {
                bestScore=score;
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

    static boolean isSafeFood(ItemStack stack) {
        var food=stack.get(DataComponentTypes.FOOD);
        if(food==null || food.nutrition()<=0) return false;
        for(var eff:food.effects()) {
            if(eff.effect().getEffectType().value().getCategory()==StatusEffectCategory.HARMFUL) return false;
        }
        return true;
    }

    /** Safe food that does NOT cook into a higher-nutrition meal (cooked meats, bread, apples, berries, etc.). */
    static boolean isReadySafeFood(MinecraftClient c,ItemStack stack) {
        return isSafeFood(stack) && !RecipeEngine.cooksIntoBetterFood(c,stack);
    }

    /** Picks the highest-nutrition hotbar food, preferring ready/cooked meals and reserving raw cookable food strictly for emergencies. */
    static int findSafeFood(MinecraftClient c,boolean allowRawEmergency) {
        if(c==null || c.player==null) return -1;
        var p=c.player;
        int bestReady=-1;
        float bestReadyScore=-1f;
        int bestRaw=-1;
        float bestRawScore=-1f;
        for(int i=0;i<9;i++) {
            var stack=p.getInventory().getStack(i);
            if(!isSafeFood(stack)) continue;
            var food=stack.get(DataComponentTypes.FOOD);
            float score=food.nutrition()+food.saturation()*0.5f;
            if(isReadySafeFood(c,stack)) {
                if(score>bestReadyScore) { bestReadyScore=score; bestReady=i; }
            } else if(allowRawEmergency) {
                if(score>bestRawScore) { bestRawScore=score; bestRaw=i; }
            }
        }
        if(bestReady>=0) return bestReady;
        if(allowRawEmergency && bestRaw>=0) return bestRaw;
        if(p.getHungerManager().getFoodLevel()<=5) {
            for(int i=0;i<9;i++) {
                var stack=p.getInventory().getStack(i);
                var food=stack.get(DataComponentTypes.FOOD);
                if(food!=null && food.nutrition()>0 && !stack.isOf(Items.SPIDER_EYE) && !stack.isOf(Items.PUFFERFISH))
                    return i;
            }
        }
        return -1;
    }

    /** Picks the highest-nutrition hotbar food without harmful status effects (falls back to emergency food like rotten flesh ONLY when starving at food<=5!). */
    static int findSafeFood(PlayerEntity p) {
        int best=-1;
        float bestScore=-1f;
        for(int i=0;i<9;i++) {
            var stack=p.getInventory().getStack(i);
            if(!isSafeFood(stack)) continue;
            var food=stack.get(DataComponentTypes.FOOD);
            float score=food.nutrition()+food.saturation()*0.5f;
            if(score>bestScore) {
                bestScore=score;
                best=i;
            }
        }
        if(best<0 && p.getHungerManager().getFoodLevel()<=5) {
            for(int i=0;i<9;i++) {
                var stack=p.getInventory().getStack(i);
                var food=stack.get(DataComponentTypes.FOOD);
                if(food!=null && food.nutrition()>0 && !stack.isOf(Items.SPIDER_EYE) && !stack.isOf(Items.PUFFERFISH))
                    return i;
            }
        }
        return best;
    }

    /** Counts ready-to-eat safe food items (excluding raw cookable foods so cooking is prioritized over raw consumption). */
    static int countSafeFood(MinecraftClient c) {
        if(c==null || c.player==null) return 0;
        int total=0;
        for(var stack:c.player.getInventory().main) {
            if(isReadySafeFood(c,stack)) total+=stack.getCount();
        }
        return total;
    }

    static int countSafeFood(PlayerEntity p) {
        int total=0;
        for(var stack:p.getInventory().main) {
            if(isSafeFood(stack)) total+=stack.getCount();
        }
        return total;
    }

    /** Total ready-to-eat safe nutrition points carried in inventory (raw cookable foods tracked separately via rawFood!). */
    static int totalSafeNutrition(MinecraftClient c) {
        if(c==null || c.player==null) return 0;
        int total=0;
        for(var stack:c.player.getInventory().main) {
            if(!isReadySafeFood(c,stack)) continue;
            var food=stack.get(DataComponentTypes.FOOD);
            if(food!=null) total+=food.nutrition()*stack.getCount();
        }
        return total;
    }

    /** Total safe hunger points (per-stack nutrition * count) carried in inventory. */
    static int totalSafeNutrition(PlayerEntity p) {
        int total=0;
        for(var stack:p.getInventory().main) {
            if(!isSafeFood(stack)) continue;
            var food=stack.get(DataComponentTypes.FOOD);
            if(food!=null) total+=food.nutrition()*stack.getCount();
        }
        return total;
    }

    /** Executes one Hard-mode combat tick: parry, dodge-roll, spells, bow-draw shield timing, diagonal strafing, and strike. */
    static void engage(MinecraftClient c,ThreatAssessment t,Walk.Navigator nav,int ticks) {
        var p=c.player;
        if(t.projectileIncoming) {
            if(t.threat!=null) Walk.face(c,t.threat.getEyePos());
            // Pantheon Parry reflects skeleton arrows right back; otherwise raise shield or dodge-roll!
            if(ClassBrain.ModBridge.tryParry(c)) return;
            if(t.hasShield) { raiseShield(c,t.threat); return; }
            if(ClassBrain.ModBridge.tryDodgeRoll(c)) return;
        }
        var target=t.threat;
        if(target==null || !target.isAlive()) return;
        double dist=p.distanceTo(target);
        Walk.face(c,target.getEyePos());

        if(t.weaponSlot>=0) p.getInventory().selectedSlot=t.weaponSlot;

        // Cast Spell Engine defensive/offensive spells when available on modded pack.
        if(ClassBrain.ModBridge.tryCastCombatSpell(c,p.getHealth(),dist)) return;

        // Dodge roll away (or parry) if suddenly surrounded in melee.
        if(t.hostileCount>=2 && dist<3.0) {
            if(ClassBrain.ModBridge.tryParry(c)) return;
            if(ClassBrain.ModBridge.tryDodgeRoll(c)) return;
        }

        // Aerial swooping attackers (e.g. Phantoms, Ghasts): hold shield during dive, strike immediately when swooping into reach!
        if(isAerial(target)) {
            unreachableTicks=0;
            float cd=p.getAttackCooldownProgress(0);
            if(dist<3.8 && cd>=0.90f) {
                if(ClassBrain.ModBridge.hasBetterCombat()) {
                    c.options.attackKey.setPressed(true);
                } else {
                    c.interactionManager.attackEntity(p,target);
                    p.swingHand(Hand.MAIN_HAND);
                }
                return;
            }
            if(dist<6.0 && ClassBrain.ModBridge.tryParry(c)) return;
            if(t.hasShield && dist<10.5) {
                raiseShield(c,target);
                return;
            }
            // No shield: sidestep perpendicularly while watching the swoop so dives miss!
            if((ticks/14)%2==0) c.options.leftKey.setPressed(true);
            else c.options.rightKey.setPressed(true);
            return;
        }

        // Smart ranged/skeleton defense: react directly to bow/crossbow draw (target.isUsingItem()) + strafe while advancing!
        if(t.ranged && dist>3.3) {
            boolean aimingShot=target.isUsingItem() && dist<=16.0;
            if(aimingShot || (t.hasShield && (ticks%28)<10)) {
                if(t.hasShield) {
                    raiseShield(c,target);
                    c.options.forwardKey.setPressed(true);
                    if((ticks/14)%2==0) c.options.leftKey.setPressed(true);
                    else c.options.rightKey.setPressed(true);
                    return;
                }
                if(dist<=11.0 && ClassBrain.ModBridge.tryDodgeRoll(c)) return;
            }
        }

        // Melee spacing, strafing, parry timing, and attack cadence (compatible with BetterCombat & vanilla).
        if(dist<3.2) {
            unreachableTicks=0;
            // Subtle strafe to dodge zombie/spider lunges.
            if((ticks/16)%2==0) c.options.leftKey.setPressed(true);
            else c.options.rightKey.setPressed(true);
            if(dist<1.8) c.options.backKey.setPressed(true);

            // Parry or raise shield right after swinging while attack cooldown recovers!
            float cd=p.getAttackCooldownProgress(0);
            if(cd<0.50f && !t.ranged) {
                if(dist<2.9 && ClassBrain.ModBridge.tryParry(c)) return;
                if(t.hasShield && p.getHealth()<16.0f) {
                    raiseShield(c,target);
                    return;
                }
            }
            if(cd>=0.95f && (c.targetedEntity==target || dist<2.6)) {
                if(ClassBrain.ModBridge.hasBetterCombat()) {
                    c.options.attackKey.setPressed(true);
                } else {
                    c.interactionManager.attackEntity(p,target);
                    p.swingHand(Hand.MAIN_HAND);
                }
            }
            return;
        }

        // Close distance via A* navigator (with diagonal strafe vs ranged mobs so arrows miss while closing!).
        if(trackedTargetId!=target.getId()) { trackedTargetId=target.getId(); unreachableTicks=0; }
        boolean planned=true;
        if(!nav.active() || ticks%10==0) {
            planned=nav.plan(c.world,p.getBlockPos(),pos->pos.getSquaredDistance(target.getBlockPos())<=4,target.getBlockPos(),280,18);
        }
        var stepRes=nav.follow(c,true);
        if(t.ranged && dist>3.8 && dist<16.0) {
            if((ticks/12)%2==0) c.options.leftKey.setPressed(true);
            else c.options.rightKey.setPressed(true);
        }
        if(!planned || stepRes==Walk.Navigator.StepResult.STUCK || ++unreachableTicks>160) {
            if(!planned) unreachableTicks+=40;
            if(unreachableTicks>=120) {
                String eid=Registries.ENTITY_TYPE.getId(target.getType()).toString();
                IGNORED_UNTIL.put(target.getId(),new IgnoredMob(c.world.getTime()+400L,dist,target.getY(),eid));
                nav.clear();
                unreachableTicks=0;
            }
        }
    }

    static void raiseShield(MinecraftClient c,Entity lookAt) {
        var p=c.player;
        if(lookAt!=null) Walk.face(c,lookAt.getEyePos());
        if(!isShield(p.getOffHandStack())) {
            int slot=findShieldSlot(p);
            if(slot>=0) p.getInventory().selectedSlot=slot;
        }
        c.options.useKey.setPressed(true);
    }

    static Vec3d fleeGoal(PlayerEntity p,Entity threat,net.minecraft.util.math.BlockPos shelter) {
        var away=p.getPos().subtract(threat.getPos());
        double len=Math.hypot(away.x,away.z);
        double dx=len<0.01?1.0:away.x/len;
        double dz=len<0.01?0.0:away.z/len;
        // Bias retreat toward shelter/land at ANY distance (prevents fleeing deeper out into open ocean!).
        if(shelter!=null) {
            var toHome=Vec3d.ofBottomCenter(shelter).subtract(p.getPos());
            double hLen=Math.hypot(toHome.x,toHome.z);
            if(hLen>3.0) {
                double hx=toHome.x/hLen, hz=toHome.z/hLen;
                double weight=p.isTouchingWater()?0.75:0.45;
                if(dx*hx+dz*hz>-0.35 || p.isTouchingWater()) {
                    dx=dx*(1.0-weight)+hx*weight;
                    dz=dz*(1.0-weight)+hz*weight;
                    double n=Math.hypot(dx,dz);
                    if(n>0.01) { dx/=n; dz/=n; }
                }
            }
        }
        return p.getPos().add(dx*14.0,0,dz*14.0);
    }

    /**
     * Plans a multi-threat-aware, terrain-aware retreat path (any walkable Y — stairs, ledges, hillsides!)
     * that actively penalizes stepping near ANY nearby monster so Eine never flees from Zombie A into Zombie B.
     */
    static boolean planFlee(MinecraftClient c,Walk.Navigator nav,ThreatAssessment t,net.minecraft.util.math.BlockPos shelter) {
        var p=c.player;
        if(p==null || c.world==null || t==null || t.threat()==null) return false;
        var hostiles=new java.util.ArrayList<net.minecraft.util.math.BlockPos>();
        double rxSum=0.0, rzSum=0.0;
        for(var e:c.world.getEntities()) {
            if(!(e instanceof LivingEntity h) || !(e instanceof Monster) || !h.isAlive()) continue;
            double d=p.distanceTo(h);
            if(d>18.0) continue;
            hostiles.add(h.getBlockPos());
            double wgt=1.0/Math.max(1.5,d*d);
            rxSum+=(p.getX()-h.getX())*wgt;
            rzSum+=(p.getZ()-h.getZ())*wgt;
        }
        var threatPos=t.threat().getBlockPos();
        if(hostiles.isEmpty()) hostiles.add(threatPos);
        double rLen=Math.hypot(rxSum,rzSum);
        Vec3d baseVec;
        if(rLen>1e-4) {
            baseVec=new Vec3d((rxSum/rLen)*14.0,0,(rzSum/rLen)*14.0);
        } else {
            baseVec=fleeGoal(p,t.threat(),shelter).subtract(p.getPos());
        }
        boolean startWet=p.isTouchingWater();
        var baseGrid=Walk.worldGrid(c.world,startWet);
        AStar.Grid threatGrid=new AStar.Grid() {
            public boolean isSafe(int x,int y,int z) { return baseGrid.isSafe(x,y,z); }
            public boolean canLand(int x,int y,int z) { return baseGrid.canLand(x,y,z); }
            public boolean isClear(int x,int y,int z) { return baseGrid.isClear(x,y,z); }
            public double penalty(int x,int y,int z) {
                double pen=baseGrid.penalty(x,y,z);
                // Always prefer dry ground over water (steers inland whether starting on shore OR already swimming!).
                var cp=new net.minecraft.util.math.BlockPos(x,y,z);
                if(!c.world.getFluidState(cp).isEmpty() || !c.world.getFluidState(cp.down()).isEmpty()) pen+=28.0;
                for(var m:hostiles) {
                    double dx=x-m.getX(), dz=z-m.getZ();
                    double d2=dx*dx+dz*dz;
                    if(d2<49.0) pen+=36.0/Math.max(1.0,Math.sqrt(d2));
                }
                return pen;
            }
        };
        var start=p.getBlockPos();
        double curHoriz=Math.hypot(start.getX()-threatPos.getX(),start.getZ()-threatPos.getZ());
        double safeDist=Math.min(18.0,Math.max(11.0,curHoriz+5.0));
        double safeSq=safeDist*safeDist;
        double[] angles={0.0, Math.toRadians(55), Math.toRadians(-55), Math.toRadians(110), Math.toRadians(-110)};
        for(double ang:angles) {
            double cos=Math.cos(ang), sin=Math.sin(ang);
            double rx=baseVec.x*cos-baseVec.z*sin;
            double rz=baseVec.x*sin+baseVec.z*cos;
            var hint=net.minecraft.util.math.BlockPos.ofFloored(p.getX()+rx,p.getY(),p.getZ()+rz);
            double goalSq=(ang==0.0)?safeSq:Math.max(64.0,(curHoriz+3.0)*(curHoriz+3.0));
            boolean ok=nav.planWithGrid(threatGrid,c.world,start,pos->{
                if(Walk.hazard(c.world.getBlockState(pos.down()))) return false;
                for(var m:hostiles) {
                    double hdx=pos.getX()-m.getX(), hdz=pos.getZ()-m.getZ();
                    if((hdx*hdx+hdz*hdz)<(m.equals(threatPos)?goalSq:36.0)) return false;
                }
                return true;
            },hint,600,28);
            if(ok) return true;
        }
        return false;
    }

    /**
     * Breaks infinite EVADE freezes when perched on a roof/balcony/cliff above melee mobs that cannot reach the player.
     * Returns true when unreachable melee threats were temporarily ignored so the bot can immediately resume normal play.
     */
    static boolean tickEvadeUnreachable(MinecraftClient c,ThreatAssessment t,boolean recentlyHurt,boolean planned,Walk.Navigator.StepResult stepRes,ExperienceBook book) {
        var p=c.player;
        if(p==null || c.world==null || t==null || t.threat()==null || recentlyHurt || t.creeperDanger() || t.projectileIncoming()) {
            evadeStuckTicks=0;
            lastEvadePos=p==null?null:p.getPos();
            return false;
        }
        boolean moved=lastEvadePos!=null && p.getPos().squaredDistanceTo(lastEvadePos)>0.16;
        if(moved) {
            lastEvadePos=p.getPos();
            evadeStuckTicks=0;
            return false;
        }
        if(lastEvadePos==null) lastEvadePos=p.getPos();
        if(!planned || stepRes==Walk.Navigator.StepResult.STUCK || stepRes==Walk.Navigator.StepResult.ARRIVED) {
            evadeStuckTicks++;
        } else {
            evadeStuckTicks=Math.max(0,evadeStuckTicks-1);
        }
        if(evadeStuckTicks<80) return false;
        long nowTick=c.world.getTime();
        int ignored=0;
        for(var e:c.world.getEntities()) {
            if(!(e instanceof LivingEntity h) || !(e instanceof Monster) || !h.isAlive()) continue;
            if(isAerial(h) || isRanged(h) || h instanceof CreeperEntity) continue;
            String eid=Registries.ENTITY_TYPE.getId(h.getType()).toString();
            if(book!=null && book.mobCanBreach(eid)) continue;
            double dist=p.distanceTo(h);
            if(dist>4.2 && dist<=18.0) {
                IGNORED_UNTIL.put(h.getId(),new IgnoredMob(nowTick+400L,dist,h.getY(),eid));
                ignored++;
            }
        }
        evadeStuckTicks=0;
        return ignored>0;
    }

    static void resetEvadeTracker() {
        evadeStuckTicks=0;
        lastEvadePos=null;
    }
}
