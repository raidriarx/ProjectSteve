package companion;

import java.util.*;
import net.fabricmc.fabric.api.registry.FuelRegistry;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.*;
import net.minecraft.recipe.*;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.CraftingScreenHandler;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Identifier;

/**
 * Universal recipe, smelting, fuel, and equipment-dominance engine reading Minecraft's live
 * RecipeManager and Fabric's FuelRegistry (vanilla + all mods, zero hard-coded grids!).
 */
final class RecipeEngine {
    record RecipePlan(Item output,int width,int height,List<Ingredient> ingredients,boolean shaped) {
        boolean fits2x2() {
            if(shaped) return width<=2 && height<=2;
            int nonEmpty=0;
            for(var ing:ingredients) if(!ing.isEmpty()) nonEmpty++;
            return nonEmpty<=4;
        }
    }

    /** Universal harvest tier via vanilla/modded block suitability (4=obsidian/diamond+, 3=diamond_ore/iron, 2=iron_ore/stone, 1=stone/wood, 0=none). */
    static int harvestTier(ItemStack stack) {
        if(stack==null || stack.isEmpty()) return 0;
        if(stack.isSuitableFor(Blocks.OBSIDIAN.getDefaultState())) return 4;
        if(stack.isSuitableFor(Blocks.DIAMOND_ORE.getDefaultState())) return 3;
        if(stack.isSuitableFor(Blocks.IRON_ORE.getDefaultState())) return 2;
        if(stack.isSuitableFor(Blocks.STONE.getDefaultState())) return 1;
        return 0;
    }

    static float durabilityRatio(ItemStack stack) {
        if(stack==null || stack.isEmpty() || !stack.isDamageable()) return 1.0f;
        int max=Math.max(1,stack.getMaxDamage());
        return 1.0f-(float)stack.getDamage()/max;
    }

    /** True if Steve already owns an equal-or-better non-nearly-broken item in the same equipment class/slot. */
    static boolean isDominatedEquipment(PlayerEntity p,ItemStack candidate) {
        if(p==null || candidate==null || candidate.isEmpty()) return false;
        Item item=candidate.getItem();
        if(item instanceof ShieldItem) {
            if(p.getOffHandStack().getItem() instanceof ShieldItem && durabilityRatio(p.getOffHandStack())>0.25f) return true;
            for(var s:p.getInventory().main)
                if(s.getItem() instanceof ShieldItem && durabilityRatio(s)>0.25f) return true;
            return false;
        }
        if(item instanceof ArmorItem candArmor) {
            EquipmentSlot slot=candArmor.getSlotType();
            ItemStack worn=p.getEquippedStack(slot);
            if(worn.getItem() instanceof ArmorItem wornArmor && durabilityRatio(worn)>0.25f &&
               wornArmor.getProtection()>=candArmor.getProtection()) return true;
            for(var s:p.getInventory().main) {
                if(s.getItem() instanceof ArmorItem a && a.getSlotType()==slot && durabilityRatio(s)>0.25f &&
                   a.getProtection()>=candArmor.getProtection()) return true;
            }
            return false;
        }
        if(item instanceof PickaxeItem || item instanceof AxeItem || item instanceof ShovelItem || item instanceof HoeItem) {
            int candTier=toolMaterialRank(candidate);
            for(var s:p.getInventory().main) {
                if(s.isEmpty() || s.getItem().getClass()!=item.getClass()) continue;
                int heldTier=toolMaterialRank(s);
                // Never downgrade to a strictly weaker tool (e.g. wooden_axe while holding a worn stone_axe!);
                // same-tier replacement is allowed once durability drops <=25%.
                if(heldTier>candTier && durabilityRatio(s)>0.05f) return true;
                if(heldTier>=candTier && durabilityRatio(s)>0.25f) return true;
            }
            return false;
        }
        if(item instanceof SwordItem) {
            double candDmg=weaponRank(candidate);
            for(var s:p.getInventory().main) {
                if(s.isEmpty() || !(s.getItem() instanceof SwordItem) || durabilityRatio(s)<=0.25f) continue;
                if(weaponRank(s)>=candDmg) return true;
            }
            return false;
        }
        // Universal deduplication for all other non-stackable gear/wands/weapons/utilities (vanilla + modded!):
        if(candidate.getMaxCount()==1) {
            if(p.getOffHandStack().isOf(item) && durabilityRatio(p.getOffHandStack())>0.25f) return true;
            for(var s:p.getInventory().main) {
                if(s.isOf(item) && durabilityRatio(s)>0.25f) return true;
            }
        }
        return false;
    }

