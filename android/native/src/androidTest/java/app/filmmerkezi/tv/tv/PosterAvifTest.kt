package app.filmmerkezi.tv.tv

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.bumptech.glide.Glide
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.engine.DiskCacheStrategy
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test

class PosterAvifTest {
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val context=instrumentation.targetContext

    @Test fun glideLoadsAvifOnTheTv(){
        val image=File.createTempFile("sample-poster",".avif",context.cacheDir)
        try {
            instrumentation.context.assets.open("poster-test/small.avif").use{input->
                image.outputStream().use{input.copyTo(it)}
            }
            checkPoster(image,24,40)
        } finally {
            image.delete()
        }
    }

    @Test fun oversizedAvifIsRejectedBeforeCreatingABitmap(){
        val glide=Glide.get(context)
        val decoder=PosterAvifDecoder(glide.registry.imageHeaderParsers,glide.arrayPool,glide.bitmapPool)
        instrumentation.context.assets.open("poster-test/oversized.avif").use{
            assertNull(decoder.decode(it,120,160,Options()))
        }
    }

    @Test fun downloadedSitePostersLoadThroughGlide(){
        val root=checkNotNull(context.getExternalFilesDir(null)).resolve("poster-qa")
        assumeTrue(root.resolve("p016.avif").isFile&&root.resolve("p006.jpg").isFile)
        checkPoster(root.resolve("p016.avif"),780,1170)
        checkPoster(root.resolve("p006.jpg"),350,227)
    }

    private fun checkPoster(file:File,width:Int,height:Int){
        instrumentation.runOnMainSync{Posters.initialize(context,TvServices.get(context))}
        val manager=Glide.with(context)
        val target=manager.asBitmap().load(file).diskCacheStrategy(DiskCacheStrategy.NONE)
            .skipMemoryCache(true).submit()
        try {
            val bitmap:Bitmap=target.get(10,TimeUnit.SECONDS)
            assertEquals(width,bitmap.width)
            assertEquals(height,bitmap.height)
        } finally {
            manager.clear(target)
        }
    }
}
