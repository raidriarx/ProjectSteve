package companion;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;
import java.util.stream.Stream;

/**
 * RPG classbuilding & modpack integration brain.
 * - Pure-Java archetype modeling & skill-tree node scoring (unit-testable without MC/mod jars).
 * - Optional reflection bridge for Puffish Skills + RPG Series Skill Trees, Spell Engine, and Combat Roll
 *   in Dungeon Heroes PLUS Dev (gracefully inactive on vanilla Fabric).
 */
final class ClassBrain {

    enum Archetype {
        PALADIN("paladin", List.of("paladin","holy","shield","hammer","mace","crusader","protection","deflection","armor","health","heal","smite","charge","ward")),
        WARRIOR("warrior", List.of("warrior","axe","sword","claymore","greatsword","melee","berserk","strength","health","armor","whirlwind","charge","rage","attack")),
        ROGUE("rogue",     List.of("rogue","dagger","sickle","crit","evasion","dodge","haste","stealth","shadow","poison","agility","speed","assassinate","slice")),
        ARCHER("archer",   List.of("archer","bow","crossbow","ranged","arrow","spear","hunter","haste","crit","precision","marksman","ranger","velocity")),
        WIZARD("wizard",   List.of("wizard","fire","frost","arcane","staff","wand","spell","magic","mana","robe","absorb","bolt","nova","meteor","intellect")),
        PRIEST("priest",   List.of("priest","holy","heal","barrier","ward","staff","wand","spell","regen","blessing","smite","light","protection","robe"));

        final String id;
        final List<String> keywords;
        Archetype(String id,List<String> keywords) { this.id=id; this.keywords=keywords; }

        static Archetype parse(String raw) {
            if(raw==null || raw.isBlank()) return PALADIN;
            String low=raw.toLowerCase(Locale.ROOT).strip();
            for(var a:values()) {
                if(low.equals(a.id) || low.contains(a.id)) return a;
            }
            if(low.contains("mage") || low.contains("fire") || low.contains("frost") || low.contains("arcane")) return WIZARD;
            if(low.contains("tank") || low.contains("knight")) return PALADIN;
            if(low.contains("fighter") || low.contains("barbarian") || low.contains("berserk")) return WARRIOR;
            if(low.contains("assassin") || low.contains("thief")) return ROGUE;
            if(low.contains("ranger") || low.contains("bow")) return ARCHER;
            if(low.contains("healer") || low.contains("cleric")) return PRIEST;
            return PALADIN;
        }
    }

    record SkillNodeCandidate(String categoryId,String categoryTitle,String skillId,String title,String description,int cost) {
        String key() { return categoryId+"#"+skillId; }
        String summary() {
            String d=description.length()>70?description.substring(0,70)+"...":description;
            return title+" ("+categoryTitle+", cost "+cost+"): "+d;
        }
    }

    record TreeSummary(int totalPointsLeft,int totalSpentPoints,List<SkillNodeCandidate> affordable,List<String> categories) {
        static final TreeSummary EMPTY=new TreeSummary(0,0,List.of(),List.of());
    }

    private static final List<String> SURVIVAL_KEYWORDS=List.of(
        "health","armor","defense","protection","heal","regen","shield","deflection","absorb","cheat_death","evasion","ward","resistance"
    );
    private static final List<String> OFFENSE_KEYWORDS=List.of(
        "damage","attack","power","crit","haste","spell","active","smite","strike","shot","bolt","slash"
    );

    /** Pure-Java deterministic scorer for Puffish / RPG Series skill tree nodes. */
    static double scoreNode(Archetype arch,SkillNodeCandidate node,int caution) {
        String hay=(node.categoryId()+" "+node.categoryTitle()+" "+node.skillId()+" "+node.title()+" "+node.description())
            .toLowerCase(Locale.ROOT);
        double score=1.0;
        for(int i=0;i<arch.keywords.size();i++) {
            String kw=arch.keywords.get(i);
            if(hay.contains(kw)) score+=(i<4?5.0:2.5);
        }
        // Penalize nodes explicitly tied to an unrelated class tree so Steve commits to a coherent build.
        for(var other:Archetype.values()) {
            if(other==arch) continue;
            if(node.categoryId().toLowerCase(Locale.ROOT).contains(other.id) ||
               node.skillId().toLowerCase(Locale.ROOT).contains(other.id)) {
                score-=4.0;
            }
        }
        // Hard-mode adaptation: if caution is high, weight survivability nodes much higher.
        double survWeight=caution>=40?3.5:1.5;
        for(String kw:SURVIVAL_KEYWORDS) if(hay.contains(kw)) score+=survWeight;
        for(String kw:OFFENSE_KEYWORDS) if(hay.contains(kw)) score+=1.4;
        // Slightly prefer lower-cost nodes early so Steve unlocks impactful roots/passives quickly.
        score-=Math.max(0,node.cost()-1)*0.4;
        return score;
    }

