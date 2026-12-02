# BPMusic

Heart-rate adaptive music player. A Wear OS watch streams heart rate to an
Android phone, the phone maps that heart rate to a musical tempo, and your own
locally stored music is time-stretched and swapped to match it.

Nothing is uploaded. No track is redistributed. All tempo changes happen at
playback time on files you already own, which is why the copyright question
stays simple.

Fourth year project, Singidunum University, Niš.

## See it working

Recorded on a Galaxy S22 and a Galaxy Watch4, with Spotify. The screen
recordings have no sound.

| Demo: the music follows the heart | Run: the beat follows the stride |
|:---:|:---:|
| <img src="docs/media/demo.gif" width="300" alt="Demo mode with the heart rate sweeping up and down and the music changing to follow it"> | <img src="docs/media/run.gif" width="300" alt="Run mode with a simulated stride taking over the tempo"> |

**[Watch the full demo, 2:40 (MP4)](docs/media/demo.mp4)**

| Home | Live session | After Stop |
|:---:|:---:|:---:|
| <img src="docs/media/home.png" width="240" alt="Home screen with the live heart rate from the watch"> | <img src="docs/media/session.png" width="240" alt="Live session with the heart rate ring and the playing track"> | <img src="docs/media/summary.png" width="240" alt="Session summary with time, heart rate and zones"> |

| Chart and soundtrack | Intervals | History |
|:---:|:---:|:---:|
| <img src="docs/media/summary-soundtrack.png" width="240" alt="Heart and music chart with the songs played"> | <img src="docs/media/intervals.png" width="240" alt="Intervals mode with the WORK countdown"> | <img src="docs/media/history.png" width="240" alt="History of past sessions"> |

<p align="center"><img src="docs/media/watch.png" width="200" alt="The watch app during a workout"><br><em>The watch during a workout: heart rate, music tempo, like, stop and skip.</em></p>

## The story

BPMusic is a project I have been working on for two years.

<!-- Write here how you got the idea. This comment does not show on GitHub. -->

Two years in, I found out that apps doing something similar already exist.
After that long, it was a real kick in the gut, and it hit harder because this
was meant to be a project I built together with other people, and in the end
it was mostly me.

What kept me going was the work itself. I found a kind of peace in coding, and
in properly studying and understanding the code, with Claude's help. The part
I learned the most from was making it work with Spotify. Spotify stopped giving
new apps the tempo of its songs at the end of 2024, which took away the one
thing a heart-rate music app needs most. Matching the beat anyway, by finding
each song's tempo elsewhere and choosing tracks instead of stretching them, is
what most of the Spotify half of this project is about.

## Status

| Piece | Status |
|---|---|
| Tempo controller (filter, Karvonen, deadband, slew, bar-quantised commits) | done, unit tested |
| Safety layer (PAR-Q screening, ceiling, cooldown, hard stop) | done, unit tested |
| BPM detection of local files (spectral flux + autocorrelation) | done, unit tested |
| Track selection by BPM with half/double-time handling | done, unit tested |
| Playback with pitch-preserving time stretch and crossfades | done |
| Wear OS heart rate streaming (ExerciseClient, survives screen off) | done, works on hardware |
| BLE heart rate strap source (0x180D) | done |
| Onboarding, baseline, home, library, session UI | done |
| File picker import with persistable URI permissions | done |
| Spotify account connection and library import | done |
| Spotify tempo lookup | done, partial coverage |
| Spotify playback over Spotify Connect, with every command verified | done, unit tested against a simulated Spotify |
| Waking the Spotify app and keeping it awake during a session | done |
| In-app Spotify diagnostics (playback test, shareable log) | done |
| Automatic playlist building per mode, with background top-ups mid-session | done |
| Demo mode with a simulated heart rate (and stride, for Run) for presentations | done |
| Wear OS tile (heart rate, effort ring, music tempo, one-tap start) | done |
| Six modes: Workout, Focus, Recovery, Sleep, Intervals, Run | done, unit tested |
| Session summary: time, heart rate, zones, calories, soundtrack | done, unit tested |
| Like, skip and "never again", on phone and watch | done, works on hardware |
| Taste learning from likes, skips, bans and songs heard to the end | done, unit tested |
| Real private Spotify playlists per mode, topped up on every rebuild | done, works on hardware |
| Run mode: the beat follows the watch's step count | done, unit tested; step count not yet confirmed on hardware |
| Sleep timer with a long fade-out | done |
| Auto-pause when the watch comes off, resume when it is back | done, unit tested |
| CPU wake lock for the length of a session | done |
| Text that shrinks to fit, layouts that adapt to narrow screens | done |
| Saved history of past sessions, and one-button erasure of all personal data | done |
| Huawei support | not started, see below |
| Generated / procedural music | not started, see below |

