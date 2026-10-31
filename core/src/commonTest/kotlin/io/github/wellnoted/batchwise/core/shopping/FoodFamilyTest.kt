package io.github.wellnoted.batchwise.core.shopping

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodSource
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FoodFamilyTest {
    private fun f(name: String, id: String = name, kind: String = "usda") = Food(id, name, Nutrients(), source = FoodSource(kind))

    @Test
    fun soySaucesAreOneFamily() {
        val keys = listOf(
            "Soy sauce made from soy (tamari)", "Soy sauce made from soy and wheat (shoyu)", "Soy sauce made from hydrolyzed vegetable protein",
            "Soy sauce, reduced sodium, made from hydrolyzed vegetable protein",
        ).map { FoodFamily.keyOf(it) }.toSet()
        assertEquals(setOf("soy sauce"), keys)
    }

    @Test
    fun rawCookedAndCannedFormsShareAFamilyAndKeepTheirForm() {
        assertEquals(FoodFamily.keyOf("Coconut milk, canned"), FoodFamily.keyOf("Coconut milk, raw"))
        assertEquals(FoodFamily.keyOf("Coconut milk, frozen"), FoodFamily.keyOf("Coconut milk, raw"))
        assertEquals(FoodFamily.keyOf("Pasta, whole-wheat, dry"), FoodFamily.keyOf("Pasta, whole-wheat, cooked"))
        assertEquals(FoodFamily.keyOf("Chicken, broilers or fryers, breast, meat only, raw"), FoodFamily.keyOf("Chicken, broilers or fryers, breast, meat only, cooked, grilled"))
        assertEquals(FoodForm.COOKED, FoodFamily.formOf("Chicken, broilers or fryers, breast, meat only, cooked, grilled"))
        assertEquals(FoodForm.CANNED, FoodFamily.formOf("Coconut milk, canned"))
        assertEquals(FoodForm.FROZEN, FoodFamily.formOf("Potato wedges, frozen"))
        assertEquals(FoodForm.RAW, FoodFamily.formOf("Coconut milk, raw"))
        assertEquals(FoodForm.DRIED, FoodFamily.formOf("Rice noodles, dry"))
        assertEquals(FoodForm.OTHER, FoodFamily.formOf("Sriracha"))
    }

    @Test
    fun genericHeadsKeepWhatMakesThemDifferent() {
        assertNotEquals(FoodFamily.keyOf("Noodles, japanese, soba, cooked"), FoodFamily.keyOf("Noodles, egg, cooked"))
        assertEquals(FoodFamily.keyOf("Noodles, japanese, soba, cooked"), FoodFamily.keyOf("Noodles, japanese, soba, dry"))
        assertEquals("rice noodle", FoodFamily.keyOf("Rice noodles, cooked"))
        assertNotEquals(FoodFamily.keyOf("Spaghetti, spinach, cooked"), FoodFamily.keyOf("Spaghetti, whole-wheat, cooked"))
        assertNotEquals(FoodFamily.keyOf("Beans, black, mature seeds, canned"), FoodFamily.keyOf("Beans, pinto, mature seeds, canned"))
        assertEquals(FoodFamily.keyOf("Beans, black, mature seeds, canned"), FoodFamily.keyOf("Beans, black, mature seeds, raw"))
    }

    @Test
    fun searchQueryIsTheThingAsAStoreSellsIt() {
        assertEquals("soy sauce", FoodFamily.searchQuery(f("Soy sauce made from soy (tamari)")))
        assertEquals("chicken breast", FoodFamily.searchQuery(f("Chicken, broilers or fryers, breast, meat only, cooked, grilled")).replace("skinless boneless ", ""))
        assertEquals("rice noodles", FoodFamily.searchQuery(f("Rice noodles, cooked")))
    }

    @Test
    fun groupingPutsTheBuyableMemberFirst() {
        val cooked = f("Pasta, whole-wheat, cooked")
        val brand = f("Pasta, whole-wheat", id = "off:1", kind = "off")
        val dry = f("Pasta, whole-wheat, dry")
        val other = f("Sriracha")
        val groups = FoodFamily.group(listOf(cooked, brand, dry, other))
        assertEquals(2, groups.size)
        assertEquals(listOf(dry, brand, cooked).map { it.id }, groups.first { it.key.startsWith("pasta") }.members.map { it.id })
    }

    @Test
    fun cookedAndBrandLockedFoodsPointAtABuyableSibling() {
        val cooked = f("Rice noodles, cooked")
        val dry = f("Rice noodles, dry")
        val brandOnly = f("Kimchi, Seoul Market", id = "off:9", kind = "off")
        assertEquals(dry, FoodFamily.buyableSibling(cooked, listOf(cooked, dry)))
        assertNull(FoodFamily.buyableSibling(dry, listOf(cooked, dry)), "already buyable")
        assertNull(FoodFamily.buyableSibling(brandOnly, listOf(brandOnly)), "no sibling")
        assertTrue(FoodFamily.isBrandLocked(brandOnly))
    }
}
