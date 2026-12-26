# Steve Companion for Fabric 1.21.1

Steve runs in his own Java Edition client. The original Python and Mineflayer experiment stays separate. You can leave both of those processes off.

## First outing

On this PC the game directory is already prepared at `C:\Users\User\Minecraft Steve\Steve Game`. In the Minecraft launcher that CurseForge opens, create a separate installation using `fabric-loader-0.19.3-1.21.1`, set Game Directory to that folder and allocate enough memory for the pack. Start at step 3 below. The saved multiplayer entry is Dungeon Heroes. This directory is local to this PC and includes copies of your configs, so keep it private.

If you prefer to set up another CurseForge profile yourself, start at step 1.

1. Duplicate the working Dungeon Heroes PLUS Dev profile in CurseForge. Use the same mods and configs as the working player client. The mods folder at the project root contains a partial update.
2. Add only [Steve-Client-0.1.0.jar](build/libs/Steve-Client-0.1.0.jar) to the duplicate's mods folder. Keep Fabric API installed. Leave the server alone.
3. Launch the duplicate using a separate Minecraft account. Join the same server as rxdr. Put normal food in Steve's hotbar. Start somewhere safe. Steve uses the account's actual name.
4. In Steve's window press F8 once. The action bar shows his activity, boredom and joy. Rebind Steve autonomy in Controls if F8 conflicts. Press again to release control. Steve refuses to take over rxdr. Menus pause his controls, and death or disconnect switches them off. For background play, disable pause on lost focus with F3+P and keep the client ticking.
5. From rxdr, type `Steve, mood`, `Steve, remember`, `Steve, tag`, `Steve, explore`, `Steve, come` or `Steve, wait` in normal chat. Answer invitations with `Steve, yes` or `Steve, no` within 30 seconds. Crouch facing him within five blocks to say hi. Replies use /msg rxdr. Server chat formatting and private-message permissions can affect this.

## What he does on his own

Once enabled Steve plays even if rxdr logs off. He explores nearby ground and keeps a wildlife journal. The first sighting of each species within five blocks is saved with coordinates, with a 30-second cooldown between entries. He can suggest an outing or a 25-second game of tag. Give him three seconds and then get within 2.2 blocks. Accepting and declining invitations changes the relative odds of his next suggestion. The journal, preferences and two recent moments live under config/steve in his instance. Delete his properties file while the client is closed to reset them.

He reads loaded entities, line of sight, hunger, health and hotbar data. A short ground search guides camera turns, jumps and forward movement. He tries to eat, strike a targeted hostile in reach or retreat from a creeper or when hurt. He can get stuck, fall, die or lose items. He doesn't mine, build, manage menus, understand every modded attack or find long routes home. Keep valuables elsewhere while testing.

## Qwen3-VL 4B and the live journal

Run `Enable Qwen 4B.cmd` from the project folder. It uses the Windows package manager to install Ollama for the current user if needed, downloads `qwen3-vl:4b` and checks a local reply. The running client retries automatically. It uses a 2,048-token context, a cached system prompt with empty `<think>` prefill, structured JSON outputs, and grounded world observations (biome, day phase, weather, nearby blocks/entities, camp distance, inventory, and recent memories). By default it runs text-only to avoid screenshot hallucinations and KV-cache bloat; pass `-Dsteve.vision=true` (or `STEVE_VISION=1` with `live.py`) to attach downscaled 480p JPEG frames. You can also override the local Ollama model with `-Dsteve.model=<tag>` (or `STEVE_MODEL`). When Qwen is unavailable, the built-in controller continues to play. Open http://127.0.0.1:18485/ and refresh once after a viewer update.

The journal is a read-only list of public game events, goals, remembered outcomes and short model captions. Only entries marked Qwen3-VL 4B come from the language model. Built-in plans and memories can appear while Qwen is offline. The game sends directed chat and selected game observations to the local Ollama endpoint (`127.0.0.1:11434`). The journal records Steve's outgoing messages and can contain world coordinates. Its append-only file is `build/record/client/steve-journal.jsonl`. The page shows the latest 60 entries.

The private live session runs via `live.py` and its separate test harness, with a loopback-only server. It can harvest wood, craft tools, dig, build a small shelter, set up a furnace and scout around camp. Those world-changing routines only run in this demo. Use `Stop Steve Live.cmd` to close it. The ordinary client JAR doesn't open a viewer or automatically change blocks on a remote server.

## Development

Use Java 21 and `gradlew.bat build`. On this computer `offline.py` builds and runs `BrainTest` from the existing Pantheon development caches; pass `offline.py --install` to also sync `Steve-Client-0.1.0.jar` into `Steve Game\mods\`. `smoke.py` runs a separate Fabric test probe with a local loopback world. Never install the probe on a play client.