## Build

1. Open the project root in Android Studio (Ladybug or newer).
2. Let it sync. If a dependency version in `gradle/libs.versions.toml` is stale,
   accept Studio's suggested bump.
3. `:mobile` is the phone app, `:wear` is the watch app. Both use the same
   `applicationId` on purpose; Wear OS pairs the two apps by package name.
4. `gradle :core:test` runs everything worth testing. `:core` is pure Kotlin
   with no Android dependencies. That includes the Spotify player, the taste
   model and the session summary, tested there against a fake Spotify on a
   fake clock.
5. For Spotify tempo lookup, add `GETSONGBPM_API_KEY=your key` to
   `local.properties`. The key is free from getsongbpm.com, which asks for a
   public page linking back to it, and is never committed.

The repository has no `gradlew` script. Android Studio builds it as is; from a
terminal, use Gradle 8.9 with JDK 17 or 21 (JDK 25, which recent Studio builds
bundle, is too new for Gradle 8.9):

```
gradle :core:test :mobile:assembleDebug :wear:assembleDebug
adb -s <phone> install -r mobile/build/outputs/apk/debug/mobile-debug.apk
adb connect <watch ip>:<port>
adb -s <watch ip>:<port> install -r wear/build/outputs/apk/debug/wear-debug.apk
```

The watch's wireless debugging port changes every time it sleeps or restarts;
once it is paired, `adb mdns services` shows the current one.

## Architecture

```
  watch                          phone
  ------                         -----
  ExerciseClient (1 Hz)
        |
        |  MessageClient  /bpmusic/hr
        v
                              WearMessageService
                                    |
                                    v
                              HeartRateSource  <- also BLE strap
                                    |
                              HeartRateFilter      median-5 then EMA
                                    |
                              TempoController      Karvonen -> safety -> BPM
                                    |                deadband -> slew limit
                                    v
                              TrackSelector        nearest BPM, least stretch
                                    |
                    +---------------+----------------+
                    |                                |
              PlaybackEngine                   SpotifyBackend
              ExoPlayer x2, Sonic stretch      ConnectPlayer + SwapPolicy
              follows tempo continuously       follows tempo by changing track
```

The two backends are the two halves of the project's argument. A local file
can be stretched, so it follows the heart bar by bar. A stream cannot, so
`SwapPolicy` decides when a track is wrong enough, for long enough, to be worth
the audible cut of replacing it.

## Modes

| Mode | Music | Who leads |
|---|---|---|
| Workout | 118 to 175 bpm | follows the heart up, eases off at the ceiling |
| Focus | 85 to 115 | follows the heart, kept steady |
| Recovery | 70 to 105 | follows the heart down |
| Sleep | 48 to 80 | leads: descends slowly, fades out on a timer |
| Intervals | 100 to 165 | leads: a minute at the top, a minute at the bottom |
| Run | 140 to 190 | follows the stride, one beat per step; the heart when walking |

The safety ceiling applies in every mode. In the two that lead, crossing it
overrides the plan: Intervals rests, and Run stops the stride pushing the
tempo up.

## The parts worth understanding

**Why ExerciseClient and not MeasureClient.** MeasureClient is the simpler API
and it is what most samples use, but the system throttles it the moment the
watch screen turns off. Nobody runs with their wrist raised, so heart rate
would die seconds into every session. An active exercise is what the platform
guarantees to keep sampling in the background. The cost is that only one app
can own an exercise at a time.

**Why the slew limiter exists.** A heart rate of 100 then 80 then 70 then 120
would otherwise produce four jump cuts. The controller emits a target and the
slew limiter walks the actual tempo toward it at a couple of BPM per second, so
you get a build-up instead of a switch.

**Why tempo changes only land on bar boundaries.** Changing playback rate
mid-bar is audible as a wobble and instantly breaks the illusion. Note that
`shouldCommit` counts bar indices rather than testing whether the position is
within a short window of a bar line. The window version sounds equivalent and is
not: the control loop ticks every 200ms, so at most tempos the window was simply
stepped over and changes landed late or never.

**Why we swap tracks instead of stretching further.** ExoPlayer's Sonic-based
stretch preserves pitch cleanly within roughly 0.85x to 1.20x and sounds
terrible outside it. So `TrackSelector` finds a track already near the target
and stretches only the residual. That is the entire reason the library is
indexed by BPM.

**Why the safety ceiling pushes back instead of just clamping.** Faster music
makes people work harder, working harder raises heart rate, higher heart rate
would make the music faster. That is a positive feedback loop with a person
inside it. Above the ceiling the controller actively drives the tempo down.
This is the part of the design that matters most.

