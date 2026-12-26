package app.filmmerkezi.tv.tv

import android.app.ActivityManager
import android.util.Log
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.PlaybackFinish
import com.bumptech.glide.Glide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class ExitScreen(private val activity: TvActivity) {
    fun cancelEntry() = cancelEntry(true)

    fun cancelEntry(restore: Boolean) {
        val a=activity
        a.entryRevision++;a.entryJob?.cancel();a.entryJob=null;a.entryBusy=false
        a.cancelSources();a.initialSourceDetail=null;a.sourceEpisode=null;a.classicOverlay?.close()
        val cp=a.pendingCheckpoint;a.pendingCheckpoint=null
        if(cp!=null)a.services.storageScope.launch{try{a.data.abandonPlayback(cp)}catch(e:Exception){Log.e("FilmStorage","Entry checkpoint",e)}}
        if(!a.playback.active){
            a.prioritizePlayback(false)
            Glide.with(a).resumeRequestsRecursive()
            a.ui.visibility=android.view.View.VISIBLE
            if(restore&&a.foreground)a.render(a.current)
        }
    }

    fun requestExit() {
        val a=activity
        if(!a.playback.active){if(a.pendingCheckpoint!=null||a.entryBusy)a.cancelEntry();return}
        if(a.finishBusy)return
        if(a.exitOpen)return
        a.nextCountdown?.cancel();a.nextEpisodeJob?.cancel();a.playerControls?.close()
        a.exitWasPlaying=a.playback.player?.playWhenReady==true;a.exitOpen=true;a.playback.setPlaying(false)
        drawExit()
    }

    fun stopFromMediaButton() {
        val a=activity
        if(app.filmmerkezi.tv.BuildConfig.DEBUG)Log.d("FilmMediaStop","active=${activity.playbackInitialized&&a.playback.active} exit=${a.exitOpen} busy=${a.finishBusy} settings=${a.settingsScreen!=null}")
        if(!activity.playbackInitialized||!a.playback.active||a.settingsScreen!=null||a.exitOpen||a.finishBusy)return
        requestExit()
    }

    fun drawExit(message:String="") {
        val a=activity
        val window=a.overlay(a.getString(R.string.ux_exit_title),header=SupportQr.content(a),back={resumeExit(false)})
        if(app.filmmerkezi.tv.BuildConfig.DEBUG)Log.d("FilmMediaStop","exit window showing=${window.showing}")
        window.canDismiss={!a.finishBusy}
        window.update(emptyList(),listOf(
            ClassicAction("continue",a.getString(R.string.ux_continue)){resumeExit(true)},
            ClassicAction("restart",a.getString(R.string.ux_restart)){resumeExit(true,true)},
            ClassicAction("save",a.getString(R.string.ux_save_exit)){finishPlayback(PlaybackFinish.SAVE)},
            ClassicAction("discard",a.getString(R.string.ux_discard_exit)){finishPlayback(PlaybackFinish.DISCARD)}
        ),message)
    }

    fun resumeExit(play:Boolean,restart:Boolean=false) {
        val a=activity
        if(a.finishBusy)return
        a.finishBusy=true
        a.scope.launch{try{
            a.checkpoint?.let{a.data.cancelPlaybackFinish(it)}
            a.classicOverlay?.close();a.exitOpen=false
            if(restart)a.playback.player?.seekTo(0)
            a.playback.setPlaying(if(play)true else a.exitWasPlaying)
        }catch(e:Exception){drawExit(a.getString(R.string.ux_storage_retry))}finally{a.finishBusy=false}}
    }

    fun finishPlayback(mode:PlaybackFinish) {
        val a=activity
        if(a.finishBusy)return
        val cp=a.checkpoint?:return
        a.finishBusy=true
        val position=a.playback.snapshot().optLong("positionMs")
        val duration=a.playback.durationMs()
        a.classicOverlay?.update(emptyList(),message=a.getString(R.string.ux_saving))
        a.scope.launch{try{
            a.data.finishPlayback(cp,mode,position,duration)
            a.checkpoint=null;a.exitOpen=false;a.uiState.adultBlocked=false;a.uiState.sleepMinutes=0;a.uiState.sleepDeadline=0
            a.classicOverlay?.close();a.cancelSources();a.playerControls?.close();a.mediaButtons.close()
            a.settingsScreen?.let{it.dispose();a.host.removeView(it)};a.settingsScreen=null
            a.playback.stopPlayback();a.playingCard=null;a.sourceEpisode=null;a.prioritizePlayback(false)
            Glide.with(a).resumeRequestsRecursive();a.render(a.current);a.firstContent?.requestFocus()
        }catch(e:CancellationException){throw e}catch(e:Exception){drawExit(a.getString(R.string.ux_storage_retry))}
        finally{a.finishBusy=false}}
    }

    fun blockAdultPlayback() {
        val a=activity
        a.uiState.adultBlocked=true
        a.playback.setPlaying(false);a.cancelSources()
        val w=a.overlay(a.getString(R.string.settings_adult),back={})
        w.canDismiss={false}
        w.update(emptyList(),listOf(
            ClassicAction("exit",a.getString(R.string.ux_save_exit)){finishPlayback(PlaybackFinish.SAVE)},
            ClassicAction("settings",a.getString(R.string.settings_title)){w.close();a.showSettings()}
        ),a.getString(R.string.settings_filtered))
    }

    fun confirmFullReset() {
        val a=activity
        val distribution=app.filmmerkezi.tv.updates.DistributionManager.get(a)
        fun busy()=a.playback.active||a.entryBusy||a.pendingCheckpoint!=null||distribution.store.restartRequired||
            distribution.store.snapshot().has("pending")||distribution.store.snapshot().has("installJob")
        if(busy()){android.widget.Toast.makeText(a,R.string.updates_busy_playing,android.widget.Toast.LENGTH_SHORT).show();return}
        a.dialog=ClassicDialog.Builder(a).setTitle(R.string.setup_reset_all).setMessage(R.string.setup_reset_confirm)
            .setNegativeButton(R.string.tv_cancel,null).setPositiveButton(R.string.setup_reset_all){_,_->
                val manager=a.getSystemService(ActivityManager::class.java)
                if(busy()||manager?.clearApplicationUserData()!=true)
                    android.widget.Toast.makeText(a,R.string.settings_saved_error,android.widget.Toast.LENGTH_SHORT).show()
            }.show()
    }

    fun showInterfaceSetup() {
        val a=activity
        a.uiState.setupShowing=true
        a.cancelWork();a.cancelCatalogLoads();a.setupView?.dispose()
        if(a.uiInitialized)a.host.removeView(a.ui)
        a.supportFragmentManager.findFragmentById(R.id.tv_content)?.let{a.supportFragmentManager.beginTransaction().remove(it).commitNow()}
        a.heroImage?.let(Posters::clear);a.detailImage?.let(Posters::clear)
        val view=ClassicSetup(a,a.scope,a.settings){a.render(TvNav())}
        a.setupView=view;a.ui=view
        a.host.addView(view,android.widget.FrameLayout.LayoutParams(-1,-1))
    }

    fun reopenSetup() {
        val a=activity
        if(a.playback.active||a.entryBusy||a.pendingCheckpoint!=null)return
        if(!UiPreferences(a).step(0)){android.widget.Toast.makeText(a,R.string.settings_saved_error,android.widget.Toast.LENGTH_SHORT).show();return}
        a.settingsScreen?.let{it.dispose();a.host.removeView(it)};a.settingsScreen=null
        showInterfaceSetup()
    }
}