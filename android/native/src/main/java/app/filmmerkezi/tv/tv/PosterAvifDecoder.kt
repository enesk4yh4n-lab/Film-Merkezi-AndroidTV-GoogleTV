package app.filmmerkezi.tv.tv

import android.graphics.Bitmap
import com.bumptech.glide.load.ImageHeaderParser
import com.bumptech.glide.load.ImageHeaderParserUtils
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.ResourceDecoder
import com.bumptech.glide.load.engine.Resource
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapResource
import org.aomedia.avif.android.AvifDecoder
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer

/** Glide's system decoders do not support AVIF on older devices. */
internal class PosterAvifDecoder(
    private val parsers:List<ImageHeaderParser>,
    private val arrays:ArrayPool,
    private val bitmaps:BitmapPool
):ResourceDecoder<InputStream,Bitmap> {
    override fun handles(source:InputStream,options:Options):Boolean {
        val type=ImageHeaderParserUtils.getType(parsers,source,arrays)
        return type==ImageHeaderParser.ImageType.AVIF||type==ImageHeaderParser.ImageType.ANIMATED_AVIF
    }

    override fun decode(source:InputStream,width:Int,height:Int,options:Options):Resource<Bitmap>? {
        val output=ByteArrayOutputStream()
        val buffer=arrays.get(8192,ByteArray::class.java)
        try {
            while(true){
                val count=source.read(buffer)
                if(count<0)break
                if(output.size()+count>MAX_BYTES)return null
                output.write(buffer,0,count)
            }
        } finally {
            arrays.put(buffer)
        }
        val encoded=ByteBuffer.allocateDirect(output.size())
        encoded.put(output.toByteArray())
        encoded.flip()
        val info=AvifDecoder.Info()
        if(!AvifDecoder.getInfo(encoded,encoded.remaining(),info)||
            info.width<=0||info.height<=0||info.width.toLong()*info.height>MAX_PIXELS)return null
        val config=if(info.alphaPresent)Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
        val bitmap=bitmaps.getDirty(info.width,info.height,config)
        if(AvifDecoder.decode(encoded,encoded.remaining(),bitmap,1))return BitmapResource.obtain(bitmap,bitmaps)
        bitmaps.put(bitmap)
        return null
    }

    private companion object {
        const val MAX_BYTES=2*1024*1024
        const val MAX_PIXELS=2_000_000L
    }
}