    private static int toolMaterialRank(ItemStack stack) {
        if(stack.getItem() instanceof ToolItem ti) {
            var mat=ti.getMaterial();
            return Math.round(mat.getMiningSpeedMultiplier()*10f)+(int)mat.getAttackDamage()*5+mat.getDurability()/100;
        }
        return harvestTier(stack)*20;
    }

    private static double weaponRank(ItemStack stack) {
        if(stack.getItem() instanceof ToolItem ti) return ti.getMaterial().getAttackDamage()+ti.getMaterial().getDurability()/500.0;
        return 0.0;
    }

    /** Universal fuel burn time in ticks via Fabric FuelRegistry, strictly excluding tools, weapons, armor, wool, and camp stations! */
    static int fuelBurnTime(ItemStack stack) {
        if(stack==null || stack.isEmpty()) return 0;
        Item item=stack.getItem();
        if(item instanceof ToolItem || item instanceof ArmorItem || item instanceof BowItem ||
           item instanceof CrossbowItem || item instanceof ShieldItem) return 0;
        if(stack.isIn(ItemTags.BEDS) || stack.isIn(ItemTags.WOOL) ||
           item==Items.CRAFTING_TABLE || item==Items.CHEST ||
           item==Items.BARREL || item==Items.TRAPPED_CHEST || item==Items.JUKEBOX || item==Items.NOTE_BLOCK) return 0;
        Integer time=FuelRegistry.INSTANCE.get(item);
        return time==null?0:time;
    }

    /** Preference score for choosing which fuel to burn first (coal/charcoal > blaze/kelp > planks > sticks > logs > fences/gates). */
    static int fuelPriority(ItemStack stack) {
        int burn=fuelBurnTime(stack);
        if(burn<=0) return -1;
        Item item=stack.getItem();
        if(item==Items.COAL || item==Items.CHARCOAL) return 1000;
        if(item==Items.BLAZE_ROD || item==Items.DRIED_KELP_BLOCK || item==Items.COAL_BLOCK) return 900;
        if(stack.isIn(ItemTags.PLANKS)) return 500;
        if(item==Items.STICK || item==Items.BAMBOO) return 400;
        if(stack.isIn(ItemTags.LOGS)) return 200;
        if(stack.isIn(ItemTags.FENCES) || stack.isIn(ItemTags.FENCE_GATES) ||
           stack.isIn(ItemTags.WOODEN_DOORS) || stack.isIn(ItemTags.WOODEN_TRAPDOORS) ||
           stack.isIn(ItemTags.SIGNS) || stack.isIn(ItemTags.BOATS)) return 100;
        return 300;
    }

    static boolean hasUsableFuel(MinecraftClient c) {
        if(c.player==null) return false;
        for(var s:c.player.getInventory().main) if(fuelBurnTime(s)>0) return true;
        return false;
    }

    /** Resolves an item name/alias or registry ID (e.g. "bed", "oak_planks", "stone_sword", "paladins:iron_claymore"). */
    static Item resolveItem(MinecraftClient c,String query) {
        if(query==null || query.isBlank()) return null;
        String clean=query.toLowerCase(Locale.ROOT).strip().replace(' ','_');
        if(clean.equals("planks") || clean.equals("wood_planks")) return matchingPlankFromBag(c);
        if(clean.equals("bed")) return matchingBedFromBag(c);

        Identifier exact=Identifier.tryParse(clean.contains(":")?clean:"minecraft:"+clean);
        if(exact!=null && Registries.ITEM.containsId(exact)) {
            var item=Registries.ITEM.get(exact);
            if(item!=Items.AIR) return item;
        }
        for(var id:Registries.ITEM.getIds())
            if(id.getPath().equals(clean) || id.toString().equals(clean)) return Registries.ITEM.get(id);
        for(var id:Registries.ITEM.getIds())
            if(id.getPath().contains(clean)) return Registries.ITEM.get(id);
        return null;
    }

    private static Item matchingPlankFromBag(MinecraftClient c) {
        if(c!=null && c.world!=null && c.player!=null) {
            var reg=c.world.getRegistryManager();
            for(var entry:c.world.getRecipeManager().listAllOfType(RecipeType.CRAFTING)) {
                var out=entry.value().getResult(reg);
                if(out.isIn(ItemTags.PLANKS)) {
                    var plan=toPlan(out.getItem(),entry.value());
                    if(plan!=null && hasAllIngredients(c,plan)) return out.getItem();
                }
            }
        }
        return Items.OAK_PLANKS;
    }

    private static Item matchingBedFromBag(MinecraftClient c) {
        if(c!=null && c.world!=null && c.player!=null) {
            var reg=c.world.getRegistryManager();
            for(var entry:c.world.getRecipeManager().listAllOfType(RecipeType.CRAFTING)) {
                var out=entry.value().getResult(reg);
                if(out.isIn(ItemTags.BEDS)) {
                    var plan=toPlan(out.getItem(),entry.value());
                    if(plan!=null && hasAllIngredients(c,plan)) return out.getItem();
                }
            }
        }
        return Items.WHITE_BED;
    }

