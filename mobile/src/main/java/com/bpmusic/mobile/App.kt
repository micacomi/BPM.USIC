package com.bpmusic.mobile

import android.app.Application
import android.content.Context
import com.bpmusic.mobile.analysis.AnalysisQueue
import com.bpmusic.mobile.analysis.LibraryScanner
import com.bpmusic.mobile.audio.PlaybackEngine
import com.bpmusic.mobile.data.ProfileStore
import com.bpmusic.mobile.data.SessionHistory
import com.bpmusic.mobile.data.TasteStore
import com.bpmusic.mobile.data.TrackLibrary
import com.bpmusic.mobile.hr.DemoHeartRateSource
import com.bpmusic.mobile.hr.WearHeartRateSource
import com.bpmusic.mobile.spotify.SpotifyAuth
import com.bpmusic.mobile.spotify.ModePlaylists
import com.bpmusic.mobile.spotify.PoolBuilder
import com.bpmusic.mobile.spotify.SpotifyBackend
import com.bpmusic.mobile.spotify.SpotifyHttp
import com.bpmusic.mobile.spotify.SpotifyWebApi
import com.bpmusic.mobile.spotify.TempoLookup
import com.bpmusic.mobile.session.BaselineRecorder
import com.bpmusic.mobile.session.SessionEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual dependency wiring. No Hilt on purpose: this app has about ten
 * singletons and annotation processing is the main reason student projects fail
 * to build on someone else's machine.
 */
class Components(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val profileStore = ProfileStore(context)
    val library = TrackLibrary(context)
    val scanner = LibraryScanner(context)
    val analysisQueue = AnalysisQueue(context, library, appScope)
    val playback = PlaybackEngine(context, appScope)
    val baselineRecorder = BaselineRecorder()

    val wearSource = WearHeartRateSource(context)

    /** Only ever used from the demo screen, never selected by default. */
    val demoSource = DemoHeartRateSource()

    val spotifyAuth = SpotifyAuth(context)
    val spotifyHttp = SpotifyHttp(spotifyAuth)
    val spotifyApi = SpotifyWebApi(spotifyHttp)
    val tempoLookup = TempoLookup(library, appScope)
    val spotifyBackend = SpotifyBackend(context, appScope, spotifyHttp)
    val modePlaylists = ModePlaylists(context, spotifyApi)
    val poolBuilder = PoolBuilder(spotifyApi, tempoLookup, library, appScope, modePlaylists)

    val tasteStore = TasteStore(context, appScope)
    val sessionHistory = SessionHistory(context, appScope)
    val sessionEngine = SessionEngine(appScope, library, profileStore, playback, tasteStore)

    init {
        // Wired here rather than in the constructor so :core stays unaware of
        // Spotify, and so a test can build a SessionEngine that never reaches
        // the network.
        sessionEngine.onNeedMoreMusic = { targetBpm, genres ->
            poolBuilder.topUp(targetBpm, genres)
        }
        sessionEngine.onLiked = { track ->
            appScope.launch(Dispatchers.IO) { modePlaylists.saveLiked(track) }
        }
        sessionEngine.onSessionFinished = { summary -> sessionHistory.add(summary) }
    }

    /**
     * Right to erasure, one button: the profile and health answers, what the
     * listener likes, and every saved session, files and all. The music
     * library and the Spotify connection stay, since they are not health data
     * and the user can remove those from their own screens.
     */
    suspend fun eraseMyData() {
        sessionEngine.stop()
        sessionEngine.forgetSummary()
        sessionHistory.wipe()
        tasteStore.wipe()
        profileStore.wipe()
    }
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = Components(this)
    }

    companion object {
        private lateinit var instance: Components
        val components: Components get() = instance
    }
}
