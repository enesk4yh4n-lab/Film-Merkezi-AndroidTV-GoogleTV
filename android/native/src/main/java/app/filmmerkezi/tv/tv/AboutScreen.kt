package app.filmmerkezi.tv.tv

import android.widget.LinearLayout
import android.widget.ScrollView
import app.filmmerkezi.tv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** About screen content. */
internal class AboutScreen(private val a: TvActivity) {
    fun show() {
        a.body.addView(a.text(a.getString(R.string.tv_about_description), 23f).apply { setPadding(a.dp(15), a.dp(25), 0, a.dp(12)) })
        val version = a.packageManager.getPackageInfo(a.packageName, 0).versionName.orEmpty()
        a.body.addView(a.text(a.getString(R.string.tv_about_version, version), 16f, ClassicUi.muted))
        val licenses = a.button(a.getString(R.string.tv_licenses)) { a.launchScreen { token ->
            val content = withContext(Dispatchers.IO) { a.assets.open("THIRD_PARTY_NOTICES.txt").bufferedReader().use { it.readText() } }
            if (a.active(token)) {
                val scroll = ScrollView(a)
                val bodyText = a.text(content, 14f).apply { setPadding(a.dp(18), a.dp(18), a.dp(18), a.dp(18)); isFocusable = true }
                scroll.addView(bodyText)
                a.dialog = ClassicDialog.Builder(a).setTitle(R.string.tv_licenses).setView(scroll).setPositiveButton(R.string.tv_back, null).create().also { it.show() }
            }
        } }
        a.body.addView(licenses, LinearLayout.LayoutParams(a.dp(410), a.dp(50)).apply { topMargin = a.dp(25) }); a.firstContent = licenses
    }
}