**Why sleep mode ignores your heart rate.** Every other mode follows. Sleep
leads: it starts near your current rate and descends at a fixed slow rate so
your heart follows the music rather than the other way around. LEAD modes
deliberately bypass the deadband. An earlier version did not, and the descent
(1 BPM per 30 seconds) was smaller than the deadband, so sleep mode silently
froze at the starting tempo forever. There is a test for that now.

**Why taste never outranks tempo.** Likes, skips and bans move a score per
artist and per genre, and the selector uses it, but only inside a shortlist
that tempo has already decided. A liked artist comes up several times more
often among tracks that fit the heart rate; it is never played at the wrong
tempo because it is liked. The bound is deliberate: in an app that steers
how hard someone works, the music's job is the tempo first. An earlier version
added the taste score to the cost and then drew evenly from the shortlist,
which made taste count for nothing; the draw is now weighted by it.

**Why a stream aims at where the tempo is going.** A local file follows the
slewed tempo bar by bar. A stream can only be replaced, so picking a track for
a point halfway up a ramp means replacing it again seconds later. On a phone,
a heart rate rising from 70 to 140 produced two cuts ten seconds apart. Streams
now choose for the controller's target, not its current value, and a mid-song
cut is a short volume dip rather than a hard switch.

**Why the watch says when it has lost the pulse.** Taken off the wrist, the
sensor reports invented readings for a few seconds, then nothing. The phone
used to keep the last value on screen and in charge indefinitely, so a watch
lying on a table read 86 bpm. The watch now drops readings its sensor flags as
off-skin and sends an explicit "no pulse"; the phone also treats twelve
seconds of silence the same way, and after thirty pauses the music until the
pulse is back.

**Why the onset envelope gets smoothed before autocorrelation.** Without it the
estimator is at the mercy of bin quantisation. A true beat period of 34.45
envelope frames correlates poorly at integer lag 34 but almost perfectly at lag
69, where the rounding error happens to be smaller, so the detector confidently
reports half tempo. 128, 150 and 174 BPM all failed this way before the fix.

**Why the subharmonic penalty, not harmonic summing.** The intuitive fix for
octave errors is to reward a candidate whose 2x and 3x lags also correlate. That
is backwards: every multiple of a slow lag is also a multiple of the fast one,
so it rewards slow candidates. The estimator instead penalises candidates whose
half and third lags correlate, because a genuine fundamental has nothing there.

## Streaming services

Spotify is supported in a reduced form, and the reasons are worth stating
because they shaped the architecture.

The Spotify Android SDK exposes play, pause, skip and metadata, but **no
playback speed control**. Time-stretching a Spotify stream is not possible, so
the core mechanic of this app cannot run on one. Separately, Spotify closed its
`audio-features` endpoint to new applications in late 2024, which is where
track tempo used to come from. New API credentials receive HTTP 403 on it.

Two more doors closed at the same time. The `recommendations` endpoint, which
took a target tempo, is gone for new apps, and so is read access to playlists
Spotify makes itself (Daily Mix, Discover Weekly, editorial lists). The app
lists those but marks them unavailable rather than importing nothing silently.
Playback goes through Spotify Connect over the Web API, because the App Remote
SDK refuses current Spotify builds.

A second round in February 2026 removed more: the batch endpoints, artist
top tracks, search pages larger than ten, and the tracks of playlists the
user does not own. The catalogue client tries the newer form of each call,
falls back to the older one, and logs a refusal rather than returning an empty
list that looks like "you have no music".

### Remote control is asynchronous, and lies

The hardest bug in the project was not in the signal processing. A play
command to Spotify returns success when the server has accepted the request,
not when sound has started. The phone may be asleep, the track unavailable, or
the command overtaken by one sent a moment later, and each of those reports
success and plays nothing. Firing commands and assuming the best produced a
session where every log line said OK and the room was silent.

`ConnectPlayer` (in `:core`) replaces that with a small state machine:

- One command at a time, from one loop, never closer than 700 ms apart. Callers
  state what they want; if three tracks are requested in a second only the
  last is sent.
- Success means the player reports the right track playing on the right
  device. Reported state lags by seconds, so it waits before doubting and
  never resends just because the answer is late.
- When a track does not start it escalates: nudge the device, wake the app,
  then reject the track so the session picks another. Three in a row is
  reported as a problem instead of blamed on the tracks.
- A pause made in the Spotify app, or playback moved to a speaker, is
  respected. The session waits instead of fighting the user.

Because none of this touches Android or HTTP, it is tested on a plain JVM
against `FakeSpotify`, which reproduces each failure seen on a real phone:
lagging state, a device that accepts and ignores, a track that never starts,
a stale device id.

