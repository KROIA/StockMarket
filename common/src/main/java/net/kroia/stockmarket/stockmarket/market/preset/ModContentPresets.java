package net.kroia.stockmarket.stockmarket.market.preset;

import java.util.ArrayList;
import java.util.List;

import static net.kroia.stockmarket.stockmarket.market.preset.DefaultPresets.ModCategory;
import static net.kroia.stockmarket.stockmarket.market.preset.DefaultPresets.p;

/**
 * SM-524: the default market presets and index presets of further mods (Create is in {@link DefaultPresets} and
 * {@link IndexPresetManager}). Each one is only added when its mod is installed. Crafted items cost the combined
 * default prices of their recipe ingredients.
 */
final class ModContentPresets {

    private ModContentPresets() {}

    /** @return the market preset categories, see {@link DefaultPresets#modCategories()} */
    static List<ModCategory> categories() {
        return List.of(
                new ModCategory("farmersdelight", farmersDelightCrops()),
                new ModCategory("farmersdelight", farmersDelightIngredients()),
                new ModCategory("farmersdelight", farmersDelightMeals()),
                new ModCategory("farmersdelight", farmersDelightKitchen()),
                new ModCategory("vinery", vineryFruits()),
                new ModCategory("vinery", vineryCellar()),
                new ModCategory("vinery", vineryDrinks()),
                new ModCategory("cobblemon", cobblemonHarvest()),
                new ModCategory("cobblemon", cobblemonBalls()),
                new ModCategory("cobblemon", cobblemonMedicine()),
                new ModCategory("cobblemon", cobblemonTrainerGear()),
                new ModCategory("createaddition", createAdditionsWiring()),
                new ModCategory("createaddition", createAdditionsMachines()),
                new ModCategory("aeronautics", aeronauticsFlight()),
                new ModCategory("offroad", offroadVehicles()),
                new ModCategory("immersiveengineering", immersiveEngineeringMaterials()),
                new ModCategory("immersiveengineering", immersiveEngineeringPower()),
                new ModCategory("immersiveengineering", immersiveEngineeringMachines()),
                new ModCategory("mekanism", mekanismMaterials()),
                new ModCategory("mekanism", mekanismComponents()),
                new ModCategory("mekanism", mekanismMachines()),
                new ModCategory("mekanism", mekanismGear()),
                new ModCategory("ae2", aE2Materials()),
                new ModCategory("ae2", aE2Storage()),
                new ModCategory("ae2", aE2Network()),
                new ModCategory("ae2", aE2Machines())
        );
    }

    private static MarketPresetCategory farmersDelightCrops() {
        return new MarketPresetCategory("FarmersDelightCrops", List.of(
                p("farmersdelight:tomato", 3, 75),
                p("farmersdelight:onion", 3, 75),
                p("farmersdelight:cabbage", 3, 70),
                p("farmersdelight:rice", 2, 80),
                p("farmersdelight:straw", 1, 80),
                p("farmersdelight:ham", 6, 30),
                p("farmersdelight:tomato_crate", 27, 12),
                p("farmersdelight:rice_bag", 18, 15)
        ));
    }

    private static MarketPresetCategory farmersDelightIngredients() {
        return new MarketPresetCategory("FarmersDelightIngredients", List.of(
                p("farmersdelight:wheat_dough", 2.67f, 50),
                p("farmersdelight:raw_pasta", 2.67f, 45),
                p("farmersdelight:pie_crust", 6.75f, 25),
                p("farmersdelight:tomato_sauce", 6, 40),
                p("farmersdelight:milk_bottle", 5.75f, 35),
                p("farmersdelight:minced_beef", 1.5f, 50),
                p("farmersdelight:bacon", 1.5f, 50),
                p("farmersdelight:cooked_rice", 2, 50)
        ));
    }

