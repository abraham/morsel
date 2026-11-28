package fyi.morsel.data

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ItemRepositoryTest {
    private lateinit var clock: MutableClock
    private lateinit var dao: FakeEntryDao
    private lateinit var txRunner: RecordingTransactionRunner
    private lateinit var repository: EntryRepository

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-21T12:00:00Z"))
        dao = FakeEntryDao()
        txRunner = RecordingTransactionRunner()
        repository = EntryRepository(dao, txRunner, clock)
    }

    @Test
    fun createEntry_trimsDescriptionDefaultsToFoodAndNowWithUuids() = runTest {
        val entryId = repository.createEntry(
            items = listOf(NewItemInput(description = "  Sourdough toast with avocado  "))
        )

        val saved = repository.getEntry(entryId)
        assertNotNull(saved)
        assertNull(saved!!.slot)
        assertEquals(4, UUID.fromString(saved.uuid).version())
        assertEquals(clock.instant(), saved.consumedAt)
        assertNull(saved.location)
        assertEquals(clock.instant(), saved.createdAt)
        assertEquals(clock.instant(), saved.updatedAt)
        assertEquals(1, saved.items.size)

        val item = saved.items.single()
        assertEquals(ItemType.FOOD, item.type)
        assertNull(item.preparation)
        assertEquals(4, UUID.fromString(item.uuid).version())
        assertEquals("Sourdough toast with avocado", item.description)
        assertEquals(0, item.position)
        assertTrue(item.photos.isEmpty())
        assertEquals(1, txRunner.transactionCount)
    }

    @Test
    fun createEntry_supportsSlottedMultiItemMixedOriginAndDrinkEntries() = runTest {
        val consumedAt = Instant.parse("2026-11-21T08:30:00Z")
        val location = EntryLocation(label = "Home", source = LocationSource.MANUAL)
        val entryId = repository.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = consumedAt,
            location = location,
            items = listOf(
                NewItemInput(
                    type = ItemType.FOOD,
                    preparation = Preparation.HOMEMADE,
                    description = "Granola and yogurt",
                    photoFileNames = listOf("a.enc")
                ),
                NewItemInput(
                    type = ItemType.FOOD,
                    preparation = Preparation.PRE_MADE,
                    description = "Protein bar"
                ),
                NewItemInput(
                    type = ItemType.DRINK,
                    preparation = Preparation.TAKEOUT,
                    description = "Oat milk latte",
                    photoFileNames = listOf("b.enc")
                )
            )
        )

        val saved = repository.getEntry(entryId)!!
        assertEquals(EntrySlot.BREAKFAST, saved.slot)
        assertEquals(consumedAt, saved.consumedAt)
        assertEquals(location, saved.location)
        assertEquals(listOf(0, 1, 2), saved.items.map { it.position })
        assertEquals(
            listOf(Preparation.HOMEMADE, Preparation.PRE_MADE, Preparation.TAKEOUT),
            saved.items.map { it.preparation }
        )
        assertEquals(listOf(ItemType.FOOD, ItemType.FOOD, ItemType.DRINK), saved.items.map { it.type })
        assertEquals(listOf("a.enc", "b.enc"), saved.allPhotoFileNames)
    }

    @Test(expected = IllegalArgumentException::class)
    fun createEntry_rejectsEmptyItemsList() = runTest {
        repository.createEntry(items = emptyList())
    }

    @Test(expected = IllegalArgumentException::class)
    fun createEntry_rejectsBlankDescription() = runTest {
        repository.createEntry(items = listOf(NewItemInput(description = "   \n\t  ")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun createEntry_rejectsInvalidUuid() = runTest {
        repository.createEntry(items = listOf(NewItemInput(description = "Toast")), uuid = "not-a-uuid")
    }

    @Test
    fun createEntry_allowsUpToFivePhotosPerItemWithContiguousPositions() = runTest {
        val photos = listOf("a.enc", "b.enc", "c.enc", "d.enc", "e.enc")
        val entryId = repository.createEntry(
            items = listOf(NewItemInput(description = "Tapas", photoFileNames = photos))
        )

        val saved = repository.getEntry(entryId)!!.items.single()
        assertEquals(photos, saved.photos.map { it.fileName })
        assertEquals(listOf(0, 1, 2, 3, 4), saved.photos.map { it.position })
    }

    @Test(expected = IllegalArgumentException::class)
    fun createEntry_rejectsMoreThanFivePhotos() = runTest {
        repository.createEntry(
            items = listOf(
                NewItemInput(
                    description = "Feast",
                    photoFileNames = listOf("1.enc", "2.enc", "3.enc", "4.enc", "5.enc", "6.enc")
                )
            )
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun createEntry_rejectsDuplicatePhotoFileNamesAcrossItems() = runTest {
        repository.createEntry(
            items = listOf(
                NewItemInput(description = "Ramen", photoFileNames = listOf("same.enc")),
                NewItemInput(description = "Tea", type = ItemType.DRINK, photoFileNames = listOf("same.enc"))
            )
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun createEntry_rejectsBlankPhotoFileName() = runTest {
        repository.createEntry(
            items = listOf(NewItemInput(description = "Ramen", photoFileNames = listOf("valid.enc", "  ")))
        )
    }

    @Test
    fun createEntry_normalizesAndPersistsLocationSnapshot() = runTest {
        val location = EntryLocation(
            label = "  Ritual Coffee Roasters  ",
            address = "  Valencia St, San Francisco  ",
            latitude = 37.75645,
            longitude = -122.42142,
            osmType = OsmElementType.NODE,
            osmId = 123456789L,
            source = LocationSource.OSM_SEARCH
        )
        val entryId = repository.createEntry(
            location = location,
            items = listOf(NewItemInput(type = ItemType.DRINK, description = "Cortado"))
        )

        val saved = repository.getEntry(entryId)!!
        assertEquals(
            location.copy(label = "Ritual Coffee Roasters", address = "Valencia St, San Francisco"),
            saved.location
        )
    }

    @Test
    fun createEntry_normalizesBlankLocationAddressToNull() = runTest {
        val entryId = repository.createEntry(
            location = EntryLocation(label = "Home", address = "   ", source = LocationSource.MANUAL),
            items = listOf(NewItemInput(description = "Toast"))
        )

        val saved = repository.getEntry(entryId)!!
        assertEquals(EntryLocation(label = "Home", address = null, source = LocationSource.MANUAL), saved.location)
    }

    @Test
    fun createEntry_rejectsInvalidLocations() = runTest {
        val invalidLocations = listOf(
            EntryLocation(label = "   ", source = LocationSource.MANUAL),
            EntryLocation(
                label = "Half coords",
                latitude = 37.7,
                longitude = null,
                source = LocationSource.OSM_MAP_PIN
            ),
            EntryLocation(
                label = "Half coords",
                latitude = null,
                longitude = -122.4,
                source = LocationSource.OSM_MAP_PIN
            ),
            EntryLocation(
                label = "Lat out of range",
                latitude = 91.0,
                longitude = 0.0,
                source = LocationSource.OSM_MAP_PIN
            ),
            EntryLocation(
                label = "Lon out of range",
                latitude = 0.0,
                longitude = -181.0,
                source = LocationSource.OSM_MAP_PIN
            ),
            EntryLocation(
                label = "NaN coord",
                latitude = Double.NaN,
                longitude = 0.0,
                source = LocationSource.OSM_MAP_PIN
            ),
            EntryLocation(
                label = "OSM type without id",
                latitude = 37.7,
                longitude = -122.4,
                osmType = OsmElementType.NODE,
                osmId = null,
                source = LocationSource.OSM_SEARCH
            ),
            EntryLocation(
                label = "OSM id without type",
                latitude = 37.7,
                longitude = -122.4,
                osmType = null,
                osmId = 42L,
                source = LocationSource.OSM_SEARCH
            ),
            EntryLocation(
                label = "Non-positive OSM id",
                latitude = 37.7,
                longitude = -122.4,
                osmType = OsmElementType.WAY,
                osmId = 0L,
                source = LocationSource.OSM_SEARCH
            ),
            EntryLocation(
                label = "OSM element without coords",
                osmType = OsmElementType.RELATION,
                osmId = 77L,
                source = LocationSource.OSM_SEARCH
            )
        )

        for (invalid in invalidLocations) {
            assertThrows("Expected rejection for $invalid", IllegalArgumentException::class.java) {
                kotlinx.coroutines.runBlocking {
                    repository.createEntry(location = invalid, items = listOf(NewItemInput(description = "Coffee")))
                }
            }
        }
    }

    @Test
    fun updateEntry_preservesUuidsUpdatesSlotLocationItemsAndReportsRemovedPhotos() = runTest {
        val createdAt = clock.instant()
        val entryId = repository.createEntry(
            slot = EntrySlot.LUNCH,
            consumedAt = createdAt,
            items = listOf(
                NewItemInput(
                    type = ItemType.FOOD,
                    preparation = Preparation.HOMEMADE,
                    description = "Soup",
                    photoFileNames = listOf("p1.enc", "p2.enc")
                ),
                NewItemInput(
                    type = ItemType.DRINK,
                    description = "Water",
                    photoFileNames = listOf("p3.enc")
                )
            )
        )
        val original = repository.getEntry(entryId)!!
        val waterItem = original.items[1]

        clock.advance(Duration.ofMinutes(15))
        val updatedAt = clock.instant()
        val newConsumedAt = createdAt.minus(Duration.ofMinutes(30))
        val newLocation = EntryLocation(label = "Cafe", source = LocationSource.MANUAL)

        // Drop Soup (p1, p2 removed), keep Water at position 0 (with p3 + new p4), add new Salad at position 1.
        val result = repository.updateEntry(
            entryId = entryId,
            slot = EntrySlot.DINNER,
            consumedAt = newConsumedAt,
            location = newLocation,
            items = listOf(
                UpdateItemInput(
                    id = waterItem.id,
                    type = ItemType.DRINK,
                    preparation = Preparation.DINING_OUT,
                    description = "  Iced matcha  ",
                    photoFileNames = listOf("p3.enc", "p4.enc")
                ),
                UpdateItemInput(
                    id = null,
                    type = ItemType.FOOD,
                    preparation = Preparation.TAKEOUT,
                    description = "Caesar salad"
                )
            )
        )

        assertEquals(listOf("p1.enc", "p2.enc"), result.removedPhotoFileNames)
        val updated = repository.getEntry(entryId)!!
        assertEquals(original.uuid, updated.uuid)
        assertEquals(EntrySlot.DINNER, updated.slot)
        assertEquals(newConsumedAt, updated.consumedAt)
        assertEquals(newLocation, updated.location)
        assertEquals(createdAt, updated.createdAt)
        assertEquals(updatedAt, updated.updatedAt)
        assertEquals(2, updated.items.size)

        val updatedFirst = updated.items[0]
        assertEquals(waterItem.id, updatedFirst.id)
        assertEquals(waterItem.uuid, updatedFirst.uuid)
        assertEquals(0, updatedFirst.position)
        assertEquals(Preparation.DINING_OUT, updatedFirst.preparation)
        assertEquals("Iced matcha", updatedFirst.description)
        assertEquals(listOf("p3.enc", "p4.enc"), updatedFirst.photos.map { it.fileName })
        assertEquals(createdAt, updatedFirst.photos[0].createdAt)
        assertEquals(updatedAt, updatedFirst.photos[1].createdAt)

        val addedSecond = updated.items[1]
        assertEquals(1, addedSecond.position)
        assertEquals(Preparation.TAKEOUT, addedSecond.preparation)
        assertEquals("Caesar salad", addedSecond.description)
    }

    @Test
    fun updateEntry_leavesPhotoRowsUntouchedWhenPhotosAreUnchanged() = runTest {
        val entryId = repository.createEntry(
            items = listOf(NewItemInput(description = "Lunch", photoFileNames = listOf("p1.enc", "p2.enc")))
        )
        val existingItem = repository.getEntry(entryId)!!.items.single()
        val photoIdsBefore = existingItem.photos.map { it.id }

        val result = repository.updateEntry(
            entryId = entryId,
            slot = null,
            consumedAt = clock.instant(),
            location = null,
            items = listOf(
                UpdateItemInput(
                    id = existingItem.id,
                    type = ItemType.FOOD,
                    description = "Bigger lunch",
                    photoFileNames = listOf("p1.enc", "p2.enc")
                )
            )
        )

        assertEquals(photoIdsBefore, repository.getEntry(entryId)!!.items.single().photos.map { it.id })
        assertTrue(result.removedPhotoFileNames.isEmpty())
        assertEquals("Bigger lunch", repository.getEntry(entryId)!!.items.single().description)
    }

    @Test(expected = NoSuchElementException::class)
    fun updateEntry_throwsWhenEntryDoesNotExist() = runTest {
        repository.updateEntry(
            entryId = 999L,
            slot = null,
            consumedAt = clock.instant(),
            location = null,
            items = listOf(UpdateItemInput(description = "Ghost item"))
        )
    }

    @Test
    fun appendItemToEntry_addsItemAtNextPositionAndUpdatesTimestamp() = runTest {
        val entryId = repository.createEntry(
            slot = EntrySlot.BREAKFAST,
            items = listOf(NewItemInput(description = "Granola"))
        )
        clock.advance(Duration.ofMinutes(5))

        repository.appendItemToEntry(
            entryId = entryId,
            item = NewItemInput(type = ItemType.DRINK, preparation = Preparation.HOMEMADE, description = "Black coffee")
        )

        val updated = repository.getEntry(entryId)!!
        assertEquals(clock.instant(), updated.updatedAt)
        assertEquals(listOf("Granola", "Black coffee"), updated.items.map { it.description })
        assertEquals(listOf(0, 1), updated.items.map { it.position })
    }

    @Test
    fun observeEntries_ordersByConsumedAtDescending() = runTest {
        val breakfast = Instant.parse("2026-11-21T07:00:00Z")
        val coffee = Instant.parse("2026-11-21T09:00:00Z")
        val lunch = Instant.parse("2026-11-21T12:30:00Z")
        val snack = Instant.parse("2026-11-21T15:00:00Z")

        repository.createEntry(consumedAt = lunch, items = listOf(NewItemInput(description = "Lunch")))
        repository.createEntry(consumedAt = breakfast, items = listOf(NewItemInput(description = "Breakfast")))
        repository.createEntry(
            consumedAt = coffee,
            items = listOf(NewItemInput(type = ItemType.DRINK, description = "Espresso"))
        )
        repository.createEntry(consumedAt = snack, items = listOf(NewItemInput(description = "Snack")))

        assertEquals(
            listOf("Snack", "Lunch", "Espresso", "Breakfast"),
            repository.observeEntries().first().map { it.items.single().description }
        )
    }

    @Test
    fun deleteAndRestoreEntry_preservesSlotLocationItemsOriginsUuidsAndPhotos() = runTest {
        val consumedAt = Instant.parse("2026-11-21T11:15:00Z")
        val location = EntryLocation(
            label = "Pho Place",
            address = "Main St",
            latitude = 41.8781,
            longitude = -87.6298,
            osmType = OsmElementType.NODE,
            osmId = 555L,
            source = LocationSource.OSM_SEARCH
        )
        val entryId = repository.createEntry(
            slot = EntrySlot.DINNER,
            consumedAt = consumedAt,
            location = location,
            items = listOf(
                NewItemInput(
                    type = ItemType.FOOD,
                    preparation = Preparation.DINING_OUT,
                    description = "Pho",
                    photoFileNames = listOf("pho1.enc", "pho2.enc")
                ),
                NewItemInput(
                    type = ItemType.DRINK,
                    preparation = Preparation.DINING_OUT,
                    description = "Iced tea"
                )
            )
        )

        val deleted = repository.deleteEntry(entryId)
        assertNotNull(deleted)
        assertNull(repository.getEntry(entryId))
        assertTrue(repository.getAllReferencedPhotoFileNames().isEmpty())

        val restoredId = repository.restoreEntry(deleted!!)
        val restored = repository.getEntry(restoredId)!!
        assertEquals(deleted, restored)
        assertEquals(setOf("pho1.enc", "pho2.enc"), repository.getAllReferencedPhotoFileNames())
    }

    @Test
    fun hasFoodConsumedBetween_matchesOnlyFoodInRangeAndNotifiesFoodCallback() = runTest {
        var foodChangeCount = 0
        val repo = EntryRepository(
            entryDao = dao,
            transactionRunner = txRunner,
            clock = clock,
            onFoodItemsChanged = { foodChangeCount += 1 }
        )

        val drinkTime = Instant.parse("2026-11-21T11:30:00Z")
        val drinkEntryId = repo.createEntry(
            consumedAt = drinkTime,
            items = listOf(NewItemInput(type = ItemType.DRINK, description = "Latte"))
        )
        assertEquals(0, foodChangeCount)
        assertFalse(
            repo.hasFoodConsumedBetween(
                Instant.parse("2026-11-21T10:30:00Z"),
                Instant.parse("2026-11-21T12:15:00Z")
            )
        )

        val foodTime = Instant.parse("2026-11-21T11:15:00Z")
        val foodEntryId = repo.createEntry(
            consumedAt = foodTime,
            items = listOf(NewItemInput(type = ItemType.FOOD, description = "Toast"))
        )
        assertEquals(1, foodChangeCount)
        assertTrue(
            repo.hasFoodConsumedBetween(
                Instant.parse("2026-11-21T10:30:00Z"),
                Instant.parse("2026-11-21T12:15:00Z")
            )
        )
        assertFalse(
            repo.hasFoodConsumedBetween(
                Instant.parse("2026-11-21T11:16:00Z"),
                Instant.parse("2026-11-21T12:15:00Z")
            )
        )

        // Updating a drink-only entry without touching food does not fire the food callback.
        val drinkItemId = repo.getEntry(drinkEntryId)!!.items.single().id
        repo.updateEntry(
            entryId = drinkEntryId,
            slot = null,
            consumedAt = drinkTime,
            location = null,
            items = listOf(UpdateItemInput(id = drinkItemId, type = ItemType.DRINK, description = "Iced latte"))
        )
        assertEquals(1, foodChangeCount)

        // Deleting and restoring a food entry fires the callback each time.
        val deleted = repo.deleteEntry(foodEntryId)!!
        assertEquals(2, foodChangeCount)
        repo.restoreEntry(deleted)
        assertEquals(3, foodChangeCount)
    }

    @Test
    fun createAndUpdateEntry_mergeItemsWhenSameDaySlotAlreadyExistsAndKeepUnslottedSeparate() = runTest {
        val morning = Instant.parse("2026-11-21T08:00:00Z")
        val laterMorning = Instant.parse("2026-11-21T08:30:00Z")
        val nextDayMorning = Instant.parse("2026-11-22T08:00:00Z")

        val firstBreakfastId = repository.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = morning,
            items = listOf(NewItemInput(ItemType.FOOD, description = "Oatmeal", photoFileNames = listOf("oats.enc"))),
            zoneId = ZoneOffset.UTC
        )
        // Logging another Breakfast on the same day merges into firstBreakfastId.
        val mergedId = repository.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = laterMorning,
            items = listOf(NewItemInput(ItemType.DRINK, description = "Black coffee")),
            zoneId = ZoneOffset.UTC
        )
        assertEquals(firstBreakfastId, mergedId)

        val mergedBreakfast = repository.getEntry(firstBreakfastId)!!
        assertEquals(listOf("Oatmeal", "Black coffee"), mergedBreakfast.items.map { it.description })
        assertEquals(listOf("oats.enc"), mergedBreakfast.items[0].photos.map { it.fileName })

        // Same slot on the next day stays a separate entry.
        val nextDayBreakfastId = repository.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = nextDayMorning,
            items = listOf(NewItemInput(ItemType.FOOD, description = "Eggs")),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(nextDayBreakfastId != firstBreakfastId)

        // Two unslotted entries on the same day remain distinct.
        val drink1Id = repository.createEntry(
            slot = null,
            consumedAt = morning,
            items = listOf(NewItemInput(ItemType.DRINK, description = "Water")),
            zoneId = ZoneOffset.UTC
        )
        val drink2Id = repository.createEntry(
            slot = null,
            consumedAt = laterMorning,
            items = listOf(NewItemInput(ItemType.DRINK, description = "Tea", photoFileNames = listOf("tea.enc"))),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(drink1Id != drink2Id)

        // Editing an unslotted entry to assign today's Breakfast merges it into firstBreakfastId cleanly.
        val teaItemId = repository.getEntry(drink2Id)!!.items.single().id
        val updateResult = repository.updateEntry(
            entryId = drink2Id,
            slot = EntrySlot.BREAKFAST,
            consumedAt = laterMorning,
            location = null,
            items = listOf(
                UpdateItemInput(
                    id = teaItemId,
                    type = ItemType.DRINK,
                    description = "Green tea",
                    photoFileNames = listOf("tea.enc")
                )
            ),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(updateResult.removedPhotoFileNames.isEmpty())
        assertNull(repository.getEntry(drink2Id))

        val afterEditMerge = repository.getEntry(firstBreakfastId)!!
        assertEquals(listOf("Oatmeal", "Black coffee", "Green tea"), afterEditMerge.items.map { it.description })
        assertEquals(teaItemId, afterEditMerge.items[2].id)
        assertEquals(listOf("tea.enc"), afterEditMerge.items[2].photos.map { it.fileName })
    }

    @Test
    fun entryWrittenInAnotherTimeZone_usesStoredLocalDateForQueriesMergesUpdatesAndRestore() = runTest {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val newYork = ZoneId.of("America/New_York")
        // 2026-11-22 07:30 JST == 2026-11-21 17:30 EST (different civil day in Tokyo vs New York/UTC).
        val tokyoBreakfastTime = ZonedDateTime.of(2026, 11, 22, 7, 30, 0, 0, tokyo).toInstant()
        val nyNov21BreakfastTime = ZonedDateTime.of(2026, 11, 21, 8, 0, 0, 0, newYork).toInstant()
        val nyNov22BreakfastTime = ZonedDateTime.of(2026, 11, 22, 8, 0, 0, 0, newYork).toInstant()

        val tokyoEntryId = repository.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = tokyoBreakfastTime,
            items = listOf(NewItemInput(ItemType.FOOD, description = "Onigiri")),
            zoneId = tokyo
        )
        assertEquals(LocalDate.of(2026, 11, 22), repository.getEntry(tokyoEntryId)!!.localDate)

        // Date-range query matches the Tokyo entry by local_date (2026-11-22), not UTC/NY day (2026-11-21).
        val nov22Entries = repository.observeEntriesInDateRange(
            LocalDate.of(2026, 11, 22),
            LocalDate.of(2026, 11, 22)
        ).first()
        assertEquals(listOf(tokyoEntryId), nov22Entries.map { it.id })
        assertTrue(
            repository.observeEntriesInDateRange(
                LocalDate.of(2026, 11, 21),
                LocalDate.of(2026, 11, 21)
            ).first().isEmpty()
        )

        // Logging Breakfast on 2026-11-21 in New York stays separate (does NOT collide with Tokyo's 2026-11-22).
        val nyNov21Id = repository.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = nyNov21BreakfastTime,
            items = listOf(NewItemInput(ItemType.FOOD, description = "Bagel")),
            zoneId = newYork
        )
        assertTrue(nyNov21Id != tokyoEntryId)
        assertEquals(LocalDate.of(2026, 11, 21), repository.getEntry(nyNov21Id)!!.localDate)

        // Logging Breakfast on 2026-11-22 in New York merges into Tokyo's 2026-11-22 Breakfast via local_date.
        val mergedId = repository.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = nyNov22BreakfastTime,
            items = listOf(NewItemInput(ItemType.DRINK, description = "Matcha")),
            zoneId = newYork
        )
        assertEquals(tokyoEntryId, mergedId)
        assertEquals(
            listOf("Onigiri", "Matcha"),
            repository.getEntry(tokyoEntryId)!!.items.map { it.description }
        )

        // Editing the Tokyo entry from New York without changing consumedAt preserves localDate = 2026-11-22.
        val loaded = repository.getEntry(tokyoEntryId)!!
        repository.updateEntry(
            entryId = tokyoEntryId,
            slot = EntrySlot.BREAKFAST,
            consumedAt = loaded.consumedAt,
            location = null,
            items = loaded.items.map { item ->
                UpdateItemInput(id = item.id, type = item.type, description = "${item.description}!")
            },
            zoneId = newYork
        )
        assertEquals(LocalDate.of(2026, 11, 22), repository.getEntry(tokyoEntryId)!!.localDate)

        // Deleting and restoring preserves localDate = 2026-11-22 even though clock.zone is UTC.
        val deleted = repository.deleteEntry(tokyoEntryId)!!
        val restoredId = repository.restoreEntry(deleted)
        assertEquals(LocalDate.of(2026, 11, 22), repository.getEntry(restoredId)!!.localDate)

        // Explicitly changing consumedAt in updateEntry recomputes localDate in the provided zoneId.
        val restored = repository.getEntry(restoredId)!!
        val movedTime = ZonedDateTime.of(2026, 11, 23, 9, 0, 0, 0, newYork).toInstant()
        repository.updateEntry(
            entryId = restoredId,
            slot = EntrySlot.BREAKFAST,
            consumedAt = movedTime,
            location = null,
            items = restored.items.map { item ->
                UpdateItemInput(id = item.id, type = item.type, description = item.description)
            },
            zoneId = newYork
        )
        assertEquals(LocalDate.of(2026, 11, 23), repository.getEntry(restoredId)!!.localDate)
    }
}
