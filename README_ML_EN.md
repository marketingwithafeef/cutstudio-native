# CutStudio Native Android v2.0 (Bug-Fixed Production Project)

## Fixes Included in v2.0 Audit
1. **Real Duration Fix**: Reads clip duration inside `Player.Listener.onPlaybackStateChanged(STATE_READY)` instead of a non-reactive Compose key.
2. **Real Speed Export**: Applies `SpeedChangeEffect` + `SonicAudioProcessor` (with Keep Pitch!) inside `Media3 Transformer` export.
3. **Live Filter Preview**: Connects Contrast & Saturation directly to `ExoPlayer.setVideoEffects()` for real-time preview.
4. **Smooth Trim Sliders**: Reloads clipped `MediaItem` only on `onValueChangeFinished` to eliminate slider stutter.
5. **Safe Gallery Saving**: Uses `MediaStore` `IS_PENDING` flag + deletes temporary cache file after export.
6. **GitHub Actions SDK 34 Fix**: Explicitly installs Android SDK Platform 34 & Build Tools 34.0.0 so cloud APK builds succeed reliably.
7. **VN Controls**: Added `Split Here`, `Duplicate`, real display file names via `OpenableColumns`.
8. **Lifecycle & Audio Focus**: Proper `AudioAttributes`, `handleAudioBecomingNoisy`, and auto-pause in `ON_PAUSE`/`ON_STOP`.