    private static MarketPresetCategory farmersDelightMeals() {
        return new MarketPresetCategory("FarmersDelightMeals", List.of(
                p("farmersdelight:hamburger", 15, 30),
                p("farmersdelight:bacon_sandwich", 12, 25),
                p("farmersdelight:kelp_roll", 10, 25),
                p("farmersdelight:rice_roll_medley_block", 23, 8),
                p("farmersdelight:beef_stew", 7.5f, 30),
                p("farmersdelight:vegetable_soup", 9.5f, 25),
                p("farmersdelight:fish_stew", 10, 20),
                p("farmersdelight:onion_soup", 12.75f, 15),
                p("farmersdelight:noodle_soup", 7.17f, 25),
                p("farmersdelight:fried_rice", 10, 25),
                p("farmersdelight:pasta_with_meatballs", 10.17f, 20),
                p("farmersdelight:apple_pie", 28.75f, 12),
                p("farmersdelight:hot_cocoa", 6.75f, 25),
                p("farmersdelight:roast_chicken_block", 31.5f, 6)
        ));
    }

    private static MarketPresetCategory farmersDelightKitchen() {
        return new MarketPresetCategory("FarmersDelightKitchen", List.of(
                p("farmersdelight:cooking_pot", 82, 8),
                p("farmersdelight:skillet", 61, 10),
                p("farmersdelight:stove", 65, 8),
                p("farmersdelight:cutting_board", 10, 25),
                p("farmersdelight:iron_knife", 16, 20),
                p("farmersdelight:diamond_knife", 161, 5),
                p("farmersdelight:rope", 0.5f, 60),
                p("farmersdelight:canvas", 4, 50),
                p("farmersdelight:safety_net", 2, 25),
                p("farmersdelight:horse_feed", 28, 10)
        ));
    }

    private static MarketPresetCategory vineryFruits() {
        return new MarketPresetCategory("VineryFruits", List.of(
                p("vinery:red_grape", 3, 70),
                p("vinery:white_grape", 3, 70),
                p("vinery:savanna_grapes_red", 3.5f, 45),
                p("vinery:savanna_grapes_white", 3.5f, 45),
                p("vinery:taiga_grapes_red", 3.5f, 40),
                p("vinery:taiga_grapes_white", 3.5f, 40),
                p("vinery:jungle_grapes_red", 4, 30),
                p("vinery:jungle_grapes_white", 4, 30),
                p("vinery:cherry", 3, 60)
        ));
    }

    private static MarketPresetCategory vineryCellar() {
        return new MarketPresetCategory("VineryCellar", List.of(
                p("vinery:wine_bottle", 2.5f, 60),
                p("vinery:fermentation_barrel", 10, 20),
                p("vinery:apple_press", 72, 8),
                p("vinery:grapevine_pot", 8, 20),
                p("vinery:grapevine_stem", 4, 35),
                p("vinery:wine_box", 6, 20),
                p("vinery:straw_hat", 14.5f, 12),
                p("vinery:winemaker_apron", 52, 5),
                p("vinery:dark_cherry_log", 8, 50),
                p("vinery:dark_cherry_planks", 2, 70),
                p("vinery:apple_log", 8, 40)
        ));
    }

    private static MarketPresetCategory vineryDrinks() {
        return new MarketPresetCategory("VineryDrinks", List.of(
                p("vinery:apple_juice", 6.5f, 35),
                p("vinery:red_wine", 8.1f, 35),
                p("vinery:cherry_wine", 10.9f, 25),
                p("vinery:noir_wine", 8.82f, 20),
                p("vinery:eiswein", 6.95f, 20),
                p("vinery:apple_cider", 7.7f, 35),
                p("vinery:mead", 7.66f, 30),
                p("vinery:solaris_wine", 10.4f, 12),
                p("vinery:chorus_wine", 13.86f, 8),
                p("vinery:cristel_wine", 37.5f, 4)
        ));
    }

