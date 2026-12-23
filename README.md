# IonEcho Private Voice Keyboard (Android)

An offline, privacy-focused speech-to-text tool for Android, built with Rust. Tap the microphone on the keyboard you already use, or switch to the built-in voice keyboard. Your speech is transcribed entirely on-device and typed into any app.

This is a fork of [Offline Voice Input](https://github.com/notune/android_transcribe_app) by notune (MIT License). Many thanks to the upstream author for the original app.

Releases: [GitHub releases](https://github.com/tkooda/private-voice-keyboard/releases/latest). Website and model list: [privatevoicekeyboard.ionecho.com](https://privatevoicekeyboard.ionecho.com).

## Features

- **Voice keyboard:** A built-in keyboard with live text for streaming models, configurable extra keys, and text rules (smart capitals, trailing "." strip, replace rules including spoken punctuation), on by default.
- **Voice input in any app:** Tap the microphone on the keyboard you already use (SwiftKey, etc.) or a website's voice search, and your speech is transcribed straight into the text field. The app registers as your device's speech-to-text provider.
- **Fully offline & private:** Speech recognition runs on the device. The app intentionally has no internet permission (only the microphone permission), so no audio can leave your phone.
- **Model management and benchmark:** Import, select and remove models, and benchmark them on your device.
- **Supported Languages (depends on the model; for example Parakeet TDT 0.6b v3):** Bulgarian, Croatian, Czech, Danish, Dutch, English, Estonian, Finnish, French, German, Greek, Hungarian, Italian, Latvian, Lithuanian, Maltese, Polish, Portuguese, Romanian, Slovak, Slovenian, Spanish, Swedish, Russian, Ukrainian.
- **Custom models:** Import any [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp) GGUF model (Parakeet, Whisper, Moonshine, Nemotron streaming, Canary, ...) from a downloaded file. The app stays fully offline; downloads happen in your browser.
- **Efficient native backend:** All models run through [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp) (ggml), wrapped in a safe Rust core.

## Screenshots

<p float="left">
  <img src=".screenshots/main.png" width="30%" />
  <img src=".screenshots/keyboard.png" width="30%" />
  <img src=".screenshots/settings.png" width="30%" />
</p>

## Usage

### Voice input in any app (recommended)

1. Open **IonEcho Private Voice Keyboard** once, grant the microphone permission and add a speech model (see *Speech models* below). The home screen shows a **Voice input** status - green when you're ready to go.
2. In any app, tap the **microphone** on your keyboard (e.g. Microsoft SwiftKey) or the voice-search mic on a website. A compact panel slides up over the app you're in, you speak, and your words are inserted as text. Tap to stop - or enable *Auto-stop after silence* in the app's settings to have it stop by itself.

The app plugs into Android's speech-to-text in **three** ways, so it works with a wide range of keyboards and apps:

| Path | Who uses it | What happens |
|---|---|---|
| **Voice-input popup** (`RECOGNIZE_SPEECH`) | SwiftKey, website voice search, many apps | The compact bottom panel opens over the current app |
| **System speech service** (`RecognitionService`) | Keyboards/apps using Android's `SpeechRecognizer` | Recognition runs invisibly in the background with automatic endpointing |
| **Voice keyboard (IME)** | Any keyboard, via the keyboard switcher - also HeliBoard/AnySoftKeyboard-style "switch to voice IME" mic keys | The dedicated voice keyboard opens |

Tap **Try voice input** on the home screen to test the whole flow in one tap.

**Keyboard notes** (mic-key behavior verified against each keyboard's source and tested in the emulator):

- **Microsoft SwiftKey** (not open source) opens the compact voice panel directly, like website voice search does. If SwiftKey's own voice typing opens instead, go to SwiftKey Settings -> *Rich input* -> turn off **Multi-modal voice typing**.
- **AnySoftKeyboard** is the open-source way to get the panel: its mic key fires the standard speech intent as long as no *voice keyboard* is enabled on the system. (If one is enabled - ours or Google's - it switches to that instead.)
- **HeliBoard, FlorisBoard, OpenBoard, Fossify Keyboard, Unexpected Keyboard:** their mic key never opens the panel - it switches to the system *voice input keyboard*. Enable the **Private Voice Keyboard** (see below) and it opens automatically; its keyboard-switch key takes you back. **FUTO Keyboard** ships its own built-in voice input.
- **Gboard:** only uses Google's own voice typing, so it can't hand speech to this app at all.
- If Android shows a chooser, pick **Private Voice Keyboard** and tap **Always**. If another app always opens, clear its default in *Settings -> Apps*.

### Dedicated voice keyboard (optional)

Prefer voice input as its own keyboard? Enable it in Setup step 4 (**Enable this voice keyboard**), switch to it from your keyboard switcher, then tap **Tap to Record**. By default the recording keeps running even if you switch apps or the keyboard closes (turn off *Record in background* in settings if you don't want that) - the text is inserted when you come back.

### Speech models

No model is bundled, and one APK serves all channels. To get a model:

1. In Setup step 1, tap **Download recommended model**, or **Download other models** for [the model list](https://privatevoicekeyboard.ionecho.com/models). The download runs in your browser.
2. In Setup step 2, tap **Import downloaded model** and pick the `.gguf` file. The app copies it into its private storage. Later imports use **+ Import model** below **Your models**.

The curated link list in the Models screen is a fallback. You can import any [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp) GGUF model (for example a tiny English-only Parakeet, the multilingual Nemotron streaming model, or Whisper large-v3-turbo). An optional language hint (e.g. `en-US`, or `auto`) can be set for imported models. The app intentionally has no internet permission.

## Prerequisites

| Dependency | Installation |
|---|---|
| **JDK 17** | Android Studio (bundled) or `sudo pacman -S jdk17-openjdk` |
| **Android SDK** | Via Android Studio or `sdkmanager` |
| **Android NDK** | `sdkmanager "ndk;28.0.13004108"` |
| **Rust** | [rustup.rs](https://rustup.rs) + `rustup target add aarch64-linux-android` |
| **cargo-ndk** | `cargo install cargo-ndk` |

### Local Configuration

Create a `local.properties` file in the project root (this file is gitignored):

```properties
sdk.dir=/path/to/your/Android/Sdk
```

Gradle uses `JAVA_HOME`. If your default Java is not JDK 17, point Gradle at one in your user-level `~/.gradle/gradle.properties` instead of the project file:

```properties
org.gradle.java.home=/path/to/jdk17
# Examples:
#   /opt/android-studio/jbr          (Android Studio bundled JBR, if it is JDK 17/21)
#   /usr/lib/jvm/java-17-openjdk     (System JDK 17)
```

## Building

```bash
./gradlew assembleDebug
# Output: app/build/outputs/apk/debug/app-debug.apk

./gradlew assembleRelease
# Output: app/build/outputs/apk/release/app-release.apk
```

There is one build and no model download step.

### Signing

For release builds, place a `release.keystore` in the project root and set these environment variables:

```bash
export KEY_ALIAS=release
export KEY_PASS=yourpassword
export STORE_PASS=yourpassword
```

## Project Structure

```
+-- app/
|   +-- src/main/
|       +-- AndroidManifest.xml
|       +-- java/com/ionecho/privatevoicekeyboard/   # Android Java code
|       +-- res/                          # Resources (layouts, drawables, etc.)
|       +-- assets/                       # Test clip of the model test
|       +-- jniLibs/                      # Native .so files (built by cargo-ndk)
+-- src/                                  # Rust source code (cdylib)
+-- Cargo.toml                            # Rust crate manifest
+-- build.gradle.kts                      # Root Gradle config
+-- app/build.gradle.kts                  # App module config (AGP 8.13.2)
+-- settings.gradle.kts
+-- gradle.properties
+-- fastlane/metadata/android/            # Store listing text
+-- site/                                 # Website and model list
+-- tests/                                # Node tests of the website
+-- .github/                              # Release workflow and F-Droid recipe
```

## Acknowledgments

- **Upstream app:** [Offline Voice Input](https://github.com/notune/android_transcribe_app) by notune (MIT License). This project is a fork of it.
- **Inference Backend:** [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp) by CJ Pais / Handy Computer.
- **Speech models:** each model has its own license; check the model page before use. For example, [Parakeet TDT 0.6b v3](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) by NVIDIA is licensed under [CC-BY 4.0](https://creativecommons.org/licenses/by/4.0/).

## License

[MIT](LICENSE). Copyright (c) 2025 Noah Muhl (upstream) and (c) 2026 Ion Echo, LLC.