    static RecipePlan findDirectCraftable(MinecraftClient c,Item targetItem) {
        if(c.world==null || c.player==null || targetItem==null || targetItem==Items.AIR) return null;
        var reg=c.world.getRegistryManager();
        for(var entry:c.world.getRecipeManager().listAllOfType(RecipeType.CRAFTING)) {
            var recipe=entry.value();
            ItemStack result=recipe.getResult(reg);
            if(!result.isOf(targetItem)) continue;
            RecipePlan plan=toPlan(targetItem,recipe);
            if(plan!=null && hasAllIngredients(c,plan)) return plan;
        }
        return null;
    }

    static RecipePlan findNextCraftStep(MinecraftClient c,Item targetItem) {
        var direct=findDirectCraftable(c,targetItem);
        if(direct!=null) return direct;
        if(c.world==null || c.player==null || targetItem==null || targetItem==Items.AIR) return null;

        var reg=c.world.getRegistryManager();
        for(var entry:c.world.getRecipeManager().listAllOfType(RecipeType.CRAFTING)) {
            var recipe=entry.value();
            if(!recipe.getResult(reg).isOf(targetItem)) continue;
            var plan=toPlan(targetItem,recipe);
            if(plan==null) continue;
            var missing=findMissingIngredients(c,plan);
            for(var ing:missing) {
                for(var matching:ing.getMatchingStacks()) {
                    if(matching.isOf(targetItem)) continue;
                    var sub=findDirectCraftable(c,matching.getItem());
                    if(sub!=null) return sub;
                    for(var subEntry:c.world.getRecipeManager().listAllOfType(RecipeType.CRAFTING)) {
                        if(!subEntry.value().getResult(reg).isOf(matching.getItem())) continue;
                        var subPlan=toPlan(matching.getItem(),subEntry.value());
                        if(subPlan==null) continue;
                        for(var subMiss:findMissingIngredients(c,subPlan)) {
                            for(var subMatch:subMiss.getMatchingStacks()) {
                                var leaf=findDirectCraftable(c,subMatch.getItem());
                                if(leaf!=null) return leaf;
                            }
                        }
                    }
                }
            }
        }
        return null;
    }

    static String describeMissing(MinecraftClient c,Item targetItem) {
        if(c.world==null || c.player==null || targetItem==null) return "unknown item";
        var reg=c.world.getRegistryManager();
        for(var entry:c.world.getRecipeManager().listAllOfType(RecipeType.CRAFTING)) {
            if(!entry.value().getResult(reg).isOf(targetItem)) continue;
            var plan=toPlan(targetItem,entry.value());
            if(plan==null) continue;
            var missing=findMissingIngredients(c,plan);
            var names=new LinkedHashSet<String>();
            for(var ing:missing) {
                var stacks=ing.getMatchingStacks();
                if(stacks.length>0) names.add(Registries.ITEM.getId(stacks[0].getItem()).getPath());
            }
            if(!names.isEmpty()) return "missing "+String.join(", ",names);
        }
        return "no matching recipe";
    }

    /**
     * Returns top non-dominated craftable items directly from Minecraft's RecipeManager,
     * pruned by universal equipment dominance and station deduplication (zero hard-coded quest rails!).
     */
    static List<String> craftableNow(MinecraftClient c,boolean hasLocalWorkbench,
                                     boolean hasNearTable,boolean hasNearFurnace,boolean hasNearBed,boolean hasNearChest,
                                     int maxItems) {
        return craftableNow(c,hasLocalWorkbench,hasNearTable,hasNearFurnace,hasNearBed,hasNearChest,maxItems,Map.of());
    }