    private static MarketPresetCategory cobblemonHarvest() {
        return new MarketPresetCategory("CobblemonHarvest", List.of(
                p("cobblemon:red_apricorn", 3, 80),
                p("cobblemon:blue_apricorn", 3, 70),
                p("cobblemon:yellow_apricorn", 3, 70),
                p("cobblemon:black_apricorn", 3, 60),
                p("cobblemon:oran_berry", 3, 80),
                p("cobblemon:sitrus_berry", 8, 60),
                p("cobblemon:lum_berry", 8, 40),
                p("cobblemon:medicinal_leek", 4, 60),
                p("cobblemon:vivichoke", 4, 40),
                p("cobblemon:revival_herb", 4, 45)
        ));
    }

    private static MarketPresetCategory cobblemonBalls() {
        return new MarketPresetCategory("CobblemonBalls", List.of(
                p("cobblemon:poke_ball", 5.25f, 80),
                p("cobblemon:great_ball", 6.75f, 60),
                p("cobblemon:ultra_ball", 13, 35),
                p("cobblemon:heal_ball", 5.25f, 40),
                p("cobblemon:dusk_ball", 13, 25),
                p("cobblemon:quick_ball", 13, 25),
                p("cobblemon:luxury_ball", 13, 15)
        ));
    }

    private static MarketPresetCategory cobblemonMedicine() {
        return new MarketPresetCategory("CobblemonMedicine", List.of(
                p("cobblemon:potion", 12, 60),
                p("cobblemon:hyper_potion", 17, 40),
                p("cobblemon:max_potion", 21, 25),
                p("cobblemon:full_heal", 12, 35),
                p("cobblemon:full_restore", 29, 15),
                p("cobblemon:revive", 7, 35),
                p("cobblemon:max_revive", 18, 15)
        ));
    }

    private static MarketPresetCategory cobblemonTrainerGear() {
        return new MarketPresetCategory("CobblemonTrainerGear", List.of(
                p("cobblemon:fire_stone", 60, 15),
                p("cobblemon:water_stone", 60, 15),
                p("cobblemon:thunder_stone", 60, 15),
                p("cobblemon:leaf_stone", 60, 15),
                p("cobblemon:moon_stone", 60, 10),
                p("cobblemon:ice_stone", 60, 12),
                p("cobblemon:link_cable", 48, 15),
                p("cobblemon:exp_share", 181, 6),
                p("cobblemon:muscle_band", 120, 8),
                p("cobblemon:focus_band", 74, 10),
                p("cobblemon:choice_band", 184, 5),
                p("cobblemon:kings_rock", 113, 6),
                p("cobblemon:healing_machine", 109, 8),
                p("cobblemon:pc", 83, 12),
                p("cobblemon:pasture", 122, 8),
                p("cobblemon:pokedex_red", 86, 15)
        ));
    }

    private static MarketPresetCategory createAdditionsWiring() {
        return new MarketPresetCategory("CreateAdditionsWiring", List.of(
                p("createaddition:electrum_ingot", 34, 20),
                p("createaddition:copper_rod", 4.5f, 50),
                p("createaddition:iron_rod", 7.5f, 40),
                p("createaddition:copper_wire", 4.5f, 60),
                p("createaddition:iron_wire", 7.5f, 45),
                p("createaddition:gold_wire", 20, 20),
                p("createaddition:electrum_wire", 17, 20),
                p("createaddition:spool", 1.56f, 60),
                p("createaddition:copper_spool", 19.56f, 30),
                p("createaddition:gold_spool", 81.56f, 10),
                p("createaddition:electrum_spool", 69.56f, 10)
        ));
    }

    private static MarketPresetCategory createAdditionsMachines() {
        return new MarketPresetCategory("CreateAdditionsMachines", List.of(
                p("createaddition:connector", 5.5f, 50),
                p("createaddition:large_connector", 15.5f, 25),
                p("createaddition:capacitor", 23, 20),
                p("createaddition:redstone_relay", 75, 8),
                p("createaddition:rolling_mill", 49.66f, 12),
                p("createaddition:modular_accumulator", 85.5f, 8),
                p("createaddition:electric_motor", 145.19f, 5),
                p("createaddition:alternator", 179.75f, 4),
                p("createaddition:tesla_coil", 199.69f, 4)
        ));
    }

