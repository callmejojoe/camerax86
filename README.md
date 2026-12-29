<p align="center">
  <img src="art/icon.svg" width="128" alt="Camerax86 icon: a camera">
</p>

# Camerax86

An optimistic project to improve the camera experience on my humble Android phone.

A photo and video app that asks each lens what it can really do and only shows those controls.
It's an early version (0.2.2), and the interface is still temporary.

- **Photo**: JPEG, PNG or DNG at the lens's largest size, fast or best quality capture, flash, timer, grid, mirrored selfies,
  HDR and night mode, QR scanning
- **Video**: 2K, 1080p and 720p at 30 fps, in H.264, HEVC, AV1 or MPEG-4, with adjustable bitrate, mirrored selfies and
  switching lenses while recording
- **Both**: tap to focus, hold to lock, zoom, manual focus, brightness, exposure lock, ISO and shutter speed, white balance, noise reduction, accent colours,
  location in the files (off by default), in-app logs
- **Default camera**: opens from camera shortcuts, a Quick Settings tile and on top of the lock screen, where it only shows the photos just taken

## Build

You need the Android SDK (API 37) and a phone with Android 10 or newer.

```sh
./gradlew installRelease                                # build and install, for using the camera
./gradlew installDebug                                  # quicker to build but much slower to use, for development
./gradlew --offline assembleDebug testDebugUnitTest     # build and test without a network
```

The offline build works once Gradle has downloaded everything. If it can't find the SDK, set
`ANDROID_HOME`. Photos and videos are saved in `DCIM/camerax86`, as `IMG86-<date>_<time>` and `VID86-<date>_<time>`.

## Structure

Kotlin and Jetpack Compose. Photos use CameraX; video uses Camera2 and MediaRecorder directly,
with every frame drawn by OpenGL in between.
Everything is in `app/src/main/kotlin/com/example/camerax86/`:

| Folder | What it does |
| --- | --- |
| `ui/` | The screens. `CameraScreen.kt` puts the parts together |
| `photo/` | `PhotoCamera.kt` runs photo mode; capture, storage and gallery are beside it |
| `video/` | `VideoCamera.kt` runs video mode. `VideoSession.kt` is the camera, `GpuPath.kt` draws its frames in the viewfinder and the recording, `VideoPlanner.kt` picks how to record and what to fall back to |
| `processing/` | Your own processing, for photos and videos |
| `merge/` | Makes one photo out of several, for HDR and night mode |
| `scan/` | QR codes |
| `location/` | Where the phone is, for the files |
| `capabilities/` | Everything the lenses and encoders say they can do |
| `settings/` | What the user picked, and saving it |
| `logging/` | The log behind Settings > View logs |
| `camera/` | What photo and video share |

**Add a processing profile:** create a `ProcessingProfile` in its own file in `processing/` and append
it to the list in `ProcessingProfiles.kt`. It then shows up in the settings when stock processing is off.

**How a look is drawn:** all of its tone and colour, and the LUT, are worked out once into a table, which `LookShader.kt`
looks up for every pixel. So more colour changes don't make it slower, only sharpness and clarity do.

**LUTs (experimental):** import `.cube` files in the settings when stock processing is off. They are resampled to
32 steps and come after the profile. Film looks made for Cineon Log, like those of DaVinci Resolve, are converted
to normal pictures. LUTs for the log footage of other cameras aren't, so their colours will be off.

**HDR and night mode:** the app takes the photos itself and merges them, because few phones let other apps use their
own versions. HDR takes one normal, one darker and one brighter photo; night takes six longer ones and averages the noise away.
They are lined up first, and whatever moved comes from the first photo only. `photo/ShotMode.kt` has the exposures.
The lens has to allow manual exposure.

**Location:** stored in JPEGs, PNGs and videos, not in DNGs. It never goes into the log. Remember that whoever gets the file can read it.

**Bring back a video size:** the disabled ones are commented out in `video/VideoOptions.kt`, with the reasons.

## Known device limits

From the only phone it's tested on, an itel P661N (Android 13, MediaTek MT6833):

- Both cameras list at most 30 fps and no high speed mode, so slow motion is disabled.
- No RAW, so DNG isn't offered.
- The phone reports no HDR of its own for other apps.
- The front camera has fixed focus and no flash.
- Neither camera has optical or electronic stabilisation, so it isn't offered.

If something doesn't work on your phone, open Settings > View logs, tap Copy and paste the result into
an issue.
