# Melodia (ميلوديا)

Give it a song; it finds the music closest to it by tempo and feel. Offline, on-device, free.

- Catalogue: the device's own music library (MediaStore). Nothing is downloaded and the app has no INTERNET permission.
- Analysis: pure-Kotlin DSP in `app/src/main/java/com/melodia/dsp` (STFT/mel/MFCC, chroma, spectral shape, onset-envelope tempo with octave folding, Krumhansl-Schmuckler key, valence/arousal), then grouped weighted cosine with a DTW rerank.
- Tests: `app/src/test/java/com/melodia/DspTest.kt` runs the pipeline on the synthetic fixtures in `app/src/test/resources/fx` (known BPM/key, degenerate inputs, self-match, ranking).
- Screenshots tour: `ci/shots.sh` pushes the fixtures to the emulator's Music folder and drives the app.
