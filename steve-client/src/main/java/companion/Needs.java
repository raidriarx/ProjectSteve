package companion;

import java.util.*;

/**
 * Pure-Java player physiological & Hard-difficulty readiness telemetry (zero hard-coded quest rails!).
 * Computes safety, sustenance, preparedness, curiosity, and combat caution; Steve's LLM synthesizes its own long-term goal.
 */
final class Needs {
    record Snapshot(
        float health, int food, boolean hardMode, boolean nightOrSunset, boolean danger,
        int edibleCount, int rawFoodCount, int pickaxeTier, int armorScore,
        boolean hasWeapon, boolean hasShield, boolean hasShelter, boolean hasFurnace, boolean hasBed,
        int campDistance, int unspentSkillPoints, String archetype, int boredom, int social
    ) {}

    int safety;       // 0-100: physiological & environmental threat pressure
    int sustenance;   // 0-100: hunger & food-reserve pressure
    int preparedness; // 0-100: equipment tier gap (0 -> wood -> stone -> iron -> diamond) & class points
    int curiosity;    // 0-100: exploration drive
    int caution;      // 0-100: learned caution from Hard-mode damage/deaths
    int kills, deaths, closeCalls;
    String topWant="Survey surroundings and set a plan";

    void load(Properties mem) {
        caution=parseInt(mem.getProperty("caution"),25);
        kills=parseInt(mem.getProperty("kills"),0);
        deaths=parseInt(mem.getProperty("deaths"),0);
        closeCalls=parseInt(mem.getProperty("closeCalls"),0);
        String savedGoal=mem.getProperty("goal","");
        if(!savedGoal.isBlank()) topWant=savedGoal;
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

    /** Safely using a shelter/home steadies nerves so Hard-mode caution doesn't stay permanently pinned at 100. */
    void calmAtHome(int floor) {
        if(caution>floor) caution=Math.max(floor,caution-2);
    }

    /** Adaptive retreat HP threshold: cautious Hard-mode players pull back earlier. */
    float retreatHealthThreshold(boolean hardMode,boolean hasShield,int armorScore) {
        float base=hardMode?10.0f:8.0f;
        base+=caution*0.04f;
        if(hasShield) base-=1.5f;
        if(armorScore>=10) base-=1.5f;
        if(armorScore>=16) base-=1.0f;
        return Math.clamp(base,6.5f,14.5f);
    }

    /** Computes purely physiological & progression-tier readiness metrics without prescribing hard-coded actions. */
    void evaluate(Snapshot s) {
        // 1. Safety pressure
        int safe=0;
        if(s.danger) safe+=55;
        if(s.health<18) safe+=(int)((20-s.health)*4.5f);
        if(s.nightOrSunset && s.hardMode) {
            safe+=s.hasShelter?(s.campDistance>8?40:10):35;
            if(!s.hasWeapon) safe+=20;
            if(!s.hasShield) safe+=15;
        }
        safe+=caution/5;
        safety=Math.clamp(safe,0,100);

        // 2. Sustenance pressure
        int sust=0;
        if(s.food<18) sust+=(20-s.food)*5;
        if(s.edibleCount==0) sust+=55;
        else if(s.edibleCount<6) sust+=25;
        if(s.rawFoodCount>0 && s.edibleCount<6) sust+=15;
        sustenance=Math.clamp(sust,0,100);

        // 3. Preparedness gap (tracks full tier climb up to diamond armor/tools!)
        int prep=0;
        if(!s.hasWeapon) prep+=25;
        if(s.hardMode && !s.hasShield) prep+=18;
        if(s.pickaxeTier<4) prep+=(4-s.pickaxeTier)*12; // 0->48, 1->36, 2->24, 3->12, 4(diamond)->0
        if(s.armorScore<20) prep+=(20-s.armorScore)*2;   // scales smoothly all the way to full diamond armor (20)!
        if(!s.hasFurnace) prep+=10;
        if(!s.hasBed && s.hardMode) prep+=10;
        if(s.unspentSkillPoints>0) prep+=20;
        preparedness=Math.clamp(prep,0,100);

        // 4. Curiosity
        curiosity=Math.clamp(s.boredom+(s.campDistance>=0 && s.campDistance<8?15:0)-(s.nightOrSunset && s.hardMode?25:0),0,100);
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
        return m;
    }
}