    static SkillNodeCandidate pickBestNode(Archetype arch,List<SkillNodeCandidate> candidates,int caution) {
        SkillNodeCandidate best=null;
        double bestScore=Double.NEGATIVE_INFINITY;
        for(var c:candidates) {
            double s=scoreNode(arch,c,caution);
            if(s>bestScore) { bestScore=s; best=c; }
        }
        return best;
    }

    /** Pure-Java class-affinity equipment scorer (boosts weapons/armor matching Steve's RPG class). */
    static double scoreEquipment(Archetype arch,String itemId,double baseValue) {
        String id=Objects.toString(itemId,"").toLowerCase(Locale.ROOT);
        double bonus=0.0;
        for(int i=0;i<Math.min(6,arch.keywords.size());i++) {
            if(id.contains(arch.keywords.get(i))) { bonus+=3.0; break; }
        }
        // Extra synergy for modded RPG Series gear namespaces.
        if(id.startsWith("paladins:") && (arch==Archetype.PALADIN || arch==Archetype.PRIEST)) bonus+=2.0;
        if(id.startsWith("rogues:") && (arch==Archetype.ROGUE || arch==Archetype.WARRIOR)) bonus+=2.0;
        if(id.startsWith("archers:") && arch==Archetype.ARCHER) bonus+=2.0;
        if(id.startsWith("wizards:") && arch==Archetype.WIZARD) bonus+=2.0;
        if(id.startsWith("armory:")) bonus+=1.0;
        return baseValue+bonus;
    }

    // -------------------------------------------------------------------------
    // Safe Reflection Bridge for Modpack Runtime (Puffish Skills, Spell Engine, Combat Roll, BetterCombat)
    // -------------------------------------------------------------------------

    static final class ModBridge {
        private static boolean checked;
        private static boolean hasPuffish, hasSpellEngine, hasCombatRoll, hasBetterCombat, hasParry;
        private static long lastRollMs, lastParryMs, lastSpellMs, lastUnlockMs;

        static void init() {
            if(checked) return;
            checked=true;
            try {
                var loader=net.fabricmc.loader.api.FabricLoader.getInstance();
                hasPuffish=loader.isModLoaded("puffish_skills");
                hasSpellEngine=loader.isModLoaded("spell_engine");
                hasCombatRoll=loader.isModLoaded("combat_roll");
                hasBetterCombat=loader.isModLoaded("bettercombat");
            } catch(Throwable ignored) {}
            try {
                Class.forName("dev.dungeonheroes.parry.client.ParryClient");
                hasParry=true;
            } catch(Throwable ignored) {}
        }

        static boolean hasPuffish() { init(); return hasPuffish; }
        static boolean hasSpellEngine() { init(); return hasSpellEngine; }
        static boolean hasCombatRoll() { init(); return hasCombatRoll; }
        static boolean hasBetterCombat() { init(); return hasBetterCombat; }
        static boolean hasParry() { init(); return hasParry; }

        static List<String> activeModFeatures() {
            init();
            var list=new ArrayList<String>();
            if(hasPuffish) list.add("puffish_skills");
            if(hasSpellEngine) list.add("spell_engine");
            if(hasCombatRoll) list.add("combat_roll");
            if(hasBetterCombat) list.add("bettercombat");
            if(hasParry) list.add("pantheon_parry");
            return list;
        }

