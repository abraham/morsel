package fyi.morsel.data.balance

import fyi.morsel.data.ItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MealBalanceRulesTest {
    @Test
    fun beverageRules_distinguishAlcoholJuicesClubSodaSoyMilkPlantLattesAndSmoothies() {
        assertEquals(listOf(PlateCategory.ALCOHOL), MealBalanceRules.classifyPhrase("red wine", ItemType.DRINK))
        assertEquals(listOf(PlateCategory.VEGETABLES), MealBalanceRules.classifyPhrase("tomato juice", ItemType.DRINK))
        assertEquals(listOf(PlateCategory.FRUIT_JUICE), MealBalanceRules.classifyPhrase("orange juice", ItemType.DRINK))
        assertEquals(listOf(PlateCategory.SUGARY_DRINK), MealBalanceRules.classifyPhrase("sweet tea", ItemType.DRINK))
        assertEquals(listOf(PlateCategory.HEALTHY_DRINK), MealBalanceRules.classifyPhrase("club soda", ItemType.DRINK))
        assertEquals(
            listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.HEALTHY_DRINK),
            MealBalanceRules.classifyPhrase("soy milk", ItemType.DRINK)
        )
        assertEquals(
            listOf(PlateCategory.HEALTHY_DRINK),
            MealBalanceRules.classifyPhrase("unsweetened green tea", ItemType.DRINK)
        )
        assertEquals(
            listOf(PlateCategory.HEALTHY_DRINK, PlateCategory.DAIRY),
            MealBalanceRules.classifyPhrase("latte", ItemType.DRINK)
        )
        assertEquals(
            listOf(PlateCategory.HEALTHY_DRINK),
            MealBalanceRules.classifyPhrase("oat milk latte", ItemType.DRINK)
        )
        assertEquals(
            listOf(PlateCategory.VEGETABLES, PlateCategory.FRUITS, PlateCategory.HEALTHY_PROTEIN),
            MealBalanceRules.classifyPhrase("spinach berry protein smoothie", ItemType.DRINK)
        )
    }

    @Test
    fun potatoRules_distinguishSweetPotatoFriesSweetsAndWhitePotatoes() {
        assertEquals(listOf(PlateCategory.VEGETABLES), MealBalanceRules.classifyPhrase("sweet potato", ItemType.FOOD))
        assertEquals(
            listOf(PlateCategory.POTATOES),
            MealBalanceRules.classifyPhrase("sweet potato fries", ItemType.FOOD)
        )
        assertEquals(
            listOf(PlateCategory.SWEETS_OR_TREATS),
            MealBalanceRules.classifyPhrase("sweet potato pie", ItemType.FOOD)
        )
        assertEquals(listOf(PlateCategory.POTATOES), MealBalanceRules.classifyPhrase("mashed potatoes", ItemType.FOOD))
        assertTrue(MealBalanceRules.classifyPhrase("stir fry", ItemType.FOOD).isEmpty())
    }

    @Test
    fun grainQualifierAndMultiWordCompoundRules_applyExpectedPrecedence() {
        assertEquals(
            listOf(PlateCategory.WHOLE_GRAINS),
            MealBalanceRules.classifyPhrase("100% whole wheat toast", ItemType.FOOD)
        )
        assertEquals(
            listOf(PlateCategory.WHOLE_GRAINS),
            MealBalanceRules.classifyPhrase("sprouted bagel", ItemType.FOOD)
        )
        assertEquals(
            listOf(PlateCategory.REFINED_GRAINS),
            MealBalanceRules.classifyPhrase("white bread", ItemType.FOOD)
        )
        assertEquals(
            listOf(PlateCategory.SWEETS_OR_TREATS),
            MealBalanceRules.classifyPhrase("oatmeal cookie", ItemType.FOOD)
        )
        assertEquals(
            listOf(PlateCategory.HEALTHY_PROTEIN),
            MealBalanceRules.classifyPhrase("black bean burger", ItemType.FOOD)
        )
        assertEquals(
            listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.DAIRY),
            MealBalanceRules.classifyPhrase("greek yogurt", ItemType.FOOD)
        )
        assertEquals(
            listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.HEALTHY_OILS),
            MealBalanceRules.classifyPhrase("peanut butter", ItemType.FOOD)
        )
    }

    @Test
    fun singleWordAndNeutralWords_returnExpectedCategories() {
        assertEquals(
            listOf(PlateCategory.VEGETABLES, PlateCategory.HEALTHY_OILS),
            MealBalanceRules.classifyPhrase("avocado", ItemType.FOOD)
        )
        assertEquals(
            listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.HEALTHY_OILS),
            MealBalanceRules.classifyPhrase("almonds", ItemType.FOOD)
        )
        assertTrue(MealBalanceRules.classifyPhrase("salt", ItemType.FOOD).isEmpty())
        assertTrue(MealBalanceRules.classifyPhrase("soy sauce", ItemType.FOOD).isEmpty())
        assertTrue(MealBalanceRules.classifyPhrase("   ", ItemType.FOOD).isEmpty())
    }

    @Test
    fun containsWholePhrase_enforcesWordBoundaries() {
        assertTrue(MealBalanceRules.containsWholePhrase("sweet potato", "sweet potato"))
        assertTrue(MealBalanceRules.containsWholePhrase("roasted sweet potato, grilled", "sweet potato"))
        assertFalse(MealBalanceRules.containsWholePhrase("grapefruit", "grape"))
        assertFalse(MealBalanceRules.containsWholePhrase("pineapple", "apple"))
    }

    @Test
    fun lexicons_entriesAreLowercaseTrimmedNonBlankAndKeyBucketsAreDisjoint() {
        val allLexicons = listOf(
            MealBalanceProduceAndGrainLexicon.SWEET_POTATO_PHRASES,
            MealBalanceProduceAndGrainLexicon.POTATO_FRY_QUALIFIERS,
            MealBalanceProduceAndGrainLexicon.POTATO_PHRASES,
            MealBalanceProduceAndGrainLexicon.POTATO_WORDS,
            MealBalanceProduceAndGrainLexicon.WHOLE_GRAIN_PHRASES,
            MealBalanceProduceAndGrainLexicon.WHOLE_GRAIN_WORDS,
            MealBalanceProduceAndGrainLexicon.HEALTHY_OIL_PHRASES,
            MealBalanceProduceAndGrainLexicon.HEALTHY_OIL_WORDS,
            MealBalanceProduceAndGrainLexicon.AVOCADO_WORDS,
            MealBalanceProduceAndGrainLexicon.VEGETABLE_PHRASES,
            MealBalanceProduceAndGrainLexicon.VEGETABLE_WORDS,
            MealBalanceProduceAndGrainLexicon.FRUIT_PHRASES,
            MealBalanceProduceAndGrainLexicon.FRUIT_WORDS,
            MealBalanceProduceAndGrainLexicon.REFINED_GRAIN_PHRASES,
            MealBalanceProduceAndGrainLexicon.REFINED_GRAIN_WORDS,
            MealBalanceProteinAndDairyLexicon.PLANT_PROTEIN_OVERRIDES,
            MealBalanceProteinAndDairyLexicon.PROTEIN_DAIRY_PHRASES,
            MealBalanceProteinAndDairyLexicon.NUT_AND_SEED_PHRASES,
            MealBalanceProteinAndDairyLexicon.NUT_AND_SEED_WORDS,
            MealBalanceProteinAndDairyLexicon.RED_OR_PROCESSED_MEAT_PHRASES,
            MealBalanceProteinAndDairyLexicon.RED_OR_PROCESSED_MEAT_WORDS,
            MealBalanceProteinAndDairyLexicon.HEALTHY_PROTEIN_PHRASES,
            MealBalanceProteinAndDairyLexicon.HEALTHY_PROTEIN_WORDS,
            MealBalanceProteinAndDairyLexicon.DAIRY_PHRASES,
            MealBalanceProteinAndDairyLexicon.DAIRY_WORDS,
            MealBalanceBeverageAndModerationLexicon.ALCOHOL_PHRASES,
            MealBalanceBeverageAndModerationLexicon.ALCOHOL_WORDS,
            MealBalanceBeverageAndModerationLexicon.SUGARY_DRINK_PHRASES,
            MealBalanceBeverageAndModerationLexicon.SUGARY_DRINK_WORDS,
            MealBalanceBeverageAndModerationLexicon.VEGETABLE_JUICE_PHRASES,
            MealBalanceBeverageAndModerationLexicon.FRUIT_JUICE_PHRASES,
            MealBalanceBeverageAndModerationLexicon.FRUIT_JUICE_WORDS,
            MealBalanceBeverageAndModerationLexicon.HEALTHY_DRINK_PHRASES,
            MealBalanceBeverageAndModerationLexicon.HEALTHY_DRINK_WORDS,
            MealBalanceBeverageAndModerationLexicon.COFFEE_DAIRY_WORDS,
            MealBalanceBeverageAndModerationLexicon.COFFEE_DAIRY_PHRASES,
            MealBalanceBeverageAndModerationLexicon.SWEETS_PHRASES,
            MealBalanceBeverageAndModerationLexicon.SWEETS_WORDS,
            MealBalanceBeverageAndModerationLexicon.NON_FOOD_OR_NEUTRAL_WORDS
        )

        for (lexicon in allLexicons) {
            assertTrue(lexicon.isNotEmpty())
            for (entry in lexicon) {
                assertTrue("Blank lexicon entry", entry.isNotBlank())
                assertEquals("Entry must be trimmed and lowercase: $entry", entry.trim().lowercase(), entry)
            }
        }

        // Sweet potatoes must stay distinct from white potato phrases.
        assertTrue(
            MealBalanceProduceAndGrainLexicon.SWEET_POTATO_PHRASES.intersect(
                MealBalanceProduceAndGrainLexicon.POTATO_PHRASES
            ).isEmpty()
        )
        // Whole grains and refined grains must stay distinct.
        assertTrue(
            MealBalanceProduceAndGrainLexicon.WHOLE_GRAIN_WORDS.intersect(
                MealBalanceProduceAndGrainLexicon.REFINED_GRAIN_WORDS
            ).isEmpty()
        )
    }
}
