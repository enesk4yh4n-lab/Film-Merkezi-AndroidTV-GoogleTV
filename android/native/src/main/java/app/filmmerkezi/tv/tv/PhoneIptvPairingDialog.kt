package app.filmmerkezi.tv.tv

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.updates.PhoneIptvPairing
import app.filmmerkezi.tv.updates.UserIptv
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.*

internal class PhoneIptvPairingDialog(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val store: UserIptv = UserIptv.get(activity),
    private val factory: () -> PhoneIptvPairing = {
        PhoneIptvPairing(client=app.filmmerkezi.tv.LegacyTls.configure(activity.applicationContext,okhttp3.OkHttpClient.Builder()).build())
    }
) {
    private val body = LinearLayout(activity).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER_HORIZONTAL }
    private var window: ClassicDialog?=null
    private var client: PhoneIptvPairing?=null
    private var work: Job?=null
    private var clock: Job?=null
    private var closed=false
    private val lifecycle=object:Application.ActivityLifecycleCallbacks {
        override fun onActivityStopped(value:Activity) { if(value===activity)window?.dismiss() }
        override fun onActivityCreated(value:Activity,state:Bundle?) {}
        override fun onActivityStarted(value:Activity) {}
        override fun onActivityResumed(value:Activity) {}
        override fun onActivityPaused(value:Activity) {}
        override fun onActivitySaveInstanceState(value:Activity,state:Bundle) {}
        override fun onActivityDestroyed(value:Activity) {}
    }
    fun open(onClosed:()->Unit):ClassicDialog {
        val dialog=ClassicDialog.Builder(activity).setTitle(R.string.iptv_phone_title).setView(body)
            .largeBack().setNegativeButton(R.string.tv_cancel,null).create()
        window=dialog
        activity.application.registerActivityLifecycleCallbacks(lifecycle)
        dialog.onClosed {
            closed=true;work?.cancel();clock?.cancel();client?.close()
            activity.application.unregisterActivityLifecycleCallbacks(lifecycle)
            onClosed()
        }
        dialog.show();start()
        return dialog
    }
    private fun text(value:String,size:Float=13f,parent:LinearLayout=body)=ClassicUi.text(activity,value,size).also { parent.addView(it) }
    private fun action(id:Int,tag:String,run:()->Unit)=ClassicUi.button(activity,activity.getString(id),action=run).apply {
        this.tag=tag;body.addView(this,LinearLayout.LayoutParams(-1,ClassicUi.u(activity,34f)).apply{topMargin=ClassicUi.u(activity,8f)})
    }
    private fun current(value:PhoneIptvPairing)=!closed&&client===value&&window?.isShowing==true
    private fun start() {
        work?.cancel();clock?.cancel();client?.close()
        val next=factory();client=next
        body.removeAllViews();text(activity.getString(R.string.iptv_phone_start))
        work=scope.launch {
            try {
                val session=next.start()
                val qr=withContext(Dispatchers.Default) {
                    val matrix=QRCodeWriter().encode(session.phoneUrl,BarcodeFormat.QR_CODE,220,220,mapOf(EncodeHintType.MARGIN to 2))
                    Bitmap.createBitmap(220,220,Bitmap.Config.ARGB_8888).apply {
                        setPixels(IntArray(220*220){i->if(matrix[i%220,i/220])android.graphics.Color.BLACK else android.graphics.Color.WHITE},0,220,0,0,220,220)
                    }
                }
                if(!current(next))return@launch
                body.removeAllViews()
                text(activity.getString(R.string.iptv_phone_info))
                val row=LinearLayout(activity).apply{gravity=Gravity.CENTER_VERTICAL}
                body.addView(row,LinearLayout.LayoutParams(-1,ClassicUi.u(activity,140f)))
                row.addView(ImageView(activity).apply{setImageBitmap(qr);contentDescription=session.phoneUrl;tag="phone:qr"},
                    LinearLayout.LayoutParams(ClassicUi.u(activity,140f),ClassicUi.u(activity,140f)))
                val details=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(ClassicUi.u(activity,16f),0,0,0)}
                row.addView(details,LinearLayout.LayoutParams(0,-2,1f))
                text(session.code,24f,details).apply{setTextColor(ClassicUi.gold);tag="phone:code"}
                text(session.phoneUrl,11f,details).apply{tag="phone:address"}
                val status=text("",13f,details).apply{tag="phone:remaining"}
                clock=scope.launch {
                    while(current(next)) {
                        val left=next.remainingSeconds()
                        status.text=activity.getString(R.string.iptv_phone_wait,"${left/60}:${(left%60).toString().padStart(2,'0')}")
                        if(left==0){work?.cancel();next.close();error(PhoneIptvPairing.Problem.EXPIRED);break}
                        delay(1000)
                    }
                }
                while(current(next)) {
                    val offer=next.status()
                    if(offer!=null){clock?.cancel();offer(next,offer);break}
                    delay(2000)
                }
            } catch(e:CancellationException){throw e}
            catch(e:Exception){if(current(next))error((e as? PhoneIptvPairing.Failure)?.problem?:PhoneIptvPairing.Problem.NETWORK)}
        }
    }
    private fun offer(next:PhoneIptvPairing,value:PhoneIptvPairing.Offer) {
        body.removeAllViews();text(activity.getString(R.string.iptv_phone_offer),19f)
        text(value.name,16f).apply{tag="phone:offer"}
        var selectedKind:app.filmmerkezi.tv.updates.IptvMediaKind?=null
        val kinds=listOf(null,app.filmmerkezi.tv.updates.IptvMediaKind.LIVE,app.filmmerkezi.tv.updates.IptvMediaKind.VOD,app.filmmerkezi.tv.updates.IptvMediaKind.SERIES)
        val labels=listOf(R.string.iptv_import_auto,R.string.iptv_kind_live,R.string.iptv_kind_movies,R.string.iptv_kind_series).map(activity::getString)
        val type=ClassicUi.button(activity,labels[0]){}.apply{tag="phone:kind"}
        type.setOnClickListener {
            ClassicDialog.Builder(activity).setTitle(R.string.iptv_import_kind).setItems(labels.toTypedArray()){_,index->
                selectedKind=kinds[index];type.text=labels[index]
            }.show()
        }
        body.addView(type,LinearLayout.LayoutParams(-1,ClassicUi.u(activity,36f)))
        if(value.kind=="file")text("M3U · %.2f MiB".format(value.size/1048576.0))
        action(R.string.iptv_phone_accept,"phone:accept") {
            body.removeAllViews();text(activity.getString(R.string.iptv_phone_busy))
            val transfer=text("0%")
            val bar=android.widget.ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply{max=100}
            body.addView(bar,LinearLayout.LayoutParams(-1,ClassicUi.u(activity,12f)))
            work=scope.launch {
                try {
                    when(val payload=next.payloadToFile(value,activity.cacheDir){received,total->
                        scope.launch { if(current(next)){val percent=(received*100/total).toInt();bar.progress=percent;transfer.text="$percent% · ${received/1024} / ${total/1024} KiB"} }
                    }) {
                        is PhoneIptvPairing.Payload.File->store.importFile(store.newList(payload.name).copy(importKind=selectedKind),payload.text)
                        is PhoneIptvPairing.Payload.DiskFile->try {
                            transfer.text=activity.getString(R.string.iptv_phone_busy)
                            bar.isIndeterminate=true
                            store.importFile(store.newList(payload.name).copy(importKind=selectedKind),totalBytes=payload.file.length()){payload.file.inputStream()}
                        } finally {payload.file.delete()}
                        is PhoneIptvPairing.Payload.Url->store.save(store.newList(payload.name).copy(importKind=selectedKind).copy(address=payload.address))
                    }
                    try{next.complete()}catch(e:CancellationException){throw e}catch(_:Exception){next.close()}
                    if(current(next)) {
                        body.removeAllViews();text(activity.getString(R.string.iptv_phone_success))
                        action(R.string.tv_back,"phone:done"){window?.dismiss()}.requestFocus()
                    }
                } catch(e:CancellationException){throw e}
                catch(e:Exception){if(current(next))error((e as? PhoneIptvPairing.Failure)?.problem?:PhoneIptvPairing.Problem.FORMAT)}
            }
        }.requestFocus()
    }
    private fun error(problem:PhoneIptvPairing.Problem) {
        clock?.cancel();client?.close();body.removeAllViews()
        val message=when(problem) {
            PhoneIptvPairing.Problem.EXPIRED->R.string.iptv_phone_expired
            PhoneIptvPairing.Problem.RATE->R.string.iptv_phone_rate
            PhoneIptvPairing.Problem.FORMAT->R.string.iptv_phone_format
            else->R.string.iptv_phone_network
        }
        text(activity.getString(message))
        action(R.string.iptv_phone_retry,"phone:retry"){start()}.requestFocus()
    }
}