    static List<String> craftableNow(MinecraftClient c,boolean hasLocalWorkbench,
                                     boolean hasNearTable,boolean hasNearFurnace,boolean hasNearBed,boolean hasNearChest,
                                     int maxItems,Map<String,Integer> buildNeeds) {
        if(c.world==null || c.player==null) return List.of();
        var p=c.player;
        var reg=c.world.getRegistryManager();
        var scored=new LinkedHashMap<String,Integer>();
        int sticks=p.getInventory().count(Items.STICK);
        int planks=0;
        for(var s:p.getInventory().main) if(s.isIn(ItemTags.PLANKS)) planks+=s.getCount();
        int torches=p.getInventory().count(Items.TORCH);
        boolean hasTableInBag=p.getInventory().count(Items.CRAFTING_TABLE)>0;
        boolean hasFurnaceInBag=p.getInventory().count(Items.FURNACE)>0;
        boolean hasChestInBag=p.getInventory().count(Items.CHEST)>0 || p.getInventory().count(Items.BARREL)>0;
        boolean hasBedInBag=false;
        int bestPickTier=0;
        int tools=0,uses=0,free=0;
        for(var s:p.getInventory().main) {
            if(s.isEmpty()) free++;
            if(s.getItem() instanceof PickaxeItem && harvestTier(s)>=2) {
                tools++;
                uses=s.isDamageable()?s.getMaxDamage()-s.getDamage():Integer.MAX_VALUE;
            }
            if(s.isIn(ItemTags.BEDS)) hasBedInBag=true;
            if(s.getItem() instanceof PickaxeItem) bestPickTier=Math.max(bestPickTier,harvestTier(s));
        }
        int ironIngots=p.getInventory().count(Items.IRON_INGOT);
        boolean spare=hasLocalWorkbench && torches>=4 && sticks>=2 && p.getInventory().count(Items.COBBLESTONE)>=3 &&
            (ProjectAdvisor.needsSparePick(p.getBlockY(),bestPickTier,uses,tools,ironIngots,free) ||
             ProjectAdvisor.needsDiggingPick(p.getBlockY(),bestPickTier,Combat.totalArmorScore(p),uses,tools,free));
        int diamonds=p.getInventory().count(Items.DIAMOND);
        ItemStack ironSample=new ItemStack(Items.IRON_INGOT);
        ItemStack diamondSample=new ItemStack(Items.DIAMOND);

        for(var entry:c.world.getRecipeManager().listAllOfType(RecipeType.CRAFTING)) {
            var recipe=entry.value();
            ItemStack result=recipe.getResult(reg);
            if(result.isEmpty()) continue;
            var plan=toPlan(result.getItem(),recipe);
            if(plan==null) continue;
            if(!hasLocalWorkbench && !plan.fits2x2()) continue;
            if(!hasAllIngredients(c,plan) && !canCraftWithIntermediates(c,plan)) continue;
            if(!hasAllIngredients(c,plan) && findNextCraftStep(c,result.getItem())==null) continue;
            if(isDominatedEquipment(p,result) && !(spare && result.isOf(Items.STONE_PICKAXE))) continue;

            // Universal progression-mineral conservation (vanilla + 250-mod packs):
            // Never burn scarce early iron ingots or diamonds on 1-2 ingot side-tools/knives/maces before crafting an iron/diamond pickaxe!
            Item outItem=result.getItem();
            if(bestPickTier<3 && ironIngots<5 && !(bestPickTier==2 && outItem instanceof ArmorItem) && !(outItem instanceof PickaxeItem) && !(outItem instanceof ShieldItem)) {
                boolean usesIron=false;
                for(var ing:plan.ingredients()) if(!ing.isEmpty() && ing.test(ironSample)) { usesIron=true; break; }
                if(usesIron) continue;
            }
            if(bestPickTier<4 && diamonds<5 && !(outItem instanceof PickaxeItem)) {
                boolean usesDiamond=false;
                for(var ing:plan.ingredients()) if(!ing.isEmpty() && ing.test(diamondSample)) { usesDiamond=true; break; }
                if(usesDiamond) continue;
            }

            Identifier id=Registries.ITEM.getId(result.getItem());
            String path=id.getPath();
            String fullKey=id.getNamespace().equals("minecraft")?path:id.toString();
            boolean neededForBuild=isNeededForBuild(result,path,buildNeeds);

            // Station & intermediate deduplication (relaxed when the active custom build explicitly needs that material!).
            if(path.equals("crafting_table") && !neededForBuild && (hasNearTable || hasTableInBag)) continue;
            if(path.equals("furnace") && !neededForBuild && (hasNearFurnace || hasFurnaceInBag)) continue;
            if(result.isIn(ItemTags.BEDS) && !neededForBuild && (hasNearBed || hasBedInBag)) continue;
            if((path.equals("chest") || path.equals("barrel")) && !neededForBuild && (hasNearChest || hasChestInBag)) continue;
            if(path.equals("stick") && !neededForBuild && sticks>=8) continue;
            if(result.isIn(ItemTags.PLANKS) && !neededForBuild && planks>=16) continue;
            if(path.equals("torch") && !neededForBuild && torches>=32) continue;

            int freeSlots=0;
            boolean hasSeeds=false, hasHoe=false;
            for(var s:p.getInventory().main) {
                if(s.isEmpty()) freeSlots++;
                else {
                    if(SkillContext.isCropSeed(s)) hasSeeds=true;
                    if(s.getItem() instanceof HoeItem) hasHoe=true;
                }
            }
            int score=categoryUtilityScore(result,id,hasNearTable,hasNearFurnace,hasNearBed,hasNearChest,freeSlots,hasSeeds && !hasHoe);
            if(neededForBuild) score=Math.max(score,90);
            if(spare && result.isOf(Items.STONE_PICKAXE)) score=Math.max(score,99);
            if(score>0) scored.merge(fullKey,score,Math::max);
        }

        return scored.entrySet().stream()
            .sorted((a,b)->Integer.compare(b.getValue(),a.getValue()))
            .limit(maxItems)
            .map(Map.Entry::getKey)
            .toList();
    }

