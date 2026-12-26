package app.filmmerkezi.tv.tv

import app.filmmerkezi.tv.R

internal class BackNavigation(private val activity: TvActivity) {
    fun onBack() {
        val a=activity
        a.settingsScreen?.let{it.back();return}
        val overlay=a.classicOverlay
        if(overlay?.showing==true){
            if(overlay.canDismiss.invoke()){
                if(a.exitOpen)a.resumeExit(false)
                else if(a.pendingCheckpoint!=null)a.cancelEntry()
                else overlay.close()
            }
            return
        }
        if(a.liveTv?.handleBack()==true)return
        if(a.playerControls?.handleBack()==true)return
        val dialog=a.dialog
        if(dialog?.isShowing==true){dialog.dismiss();return}
        if(a.uiState.setupShowing){
            if(a.setupView?.back()==true)return
            if(UiPreferences(a).configured)a.render(TvNav())else a.finish()
            return
        }
        if(a.playback.active){a.requestExit();return}
        if(a.pendingCheckpoint!=null||a.entryBusy){a.cancelEntry();return}
        if(a.stack.isNotEmpty()){
            val previous=a.stack.removeLast();val savedFocus=a.focuses[previous.screen];a.render(previous)
            savedFocus?.let{(row,key)->a.body.post{
                a.rows?.restore(row,key)
                a.grid?.restore(key)
                if(a.rows!=null)a.rows?.focusContent()else a.grid?.focusContent()
            }}
            return
        }
        if(a.current.screen!=TvScreen.HOME){a.navigate(TvNav());return}
        askAppExit()
    }

    private fun askAppExit() {
        val a=activity
        if(!a.settings.value.exitConfirmation){a.finish();return}
        a.dialog=ClassicDialog.Builder(a).header(SupportQr.content(a),compact=true)
            .setMessage(R.string.tv_exit_message).setPositiveButton(R.string.tv_exit){_,_->a.finish()}
            .setNegativeButton(R.string.tv_cancel,null).create().also{it.setOnDismissListener{a.navigation[TvScreen.HOME]?.requestFocus()};it.show()}
    }
}