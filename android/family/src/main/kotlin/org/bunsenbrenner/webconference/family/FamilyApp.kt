package org.bunsenbrenner.webconference.family

import android.app.Application

/** Runs whenever Android starts this app, also in the background for a push. */
class FamilyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Reports.start(this)
        KidTablet.started(this)
        UpdateJob.plan(this)
    }
}
