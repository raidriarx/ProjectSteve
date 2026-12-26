# Play with Steve

Start with the [Fabric client guide](steve-client/README.md). The prepared `Steve Game` directory contains a second copy of the pack, Steve's client mod and the multiplayer server entry. Use a separate account and press F8 in that client. The Python and Mineflayer code below is a separate prototype. Its architecture describes intended features, including some that have no in-game implementation yet.

## Earlier Python and Mineflayer prototype

A dual-tier autonomous Minecraft agent combining **System 1 (Laya fast reflexes < 35ms)**, **System 2 (Deliberate Macro-Planner)**, **Deterministic Motor Control (Baritone / Mineflayer)**, and a **Lifelong Skill Learning Engine** for generalized interaction with modded GUIs, redstone machines, and custom items.

---

## 🏛️ Architecture Overview

```
                                  +-----------------------------+
                                  |    Minecraft World / Bot    |
                                  |   (Mineflayer / Baritone)   |
                                  +--------------+--------------+
                                                 |
                       10Hz Telemetry Stream     |  Reflex Overrides & Macro Commands
                      (Health, Mobs, Pos, O2)   | (Flee, Shield, Mine, Goto, Build)
                      (Modded Windows / Slots)   | (Click Slot, Activate Block, Wait)
                                                 v
                                  +-----------------------------+
                                  |   WebSocket Bridge Server   |
                                  |     (src/bridge/server.py)  |
                                  +--------------+--------------+
                                                 |
         +---------------------------------------+---------------------------------------+
         |                                                                               |
         v                                                                               v
+-------------------------------+                                       +-------------------------------+
| Tier 1: System 1 (Reflexes)   |                                       | Tier 2: System 2 (Macro-Plan) |
| - Laya Decision Engine        |                                       | - Recipe tree decomposition   |
| - Action Triage (choice)      |  -- Invalidation Signal (noul) ---->  | - Schematic material BOM      |
| - Threat Assessment (score)   |                                       | - Baritone dispatch loop      |
| - Latency: < 35ms / tick      |                                       | - Skill Library Execution     |
+-------------------------------+                                       +---------------+---------------+
                                                                                        |
                                                                                        v
                                                                        +-------------------------------+
                                                                        | Lifelong Skill Learning System|
                                                                        | - Modded GUI Slot Predicates  |
                                                                        | - Timed Redstone Sequences    |
                                                                        | - Demonstration Mode (Record) |
                                                                        | - Postcondition Verification  |
                                                                        +-------------------------------+
```

---

## 🧠 Lifelong Skill Learning & Generalization

Steve can learn and retain skills for non-vanilla mechanics:
1. **Modded GUIs (Waystones, Backpacks, Tech Mod Menus):**
   * Intercepts `windowOpen` events, parsing all slot names, display names, counts, and NBT tags.
   * Uses **dynamic slot predicates** (e.g. `{"slot_predicate": {"name_contains": "spawn"}}`) so that buttons can be clicked accurately regardless of which slot index the server assigns them to.
2. **Redstone Machines & Timed Choreography:**
   * Sequences button presses, lever toggles, and piston waits using precise tick delays (`wait_ticks`).
3. **Demonstration Mode ("Watch & Learn"):**
   * Chat command `!record_skill <id> <name>` starts recording player interactions.
   * Chat command `!stop_record` analyzes what changed ($\Delta \text{distance}$, inventory deltas, closed windows), generates verification rules, and commits the skill to `skills_storage/`.
4. **Autonomous Synthesis & Verification:**
   * Synthesizes interaction steps from natural language goals, executes them, and verifies postconditions (e.g. confirming teleportation $\ge 20$ blocks).

---

## 📂 Repository Structure

