package fyi.morsel.data.photo

import android.Manifest
import android.graphics.BitmapFactory
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Captures a real photo the same way CaptureScreen does (in-memory JPEG + ImageInfo.rotationDegrees)
 * and checks AndroidPhotoProcessor turns it upright. Runs against the device's actual camera HAL.
 */
@RunWith(AndroidJUnit4::class)
class CameraCaptureOrientationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Before
    fun grantCamera() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
    }

    @Test
    fun portraitCapture_isPortraitAfterProcessing() {
        val provider = ProcessCameraProvider.getInstance(context).get(10, TimeUnit.SECONDS)
        assumeTrue("No back camera", provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))

        // Natural (portrait) device orientation, as when holding a phone upright to photograph a meal.
        val imageCapture = ImageCapture.Builder().setTargetRotation(Surface.ROTATION_0).build()
        val captured = CompletableFuture<Pair<ByteArray, Int>>()
        val callbackExecutor = Executors.newSingleThreadExecutor()

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                provider.unbindAll()
                provider.bindToLifecycle(activity, CameraSelector.DEFAULT_BACK_CAMERA, imageCapture)
                imageCapture.takePicture(
                    callbackExecutor,
                    object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureSuccess(image: ImageProxy) {
                            image.use {
                                val buffer = it.planes[0].buffer.apply { rewind() }
                                captured.complete(
                                    ByteArray(buffer.remaining()).also(buffer::get) to it.imageInfo.rotationDegrees
                                )
                            }
                        }

                        override fun onError(exception: ImageCaptureException) {
                            captured.completeExceptionally(exception)
                        }
                    }
                )
            }
            val (jpeg, rotationDegrees) = captured.get(20, TimeUnit.SECONDS)
            scenario.onActivity { provider.unbindAll() }
            callbackExecutor.shutdown()

            val exifOrientation = ExifInterface(ByteArrayInputStream(jpeg))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
            val raw = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                .also { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, it) }

            val processed = AndroidPhotoProcessor().process({ ByteArrayInputStream(jpeg) }, rotationDegrees).fullJpeg
            val output = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                .also { BitmapFactory.decodeByteArray(processed, 0, processed.size, it) }

            assertTrue(
                "Expected portrait output but got ${output.outWidth}x${output.outHeight} " +
                    "(raw JPEG ${raw.outWidth}x${raw.outHeight}, EXIF orientation=$exifOrientation, " +
                    "ImageInfo.rotationDegrees=$rotationDegrees)",
                output.outHeight > output.outWidth
            )
        }
    }
}
