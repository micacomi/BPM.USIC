package com.bpmusic.mobile.spotify

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Opens Spotify and finishes. It has no screen of its own.
 *
 * It exists for what finishing does. Android lets an app that has just
 * started or finished one of its own activities bring itself forward for a
 * few seconds afterwards, and only then. Opening Spotify from here starts
 * that clock, so the app can return on its own once Spotify is up, instead
 * of leaving the user stranded in another app.
 */
class WakeSpotifyActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
            packageManager.getLaunchIntentForPackage("com.spotify.music")
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ?.let(::startActivity)
        }
        finish()
    }
}
