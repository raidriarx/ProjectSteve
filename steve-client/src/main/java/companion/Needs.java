package companion;

import java.util.*;

/**
 * Pure-Java player motivation, survival needs, and Hard-difficulty adaptation model.
 * Computes human-like wants from physiological state, gear readiness, time of day, and combat history.
 */
final class Needs {
    record Snapshot(
        float health, int food, boolean hardMode, boolean nightOrSunset, boolean danger,
        int edibleCount, int rawMeatCount, int rawIronCount, int ironIngotCount, int coalCount,
        int cobblestoneCount, int bestWoolCount, boolean hasShelter, boolean hasFurnace, boolean hasBed,
        boolean hasWeapon, boolean hasShield, int armorScore, int torches, int campDistance,
        int unspentSkillPoints, String archetype, int boredom, int social
    ) {}

    int safety;       // 0-100: urgency to stay safe, heal, light camp, or retreat to shelter
    int sustenance;   // 0-100: urgency to eat, hunt animals, or cook raw meat
    int preparedness; // 0-100: urgency to upgrade tools, weapon, shield, armor, torches, or spend skill points
    int curiosity;    // 0-100: urgency to scout and discover new terrain/wildlife
    int caution;      // 0-100: learned caution from Hard-mode damage/deaths
    int kills, deaths, closeCalls;
    String topWant="Settle in and take stock";
    String recommendedAction="explore";

    void load(Properties mem) {
        caution=parseInt(mem.getProperty("caution"),25);
        kills=parseInt(mem.getProperty("kills"),0);
        deaths=parseInt(mem.getProperty("deaths"),0);
        closeCalls=parseInt(mem.getProperty("closeCalls"),0);
    }

    void save(Properties mem) {
        mem.setProperty("caution",String.valueOf(caution));
        mem.setProperty("kills",String.valueOf(kills));
        mem.setProperty("deaths",String.valueOf(deaths));
        mem.setProperty("closeCalls",String.valueOf(closeCalls));
    }

    private static int parseInt(String s,int fallback) {
        try { return s==null?fallback:Integer.parseInt(s.strip()); }
        catch(Exception e) { return fallback; }
    }

    void onDeath() {
        deaths++;
        caution=Math.min(100,caution+30);
    }

    void onCloseCall() {
        closeCalls++;
        caution=Math.min(100,caution+15);
    }

    void onKill() {
        kills++;
        caution=Math.max(10,caution-6);
    }

    /** Adaptive retreat HP threshold: cautious Hard-mode players pull back earlier. */
    float retreatHealthThreshold(boolean hardMode,boolean hasShield,int armorScore) {
        float base=hardMode?10.0f:8.0f;
        base+=caution*0.04f;
        if(hasShield) base-=1.5f;
        if(armorScore>=10) base-=1.5f;
        return Math.clamp(base,7.0f,14.5f);
    }

