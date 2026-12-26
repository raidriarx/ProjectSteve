# How small can Steve be?

26 December 2026 • Java 1.21.1 • Dungeon Heroes PLUS Dev • one Windows machine

## Decision

Test a **2B model for conversation and choosing the next goal**. Keep a 4B model as the quality comparison and a 0.8B model as a cheap baseline. A real minimum has to pass the same play test. No published result here certifies any of these models as a believable friend in this modpack.

## Measurements on this PC

An Intel Core i5-12400F has six physical cores and 12 threads here. Windows reports 31.84 GiB usable physical memory. NVIDIA reports an RTX 3060 with 12,288 MiB VRAM. The local demo uses a separate Java client and a loopback server, both running during the pack test.

| System-wide reading | Demo plus desktop | Most constrained reading during pack launch |
|---|---:|---:|
| Available physical RAM | 10.16 GiB | 7.34 GiB |
| Remaining system commit capacity | 8.48 GiB | 5.06 GiB |
| Free VRAM | 10,053 MiB | 9,690 MiB |

[Raw samples](evidence/resources.csv) were taken about once a second over 67 seconds with Windows GlobalMemoryStatusEx and nvidia-smi. The second client reached the title screen with a 6 GiB Java heap cap and closed. The difference includes other programs. This doesn't measure in-world chunks, shaders, two modded players, frame times or inference. A local crash report for the pack recorded a 16,224 MiB heap ceiling. A ceiling is not a reservation. Avoid assuming two such heaps can grow to their limits simultaneously.

The original Python Laya checkpoint is already cached. [Local timings](evidence/reflex.txt) used offline inference with OMP and MKL thread limits of two and a repeated state with 18 health, full food and no enemies. Laya chose flee and emitted a calibration warning. With this setup its seconds-long calls miss the 50 ms tick budget. The Python rule baseline chose continue in under 1 ms. The live client runs Java controls independently of both. This test measures a router, not conversational generation.

## Model shortlist

| Model | Ollama listed package size | Published BFCL-V4 | Role to test |
|---|---:|---:|---|
| Qwen3.5 0.8B | 1.2–1.3 GB | 25.3 | Classify simple requests and compare against rules |
| Qwen3.5 2B | 2.7–3.1 GB | 43.6 | First trial for supported goal choice and short chat |
| Qwen3.5 4B | 3.3–4.0 GB | 50.3 | Try if 2B fails multi-turn context or tool selection |
| Qwen3.5 9B | 6.6–7.6 GB | 66.1 | Defer until in-world headroom is proven |

[Ollama sizes](https://ollama.com/library/qwen3.5) describe packages. Runtime buffers, context, quantization, driver allocations and CPU offload change the actual footprint. [Small-model results](https://huggingface.co/Qwen/Qwen3.5-2B) and [larger-model results](https://huggingface.co/Qwen/Qwen3.5-4B) are vendor function-calling benchmarks. They do not predict Minecraft completion rates or the speed of a specific quantization. Also compare [Qwen3 4B text-only](https://ollama.com/library/qwen3) at 2.5 GB if memory is tight. [Gemma 4 E2B](https://ollama.com/library/gemma4/tags) is listed at 4.6–7.5 GB, so the smaller active parameter count doesn't guarantee a smaller package.

The 2B model gains 18.3 BFCL points over 0.8B. The next step gains 6.7 more. The 4B package is only about 0.6–0.9 GB larger than 2B at the corresponding ends of the ranges, so it is worth testing both. Treat 2B as the first size to try, not a certification. With only 5.06 GiB of remaining commit capacity at the lowest observed point, even 2B merits a monitored test. Use a single GPU-resident instance if it fits and avoid loading the separate Laya stack. The Laya median over five warm runs was 4,612 ms on this setup.

## Local gameplay evidence

In the private peaceful Java world, the Fabric client [crafted a pickaxe and earned Stone Age](evidence/outing.txt). Its first quarry route left it trapped. After a code change and restart it [used seven blocks to climb out, replenished its cobblestone and placed a small shelter](evidence/building.txt). The shelter has a one-block interior, a doorway and overhead cover. This was an engineered sequence across restarts. The model did not invent the building or learn the escape. No generative model ran in these tests. The full pack was only verified through the title screen. The survival sequence is limited to the isolated live demo.

## Lessons from gameplay research

- [Voyager](https://arxiv.org/abs/2305.16291) used GPT-4, an expanding library of skills, a curriculum and feedback. It reported 3.3 times as many distinct items as its comparison baseline. Give Steve reusable skills with explicit success checks. The study does not establish equivalent performance from a tiny model.
- [Dreamer 4](https://arxiv.org/abs/2509.24527) learned a Minecraft diamond policy using offline data and simulated experience. Training such a policy is a different investment from running a downloaded chat model.
- [MineExplorer](https://arxiv.org/abs/2605.30931) found that hidden prerequisites made long tasks much harder even for strong models. Keep prerequisites such as logs, sticks, tool tier, reachable ground and an exit route in game code.
- [The Gemini 4 Argon team report](https://arxiv.org/abs/2610.22319) describes four agents defeating the dragon in 27 hours and 14 minutes with 605 deaths. This demonstrates long-running collaboration with a different stack. It doesn't measure independent friendship or single-GPU play.

## Proposed minimum loop

1. At game speed, check hazards, aim, move, mine, pick up drops, place blocks and validate results. Keep a route out of a quarry. Stop retrying an unchanged action after a bounded number of failures.
2. Maintain one active project, the next missing prerequisite, remembered locations, recent events and what rxdr is doing. Rank projects by unmet needs, novelty, personal preferences and nearby opportunities. Include a social option without forcing Steve to follow.
3. Ask the model asynchronously after a meaningful event, a message or a failed plan. Send a small structured observation. Start with one request in flight, 2,048–4,096 tokens of context, a short reply and a single loaded model. Use [schema-constrained responses](https://docs.ollama.com/capabilities/structured-outputs) and [monitor context memory](https://docs.ollama.com/context-length). Only offer skills with satisfiable prerequisites. Verify that the situation still matches before acting. Never execute model text as code.
4. Verify inventory and world changes, then update memory. A model saying it completed a house is insufficient. Leave screen vision off unless a specific modded UI lacks structured data.

The current optional Mind connector only proposes social and exploration activities. The local survival project is deterministic and separate. Connecting verified mining and building skills to model-selected projects is a further integration step.

## How to find the smallest acceptable model

Use the same three seeds and two 20-minute runs per seed for each candidate and the no-model control. Include a coast, forest and steep terrain. Run once with rxdr absent, then interrupt with a greeting, a request and a refusal. Keep the loadout, settings and available skills fixed. Log seeds, outcomes and timings.

Suggested acceptance criteria, not current results:

- Complete a tool, mine stone and build usable cover in at least five of six runs. Verify the inventory, a roof, a clear entrance and a walkable exit.
- Recover from a blocked route or missing material within 30 seconds. Never break a protected build. Do not count survival on peaceful as combat competence.
- Correctly answer at least eight of ten questions about shared events, respect a declined invitation and resume an interrupted goal without prompting.
- Compare blind ratings by rxdr for initiative, relevance and repetition. Keep the smaller model if it feels as good.
- Under actual dual-client load target a warm chat response within 3 seconds at p95, less than 10% loss of the player's 1% low FPS, at least 3 GiB available RAM and 2 GiB free VRAM. Check commit headroom as well. If memory gets tight, reduce the second client's render distance, cap its FPS and disable shaders before increasing model size.
