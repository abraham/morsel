package fyi.morsel

import android.content.Context
import coil3.ImageLoader
import fyi.morsel.data.MealRepository
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.db.DatabaseKeyProvider
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.photo.MorselImageLoader
import fyi.morsel.data.photo.PhotoStore
import java.time.Clock

class AppContainer(context: Context, val clock: Clock = Clock.systemUTC()) {
    private val appContext = context.applicationContext

    val databaseKeyProvider: DatabaseKeyProvider by lazy {
        DatabaseKeyProvider.create(appContext)
    }

    val database: MorselDatabase by lazy {
        MorselDatabase.create(appContext, databaseKeyProvider)
    }

    val mealRepository: MealRepository by lazy {
        MealRepository(
            mealDao = database.mealDao(),
            transactionRunner = RoomTransactionRunner(database),
            clock = clock
        )
    }

    val photoStore: PhotoStore by lazy {
        PhotoStore.create(appContext)
    }

    val imageLoader: ImageLoader by lazy {
        MorselImageLoader.create(appContext, photoStore)
    }
}