    private static MarketPresetCategory aeronauticsFlight() {
        return new MarketPresetCategory("AeronauticsFlight", List.of(
                p("aeronautics:white_envelope", 2.33f, 70),
                p("aeronautics:end_stone_powder", 4, 50),
                p("aeronautics:adjustable_burner", 138, 6),
                p("aeronautics:steam_vent", 120, 6),
                p("aeronautics:andesite_propeller", 63.33f, 12),
                p("aeronautics:smart_propeller", 58.48f, 10),
                p("aeronautics:propeller_bearing", 34, 15),
                p("aeronautics:gyroscopic_propeller_bearing", 55.96f, 10),
                p("aeronautics:aviators_goggles", 54, 10),
                p("simulated:gyroscopic_mechanism", 36.96f, 15),
                p("simulated:altitude_sensor", 29, 15),
                p("simulated:gimbal_sensor", 74.96f, 8),
                p("simulated:navigation_table", 131.17f, 5)
        ));
    }

    private static MarketPresetCategory offroadVehicles() {
        return new MarketPresetCategory("OffroadVehicles", List.of(
                p("offroad:tire", 4.33f, 40),
                p("offroad:large_tire", 24.33f, 15),
                p("offroad:monstrous_tire", 20.33f, 12),
                p("offroad:wheel_mount", 42, 12),
                p("simulated:engine_assembly", 30, 15),
                p("simulated:steering_wheel", 15.66f, 20)
        ));
    }

    private static MarketPresetCategory immersiveEngineeringMaterials() {
        return new MarketPresetCategory("ImmersiveEngineeringMaterials", List.of(
                p("immersiveengineering:ore_aluminum", 8, 35),
                p("immersiveengineering:raw_aluminum", 9, 45),
                p("immersiveengineering:ingot_aluminum", 12, 40),
                p("immersiveengineering:raw_lead", 9, 45),
                p("immersiveengineering:ingot_lead", 12, 40),
                p("immersiveengineering:raw_silver", 24, 25),
                p("immersiveengineering:ingot_silver", 28, 20),
                p("immersiveengineering:raw_nickel", 14, 30),
                p("immersiveengineering:ingot_nickel", 18, 30),
                p("immersiveengineering:raw_uranium", 28, 12),
                p("immersiveengineering:ingot_uranium", 35, 10),
                p("immersiveengineering:ingot_steel", 23, 35),
                p("immersiveengineering:plate_steel", 23, 30),
                p("immersiveengineering:ingot_electrum", 34, 20),
                p("immersiveengineering:ingot_constantan", 13.5f, 30),
                p("immersiveengineering:coal_coke", 8, 60),
                p("immersiveengineering:treated_wood_horizontal", 2, 80),
                p("immersiveengineering:hemp_fiber", 2, 70),
                p("immersiveengineering:hemp_fabric", 17, 30),
                p("immersiveengineering:concrete", 0.53f, 80)
        ));
    }

    private static MarketPresetCategory immersiveEngineeringPower() {
        return new MarketPresetCategory("ImmersiveEngineeringPower", List.of(
                p("immersiveengineering:wirecoil_copper", 4.75f, 60),
                p("immersiveengineering:wirecoil_electrum", 17.25f, 35),
                p("immersiveengineering:wirecoil_steel", 9, 40),
                p("immersiveengineering:connector_lv", 6.75f, 40),
                p("immersiveengineering:connector_hv", 9, 30),
                p("immersiveengineering:capacitor_lv", 59, 12),
                p("immersiveengineering:capacitor_mv", 118, 6),
                p("immersiveengineering:dynamo", 130, 6),
                p("immersiveengineering:windmill", 95, 10),
                p("immersiveengineering:watermill", 63, 12),
                p("immersiveengineering:floodlight", 173.72f, 5)
        ));
    }

