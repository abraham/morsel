package fyi.morsel.data

import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SavedPlaceRepositoryTest {
    private lateinit var entryDao: FakeEntryDao
    private lateinit var savedPlaceDao: FakeSavedPlaceDao
    private lateinit var txRunner: RecordingTransactionRunner
    private lateinit var clock: MutableClock
    private lateinit var entryRepository: EntryRepository
    private lateinit var savedPlaceRepository: SavedPlaceRepository

    @Before
    fun setUp() {
        entryDao = FakeEntryDao()
        savedPlaceDao = FakeSavedPlaceDao(entryDao)
        txRunner = RecordingTransactionRunner()
        clock = MutableClock(Instant.parse("2026-11-21T12:00:00Z"))
        entryRepository = EntryRepository(entryDao, txRunner, clock)
        savedPlaceRepository = SavedPlaceRepository(savedPlaceDao, txRunner, clock)
    }

    @Test
    fun getRecentLocations_deduplicatesByOsmOrNormalizedLabelAndOrdersMostRecentFirst() = runTest {
        val osmCafeOlder = EntryLocation(
            label = "Cafe Old Name",
            latitude = 37.75645,
            longitude = -122.42142,
            osmType = OsmElementType.NODE,
            osmId = 100L,
            source = LocationSource.OSM_SEARCH
        )
        val osmCafeNewer = osmCafeOlder.copy(label = "Cafe New Name")
        val homeLower = EntryLocation(label = "home", source = LocationSource.MANUAL)
        val homeTitle = EntryLocation(label = "Home", source = LocationSource.MANUAL)

        entryRepository.createEntry(
            consumedAt = Instant.parse("2026-11-21T08:00:00Z"),
            location = homeLower,
            items = listOf(NewItemInput(description = "Breakfast"))
        )
        entryRepository.createEntry(
            consumedAt = Instant.parse("2026-11-21T09:00:00Z"),
            location = osmCafeOlder,
            items = listOf(NewItemInput(description = "Coffee 1"))
        )
        entryRepository.createEntry(
            consumedAt = Instant.parse("2026-11-21T18:00:00Z"),
            location = homeTitle,
            items = listOf(NewItemInput(description = "Dinner"))
        )
        entryRepository.createEntry(
            consumedAt = Instant.parse("2026-11-21T19:00:00Z"),
            location = osmCafeNewer,
            items = listOf(NewItemInput(description = "Coffee 2"))
        )

        val recent = savedPlaceRepository.getRecentLocations()
        assertEquals(listOf("Cafe New Name", "Home"), recent.map { it.label })
        assertEquals(listOf("Cafe New Name"), savedPlaceRepository.getRecentLocations(limit = 1).map { it.label })
    }

    @Test
    fun savedPlaces_crudWorksAndDoesNotMutateHistoricalEntrySnapshots() = runTest {
        val placeId = savedPlaceRepository.savePlace(label = "  Home  ", address = "  ")
        val savedPlace = savedPlaceRepository.getSavedPlace(placeId)!!
        assertEquals("Home", savedPlace.label)
        assertNull(savedPlace.address)

        val entryId = entryRepository.createEntry(
            location = EntryLocation(
                label = savedPlace.label,
                address = savedPlace.address,
                source = LocationSource.SAVED_PLACE
            ),
            items = listOf(NewItemInput(description = "Oatmeal"))
        )

        clock.advance(Duration.ofMinutes(10))
        savedPlaceRepository.updateSavedPlace(placeId = placeId, label = "Old Apartment", address = "Oak St")
        assertEquals("Old Apartment", savedPlaceRepository.getSavedPlace(placeId)!!.label)
        assertEquals("Home", entryRepository.getEntry(entryId)!!.location!!.label)

        assertTrue(savedPlaceRepository.deleteSavedPlace(placeId))
        assertNull(savedPlaceRepository.getSavedPlace(placeId))
        assertEquals("Home", entryRepository.getEntry(entryId)!!.location!!.label)
    }

    @Test
    fun deleteReturningRestoreAndFindDuplicate_preserveAllFieldsAndRespectExclusions() = runTest {
        val cafeId = savedPlaceRepository.savePlace(
            label = "Ritual Coffee",
            address = "Valencia Street, San Francisco",
            latitude = 37.75645,
            longitude = -122.42142,
            osmType = OsmElementType.NODE,
            osmId = 4242L
        )
        val homeId = savedPlaceRepository.savePlace(label = "Home")

        // Duplicate detection matches OSM identity even under a different label, and matches label-only places case-insensitively.
        val osmKey = PlaceKey.Osm(OsmElementType.NODE, 4242L)
        assertEquals(cafeId, savedPlaceRepository.findDuplicate(osmKey)?.id)
        assertNull(savedPlaceRepository.findDuplicate(osmKey, excludePlaceId = cafeId))

        val homeKey = PlaceKey.of("  HOME ", null, null, null, null)
        assertEquals(homeId, savedPlaceRepository.findDuplicate(homeKey)?.id)
        assertNull(savedPlaceRepository.findDuplicate(homeKey, excludePlaceId = homeId))

        // Delete returning snapshot + restore preserves label, address, coordinates, OSM identity, and timestamps.
        val deleted = savedPlaceRepository.deleteSavedPlaceReturning(cafeId)!!
        assertEquals("Ritual Coffee", deleted.label)
        assertNull(savedPlaceRepository.getSavedPlace(cafeId))
        assertNull(savedPlaceRepository.deleteSavedPlaceReturning(cafeId))

        val restoredId = savedPlaceRepository.restoreSavedPlace(deleted)
        val restored = savedPlaceRepository.getSavedPlace(restoredId)!!
        assertEquals(deleted.label, restored.label)
        assertEquals(deleted.address, restored.address)
        assertEquals(deleted.latitude, restored.latitude)
        assertEquals(deleted.longitude, restored.longitude)
        assertEquals(deleted.osmType, restored.osmType)
        assertEquals(deleted.osmId, restored.osmId)
        assertEquals(deleted.createdAt, restored.createdAt)
        assertEquals(deleted.updatedAt, restored.updatedAt)
    }
}
