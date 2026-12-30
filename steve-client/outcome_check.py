"""Read-only validation against Minecraft's local server saves, independent of model captions."""
import argparse
import json
import time
from datetime import datetime
from pathlib import Path
from uuid import UUID

# Conservative vanilla evidence. Unknown/modded foods are unclassified, never inferred from hunger.
FOOD = set("""apple baked_potato beef beetroot beetroot_soup bread carrot chorus_fruit
cooked_beef cooked_chicken cooked_cod cooked_mutton cooked_porkchop cooked_rabbit cooked_salmon
cod cookie dried_kelp enchanted_golden_apple glow_berries golden_apple golden_carrot honey_bottle
melon_slice mushroom_stew mutton porkchop potato pumpkin_pie rabbit rabbit_stew salmon
sweet_berries tropical_fish""".split())
LIVESTOCK = set("cow sheep chicken pig rabbit".split())
COOKED = {item for item in FOOD if item.startswith("cooked_")}


def measure(stats, advancements):
    def count(group, items):
        data = stats.get("minecraft:" + group, {})
        return sum(data.get("minecraft:" + item, 0) for item in items)

    def done(key):
        return advancements.get("minecraft:" + key, {}).get("done") is True

    values = {"play_ticks": count("custom", ["play_time"]), "deaths": count("custom", ["deaths"]),
              "livestock_kills": count("killed", LIVESTOCK), "food_picked_up": count("picked_up", FOOD),
              "cooked_meat_collected": count("crafted", COOKED), "food_used": count("used", FOOD),
              "rotten_flesh_used": count("used", ["rotten_flesh"]),
              "wheat_seeds_used": count("used", ["wheat_seeds"]), "wheat_collected": count("picked_up", ["wheat"]),
              "bread_crafted": count("crafted", ["bread"]),
              "animals_bred": count("custom", ["animals_bred"]),
              "beef_collected": count("picked_up", ["beef", "cooked_beef"]),
              "leather_collected": count("picked_up", ["leather"]),
              "bed_sleeps": count("custom", ["sleep_in_bed"])}
    for item in ("stone_pickaxe", "iron_ingot", "iron_pickaxe", "shield", "iron_boots",
                 "iron_leggings", "iron_chestplate", "iron_helmet", "crafting_table", "furnace", "chest"):
        values["crafted_" + item] = count("crafted", [item])
    for key in ("husbandry/plant_seed", "story/obtain_armor", "story/mine_diamond", "story/enter_the_nether",
                "story/enter_the_end", "end/kill_dragon"):
        values[key] = int(done(key))
    criteria = advancements.get("minecraft:husbandry/balanced_diet", {}).get("criteria", {})
    values["confirmed_food_types"] = len(FOOD.intersection(criteria))
    return values


def read_save(server, name):
    cache = json.loads((server / "usercache.json").read_text(encoding="utf-8"))
    uid = str(UUID(next(entry["uuid"] for entry in cache if entry["name"].casefold() == name.casefold())))
    world = server / "world"
    files = [world / folder / (uid + ".json") for folder in ("stats", "advancements")]
    stamps = [p.stat().st_mtime_ns for p in files]
    data, advancements = [json.loads(p.read_text(encoding="utf-8")) for p in files]
    if stamps != [p.stat().st_mtime_ns for p in files]:
        raise ValueError("save in progress")
    stats = data["stats"]
    if not stats.get("minecraft:custom", {}).get("minecraft:play_time"):
        raise ValueError("missing play time")
    return {"player": name, "uuid": uid, "server": str(server.resolve()),
            "saved": [datetime.fromtimestamp(t / 1e9).isoformat(timespec="seconds") for t in stamps],
            "totals": measure(stats, advancements)}


def differences(old, new):
    if not old or any(old.get(k) != new[k] for k in ("server", "uuid")):
        return {}
    before, after = old["totals"], new["totals"]
    if any(after[k] < v for k, v in before.items() if k in after):
        return {}
    return {k: v - before[k] for k, v in after.items() if k in before and v > before[k]}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--server", type=Path, required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--watch", action="store_true")
    args = parser.parse_args()
    output = args.output
    if output.resolve().is_relative_to(args.server.resolve()):
        parser.error("write reports outside the server directory")
    output.mkdir(exist_ok=True, parents=True)
    report = output / "outcomes.json"
    events = output / "changes.jsonl"
    while True:
        try:
            current = read_save(args.server, args.name)
            old = json.loads(report.read_text(encoding="utf-8")) if report.exists() else {}
            if old.get("saved") != current["saved"] or old.get("totals") != current["totals"]:
                current["gains"] = differences(old, current)
                tmp = report.with_suffix(".tmp")
                tmp.write_text(json.dumps(current, indent=2), encoding="utf-8")
                tmp.replace(report)
                with events.open("a", encoding="utf-8") as out:
                    out.write(json.dumps(current) + "\n")
        except (OSError, ValueError, StopIteration, KeyError) as exc:
            if not args.watch:
                raise
            print("Waiting for complete save", repr(exc), flush=True)
        if not args.watch or (output / "stop").exists():
            break
        time.sleep(60)


if __name__ == "__main__":
    main()
