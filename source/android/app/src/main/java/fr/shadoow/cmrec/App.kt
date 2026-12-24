package fr.shadoow.cmrec

import android.app.Application
import android.content.res.Configuration
import android.content.res.Resources

class App : Application() {
    companion object { lateinit var ctx: android.content.Context; private set }

    /** Textes dans la langue choisie, avant Android 13 seulement. Ne pas remplacer getResources() : WebView y cherche les siennes et plante. */
    @Volatile var texts: Resources? = null; private set

    fun relocale() { texts = Lang.resources(this); Notifs.channels(this) }

    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); relocale() }

    override fun onCreate() {
        super.onCreate()
        ctx = this
        relocale()
        Subjects.refresh(this)
        Courses.refresh(this)
        Migration.run(this)
        Sessions.refresh(this)
    }
}