- [PROJECT_BRIEF.md](file:///C:/Users/User/Minecraft%20Steve/PROJECT_BRIEF.md): Core vision, hierarchical architecture, and project roadmap.
- [`src/skills/`](file:///C:/Users/User/Minecraft%20Steve/src/skills/):
  - [`models.py`](file:///C:/Users/User/Minecraft%20Steve/src/skills/models.py): Generalized skill models, action steps, preconditions, and postconditions.
  - [`library.py`](file:///C:/Users/User/Minecraft%20Steve/src/skills/library.py): Persistent skill library loading and indexing `.json` skills from `skills_storage/`.
  - [`executor.py`](file:///C:/Users/User/Minecraft%20Steve/src/skills/executor.py): Sequential execution engine with dynamic slot predicate resolution and postcondition verification.
  - [`recorder.py`](file:///C:/Users/User/Minecraft%20Steve/src/skills/recorder.py): Demonstration recorder compiling live player actions into reusable skills.
  - [`synthesizer.py`](file:///C:/Users/User/Minecraft%20Steve/src/skills/synthesizer.py): Autonomous generator for modded GUIs and timed redstone machines.
- [`src/system1/`](file:///C:/Users/User/Minecraft%20Steve/src/system1/):
  - [`schemas.py`](file:///C:/Users/User/Minecraft%20Steve/src/system1/schemas.py): Laya typed question definitions (`choice`, `score`, `noul`) & state formatting.
  - [`engine.py`](file:///C:/Users/User/Minecraft%20Steve/src/system1/engine.py): Laya Router forward-pass runner with latency benchmarking and deterministic safety fallbacks.
- [`src/system2/`](file:///C:/Users/User/Minecraft%20Steve/src/system2/):
  - [`recipe_graph.py`](file:///C:/Users/User/Minecraft%20Steve/src/system2/recipe_graph.py): Multi-step crafting/smelting/mining dependency tree solver.
  - [`planner.py`](file:///C:/Users/User/Minecraft%20Steve/src/system2/planner.py): Macro-planner managing long-horizon goals and replanning on interrupt.
- [`src/schematics/`](file:///C:/Users/User/Minecraft%20Steve/src/schematics/):
  - [`parser.py`](file:///C:/Users/User/Minecraft%20Steve/src/schematics/parser.py): Reader for `.schem`, `.schematic`, and `.litematic` formats.
  - [`bom.py`](file:///C:/Users/User/Minecraft%20Steve/src/schematics/bom.py): Bill of Materials calculator with inventory shortage resolution.
  - [`build_planner.py`](file:///C:/Users/User/Minecraft%20Steve/src/schematics/build_planner.py): Layer-by-layer dependency-safe construction ordering.
- [`src/bridge/`](file:///C:/Users/User/Minecraft%20Steve/src/bridge/):
  - [`server.py`](file:///C:/Users/User/Minecraft%20Steve/src/bridge/server.py): Asynchronous WebSocket server for bot telemetry and commands.
  - [`protocol.py`](file:///C:/Users/User/Minecraft%20Steve/src/bridge/protocol.py): Pydantic data schemas for telemetry, screen/window states, events, and action commands.
- [`bot/`](file:///C:/Users/User/Minecraft%20Steve/bot/):
  - [`index.js`](file:///C:/Users/User/Minecraft%20Steve/bot/index.js): Mineflayer bot bridge client with 10Hz telemetry, modded GUI inspection, and Baritone routing.
- [`skills_storage/`](file:///C:/Users/User/Minecraft%20Steve/skills_storage/): Persisted JSON skill definitions (e.g. `waystone_warp_spawn.json`, `redstone_bubble_elevator.json`).
- [`tests/`](file:///C:/Users/User/Minecraft%20Steve/tests/): Comprehensive pytest suite covering System 1, System 2, Schematics, Skills, and Agent master loop.

---

## 🎮 In-Game Chat Commands

When Steve is connected to a server, you can control and teach him via chat:

* **Macro Goals:**
  * `!goal Acquire 64 iron for hopper farm`
  * `!goal Craft 5 hoppers`
  * `!stop`: Instantly cancels active tasks and clears queue.
* **Skill Learning & Execution:**
  * `!record_skill <id> <name>`: Starts demonstration recording mode.
  * `!stop_record`: Stops recording, compiles verification rules, and commits skill to disk.
  * `!use_skill <id or name>`: Executes a learned skill (e.g. `!use_skill waystone_warp_spawn`).
  * `!list_skills`: Lists all skills stored in Steve's library.

---

## 🚀 Quickstart

### 1. Run All Unit Tests
```powershell
.\.venv\Scripts\python -m pytest
```

### 2. Run Latency Benchmark
Verify that reflex triage operates well within the 50ms tick budget:
```powershell
.\.venv\Scripts\python -m src.main --benchmark
```

### 3. Analyze a Schematic and Calculate BOM
```powershell
.\.venv\Scripts\python -m src.main --schematic schematics_storage/micro_iron_farm.schem
```

### 4. Start the Agent Bridge Server
```powershell
.\.venv\Scripts\python -m src.main --port 8765
```

### 5. Launch the Bot Client (Mineflayer)
In another terminal:
```powershell
cd bot
node index.js
```
*(Configure `MC_HOST`, `MC_PORT`, and `MC_USERNAME` via environment variables if connecting to an external server).*