        /** Reads all Puffish Skills / RPG Series skill trees synced to the client. */
        static TreeSummary inspectSkillTrees() {
            init();
            if(!hasPuffish) return TreeSummary.EMPTY;
            try {
                Class<?> modCls=Class.forName("net.puffish.skillsmod.client.SkillsClientMod");
                Object mod=modCls.getMethod("getInstance").invoke(null);
                if(mod==null) return TreeSummary.EMPTY;
                Field fScreen=modCls.getDeclaredField("screenData");
                fScreen.setAccessible(true);
                Object screenData=fScreen.get(mod);
                if(screenData==null) return TreeSummary.EMPTY;

                Stream<?> stream=(Stream<?>)screenData.getClass().getMethod("streamCategories").invoke(screenData);
                int totalLeft=0, totalSpent=0;
                var affordable=new ArrayList<SkillNodeCandidate>();
                var cats=new ArrayList<String>();

                for(Object cat:stream.toList()) {
                    int ptsLeft=(int)cat.getClass().getMethod("getPointsLeft").invoke(cat);
                    int ptsSpent=(int)cat.getClass().getMethod("getSpentPoints").invoke(cat);
                    totalLeft+=ptsLeft;
                    totalSpent+=ptsSpent;
                    Object cfg=cat.getClass().getMethod("getConfig").invoke(cat);
                    Object catIdObj=cfg.getClass().getMethod("id").invoke(cfg);
                    String catId=catIdObj.toString();
                    String catTitle=textString(cfg.getClass().getMethod("title").invoke(cfg));
                    cats.add(catTitle+" ("+ptsSpent+" spent, "+ptsLeft+" left)");

                    if(ptsLeft<=0) continue;
                    @SuppressWarnings("unchecked")
                    Map<String,Object> skills=(Map<String,Object>)cfg.getClass().getMethod("skills").invoke(cfg);
                    @SuppressWarnings("unchecked")
                    Map<String,Object> defs=(Map<String,Object>)cfg.getClass().getMethod("definitions").invoke(cfg);
                    Method getState=cat.getClass().getMethod("getSkillState",Class.forName("net.puffish.skillsmod.client.config.skill.ClientSkillConfig"));

                    for(var entry:skills.entrySet()) {
                        Object skillCfg=entry.getValue();
                        Object state=getState.invoke(cat,skillCfg);
                        String stName=state==null?"":state.toString();
                        if(!"AFFORDABLE".equals(stName) && !"AVAILABLE".equals(stName)) continue;
                        String defId=(String)skillCfg.getClass().getMethod("definitionId").invoke(skillCfg);
                        Object def=defs.get(defId);
                        if(def==null) continue;
                        int cost=(int)def.getClass().getMethod("cost").invoke(def);
                        if(cost>ptsLeft) continue;
                        String title=textString(def.getClass().getMethod("title").invoke(def));
                        String desc=textString(def.getClass().getMethod("description").invoke(def));
                        affordable.add(new SkillNodeCandidate(catId,catTitle,entry.getKey(),title,desc,cost));
                    }
                }
                return new TreeSummary(totalLeft,totalSpent,affordable,cats);
            } catch(Throwable ex) {
                return TreeSummary.EMPTY;
            }
        }

        /** Sends Puffish Skills' legitimate client-to-server unlock packet for a chosen skill node. */
        static boolean unlockSkillNode(String categoryId,String skillId) {
            init();
            if(!hasPuffish) return false;
            long now=System.currentTimeMillis();
            if(now-lastUnlockMs<1500) return false;
            try {
                Class<?> modCls=Class.forName("net.puffish.skillsmod.client.SkillsClientMod");
                Object mod=modCls.getMethod("getInstance").invoke(null);
                if(mod==null) return false;
                // The Fabric implementation is package-private. Invoke the public API it implements.
                var accessor=modCls.getMethod("getPacketSender");
                Object sender=accessor.invoke(mod);
                Class<?> pktCls=Class.forName("net.puffish.skillsmod.client.network.packets.out.SkillClickOutPacket");
                var id=net.minecraft.util.Identifier.of(categoryId);
                Object pkt=pktCls.getConstructor(net.minecraft.util.Identifier.class,String.class).newInstance(id,skillId);
                Class<?> outPktCls=Class.forName("net.puffish.skillsmod.network.OutPacket");
                accessor.getReturnType().getMethod("send",outPktCls).invoke(sender,pkt);
                lastUnlockMs=now;
                return true;
            } catch(Throwable ex) {
                System.err.println("Steve skill unlock failed: "+ex.getMessage());
                return false;
            }
        }

        /** Returns names of equipped Spell Engine spells on Steve's hotbar (empty on vanilla). */
        static List<String> equippedSpells() {
            init();
            if(!hasSpellEngine) return List.of();
            try {
                Class<?> hbCls=Class.forName("net.spell_engine.client.input.SpellHotbar");
                Object hb=hbCls.getField("INSTANCE").get(null);
                @SuppressWarnings("unchecked")
                List<Object> slots=(List<Object>)hbCls.getField("slots").get(hb);
                if(slots==null || slots.isEmpty()) return List.of();
                var names=new ArrayList<String>();
                for(Object slot:slots) {
                    Object entry=slot.getClass().getMethod("spell").invoke(slot);
                    if(entry!=null) names.add(entry.toString());
                }
                return names;
            } catch(Throwable ignored) {
                return List.of();
            }
        }

