# Companion gameplay benchmarks

These are proposed evaluation criteria. Do not put them in the agent's instructions as a fixed itinerary. Give the player room to improvise and change projects. Test with ordinary survival actions and record help from other players.

## Evidence from the local modded world

Eine, 31 December 2026, Bangkok time. Hard difficulty with inventory retained on death. This run measures development progress. It cannot establish fresh-world survival competence. The 13:46 server save records 21 deaths, 109 wheat collected, 34 bread crafted, two breeding events, 19 sleeps, 27 stone picks, three iron picks and 17 iron ingots. Armor, diamond, Nether, End and dragon advancements were all absent. A repeated craft can indicate lost tools or wasted material. Count equipped gear and available reserves.

At 06:37 the save had 1,710 stone mined and nine iron ore. By 13:49 the latest reading had 3,924 stone and 20 iron ore. That interval yielded 11 iron ore for 2,214 stone, about 0.50 iron ore per 100 stone across all activities. This is an aggregate, not evidence for either mining method. Earlier cave trips included a timed-out retreat and several safe returns with zero measured ore gain. The diary held a farm and two homes across restarts. The old home from day nine still lacked a verified later visit at 11:39.

## Next experiments

1. **Resource decisions.** Compare at least five cave trips and five excavated routes under similar gear and terrain. Record initial and ending inventory, active time, torches confirmed, lowest block light, ore gained by type, durability spent, return distance and deaths. Use needed materials delivered per active minute. Record failed attempts and trips with no gain. Separate light already present from light the agent placed. Reconsider a route after two fruitless trips and record the evidence for switching.
2. **Turn materials into usable equipment.** Verify armor on the character, a working pick and a reserve for the next outing. Check every transfer from drop through furnace, inventory, storage and equipped slot. Record duplicate stations and tool breakages per hour. Prioritize reducing avoidable wear and walking back via existing passages.
3. **Independent choices.** Observe a self-chosen trip beyond the previous 240-block range, a return to a remembered base and resumption of a paused project after a restart. Test two bases in the same dimension and another dimension. Check that the agent distinguishes remembered stock from currently observed stock. Only call a return nostalgic when a voluntary choice and its stated reason support that interpretation.
4. **Home life.** Verify repeated harvest and replant cycles, an intact home with usable door and bed, and a bounded pen with two adults and a calf. Inspect the world after a night away. Evaluate a freely designed build on a second terrain type. Test conversation with rxdr during an outing and resumption after the interruption.
5. **Transfer and completion.** Demonstrate diamond mining, safe Nether entry and return, blaze and pearl acquisition, stronghold navigation, End entry and an independent dragon kill. Repeat from fresh seeds with normal death drops, including the modpack. Proposed consistency target is three consecutive unaided completions. Track deaths, active time and human interventions on every attempt.

## Independent verification

Use the local server statistics, saved blocks, advancements and inventory. Cross-check skill completion against actual deltas. Compare timestamps across restarts before crediting a result. Keep all world inspection outside the player's observation and planning inputs. Exclude generated narration as proof. The local run collects snapshots under `build/record/check-eine/` with `outcome_check.py`.

## Field evidence on 2026-12-31 (Eine, modded, Bangkok time)

- 16:30 cave trial gained two raw iron and placed lights. Count as partial because the goal changed before a verified exit. Retain later zero-yield trips in the sample.
- 20:18 server skill data confirmed a class purchase and a weapon purchase.
- Day 75, 20:46:52 selected move:range after failing to find a pasture site. Position samples reached 277 m horizontally from the farm at 20:47:15. The diary records return within 22 m. Sleep rose from 48 to 49 and wheat harvested from 214 to 216 by 21:01. One successful long trip. Growth while away and a nostalgic return remain unverified.
- Day 76 at 21:01, 46 iron ore mined and seven iron picks crafted, armor score still two. Verify equipment actually worn and retained. Progression and a bounded, stocked pasture remain open.

## Overnight results on 2027-01-01 (same local world)

- Day 82, deliberate move:base_2 reached the day 9 home again after 28 days. The stated purpose was sleep. A later outing reached 403 m from origin and ended at another known home. A separate 316 m outing ended back at the farm with no death, but required several development restarts and cliff recovery changes. Require two further long trips without intervention, including one for supplies. Revisit motivation remains unconfirmed.
- Day 99, equipped Paladin boots and leggings plus iron helmet and chestplate, armor score 15, shield and iron pick. Inventory and equipment verified in the save.
- Day 101, first diamond mined and held. Drowned on the way out at 03:43, retaining the diamond via keepInventory. Failed return. Require delivery without dying or manual rescue, a diamond pick and a second independent run before treating progression as reliable.
- Day 122, 27 deaths and 75 sleeps, still no confirmed bounded pasture, diamond pick or Nether entry. Prioritize repeatable extraction and return, safe destination selection and successful construction. Keep the live main server out of testing.