    private static MarketPresetCategory immersiveEngineeringMachines() {
        return new MarketPresetCategory("ImmersiveEngineeringMachines", List.of(
                p("immersiveengineering:component_iron", 39, 25),
                p("immersiveengineering:component_steel", 55, 20),
                p("immersiveengineering:component_electronic", 32, 20),
                p("immersiveengineering:light_engineering", 56.25f, 15),
                p("immersiveengineering:heavy_engineering", 86.5f, 10),
                p("immersiveengineering:conveyor_basic", 7.25f, 50),
                p("immersiveengineering:cloche", 65.33f, 12),
                p("immersiveengineering:drill", 137.5f, 6),
                p("immersiveengineering:revolver", 257.5f, 4)
        ));
    }

    private static MarketPresetCategory mekanismMaterials() {
        return new MarketPresetCategory("MekanismMaterials", List.of(
                p("mekanism:osmium_ore", 10, 35),
                p("mekanism:deepslate_osmium_ore", 11, 30),
                p("mekanism:raw_osmium", 12, 60),
                p("mekanism:ingot_osmium", 15, 40),
                p("mekanism:raw_tin", 7, 60),
                p("mekanism:ingot_tin", 9, 40),
                p("mekanism:raw_lead", 9, 50),
                p("mekanism:ingot_lead", 12, 35),
                p("mekanism:uranium_ore", 24, 12),
                p("mekanism:raw_uranium", 28, 15),
                p("mekanism:ingot_uranium", 35, 10),
                p("mekanism:fluorite_gem", 25, 20),
                p("mekanism:ingot_bronze", 7.03f, 40),
                p("mekanism:ingot_steel", 16.5f, 35),
                p("mekanism:hdpe_sheet", 6, 30),
                p("mekanism:ingot_refined_glowstone", 21, 15),
                p("mekanism:ingot_refined_obsidian", 38.75f, 12)
        ));
    }

    private static MarketPresetCategory mekanismComponents() {
        return new MarketPresetCategory("MekanismComponents", List.of(
                p("mekanism:alloy_infused", 9.5f, 40),
                p("mekanism:alloy_reinforced", 49.5f, 15),
                p("mekanism:alloy_atomic", 61.38f, 8),
                p("mekanism:basic_control_circuit", 16, 30),
                p("mekanism:advanced_control_circuit", 19, 20),
                p("mekanism:elite_control_circuit", 118, 8),
                p("mekanism:ultimate_control_circuit", 189.25f, 4),
                p("mekanism:energy_tablet", 155, 12),
                p("mekanism:steel_casing", 85, 15),
                p("mekanism:basic_universal_cable", 4.62f, 60)
        ));
    }

    private static MarketPresetCategory mekanismMachines() {
        return new MarketPresetCategory("MekanismMachines", List.of(
                p("mekanism:metallurgic_infuser", 99, 10),
                p("mekanism:enrichment_chamber", 163, 8),
                p("mekanism:crusher", 153, 8),
                p("mekanism:energized_smelter", 135, 10),
                p("mekanism:basic_energy_cube", 441, 5),
                p("mekanism:digital_miner", 1882.12f, 3),
                p("mekanism:teleporter", 806.75f, 3)
        ));
    }

    private static MarketPresetCategory mekanismGear() {
        return new MarketPresetCategory("MekanismGear", List.of(
                p("mekanism:jetpack", 152, 8),
                p("mekanism:free_runners", 361, 5),
                p("mekanism:atomic_disassembler", 293.12f, 4),
                p("mekanism:geiger_counter", 64, 12),
                p("mekanism:hazmat_mask", 60.25f, 10),
                p("mekanism:hazmat_gown", 96.25f, 8)
        ));
    }