On the phone, the Spotify app is kept awake for the length of a session by
holding a binding to its media browser service, the one car stereos use.
Android does not put a bound app to sleep, which is what otherwise makes
Spotify drop off its own device list a few minutes after it stops playing.

If Spotify still does not play, the Spotify screen has a playback test and
the full log of what was sent and what came back, shareable as text. No cable
needed.

So the Spotify mode selects rather than stretches: it picks the track in your
library whose tempo is nearest your target and plays it unmodified. Tempo comes
from an external database matched on title and artist, which means partial
coverage and occasional mismatches between a live version and a studio cut.

What the app writes back to Spotify is limited to the user's own account.
Building playlists makes one private playlist per mode ("BPMusic · Workout"
and so on), remembers it, and adds only tracks it does not already hold; each
rebuild searches further than the last, so it keeps finding new music. A like
saves the track to a private "BPMusic · Liked" playlist, and to Liked Songs
for connections made since the `user-library-modify` permission was added.

YouTube Music has no public API and its terms do not permit this use.

This is the clearest argument for why the full product has to run on local
files.

## Huawei

Huawei watches do not run Wear OS, so `:wear` will not install on them.

1. **Wear Engine** (recommended first). A phone-side HMS kit that exposes heart
   rate from a paired Huawei wearable. You write no watch code at all, just
   another `HeartRateSource` implementation. Needs a Huawei developer account
   and a permission application.
2. **Native HarmonyOS app** in DevEco Studio, written in ArkTS. Entirely
   separate codebase that only has to read the sensor and send samples. Keep
   `Protocol.kt` as the contract.

Until then, a BLE chest strap covers every Huawei user and everyone else.

## Generated music

Not implemented, deliberately. Real-time neural generation on a phone is not
viable yet for continuous playback: the models are too slow and the battery cost
is unacceptable. Two realistic routes:

- Procedural: MIDI patterns plus a sampler, rendered through Oboe. You own the
  output, no copyright question, and tempo is just a variable, so there is no
  time-stretching artifact at all.
- Stem layering: pre-rendered royalty-free loops at a few base tempos, layered
  in and out by intensity. Cheap on CPU, sounds good.

## Legal and privacy

This app is framed as entertainment and fitness. It makes no claim to diagnose,
monitor or treat anything: under EU MDR that would reclassify it as a medical
device and the compliance burden changes completely.

Heart rate and the health questionnaire are special-category personal data under
GDPR and the Serbian ZZPL. They are stored in app-private storage and never
transmitted. "Delete my data" in Health check is the right-to-erasure
implementation (`Components.eraseMyData()`): it deletes the profile and health
answers, the taste data and the whole session history, files and all.

What the listener likes and skips is kept the same way, in `taste.json`, and
past sessions in `sessions.json`, both in app-private storage and never sent
anywhere. The optional weight in the
profile is used only to estimate calories in the session summary.

## Known gaps

- Genre tags are not read from file metadata yet, so genre routing falls back to
  mode defaults.
- Crossfades between local files are volume-matched but not beat-matched.
  `Track.beatOffsetSec` is already computed for this, it just is not used yet.
  It was left for later on purpose: recent work went into the Spotify side,
  where my own music is, and beat matching cannot apply there at all (Spotify
  gives no control over playback speed or exact start timing). Doing it for
  local files is the natural next step, since that is where the full idea
  works, but it needs a library of local songs on the phone to test against.
- Analysis runs in a plain coroutine. Move it to WorkManager with a
  `requiresCharging` constraint before shipping.
- No BLE device picker UI; `BleHeartRateSource` takes a MAC address directly.
- History keeps summaries, not the minute-by-minute chart.
- Run mode depends on the watch reporting steps per minute during a walking
  exercise, which is not yet confirmed on a Galaxy Watch4; without it, Run
  follows the heart.
- Calories use the mean of Keytel's male and female equations, since the
  profile does not ask for sex. An estimate, labelled as one.

## How this was made

I built BPMusic with a lot of help from Claude - Used it throughout development: writing and fixing code, debugging the app on
my own phone and watch, the visual design, and a large part of this README.

I relied on it most for the documentation, and above all for the legal and
privacy sections. I am a beginner, I had no experience with GDPR, the Serbian
data protection law or medical device rules, and those parts worried me most.
They describe what the app does and the reasoning behind it as well as I
understand it, but they are not legal advice and have not been reviewed by a
lawyer.

The project idea, the written code, the decisions about what it should do, 
the testing on real devices and the responsibility for the result are mine.

## Credits

Tempo data for Spotify tracks provided by [GetSongBPM](https://getsongbpm.com).

Colours from combination 340 of Sanzo Wada's *A Dictionary of Color
Combinations* (Seigensha): Black, Peach Red for the heart, Sea Green for the
music, Neutral Gray.
