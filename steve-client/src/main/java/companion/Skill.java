package companion;

/**
 * Reusable skill unit with explicit preconditions, bounded execution, and verified postconditions.
 */
interface Skill {
    enum Status { RUNNING, SUCCEEDED, FAILED }

    /** Stable identifier (also used for model action routing when applicable). */
    String id();

    /** Human-readable project label for the live journal and HUD. */
    String project();

    /** True if this skill breaks/places blocks or crafts; false for pure navigation/rest. */
    boolean worldModifying();

    /** Explicit preconditions that must hold before starting this skill. */
    boolean canRun(SkillContext ctx);

    /** Explicit world/inventory postconditions confirming the skill's goal is achieved. */
    boolean isSatisfied(SkillContext ctx);

    default void onStart(SkillContext ctx) {}

    /** Executes one client tick of the skill and returns RUNNING, SUCCEEDED, or FAILED. */
    Status tick(SkillContext ctx);

    default void onStop(SkillContext ctx) {}

    /** Optional coded failure reason (e.g. unreachable, lost_sight, damage_without_kill, no_pickup, timeout). */
    default String failureReason() { return ""; }
}