    private static boolean isNeededForBuild(ItemStack result,String path,Map<String,Integer> buildNeeds) {
        if(buildNeeds==null || buildNeeds.isEmpty()) return false;
        if(buildNeeds.getOrDefault(path,0)>0) return true;
        for(var e:buildNeeds.entrySet()) {
            if(e.getValue()<=0) continue;
            String k=e.getKey();
            if(k.endsWith("_planks") && result.isIn(ItemTags.PLANKS)) return true;
            if(k.endsWith("_door") && result.isIn(ItemTags.DOORS)) return true;
            if(k.endsWith("_fence") && result.isIn(ItemTags.FENCES)) return true;
            if(k.endsWith("_fence_gate") && result.isIn(ItemTags.FENCE_GATES)) return true;
            if(k.endsWith("_bed") && result.isIn(ItemTags.BEDS)) return true;
        }
        return false;
    }

    /**
     * General 2-step inventory check (logs -> planks -> sticks) so multi-step CraftSkill targets
     * like crafting_table or stone_pickaxe appear immediately when Steve holds logs + stone!
     */
    private static boolean canCraftWithIntermediates(MinecraftClient c,RecipePlan plan) {
        if(c.player==null) return false;
        var inv=c.player.getInventory().main;
        int[] counts=new int[inv.size()];
        int logs=0, planks=0, sticks=0;
        for(int i=0;i<inv.size();i++) {
            var s=inv.get(i);
            counts[i]=s.getCount();
            if(s.isIn(ItemTags.LOGS)) logs+=s.getCount();
            else if(s.isIn(ItemTags.PLANKS)) planks+=s.getCount();
            else if(s.isOf(Items.STICK)) sticks+=s.getCount();
        }
        int virtualPlanks=planks+logs*4;
        int virtualSticks=sticks;
        int needPlanks=0, needSticks=0;
        for(var ing:plan.ingredients()) {
            if(ing.isEmpty()) continue;
            if(ing.test(new ItemStack(Items.STICK))) { needSticks++; continue; }
            if(ing.test(new ItemStack(Items.OAK_PLANKS)) || ing.test(new ItemStack(Items.BIRCH_PLANKS))) { needPlanks++; continue; }
            boolean matched=false;
            for(int i=0;i<inv.size();i++) {
                if(counts[i]>0 && ing.test(inv.get(i))) { counts[i]--; matched=true; break; }
            }
            if(!matched) return false;
        }
        if(needSticks>virtualSticks) {
            int stickCrafts=(int)Math.ceil((needSticks-virtualSticks)/4.0);
            needPlanks+=stickCrafts*2;
        }
        return virtualPlanks>=needPlanks;
    }

    private static int categoryUtilityScore(ItemStack stack,Identifier id,
                                            boolean hasNearTable,boolean hasNearFurnace,boolean hasNearBed,boolean hasNearChest,
                                            int freeSlots,boolean needsHoeForSeeds) {
        Item item=stack.getItem();
        String path=id.getPath();
        // 1. Direct gear / tool / weapon / armor / shield upgrades (exclude non-wearable AnimalArmorItem like horse/wolf armor!).
        if(item instanceof PickaxeItem) return (harvestTier(stack)>=3?97:90)+toolMaterialRank(stack)/2;
        if(item instanceof SwordItem) return 88+(int)(weaponRank(stack)*4);
        if(item instanceof ArmorItem a && !(item instanceof AnimalArmorItem)) return 86+a.getProtection()*3;
        if(item instanceof ShieldItem) return 89;
        if(item instanceof AxeItem) return 70+toolMaterialRank(stack)/3;
        if(item instanceof HoeItem) return needsHoeForSeeds?85:68;
        if(item instanceof BowItem || item instanceof CrossbowItem) return 72;
        // 2. Essential camp / mining / farming utilities.
        if(path.equals("crafting_table")) return hasNearTable?0:95;
        if(path.equals("furnace")) return hasNearFurnace?0:90;
        if(stack.isIn(ItemTags.BEDS)) return hasNearBed?0:91;
        if(path.equals("torch")) return 86;
        if(path.equals("chest") || path.equals("barrel")) return hasNearChest?0:(freeSlots<=8?94:74);
        if(path.equals("bucket")) return 73;
        if(path.equals("shears")) return 66;
        if(path.equals("bone_meal")) return 82;
        if(path.equals("bread") || stack.contains(DataComponentTypes.FOOD)) return 78;
        // 3. Modded RPG class gear / weapons / spellbooks.
        if(!id.getNamespace().equals("minecraft") &&
           (item instanceof ToolItem || item instanceof ArmorItem || path.contains("staff") || path.contains("wand") ||
            path.contains("spell") || path.contains("hammer") || path.contains("claymore") || path.contains("dagger") || path.contains("spear")))
            return 84;
        // 4. Core crafting intermediates (planks, sticks).
        if(stack.isIn(ItemTags.PLANKS)) return 75;
        if(path.equals("stick")) return 72;
        if(path.equals("enchanting_table") || path.equals("anvil") || path.equals("smithing_table") || path.equals("blast_furnace")) return 76;
        if(path.equals("arrow")) return 45;
        return 0;
    }