    /** Updates all need scores and selects Steve's current driving want and recommended action. */
    void evaluate(Snapshot s) {
        // 1. Safety need
        int safe=0;
        if(s.danger) safe+=55;
        if(s.health<18) safe+=(int)((20-s.health)*4.5f);
        if(s.nightOrSunset && s.hardMode) {
            safe+=s.hasShelter?(s.campDistance>8?45:15):40;
            if(!s.hasWeapon) safe+=20;
            if(!s.hasShield) safe+=15;
        }
        safe+=caution/5;
        safety=Math.clamp(safe,0,100);

        // 2. Sustenance need (hunger + food security)
        int sust=0;
        if(s.food<18) sust+=(20-s.food)*5;
        if(s.edibleCount==0) sust+=55;
        else if(s.edibleCount<4) sust+=30;
        if(s.rawMeatCount>0 && s.hasFurnace && s.edibleCount<6) sust+=25;
        sustenance=Math.clamp(sust,0,100);

        // 3. Preparedness / progression need (tools, weapon, shield, iron, armor, torches, class points)
        int prep=0;
        if(!s.hasShelter) prep+=35;
        if(!s.hasWeapon) prep+=40;
        if(s.hardMode && !s.hasShield) prep+=25;
        if(s.hardMode && !s.hasBed) prep+=20;
        if(s.hardMode && s.armorScore<8) prep+=20;
        if(s.hasFurnace && s.rawIronCount>0) prep+=25;
        if(s.ironIngotCount>=1 && !s.hasShield) prep+=30;
        if(s.ironIngotCount>=5 && s.armorScore<10) prep+=25;
        if(s.hardMode && s.hasShelter && s.torches<2 && s.coalCount>0) prep+=20;
        if(s.unspentSkillPoints>0) prep+=35;
        preparedness=Math.clamp(prep,0,100);

        // 4. Curiosity
        curiosity=Math.clamp(s.boredom+(s.campDistance>=0 && s.campDistance<8?15:0)-(s.nightOrSunset && s.hardMode?25:0),0,100);

        // Choose concrete player-like top want & recommended action.
        if(s.danger) {
            topWant=s.health<retreatHealthThreshold(s.hardMode,s.hasShield,s.armorScore)
                ?"Survive this fight — backing off to recover"
                :"Fight off the hostile threat";
            recommendedAction=s.health<retreatHealthThreshold(s.hardMode,s.hasShield,s.armorScore)?"evade":"defend";
            return;
        }
        if(s.unspentSkillPoints>0) {
            topWant="Spend "+s.unspentSkillPoints+" skill point"+(s.unspentSkillPoints>1?"s":"")+" on my "+s.archetype+" build";
            recommendedAction="levelup";
            return;
        }
        if(s.nightOrSunset && s.hasBed) {
            topWant="Nightfall — heading to my bed to sleep until morning";
            recommendedAction="sleep";
            return;
        }
        if(s.nightOrSunset && s.hardMode && s.hasShelter && s.campDistance>8 && (!s.hasShield || s.armorScore<8 || s.health<16)) {
            topWant="Night is dangerous on Hard — heading back to shelter";
            recommendedAction="camp";
            return;
        }
        if(s.rawMeatCount>0 && s.hasFurnace && s.edibleCount<6) {
            topWant="Cook raw meat in the furnace for proper food";
            recommendedAction="smelt";
            return;
        }
        if(!s.hasBed && s.bestWoolCount>=3 && s.hasShelter) {
            topWant="Craft and place a bed at camp so I can skip Hard nights";
            recommendedAction="craft";
            return;
        }
        if(s.edibleCount<3 && sustenance>=50) {
            topWant=!s.hasBed?"Low on food & need a bed — hunting sheep and animals":"Low on food — hunting animals for supplies";
            recommendedAction="hunt";
            return;
        }
        if(s.hasFurnace && s.rawIronCount>0) {
            topWant="Smelt raw iron for better weapons, shield, and armor";
            recommendedAction="smelt";
            return;
        }
        if(!s.hasWeapon || (s.ironIngotCount>=1 && !s.hasShield) || (s.ironIngotCount>=2 && s.armorScore<10) ||
           (s.hasShelter && s.torches==0 && s.coalCount>0)) {
            topWant=!s.hasWeapon?"Craft a real melee weapon for Hard mode"
                :!s.hasShield && s.ironIngotCount>=1?"Craft a shield to block skeletons and creepers"
                :s.ironIngotCount>=2?"Forge iron gear for survivability"
                :"Craft torches to light up camp against night spawns";
            recommendedAction="craft";
            return;
        }
        if(!s.nightOrSunset && !s.hasBed && s.bestWoolCount<3 && s.hasWeapon) {
            topWant="Hunt sheep for 3 wool so I can craft a bed before nightfall";
            recommendedAction="hunt";
            return;
        }
        if(s.hardMode && (!s.hasShield || s.armorScore<8) && s.cobblestoneCount<12) {
            topWant="Mine stone, coal, and iron to gear up for Hard mode";
            recommendedAction="mine";
            return;
        }
        if(s.nightOrSunset && s.hardMode && s.hasShelter && s.campDistance<=8) {
            topWant="Hold camp through the night and stay alert";
            recommendedAction="rest";
            return;
        }
        if(curiosity>=45) {
            topWant="Scout new ground for iron, animals, and landmarks";
            recommendedAction="explore";
            return;
        }
        topWant=s.campDistance>14?"Head back toward camp to regroup":"Take a breather and check my gear";
        recommendedAction=s.campDistance>14?"camp":"rest";
    }

    Map<String,Object> toMap() {
        var m=new LinkedHashMap<String,Object>();
        m.put("safety",safety);
        m.put("sustenance",sustenance);
        m.put("preparedness",preparedness);
        m.put("curiosity",curiosity);
        m.put("caution",caution);
        m.put("kills",kills);
        m.put("deaths",deaths);
        m.put("topWant",topWant);
        return m;
    }
}