    private static MarketPresetCategory aE2Materials() {
        return new MarketPresetCategory("AE2Materials", List.of(
                p("ae2:certus_quartz_crystal", 10, 60),
                p("ae2:charged_certus_quartz_crystal", 10, 40),
                p("ae2:fluix_crystal", 12, 50),
                p("ae2:silicon", 10, 60),
                p("ae2:sky_stone_block", 6, 70),
                p("ae2:quartz_glass", 13.5f, 35),
                p("ae2:quartz_fiber", 12, 40),
                p("ae2:fluix_pearl", 106, 10),
                p("ae2:logic_processor", 54, 20),
                p("ae2:calculation_processor", 24, 25),
                p("ae2:engineering_processor", 174, 10),
                p("ae2:logic_processor_press", 150, 5),
                p("ae2:calculation_processor_press", 150, 5),
                p("ae2:engineering_processor_press", 150, 5),
                p("ae2:silicon_press", 150, 5)
        ));
    }

    private static MarketPresetCategory aE2Storage() {
        return new MarketPresetCategory("AE2Storage", List.of(
                p("ae2:cell_component_1k", 110, 18),
                p("ae2:cell_component_4k", 383.5f, 10),
                p("ae2:cell_component_16k", 1212, 5),
                p("ae2:item_storage_cell_1k", 188, 15),
                p("ae2:item_storage_cell_4k", 461.5f, 8),
                p("ae2:item_storage_cell_16k", 1290, 4),
                p("ae2:item_storage_cell_64k", 3775.5f, 3)
        ));
    }

    private static MarketPresetCategory aE2Network() {
        return new MarketPresetCategory("AE2Network", List.of(
                p("ae2:fluix_glass_cable", 9, 70),
                p("ae2:fluix_smart_cable", 25, 40),
                p("ae2:controller", 246, 8),
                p("ae2:drive", 426, 6),
                p("ae2:terminal", 153.83f, 12),
                p("ae2:crafting_terminal", 182.83f, 10),
                p("ae2:wireless_terminal", 1152.83f, 3),
                p("ae2:interface", 138, 12),
                p("ae2:import_bus", 83, 15),
                p("ae2:export_bus", 83, 15),
                p("ae2:energy_acceptor", 123, 12),
                p("ae2:energy_cell", 101.5f, 12)
        ));
    }

    private static MarketPresetCategory aE2Machines() {
        return new MarketPresetCategory("AE2Machines", List.of(
                p("ae2:inscriber", 114, 12),
                p("ae2:charger", 93, 12),
                p("ae2:growth_accelerator", 153, 8),
                p("ae2:molecular_assembler", 168, 8),
                p("ae2:pattern_provider", 146, 10),
                p("ae2:crafting_unit", 180, 10)
        ));
    }