    /** Returns registry paths of high-value smeltable items in Steve's inventory sorted by progression/survival priority! */
    static List<String> smeltableInBag(MinecraftClient c) {
        if(c.world==null || c.player==null) return List.of();
        var reg=c.world.getRegistryManager();
        int coal=c.player.getInventory().count(Items.COAL)+c.player.getInventory().count(Items.CHARCOAL);
        int logs=0;
        for(var s:c.player.getInventory().main) if(s.isIn(ItemTags.LOGS)) logs+=s.getCount();
        boolean lowFood=Combat.totalSafeNutrition(c)<12 || c.player.getHungerManager().getFoodLevel()<=14;

        var scored=new LinkedHashMap<String,Integer>();
        for(var stack:c.player.getInventory().main) {
            if(stack.isEmpty() || stack.isDamageable()) continue;
            // Only offer log->charcoal smelting when Steve actually lacks coal and has >= 6 logs!
            if(stack.isIn(ItemTags.LOGS) && (coal>0 || logs<6)) continue;
            for(var entry:c.world.getRecipeManager().listAllOfType(RecipeType.SMELTING)) {
                var out=entry.value().getResult(reg);
                if(out.isEmpty()) continue;
                boolean matches=false;
                for(var ing:entry.value().getIngredients()) if(ing.test(stack)) { matches=true; break; }
                if(!matches) continue;
                String outPath=Registries.ITEM.getId(out.getItem()).getPath();
                String inPath=Registries.ITEM.getId(stack.getItem()).getPath();
                boolean craftsGear=outPath.contains("ingot") && craftsAnyGearOrUtility(c,out);
                boolean isFood=out.contains(DataComponentTypes.FOOD);
                int pri=0;
                if(outPath.equals("iron_ingot") || outPath.equals("diamond") || outPath.equals("netherite_scrap")) pri=100;
                else if(isFood && lowFood) pri=95;
                else if(craftsGear && !outPath.equals("copper_ingot")) pri=88;
                else if(isFood) pri=75;
                else if(craftsGear) pri=70;
                else if(outPath.equals("emerald")) pri=65;
                else if(outPath.equals("charcoal")) pri=55;
                if(pri>0) {
                    scored.merge(inPath,pri,Math::max);
                    break;
                }
            }
        }
        return scored.entrySet().stream()
            .sorted((a,b)->Integer.compare(b.getValue(),a.getValue()))
            .map(Map.Entry::getKey)
            .toList();
    }

    private static final Map<String,Boolean> USEFUL_ORE_CACHE=new HashMap<>();

    /** Universally checks RecipeManager to see if an ore's smelted ingot crafts any gear/utility (or is a gem/coal/redstone/lapis). */
    static boolean isUsefulOreResource(MinecraftClient c,String resourceLabel) {
        if(resourceLabel==null || !resourceLabel.endsWith("_ore")) return true;
        if("coal_ore".equals(resourceLabel) || "iron_ore".equals(resourceLabel) || "diamond_ore".equals(resourceLabel) ||
           "emerald_ore".equals(resourceLabel) || "gold_ore".equals(resourceLabel) || "redstone_ore".equals(resourceLabel) ||
           "lapis_ore".equals(resourceLabel)) return true;
        Boolean cached=USEFUL_ORE_CACHE.get(resourceLabel);
        if(cached!=null) return cached;
        String metal=resourceLabel.substring(0,resourceLabel.length()-"_ore".length());
        Item ingot=resolveItem(c,metal+"_ingot");
        boolean useful=ingot==null || craftsAnyGearOrUtility(c,new ItemStack(ingot));
        USEFUL_ORE_CACHE.put(resourceLabel,useful);
        return useful;
    }

