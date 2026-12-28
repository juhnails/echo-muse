# Local wake word ("eco" / "muse")

The installed 0.3.2 build carried a local wake-word customization that was
not in this repository. On 2026-12-28 it was reconstructed from the installed
APK (decompiled with the owner's approval) so the source here matches the
device again, plus a detection fix. This note records what was reconstructed
and what changed.

## Reconstructed from 0.3.2

- `LocalWake` (Vosk PT small 0.3, restricted grammar, model unpacked from
  `assets/vosk-pt-0.3.zip` into `noBackupFilesDir`), `LocalInputGain`
  (envelope AGC, target peak 24576, up to 16x) and `WakeStats`
  (counters, mic meter, `dump` output with `meter30`).
- Audio loop integration: empty word = official Hey Muse detector with fixed
  gain; "eco"/"muse" = local detector with AGC. Guided 10 s tuning test with
  silence/3-attempt prompts, mic dBFS meter, gain cycling 1-4x and a
  threshold suggestion computed from the test.
- Settings UI in Portuguese ("Ativação", Hey Muse/Eco/Muse selectors),
  persisted in the `wake` SharedPreferences (`milli`, `gain`, `word`,
  `enabled`), thresholds in thousandths (default 220, range 5-300).
- Dependencies pinned to the exact artifacts in the 0.3.2 APK:
  `com.alphacephei:vosk-android:0.3.75@aar`, `net.java.dev.jna:jna:5.18.1@aar`.
  The model zip is byte-identical to the official
  `vosk-model-small-pt-0.3.zip`; it is downloaded at build time and verified
  by SHA-256 instead of being committed.

## Detection fix in 0.3.3

The 0.3.2 detector fed 24 kHz frames to a recognizer created at 24000 Hz,
while the Vosk PT model is trained at 16 kHz (the Echo hardware already
delivers 16 kHz; Android resamples up to 24 kHz for the app). It also only
accepted a final result with exactly one word at confidence >= 0.90, which
rarely fired at a distance. Changes:

- Audio is downsampled 24 kHz -> 16 kHz (windowed-sinc low-pass, ratio 2/3)
  and the recognizer is created at 16000 Hz.
- Acceptance: confidence >= 0.70 per word, duration 0.15-1.8 s, and the
  phrases "ei eco"/"olá eco" (likewise for "muse") are accepted in addition
  to the bare word.
- A stable partial result matching the target (same partial in two
  consecutive frames) also wakes, without waiting for end-of-speech.

Known divergence: the tuning screen's "suggest" button enable condition was
inferred during decompilation (enabled only when a suggestion exists and no
test is running).
