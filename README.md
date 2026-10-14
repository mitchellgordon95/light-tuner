# Tuner — a guitar and ukulele tuner for the Light Phone III

A LightOS **tool** built on Light's official SDK. Pluck a string; it names the note, shows
how many cents flat or sharp you are, and lights up the string it thinks you are tuning.

## Using it

- **Open it and play.** The big letter is the note, the meter runs from −50 to +50 cents,
  and the band under the meter fills in when you are within ±5 cents. The reading stays up
  for a second and a half after the string dies away.
- By default it names **any note** you play (the nearest semitone) and outlines the string
  along the bottom whose open note that is. Strings are in physical order (for a ukulele
  G C E A, with the re-entrant high G first).
- **Tap a string** to lock onto it (the box fills in) and hear its reference pitch, a short
  plucked tone; the meter then measures against that string however far off you are. Tap
  it again to unlock. The scroll **wheel** also walks through the strings; a wheel **click**
  unlocks.
- The **speaker** button sounds the current target string.
- The **list** button picks the instrument and tuning, and nudges the A4 reference (440 Hz by
  default; 441–444 for orchestral pitch, 432 for the curious).

Tunings (guitar standard is the default): guitar standard, drop D, half step down, DADGAD, open G; ukulele standard
(high G), low G, D tuning (A D F♯ B), baritone (D G B E); and chromatic, which simply
names the nearest note.

## How it hears pitch

Microphone PCM comes in through the SDK's `LightAudioCapture`. The engine low-passes it,
decimates to about 16 kHz, and runs YIN (de Cheveigné & Kawahara) over an ~85 ms window
with parabolic refinement of the chosen lag, then median-smooths the last five estimates.
The lag is chosen as the shortest dip within a small margin of the deepest one rather than
the first dip under a threshold: a phone mic rolls off a guitar's low fundamentals, and the
strong second harmonic otherwise reads the A and E strings an octave up.
That is pure Kotlin (`PitchDetector.kt`, `TunerEngine.kt`) with unit tests on synthetic
plucks: every guitar and uke string is resolved to within a cent.

Nothing is recorded or stored; the audio never leaves the device.

## Building

Light's SDK comes in as the `light-sdk` git submodule; Tuner is the `tool/` module built
against it, which is the shape a LightOS tool takes.

```
git submodule update --init
./gradlew :tool:testDebugUnitTest :tool:assembleDebug
```

The APK lands in `tool/build/outputs/apk/debug/`. It is signed with the SDK's shared
development key, which is fine for side-loading your own builds.

### Installing today (ADB)

Production LightOS (v572, September 2026) hides tools that Light hasn't signed. Two steps
make a dev-key build visible:

1. Turn on **Developer Mode** for your phone in the [Light dashboard](https://dashboard.thelightphone.com).
   A **Developer** entry then appears in the phone's Settings; set the tool filter there
   to **All Tools**.
2. `adb install -r tool/build/outputs/apk/debug/tool-debug.apk`

Tuner then shows up in the toolbox. It asks for microphone access the first time it opens
(RECORD_AUDIO, which is on the SDK's permission allowlist).

## Known limits

- The SDK has no keep-screen-on API, so the screen will time out as usual while you tune.
- It listens on the regular microphone source. The SDK's "unprocessed" source comes
  through at about −64 dBFS on the LP3 (effectively silent), so it is not used.
- Very quiet playing may read as silence; the gate is about −48 dBFS. Lower
  `PitchDetector.SILENCE_RMS` if that proves too strict. `adb logcat -s Tuner` prints the
  mic level and the engine's verdict once a second.
