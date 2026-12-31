package companion;

/**
 * Pure-Java natural cave exploration rules (zero Minecraft imports, offline-testable).
 * Enforces start supplies, return torch reserve, durability, excursion bounds, and gallery geometry.
 */
final class CaveRules {
    static final int MIN_START_TORCHES=8;
    static final int RESERVE_RETURN_TORCHES=3;
    static final int MIN_PICK_TIER=2;
    static final int MIN_START_PICK_DURABILITY=48;
    static final int RETREAT_PICK_DURABILITY=16;
    static final float MIN_START_HP=15.0f;
    static final int MIN_START_HUNGER=14;
    static final int MIN_START_MEALS=2;
    static final int MIN_START_NUTRITION=12;
    static final int MAX_FRONTIERS=8;
    static final int MAX_EXCURSION_BLOCKS=40;
    static final int MAX_EXCURSION_TICKS=2400; // 120s bounded excursion
    static final int DEPLETED_COOLDOWN_TICKS=6000; // 5m cooldown for exhausted cave galleries

    private CaveRules() {}

    static boolean canStart(float hp,int hunger,int torches,int pickTier,int pickDurability,
                            int safeMeals,int safeNutrition,int freeSlots) {
        return hp>=MIN_START_HP
            && hunger>=MIN_START_HUNGER
            && torches>=MIN_START_TORCHES
            && pickTier>=MIN_PICK_TIER
            && pickDurability>=MIN_START_PICK_DURABILITY
            && safeMeals>=MIN_START_MEALS
            && safeNutrition>=MIN_START_NUTRITION
            && freeSlots>=2;
    }

    static String retreatReason(float hp,int hunger,int torches,int pickTier,int pickDurability,
                                int freeSlots,int stepsDone,double distFromEntry,int elapsedTicks) {
        if(hp<=11.0f) return "low_hp";
        if(hunger<=8) return "low_hunger";
        if(pickTier<MIN_PICK_TIER || pickDurability<RETREAT_PICK_DURABILITY) return "worn_pickaxe";
        if(torches<=RESERVE_RETURN_TORCHES) return "low_torches";
        if(freeSlots<=1) return "bag_full";
        if(stepsDone>=MAX_FRONTIERS || distFromEntry>MAX_EXCURSION_BLOCKS || elapsedTicks>=MAX_EXCURSION_TICKS)
            return "max_excursion";
        return "";
    }

    /**
     * True for genuine natural cave openings/galleries: requires lateral width (a perpendicular open pair,
     * rejecting straight 1x2 North-South or East-West strip-mine tunnels!) OR taller cavern headroom (>=3 clear blocks).
     */
    static boolean hasNaturalCaveGeometry(boolean openNorth,boolean openSouth,boolean openEast,boolean openWest,int headroomBlocks) {
        boolean lateralWidth=(openNorth || openSouth) && (openEast || openWest);
        return lateralWidth || headroomBlocks>=3;
    }

    /** Coarse 16x16x16 section key for cooling down depleted cave galleries. */
    static long galleryKey(int x,int y,int z) {
        long sx=(x>>4) & 0x3FFFFFL;
        long sy=(y>>4) & 0xFFFFFL;
        long sz=(z>>4) & 0x3FFFFFL;
        return (sx<<42) | (sy<<22) | sz;
    }

    /** Proportional retreat tick budget based on actual route length + breadcrumb count (20s..60s). */
    static int retreatBudgetTicks(double routeBlocks,int breadcrumbCount) {
        int ticks=(int)Math.round(Math.max(0.0,routeBlocks)*16.0)+Math.max(1,breadcrumbCount)*40;
        return Math.clamp(ticks,400,1200);
    }
}
