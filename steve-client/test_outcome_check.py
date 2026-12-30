from outcome_check import differences, measure


def test_respawn_and_bad_food_do_not_count():
    m = measure({"minecraft:custom": {"minecraft:deaths": 3}, "minecraft:used": {"minecraft:rotten_flesh": 4}},
                {"minecraft:husbandry/balanced_diet": {"criteria": {"rotten_flesh": "time"}}})
    assert m["food_used"] == m["confirmed_food_types"] == 0
    assert m["deaths"] == 3 and m["rotten_flesh_used"] == 4


def test_different_stages_are_independent():
    m = measure({"minecraft:killed": {"minecraft:sheep": 2, "minecraft:zombie": 5},
                 "minecraft:crafted": {"minecraft:cooked_mutton": 3},
                 "minecraft:used": {"minecraft:wheat_seeds": 1, "minecraft:cooked_mutton": 2}},
                {"minecraft:husbandry/plant_seed": {"done": True}})
    assert (m["livestock_kills"], m["cooked_meat_collected"], m["food_used"]) == (2, 3, 2)
    assert m["wheat_seeds_used"] == 1 and m["wheat_collected"] == 0
    assert m["husbandry/plant_seed"] == 1 and m["end/kill_dragon"] == 0


def test_baseline_and_resets():
    def sample(n):
        return {"server": "local", "uuid": "a", "totals": {"food_used": n}}
    assert differences({}, sample(2)) == differences(sample(2), sample(0)) == {}
    assert differences(sample(1), sample(3)) == {"food_used": 2}
    assert differences(sample(1), dict(sample(2), uuid="b")) == {}


def test_ranching_and_bread_counters():
    m = measure({"minecraft:custom": {"minecraft:animals_bred": 3},
                 "minecraft:crafted": {"minecraft:bread": 4},
                 "minecraft:picked_up": {"minecraft:beef": 6, "minecraft:cooked_beef": 2, "minecraft:leather": 5}},
                {})
    assert m["animals_bred"] == 3
    assert m["bread_crafted"] == 4
    assert m["beef_collected"] == 8
    assert m["leather_collected"] == 5
