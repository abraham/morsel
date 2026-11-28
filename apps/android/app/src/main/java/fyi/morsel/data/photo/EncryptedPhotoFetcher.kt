package fyi.morsel.data.photo

import android.content.Context
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import okio.buffer
import okio.source

data class EncryptedPhotoRequest(val fileName: String, val thumbnail: Boolean = false)

class EncryptedPhotoKeyer : Keyer<EncryptedPhotoRequest> {
    override fun key(data: EncryptedPhotoRequest, options: Options): String =
        "${data.fileName}:${if (data.thumbnail) "thumb" else "full"}"
}

class EncryptedPhotoFetcher(
    private val data: EncryptedPhotoRequest,
    private val options: Options,
    private val photoStore: PhotoStore
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val stream = photoStore.openDecryptedStream(
            fileName = data.fileName,
            thumbnail = data.thumbnail
        )
        return SourceFetchResult(
            source = ImageSource(
                source = stream.source().buffer(),
                fileSystem = options.fileSystem
            ),
            mimeType = "image/jpeg",
            dataSource = DataSource.DISK
        )
    }

    class Factory(private val photoStore: PhotoStore) : Fetcher.Factory<EncryptedPhotoRequest> {
        override fun create(data: EncryptedPhotoRequest, options: Options, imageLoader: ImageLoader): Fetcher =
            EncryptedPhotoFetcher(data, options, photoStore)
    }
}

object MorselImageLoader {
    /**
     * Creates a Coil [ImageLoader] with disk caching disabled so decrypted photos never touch disk.
     */
    fun create(context: Context, photoStore: PhotoStore): ImageLoader = ImageLoader.Builder(context.applicationContext)
        .diskCache(null)
        .components {
            add(EncryptedPhotoKeyer())
            add(EncryptedPhotoFetcher.Factory(photoStore))
        }
        .build()
}