    /** Universally checks RecipeManager to see if an ingot/material actually crafts any tool, weapon, armor, or shield (vanilla + modded!). */
    private static boolean craftsAnyGearOrUtility(MinecraftClient c,ItemStack material) {
        if(c.world==null || material.isEmpty()) return false;
        var reg=c.world.getRegistryManager();
        for(var entry:c.world.getRecipeManager().listAllOfType(RecipeType.CRAFTING)) {
            var res=entry.value().getResult(reg);
            if(res.isEmpty()) continue;
            var item=res.getItem();
            boolean isGear=item instanceof ToolItem || (item instanceof ArmorItem && !(item instanceof AnimalArmorItem)) ||
                item instanceof ShieldItem || item==Items.BUCKET;
            if(!isGear) continue;
            for(var ing:entry.value().getIngredients()) {
                if(ing.test(material)) return true;
            }
        }
        return false;
    }

    static boolean isSmeltable(MinecraftClient c,ItemStack stack) {
        if(c.world==null || stack.isEmpty()) return false;
        for(var entry:c.world.getRecipeManager().listAllOfType(RecipeType.SMELTING)) {
            for(var ing:entry.value().getIngredients()) {
                if(ing.test(stack)) return true;
            }
        }
        return false;
    }

    private static Object cookCacheManager;
    private static final Map<Item,Boolean> COOKS_BETTER_FOOD_CACHE=new HashMap<>();

    /** Universally checks RecipeType.SMELTING: does this food cook into a strictly higher-nutrition safe food (vanilla + modded)? */
    static boolean cooksIntoBetterFood(MinecraftClient c,ItemStack stack) {
        if(c==null || c.world==null || stack.isEmpty()) return false;
        var rawFood=stack.get(DataComponentTypes.FOOD);
        if(rawFood==null) return false;
        var manager=c.world.getRecipeManager();
        if(manager!=cookCacheManager) {
            COOKS_BETTER_FOOD_CACHE.clear();
            cookCacheManager=manager;
        }
        Item item=stack.getItem();
        Boolean cached=COOKS_BETTER_FOOD_CACHE.get(item);
        if(cached!=null) return cached;
        var reg=c.world.getRegistryManager();
        boolean better=false;
        for(var entry:manager.listAllOfType(RecipeType.SMELTING)) {
            var out=entry.value().getResult(reg);
            if(!Combat.isSafeFood(out)) continue;
            var outFood=out.get(DataComponentTypes.FOOD);
            if(outFood==null || outFood.nutrition()<=rawFood.nutrition()) continue;
            for(var ing:entry.value().getIngredients()) {
                if(ing.test(stack)) { better=true; break; }
            }
            if(better) break;
        }
        COOKS_BETTER_FOOD_CACHE.put(item,better);
        return better;
    }

    /** True if the player can reasonably cook raw food soon (has fuel/wood AND a known/carried/craftable furnace). */
    static boolean canCookNowOrAtKnownStation(MinecraftClient c,boolean hasKnownFurnace) {
        if(c==null || c.player==null) return false;
        boolean hasFuel=hasUsableFuel(c);
        int stone=0;
        boolean hasFurnace=hasKnownFurnace;
        for(var s:c.player.getInventory().main) {
            if(s.isEmpty()) continue;
            if(!hasFuel && (s.isIn(ItemTags.LOGS) || s.isIn(ItemTags.PLANKS))) hasFuel=true;
            if(s.isOf(Items.FURNACE)) hasFurnace=true;
            if(s.isOf(Items.COBBLESTONE) || s.isOf(Items.COBBLED_DEEPSLATE)) stone+=s.getCount();
        }
        return hasFuel && (hasFurnace || stone>=8);
    }

    /** Counts raw food items in inventory whose RecipeType.SMELTING output is edible (vanilla + modded!). */
    static int countSmeltableFood(MinecraftClient c) {
        if(c.world==null || c.player==null) return 0;
        var reg=c.world.getRegistryManager();
        int total=0;
        for(var stack:c.player.getInventory().main) {
            if(stack.isEmpty()) continue;
            for(var entry:c.world.getRecipeManager().listAllOfType(RecipeType.SMELTING)) {
                var out=entry.value().getResult(reg);
                if(!out.contains(DataComponentTypes.FOOD)) continue;
                boolean matches=false;
                for(var ing:entry.value().getIngredients()) if(ing.test(stack)) { matches=true; break; }
                if(matches) { total+=stack.getCount(); break; }
            }
        }
        return total;
    }