    /** @return the index presets, see {@link IndexPresetManager#modDefaults()} */
    static List<IndexPreset> indexes() {
        List<IndexPreset> l = new ArrayList<>();
        l.add(preset(List.of("farmersdelight"), "Farmers Delight Crops", "item:farmersdelight:tomato",
                "farmersdelight:tomato", 3, "farmersdelight:onion", 3, "farmersdelight:cabbage", 3, "farmersdelight:rice", 5));
        l.add(preset(List.of("farmersdelight"), "Farmers Delight Pantry", "item:farmersdelight:wheat_dough",
                "farmersdelight:wheat_dough", 5, "farmersdelight:raw_pasta", 5, "farmersdelight:pie_crust", 1, "farmersdelight:tomato_sauce", 2, "farmersdelight:milk_bottle", 2));
        l.add(preset(List.of("farmersdelight"), "Farmers Delight Meals", "item:farmersdelight:hamburger",
                "farmersdelight:hamburger", 2, "farmersdelight:beef_stew", 3, "farmersdelight:vegetable_soup", 2, "farmersdelight:fried_rice", 2, "farmersdelight:pasta_with_meatballs", 2));
        l.add(preset(List.of("farmersdelight"), "Farmers Delight Kitchen", "item:farmersdelight:cooking_pot",
                "farmersdelight:cooking_pot", 1, "farmersdelight:skillet", 1, "farmersdelight:stove", 1, "farmersdelight:iron_knife", 4, "farmersdelight:cutting_board", 5));
        l.add(preset(List.of("vinery"), "Vinery Vineyards", "item:vinery:red_grape",
                "vinery:red_grape", 4, "vinery:white_grape", 4, "vinery:savanna_grapes_red", 2, "vinery:taiga_grapes_white", 2, "vinery:jungle_grapes_red", 2));
        l.add(preset(List.of("vinery"), "Vinery Wines", "item:vinery:red_wine",
                "vinery:red_wine", 3, "vinery:cherry_wine", 2, "vinery:eiswein", 2, "vinery:apple_cider", 3, "vinery:mead", 2));
        l.add(preset(List.of("vinery"), "Vinery Cellar Supplies", "item:vinery:fermentation_barrel",
                "vinery:wine_bottle", 12, "vinery:fermentation_barrel", 5, "vinery:grapevine_stem", 8, "vinery:apple_press", 1));
        l.add(preset(List.of("cobblemon"), "Cobblemon Harvest", "item:cobblemon:red_apricorn",
                "cobblemon:red_apricorn", 3, "cobblemon:oran_berry", 3, "cobblemon:sitrus_berry", 2, "cobblemon:lum_berry", 1, "cobblemon:vivichoke", 2));
        l.add(preset(List.of("cobblemon"), "Cobblemon Balls", "item:cobblemon:poke_ball",
                "cobblemon:poke_ball", 10, "cobblemon:great_ball", 6, "cobblemon:ultra_ball", 3, "cobblemon:luxury_ball", 1));
        l.add(preset(List.of("cobblemon"), "Cobblemon Medicine", "item:cobblemon:potion",
                "cobblemon:potion", 3, "cobblemon:max_potion", 2, "cobblemon:full_heal", 3, "cobblemon:revive", 4));
        l.add(preset(List.of("cobblemon"), "Cobblemon Evolution", "item:cobblemon:fire_stone",
                "cobblemon:fire_stone", 1, "cobblemon:water_stone", 1, "cobblemon:thunder_stone", 1, "cobblemon:moon_stone", 1, "cobblemon:link_cable", 1));
        l.add(preset(List.of("createaddition"), "Create Additions Wiring", "item:createaddition:copper_spool",
                "createaddition:copper_wire", 6, "createaddition:iron_wire", 3, "createaddition:gold_wire", 1, "createaddition:copper_spool", 1, "createaddition:connector", 4));
        l.add(preset(List.of("createaddition"), "Create Additions Machines", "item:createaddition:electric_motor",
                "createaddition:alternator", 1, "createaddition:electric_motor", 1, "createaddition:tesla_coil", 1, "createaddition:rolling_mill", 2, "createaddition:capacitor", 4));
        l.add(preset(List.of("aeronautics"), "Aeronautics Airships", "item:aeronautics:andesite_propeller",
                "aeronautics:white_envelope", 40, "aeronautics:adjustable_burner", 1, "aeronautics:andesite_propeller", 2, "aeronautics:propeller_bearing", 2));
        l.add(preset(List.of("offroad", "simulated"), "Aeronautics Vehicles", "item:offroad:large_tire",
                "offroad:tire", 8, "offroad:large_tire", 2, "offroad:wheel_mount", 2, "simulated:engine_assembly", 2, "simulated:steering_wheel", 2));
        l.add(preset(List.of("immersiveengineering"), "Immersive Engineering Metals", "item:immersiveengineering:ingot_steel",
                "immersiveengineering:ingot_aluminum", 3, "immersiveengineering:ingot_lead", 2, "immersiveengineering:ingot_silver", 1, "immersiveengineering:ingot_nickel", 2, "immersiveengineering:ingot_steel", 2));
        l.add(preset(List.of("immersiveengineering"), "Immersive Engineering Power Grid", "item:immersiveengineering:wirecoil_copper",
                "immersiveengineering:wirecoil_copper", 10, "immersiveengineering:wirecoil_electrum", 3, "immersiveengineering:wirecoil_steel", 5, "immersiveengineering:connector_lv", 4, "immersiveengineering:capacitor_lv", 1));
        l.add(preset(List.of("immersiveengineering"), "Immersive Engineering Renewables", "item:immersiveengineering:watermill",
                "immersiveengineering:windmill", 2, "immersiveengineering:watermill", 2, "immersiveengineering:dynamo", 1, "immersiveengineering:hemp_fabric", 3));
        l.add(preset(List.of("immersiveengineering"), "Immersive Engineering Machines", "item:immersiveengineering:heavy_engineering",
                "immersiveengineering:component_iron", 1, "immersiveengineering:light_engineering", 1, "immersiveengineering:heavy_engineering", 1, "immersiveengineering:conveyor_basic", 4, "immersiveengineering:drill", 1));
        l.add(preset(List.of("mekanism"), "Mekanism Metals", "item:mekanism:ingot_osmium",
                "mekanism:ingot_osmium", 3, "mekanism:ingot_tin", 3, "mekanism:ingot_lead", 2, "mekanism:ingot_bronze", 4, "mekanism:ingot_steel", 2));
        l.add(preset(List.of("mekanism"), "Mekanism Circuits", "item:mekanism:ultimate_control_circuit",
                "mekanism:basic_control_circuit", 6, "mekanism:advanced_control_circuit", 5, "mekanism:elite_control_circuit", 1, "mekanism:ultimate_control_circuit", 1));
        l.add(preset(List.of("mekanism"), "Mekanism Machines", "item:mekanism:metallurgic_infuser",
                "mekanism:metallurgic_infuser", 4, "mekanism:enrichment_chamber", 3, "mekanism:crusher", 3, "mekanism:energized_smelter", 3, "mekanism:basic_energy_cube", 1));
        l.add(preset(List.of("mekanism"), "Mekanism Nuclear", "item:mekanism:ingot_uranium",
                "mekanism:raw_uranium", 4, "mekanism:ingot_uranium", 3, "mekanism:fluorite_gem", 4, "mekanism:geiger_counter", 1, "mekanism:hazmat_gown", 1));
        l.add(preset(List.of("ae2"), "AE2 Materials", "item:ae2:certus_quartz_crystal",
                "ae2:certus_quartz_crystal", 4, "ae2:fluix_crystal", 3, "ae2:silicon", 3, "ae2:sky_stone_block", 5));
        l.add(preset(List.of("ae2"), "AE2 Processors", "item:ae2:engineering_processor",
                "ae2:logic_processor", 3, "ae2:calculation_processor", 5, "ae2:engineering_processor", 1));
        l.add(preset(List.of("ae2"), "AE2 Storage", "item:ae2:drive",
                "ae2:item_storage_cell_1k", 4, "ae2:item_storage_cell_4k", 2, "ae2:item_storage_cell_16k", 1, "ae2:drive", 2));
        l.add(preset(List.of("ae2"), "AE2 Autocrafting", "item:ae2:molecular_assembler",
                "ae2:molecular_assembler", 2, "ae2:pattern_provider", 2, "ae2:crafting_unit", 2, "ae2:crafting_terminal", 1));
        return l;
    }

    /** An index preset that needs {@code mods}; the legs alternate item id and quantity. */
    private static IndexPreset preset(List<String> mods, String name, String icon, Object... legs) {
        IndexPreset p = IndexPresetManager.preset(name, icon, legs);
        p.requiredMods = mods;
        return p;
    }
}
