<p align="center">
  <img src="art/icon.svg" width="128" alt="camerax86 icon: a camera with the pins of a computer chip">
</p>

# camerax86

An optimistic project to improve the camera experience on my humble Android phone.

It's a photo and video app that asks each lens what it can really do and only shows those
controls. It's an early version (0.1.0), and the interface is still temporary.

## Features

**Photo**
- JPEG, PNG or DNG (RAW), at any resolution the camera offers
- Flash, a 3 or 10 second timer, a grid and mirrored selfies
- The phone's own noise reduction and sharpening can be turned off

**Video**
- H.264, HEVC, AV1 or MPEG-4 in an MP4, with adjustable bitrate
- 480p to 1080p at up to 30 fps, plus 2K, open gate, 1080p60 and 720p120 where the phone allows it
- Pause and resume, torch, stabilisation and a sound level meter

**Both**
- Tap to focus, hold to lock focus and exposure, pinch to zoom, slide to adjust exposure
- The volume buttons work as the shutter
- Logs you can search and copy inside the app, including crashes

What you see depends on your phone. DNG only appears after a test capture has worked, and video
sizes marked "(test)" are ones the phone hints at but doesn't promise. If a setting fails, the app
goes back to one that worked.

## Install

There are no ready-made APKs yet, so you have to build it. You need the Android SDK (API 37) and a
phone with Android 10 or newer with USB debugging turned on.

```sh
git clone https://github.com/callmejojoe/camerax86.git
cd camerax86
./gradlew installDebug
```

If Gradle can't find the SDK, set `ANDROID_HOME` or open the project in Android Studio once.

The app needs the camera permission. The microphone is optional: without it, videos have no sound.
Photos are saved in `Pictures/camerax86` and videos in `Movies/camerax86`.

## Development

It's written in Kotlin with Jetpack Compose. Photos use CameraX; video uses Camera2 and
MediaRecorder directly.

| To change | Look in |
| --- | --- |
| Photo capture | `CameraController.kt` |
| Video recording | `VideoCamera.kt` |
| Which video sizes are offered | `VideoOptions.kt` |
| The interface | `CameraScreen.kt`, `CameraSheets.kt` |
| Your own photo processing | `ProcessingProfile.kt` |
| The icon | `art/icon.svg`, then copy the paths to `ic_launcher_foreground.xml` |

Run the unit tests with `./gradlew testDebugUnitTest`.

If something doesn't work on your phone, open Settings > View logs in the app, tap Copy and paste
the result into an issue.
