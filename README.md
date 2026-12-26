# <img src="src/main/res/drawable-xxhdpi/ic_studio.png" width="40" alt=""> E-Cam Studio

E-Cam Studio is a camera app for the Samsung Galaxy Camera (EK-GC100) from 2012. It takes 16 MP photos with the electronic shutter, because the mechanical shutter in this camera no longer works. It also has thirteen film looks, a touch shutter, panoramas, and a gallery that sends photos to a phone.

![A white Samsung Galaxy Camera standing on a garden table in the sun](docs/images/camera.jpg)

**Current version: 15.1**, 24 December 2026. See [what changed](docs/v15.1.md), [how to build it](#build-and-install), or [the safeguards](#camera-safeguards) to read before you change any camera code.

## Why it exists

The zoom of this camera was repaired at a market in Wuhan. The zoom worked again, but the shutter and aperture blades stayed open from then on, and photos taken outside came out completely white. The picture on the screen still looked normal, and so did a photo taken in the middle of recording a video.

| Photo from Samsung's camera app at 12:33:04 | Video of the same view, started at 12:33:05 |
| --- | --- |
| ![A square in Venice, so overexposed that only faint outlines of a statue and a few people are left](docs/images/fault-photo.jpg) | ![The same square a second later with normal colors, a dark statue and orange houses](docs/images/fault-video.jpg) |

A normal photo relies on the mechanical shutter. The live view and video use an electronic one, which reads the sensor line by line. E-Cam makes the camera's image processor use the electronic shutter for 16 MP photos too. The processor forgets this setting after every shot, so the app sends it again before each photo and reads it back before it fires.

The app was built with Gemini, ChatGPT and Claude.

## Photos taken with it

![Seven photos: yellow cube houses, a canal with a church tower, a lit hotel on the water at night, a windmill, the moon, a canal at sunset, and an airplane wing above clouds](docs/images/photos.jpg)

*Taken from 18 to 21 December 2026 with E-Cam 11, the version before Studio. All of them use the Velvia look and were 16 MP before they were scaled down for this page.*

## Using the camera

| The viewfinder | The settings |
| --- | --- |
| ![The viewfinder, with shutter, exposure, ISO, EV and lens on the left, mode and film at the top, and the shutter button on the right](docs/images/viewfinder.jpg) | ![The Exposure page of the settings, with rows for who decides, slowest shutter, highest ISO and lamp flicker](docs/images/settings.jpg) |
| Tap shutter, exposure, ISO, EV or lens on the left to change it. Hold one to put it back to normal. | Every row shows all its choices and explains the chosen one. White is the usual choice, amber is one you changed. |

*Screenshots from the camera, version 15.1.*

The two keys at the top left choose the mode and the film. On the right are the last photo, the self-timer, the shutter, the settings, and a key that switches between the Standard, Pro and Clean views. Pro can show a grid, a level, a histogram, an exposure scale and frame lines. None of these end up in the photo.

### Modes

| Mode | What it takes |
| --- | --- |
| Photo | 16 MP photos with every control |
| Pano | Up to eight 16 MP photos, joined into one wide or tall picture |
| Video | 1080p with sound |
| Rapid | Small photos without any delay, taken from the live view |
| Double | Two photos on top of each other |
| Slit scan | The scene drawn line by line, so anything that moves bends |

### What the shutter button does

| Choice | Good for | Measured on the camera |
| --- | --- | --- |
| **Quick**, the usual choice | One photo, with the live view back while the photo is still being developed. Very dark scenes use Best automatically. | Photo stored after 0.8 to 0.9 s, live view back after 1.1 to 1.4 s |
| **Best** | One photo with the least noise | About 2 s until the next photo |
| **Burst** | Up to 10 photos while you hold the button | Five photos from a two-second hold, all saved 11.1 s after the press |

The Quick times start when the camera fires. Focusing takes another 0.6 to 0.9 s, unless you half-press first. Zoomed in, the live view came back after 1.0 to 1.7 s. All of this was measured indoors in dim light, and the notes for [12.2](docs/v12.2.md), [12.3](docs/v12.3.md), [12.4](docs/v12.4.md) and [14.1](docs/v14.1.md) describe how.

Quick and Burst need root access, which SuperSU asks for on the camera. Until you allow it, every photo uses Best.

### Touch

| Gesture | What happens |
| --- | --- |
| Tap | Focuses there. Later photos use the same point. |
| Tap twice | Focuses in the middle again. |
| Hold and drag | Shows that spot at 3×, with sharp edges marked in mint. |
| Swipe up | Opens the films, with your pinned ones first. Hold a film to pin it. |
| Swipe sideways | Switches between your last two films. |
| Swipe down | Hides everything but the picture, and brings it back. |

The key at the lower left turns on the touch shutter. A tap then focuses and takes one photo.

### Panorama

![Two hands holding the camera in a garden. The screen shows a ring in the middle, an orange dot on either side and the words "Turn to a dot, left or right"](docs/images/panorama.jpg)

Press the shutter for the first photo, turn until the ring is on a dot, and hold still. The camera takes each photo by itself and shows the next dot. Press the shutter again to finish. Three level photos make about 21 MP, and joining them takes 12 to 16 seconds in the background while you go on shooting.

Turn around the camera instead of swinging it at arm's length, because close objects otherwise shift against the background. Panorama works up to 85 mm, and holding the camera upright gives a taller picture. The panorama started in this picture joined two photos into one of 5504 × 2784 pixels.

### Film looks

![One photo of lit buildings in Shanghai at dusk in all thirteen looks, from Provia to Silver 500](docs/images/looks.jpg)

*One photo from this camera, run through the app's color tables on a PC with standard tone and no grain.*

Provia keeps the camera's own colors. The other looks are interpretations of film styles, made for this camera and not matched against real film, and the numbers in their names don't change the ISO. Grain, tone and white balance can be set separately, and the settings have room for three looks of your own. The live view shows the look before you shoot, though its exposure and fine detail can differ from the saved photo. [More about the looks and low light](docs/v14.0.md)

For a photo exactly as the camera delivers it, use Best with Provia, standard tone and no grain.

### Gallery and phone

Tap the last photo to open the gallery. There you can zoom in, mark favorites, delete photos, or develop a copy with a different film, grain and tone. The original stays as it was.

**Wi-Fi** in the gallery shows a QR code. A phone on the same network can scan it to look through the photos and videos and save them, one at a time or as a zip file. The page has no password, so anyone on that network can open it until you turn Wi-Fi sharing off again.

## What has not been tested

* Studio has been used by hand in daylight, but its speed and exposure were only measured indoors.
* Panoramas have not been tried zoomed in.
* The flash and battery life have not been tested in Studio.
* Everything here comes from one camera, an EK-GC100 with Android 4.1.2.

## Build and install

You need Windows and:

* Android Studio in its standard folder, for its Java tools
* Android SDK Platform 36 and Build Tools 36.0.0. Set `ECAM_SDK` if the SDK is not in its usual place.
* Zig 0.13.0. Set `ECAM_ZIG` to `zig.exe`.

If `build/toolchain` already contains the SDK and Zig, the script finds them there.

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tools\Build-Studio.ps1
```

This runs the offline tests, then builds and signs `dist/ECam-Studio-v15.1.apk`. It doesn't touch the camera. To install it over an earlier Studio and keep the settings, use `adb` from the SDK's `platform-tools` folder:

```powershell
adb install -r dist\ECam-Studio-v15.1.apk
```

Android refuses the update when the camera has less than about 410 MB of internal storage free.

<details>
<summary><strong>Signing key and fonts</strong></summary>

The Studio key and its password file are in `$HOME\E-Cam-private\keys`, outside this repository. Add `-CreateKey` to the build command only the first time, to make a new key. An app signed with a different key can't update the installed one.

Windows ties the password file to one account on one computer. Back up the key and the password itself before you move to another PC.

The app uses Atkinson Hyperlegible. If `$HOME\E-Cam-private\fonts\Gotham-Medium.otf` exists, headings and film names use Gotham instead. Keep that font out of the repository and out of any build you give to someone else.

</details>

### The original app

Studio (`com.ecam.studio`) is installed beside the original E-Cam (`com.ecam.gc100`). Each has its own settings, signing key and album, and Studio saves to `DCIM/ECamStudio`. Studio opens from its icon. Only the original can open when the camera is turned on or when you press the shutter button. [START-HERE.md](START-HERE.md) explains how to build the original and restore its key.

## Tests

The ten offline suites need only a Java JDK and no camera:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tools\Check-ECam.ps1
```

After a change to the panorama, also join nine simulated ones with the app's own code. This needs `ECAM_ZIG`, a JDK, NumPy and Pillow:

```powershell
python tests/check-stitch.py
```

The notes for each version list the tests that run on the camera itself. Some of them take photos and move the lens, so make sure that the lens has room. [tests/benchmark.ps1](tests/benchmark.ps1) was written for the original app and doesn't test Studio.

## Camera safeguards

> [!WARNING]
> * Keep Samsung's Camera app and its `BootCamera` component enabled. Without them the camera may not finish starting.
> * Never write to category `0x0F` of the M-9MO image processor. It writes to the processor's own firmware memory.
> * Set the electronic shutter before every 16 MP photo and read it back from the processor. A write can report success without arriving.
> * Keep the aperture wide open, and keep the flash protections and the fallbacks for low memory.
> * Don't use the Lab button in the original E-Cam 11.3. It fires the damaged mechanical shutter.

Quick and Burst depend on exact timing. Read the notes for [12.2](docs/v12.2.md), [12.3](docs/v12.3.md) and [12.4](docs/v12.4.md) before you change them. Test at several zoom steps afterwards, and compare the exposure of the photos as well as counting them.

## Inside the app

The Java code is in [src/main/java/com/ecam/gc100](src/main/java/com/ecam/gc100/).

| Part | Where to start |
| --- | --- |
| Viewfinder, touch and modes | [MainActivity](src/main/java/com/ecam/gc100/MainActivity.java), [CameraGlView](src/main/java/com/ecam/gc100/CameraGlView.java), [HudOverlayView](src/main/java/com/ecam/gc100/HudOverlayView.java) |
| Settings | [SettingsPanel](src/main/java/com/ecam/gc100/SettingsPanel.java) |
| Exposure | [ExposurePlanner](src/main/java/com/ecam/gc100/ExposurePlanner.java) |
| Electronic shutter and Samsung's camera library | [SecCameraBridge](src/main/java/com/ecam/gc100/SecCameraBridge.java) |
| Quick and Burst | [QuickBurst](src/main/java/com/ecam/gc100/QuickBurst.java), [DrivePolicy](src/main/java/com/ecam/gc100/DrivePolicy.java), [FrameClock](src/main/java/com/ecam/gc100/FrameClock.java) |
| Film looks | [FilmLooks](src/main/java/com/ecam/gc100/FilmLooks.java), [FilmCube](src/main/java/com/ecam/gc100/FilmCube.java) |
| Developing and saving on four cores | [ParallelJpeg](src/main/java/com/ecam/gc100/ParallelJpeg.java), [native code for ARMv7](src/main/native/) |
| Panorama | [AimGuide](src/main/java/com/ecam/gc100/AimGuide.java), [Stitch](src/main/java/com/ecam/gc100/Stitch.java), [Panorama](src/main/java/com/ecam/gc100/Panorama.java) |
| Gallery and phone page | [PlaybackPanel](src/main/java/com/ecam/gc100/PlaybackPanel.java), [WifiPhotoServer](src/main/java/com/ecam/gc100/WifiPhotoServer.java) |

## Version notes

| Version | What it brought |
| --- | --- |
| [15.1](docs/v15.1.md) | Panoramas from separate 16 MP photos, and settings that explain themselves |
| [15.0](docs/v15.0.md) | Touch shutter and a focus point that stays |
| [14.1](docs/v14.1.md) | Faster saving, most of all after a burst |
| [14.0](docs/v14.0.md) | New color tables for six films, and less color noise in low light |
| [12.4](docs/v12.4.md) | Quick photos no longer reset the lens when zoomed in |
| [12.3](docs/v12.3.md) | The live view comes back sooner after a photo |
| [12.2](docs/v12.2.md) | Quick and Burst |
| [11.0](docs/v11.0.md) | Chrome S and Neg 400, and faster saving on four cores |

## Also in this repository

* [CLAUDE.md](CLAUDE.md) is the technical handoff: architecture, history and open work.
* [START-HERE.md](START-HERE.md) and [handoff](handoff/) cover the move to a new PC in December 2026, with [older versions](handoff/history/README.md) and the [conversation](handoff/CONVERSATION.md) about it.
* [Digital Classics](experiments/digital-classics/README.md) is a desktop experiment with the looks of old digital cameras. It isn't part of the app.

Signing keys, full-size photos and device logs are kept out of the repository.

## Credits

* [Atkinson Hyperlegible](src/main/assets/fonts/OFL.txt) is used under the SIL Open Font License.
* [jni.h](src/main/native/jni.h) comes from the Android Open Source Project under the [Apache License 2.0](src/main/native/LICENSE-Apache-2.0.txt).
* [Samsung's published kernel source](https://github.com/adamoutler/EK-GC100_Galaxy_Camera/blob/master/drivers/media/video/m9mo.c) for this camera and the notes in [GalaxyCameraRevived](https://github.com/simoneluconi/GalaxyCameraRevived) helped to explain the camera driver.

E-Cam is a personal project and isn't connected to Samsung or to the makers of the films its looks are named after.
