# Build and contribute

The Gradle project is in `android/`.

- **JDK 17** and **Android SDK 34** (`build-tools;34.0.0`). The native parts (sound, music visuals, Kinect) need NDK `26.3.11579264` and CMake `3.22.1`.
- Build the app: `./gradlew :agent:assembleDebug`
- Build Polyorama Setup: `./gradlew :provisioner:assembleRelease`. It downloads Magisk 30.7 from its official release, checks it against a fixed SHA-256, and builds the three small programs in `provisioner/helpers/`. It needs `xz`.
- The probe (a developer tool that answers the privilege and rendering questions on a real unit): `./gradlew :probe:assembleDebug`
- Unit tests for the shared logic: `./gradlew :core:test`
- The Home Assistant integration is plain Python; test it against a Home Assistant checkout.

The app targets Android 11 (SDK 30), `armeabi-v7a` only, and expects a Mali-G31-class GPU with no Vulkan.

## Writing a scene

A scene is one file plus one manifest entry. It renders its slice of one shared world from a deterministic function of `(seed, time, wall, walls)`, so nothing is streamed between projectors. A scene can opt in to being usable as a light (`canBeLight`); it then appears in the Show grid, the web UI, the Home Assistant `Light content` select and the light entity at once, with no UI code changes.

## Writing a mask (a light shape)

A mask is an **alpha field, not a coloured image**: white means full light, black means none. The light's colour and brightness are applied at render time, so the same mask works for every colour.

- **Any resolution is accepted.** The image is decoded, **downscaled to fit the 1280×720 panel**, centred, and **black margins** are added when the aspect ratio does not fit (letterbox/pillarbox). It is never upscaled; oversized inputs are capped to protect memory.
- Supply at least 1280×720; anything larger is fine. A static PNG is preferred — soft feathered edges need real alpha (a GIF's 1-bit alpha ruins them). Gentle motion is better done by animating a static mask on the GPU than by baking frames.
- A procedural shape (Glow, Wash, Beam, Panel) needs no file at all.

Drop the file in the mask library and add a manifest entry; it then shows up in the Light menus, the web UI and Home Assistant automatically.