        /** Attempts to cast an off-cooldown Spell Engine spell (heals/wards when hurt, offense when in range). */
        static boolean tryCastCombatSpell(net.minecraft.client.MinecraftClient c,float health,double targetDist) {
            init();
            if(!hasSpellEngine || c.player==null) return false;
            long now=System.currentTimeMillis();
            if(now-lastSpellMs<1200) return false;
            try {
                Class<?> casterCls=Class.forName("net.spell_engine.internals.casting.SpellCasterClient");
                if(!casterCls.isInstance(c.player)) return false;
                if((boolean)casterCls.getMethod("isCastingSpell").invoke(c.player)) return true;

                Object cdMgr=casterCls.getMethod("getCooldownManager").invoke(c.player);
                Method isCooling=cdMgr.getClass().getMethod("isCoolingDown",net.minecraft.registry.entry.RegistryEntry.class);

                Class<?> hbCls=Class.forName("net.spell_engine.client.input.SpellHotbar");
                Object hb=hbCls.getField("INSTANCE").get(null);
                @SuppressWarnings("unchecked")
                List<Object> slots=(List<Object>)hbCls.getField("slots").get(hb);
                if(slots==null || slots.isEmpty()) return false;

                boolean wantHeal=health<13.5f;
                Object chosenSlot=null;
                for(Object slot:slots) {
                    var spellEntry=(net.minecraft.registry.entry.RegistryEntry<?>)slot.getClass().getMethod("spell").invoke(slot);
                    if(spellEntry==null || (boolean)isCooling.invoke(cdMgr,spellEntry)) continue;
                    String id=spellEntry.getIdAsString().toLowerCase(Locale.ROOT);
                    boolean isDefensive=id.contains("heal") || id.contains("ward") || id.contains("barrier") ||
                        id.contains("shield") || id.contains("bless") || id.contains("absorb") || id.contains("vanish");
                    if(wantHeal && isDefensive) { chosenSlot=slot; break; }
                    if(!wantHeal && !isDefensive && targetDist<=14.0) { chosenSlot=slot; break; }
                }
                if(chosenSlot==null) return false;
                var stack=(net.minecraft.item.ItemStack)chosenSlot.getClass().getMethod("itemStack").invoke(chosenSlot);
                var spellEntry=(net.minecraft.registry.entry.RegistryEntry<?>)chosenSlot.getClass().getMethod("spell").invoke(chosenSlot);
                casterCls.getMethod("startSpellCast",net.minecraft.item.ItemStack.class,net.minecraft.registry.entry.RegistryEntry.class)
                    .invoke(c.player,stack,spellEntry);
                lastSpellMs=now;
                return true;
            } catch(Throwable ignored) {
                return false;
            }
        }

        /** Triggers a Pantheon-Parry timed parry via its client KeyBinding when off cooldown (reflects arrows & staggers melee!). */
        static boolean tryParry(net.minecraft.client.MinecraftClient c) {
            init();
            if(!hasParry || c.player==null) return false;
            long nowMs=System.currentTimeMillis();
            if(nowMs-lastParryMs<350) return false;
            try {
                Class<?> pcCls=Class.forName("dev.dungeonheroes.parry.client.ParryClient");
                Field fReady=pcCls.getDeclaredField("readyAt");
                fReady.setAccessible(true);
                long readyAt=fReady.getLong(null);
                if(System.nanoTime()<readyAt) return false;
                Field fKey=pcCls.getDeclaredField("key");
                fKey.setAccessible(true);
                var parryKey=(net.minecraft.client.option.KeyBinding)fKey.get(null);
                if(parryKey==null) return false;
                net.minecraft.client.option.KeyBinding.onKeyPressed(parryKey.getDefaultKey());
                lastParryMs=nowMs;
                return true;
            } catch(Throwable ignored) {
                return false;
            }
        }

        /** Triggers a Combat Roll dodge roll when installed (great against creepers, arrows, and swarms). */
        static boolean tryDodgeRoll(net.minecraft.client.MinecraftClient c) {
            init();
            if(!hasCombatRoll || c.player==null || !c.player.isOnGround()) return false;
            long now=System.currentTimeMillis();
            if(now-lastRollMs<2200) return false;
            try {
                Class<?> kbCls=Class.forName("net.combat_roll.client.Keybindings");
                var rollKey=(net.minecraft.client.option.KeyBinding)kbCls.getField("roll").get(null);
                if(rollKey==null) return false;
                net.minecraft.client.option.KeyBinding.onKeyPressed(rollKey.getDefaultKey());
                lastRollMs=now;
                return true;
            } catch(Throwable ignored) {
                return false;
            }
        }

        private static String textString(Object text) {
            if(text==null) return "";
            if(text instanceof net.minecraft.text.Text t) return t.getString();
            return text.toString();
        }
    }
}
