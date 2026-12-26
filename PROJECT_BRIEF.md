# Project Brief: Laya/Jev-Powered Autonomous Minecraft Agent

## 1. Project Overview & Vision
Build a fast, autonomous Minecraft bot capable of:
1. **General gameplay & survival:** Navigating terrain, managing hunger/health, defending against hostiles.
2. **Schematic construction:** Reading `.litematic` or `.schem` files, generating bills of materials, and building farm structures block-by-block.
3. **Resource gathering:** Mining, foraging, and harvesting both vanilla and modded resources.
4. **Modded Minecraft support:** Interacting with modded blocks, containers, and multi-step recipe trees (JEI / EMI compatibility).

---

## 2. Core Architecture: Hierarchical System 1 / System 2

To operate at Minecraft's 20 ticks/sec (50ms per tick) without slow LLM latency (1–3s) or token burns:

### Tier 1: System 1 (Fast Reactive Reflexes — Laya / Jev)
* **Engine:** [Laya](https://github.com/NandhaKishorM/laya) (open-source non-autoregressive decision engine based on ModernBERT / RLCD).
* **Latency:** ~7ms–33ms single-forward pass.
* **Role:**
  * Threat assessment (`score`: safe / cautious / critical).
  * Immediate action triage (`choice`: flee, shield, attack, eat, continue_build).
  * Interrupt detection (`noul`: does the current macro-plan need invalidation?).

### Tier 2: System 2 (Deliberate Macro-Planner — Small LLM)
* **Engine:** Fast, structured LLM (e.g., Qwen 2.5 7B/14B via Ollama, or Gemini Flash).
* **Role:**
  * Long-horizon goal setting ("Acquire 64 iron for hopper farm").
  * Recipe tree decomposition ("Iron Ore -> Smelt with Coal -> Iron Ingot").
  * Schematic site selection and missing material resolution.
  * Frequency: Only invoked when a macro-task completes, fails, or is interrupted.

### Tier 3: Deterministic Execution (Motor & Voxel Control)
* **Engine:** **Baritone** (pathfinding, mining, parkour, schematic printer).
* **Role:** Exact 3D coordinate pathfinding, block breaking, block placement, chest interactions.

---

## 3. Recommended Tech Stack
* **Language:** Python 3.10+ (for Laya, agent orchestration, and LLM bridge).
* **Decision Engine:** `laya` (`pip install laya[serve,onnx]`).
* **Bot Interface Options:**
  * **Option A (Fast prototype / Vanilla):** Node.js `mineflayer` + `mineflayer-pathfinder` + Python bridge via WebSocket.
  * **Option B (Recommended for Modded):** Lightweight Fabric client mod embedding Baritone + a local HTTP/WebSocket JSON RPC server. Direct access to modded registries and JEI/EMI recipes.
* **Schematic Parsing:** Python schematic parsers (`nbtlib` / `schematic-utils`) or Baritone's native `#build` parser.

---

## 4. Immediate Roadmap for New Session
1. **Environment Setup:** Initialize Python venv, install `laya`, and verify inference speed.
2. **Schema Definition:** Define Laya question templates (`choice`, `score`, `noul`) for Minecraft survival states.
3. **Game Connector:** Set up the bridge between the game client (Baritone/Mineflayer) and the Python controller.
4. **Schematic Pipeline:** Build the material calculator and printer-dispatch loop for `.litematic` / `.schem` files.