    /** Returns ground-placeable utility BlockItems in Steve's inventory (excludes wall-only/junk blocks like ladders). */
    static List<String> placeableUtilityInBag(MinecraftClient c,boolean hasNearTable,boolean hasNearFurnace,
                                              boolean hasNearBed,boolean hasNearChest) {
        if(c.player==null) return List.of();
        var found=new LinkedHashSet<String>();
        for(var stack:c.player.getInventory().main) {
            if(stack.isEmpty() || !(stack.getItem() instanceof BlockItem)) continue;
            String path=Registries.ITEM.getId(stack.getItem()).getPath();
            if(path.equals("crafting_table") && !hasNearTable) found.add(path);
            else if(path.equals("furnace") && !hasNearFurnace) found.add(path);
            else if(stack.isIn(ItemTags.BEDS) && !hasNearBed) found.add(path);
            else if((path.equals("chest") || path.equals("barrel")) && !hasNearChest) found.add(path);
            else if(path.equals("enchanting_table") || path.equals("anvil") || path.equals("blast_furnace") ||
                    path.equals("smoker") || path.equals("smithing_table") || path.equals("composter")) found.add(path);
        }
        return List.copyOf(found);
    }

    private static RecipePlan toPlan(Item out,CraftingRecipe recipe) {
        if(recipe instanceof ShapedRecipe shaped)
            return new RecipePlan(out,shaped.getWidth(),shaped.getHeight(),shaped.getIngredients(),true);
        if(recipe instanceof ShapelessRecipe shapeless)
            return new RecipePlan(out,3,3,shapeless.getIngredients(),false);
        return null;
    }

    static List<Ingredient> findMissingIngredients(MinecraftClient c,RecipePlan plan) {
        var avail=new ArrayList<ItemStack>();
        for(var s:c.player.getInventory().main) if(!s.isEmpty()) avail.add(s.copy());
        var missing=new ArrayList<Ingredient>();
        for(var ing:plan.ingredients()) {
            if(ing.isEmpty()) continue;
            boolean matched=false;
            for(var s:avail) {
                if(s.getCount()>0 && ing.test(s)) { s.decrement(1); matched=true; break; }
            }
            if(!matched) missing.add(ing);
        }
        return missing;
    }

    static boolean hasAllIngredients(MinecraftClient c,RecipePlan plan) {
        return findMissingIngredients(c,plan).isEmpty();
    }

    /** Fills either 2x2 PlayerScreenHandler (slots 1..4) or 3x3 CraftingScreenHandler (slots 1..9). */
    static boolean fillGrid(SkillContext ctx,RecipePlan plan) {
        ScreenHandler h=ctx.c.player.currentScreenHandler;
        boolean bench=h instanceof CraftingScreenHandler;
        if(!bench && !(h instanceof PlayerScreenHandler)) return false;
        int gridWidth=bench?3:2;
        int invStart=bench?10:9;
        // Recover cleanly from any stray cursor item (return to empty slot or toss) so crafting never wedges permanently!
        if(!h.getCursorStack().isEmpty()) {
            boolean placed=false;
            for(int i=invStart;i<h.slots.size();i++) {
                if(!h.getSlot(i).hasStack()) { ctx.click(i,0,SlotActionType.PICKUP); placed=true; break; }
            }
            if(!placed) ctx.click(-999,0,SlotActionType.PICKUP);
            if(!h.getCursorStack().isEmpty()) return false;
        }
        for(int i=1;i<=(bench?9:4);i++) if(h.getSlot(i).hasStack()) ctx.click(i,0,SlotActionType.QUICK_MOVE);

        if(plan.shaped()) {
            for(int row=0;row<plan.height();row++) {
                for(int col=0;col<plan.width();col++) {
                    int idx=row*plan.width()+col;
                    if(idx>=plan.ingredients().size()) continue;
                    var ing=plan.ingredients().get(idx);
                    if(ing.isEmpty()) continue;
                    int gridSlot=1+row*gridWidth+col;
                    if(!placeOneMatching(ctx,h,invStart,ing,gridSlot)) return false;
                }
            }
        } else {
            int gridSlot=1;
            int maxSlot=bench?9:4;
            for(var ing:plan.ingredients()) {
                if(ing.isEmpty()) continue;
                if(gridSlot>maxSlot || !placeOneMatching(ctx,h,invStart,ing,gridSlot++)) return false;
            }
        }
        return true;
    }

    private static boolean placeOneMatching(SkillContext ctx,ScreenHandler h,int invStart,Ingredient ing,int gridSlot) {
        for(int i=invStart;i<h.slots.size();i++) {
            var stack=h.getSlot(i).getStack();
            if(!stack.isEmpty() && ing.test(stack)) {
                ctx.click(i,0,SlotActionType.PICKUP);
                ctx.click(gridSlot,1,SlotActionType.PICKUP);
                if(!h.getCursorStack().isEmpty()) ctx.click(i,0,SlotActionType.PICKUP);
                return true;
            }
        }
        return false;
    }
}
