# X7 Private AI Community

A private AI assistant for Android, iPhone and iPad. Write a draft, ask about a photo or transcribe a voice note on your device. Once the models are installed, you can switch to airplane mode and keep working.

**Free · No ads · No X7 account · No API key**

The interface is in Spanish. You can chat and dictate in other languages. Results vary by language, device and available memory.

**Source-only release.** Build and sign your own copy for [Android](#build-for-android) or [iPhone and iPad](#build-for-apple-devices).

[Download the source with native dependencies](https://github.com/Neux7zStudio/X7-Private-AI-Community/releases/download/v0.8.0/X7-Private-AI-Community-0.8.0-source.zip) · [Verify the source archive](https://github.com/Neux7zStudio/X7-Private-AI-Community/releases/download/v0.8.0/SHA256SUMS.txt)

<p>
  <img src="screenshots/01-chat.png" width="30%" alt="X7 chat start screen with writing and summarizing shortcuts">
  <img src="screenshots/03-shield.png" width="30%" alt="X7 Shield highlighting warning signs in a synthetic message">
  <img src="screenshots/04-privacidad.png" width="30%" alt="Privacy preview with three pieces of identifying information replaced by labels">
</p>

## Get started

1. Build the app for an Android 10+ phone or tablet with a 64-bit ARM or x86 processor, or for an iPhone or iPad running iOS or iPadOS 17.4 or later.
2. Install your build on the device. For Android updates, keep the same application ID and signing key. Changing either may require a separate installation. Uninstalling the app removes its local data.
3. Connect to unmetered Wi-Fi, leave at least 4 GB of free storage and tap **Descargar**. Keep the app open. If interrupted, tap **Reanudar**.
4. X7 checks each download and tests the device. You can choose **Abrir el chat ahora** to skip calibration and run it later.

## What runs locally

| Feature | How it works |
| --- | --- |
| Chat, photos and documents | Qwen3.5-4B and its vision projector run through llama.cpp. Long documents may be truncated. |
| Dictation and voice notes | A multilingual Whisper Tiny model ships with the app. Review transcripts for mistakes. |
| Temporary chats | They stay out of chat history and clear when you switch chats or leave the app. |
| App lock | The operating system handles biometric or device credential checks. X7 does not receive biometric templates. |
| Privacy preview | **Ocultar datos** replaces detected details and terms you add. Check the preview before sharing. It can miss identifying details. |
| X7 Shield | Check a selected message, link or voice note for signs of a scam. Basic checks work before the model download. Shield cannot certify that a link is safe or detect every threat. |

### Downloads and privacy

The first setup downloads about **3.41 GB** from a [pinned Hugging Face revision](https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/tree/e87f176479d0855a907a41277aca2f8ee7a09523). The app checks file sizes and SHA-256 hashes. Qwen and the vision weights are downloaded separately from the app package.

| File | Download |
| --- | ---: |
| `Qwen3.5-4B-Q4_K_M.gguf` | 2.74 GB |
| `mmproj-F16.gguf` | 672 MB |

Hugging Face and its delivery network receive your IP address and file requests during setup. Inference runs on the device. The app does not send chat messages, photos or recordings to an AI service. Your keyboard, cloud file provider, clipboard and apps you choose to share with may have their own sync settings. Opening external links contacts the destination.

## Build from source

Use the [source archive with native dependencies](https://github.com/Neux7zStudio/X7-Private-AI-Community/releases/download/v0.8.0/X7-Private-AI-Community-0.8.0-source.zip) or clone this repository. The build downloads missing native sources from pinned upstream revisions and verifies them against [SHA-256 hashes](dependencies/sha256.json). A network connection is also needed to resolve Gradle dependencies on the first Android build. Use Python 3.12 or newer, or 3.11 with tar extraction filters.

### Build for Android

The Windows build uses JDK 21, Android SDK Platform 36.1, Build Tools 36.0.0, NDK 27.1.12297006, Android SDK CMake 3.22.1, host CMake, Ninja and Visual Studio 2022 C++ Build Tools. Set `ANDROID_HOME` and `JAVA_HOME`. Use a short checkout path, with CMake, Ninja and Python on your PATH. Run from the repository root in an x64 Native Tools Command Prompt.

```sh
python build.py android
```

This builds the native engines, runs the Android unit tests and produces `app/build/outputs/apk/release/app-release-unsigned.apk`. Sign your own release with your own key. To try a development build after the native build, use `gradlew.bat :app:installDebug` on a separate test device or emulator. Keep your signing keys outside the repository.

### Build for Apple devices

Use an Apple silicon Mac with Xcode, the iOS SDK, CMake 3.28 or newer, Python and XcodeGen on your PATH.

**Apple account and signing requirements**

- **Simulator** — You can build and run X7 in the iOS Simulator without joining the Apple Developer Program.
- **Your iPhone or iPad** — Sign in to Xcode with your Apple Account. A free Personal Team is enough for testing on your own device. Free provisioning profiles expire after seven days. Rebuild and reinstall the app when the profile expires.
- **TestFlight or the App Store** — Distribution requires [Apple Developer Program membership](https://developer.apple.com/help/account/basics/about-your-developer-account/).

From the repository root, run the following commands.

```sh
python3 build.py ios
open ios/X7PrivateAI.xcodeproj
```

The script builds llama.cpp and the Whisper framework for devices and the simulator. It then generates the Xcode project from [project.yml](ios/project.yml).

For a physical device, open **Signing & Capabilities** in Xcode and select the same team for both targets, `X7PrivateAI` and `X7ShieldAction`. Use a unique bundle ID for the app and append `.shield` to it for the extension. To keep these IDs when regenerating the project, set them in [project.yml](ios/project.yml).

Select the `X7PrivateAI` scheme, choose your device or simulator, and click **Run**.

### Test the shared privacy code

```sh
cmake -S privacy -B work/privacy-tests
cmake --build work/privacy-tests --config Release
ctest --test-dir work/privacy-tests -C Release --output-on-failure
```

## Contribute

Issues and pull requests are welcome. For a bug report, include the app version, device model, OS version, steps to reproduce and what you expected. Use synthetic examples. Leave out personal conversations, device identifiers, local paths and signing material. Describe how you tested your changes. Contributions to the app use the same AGPLv3 terms.

This is an experimental community release. Performance, compatibility and available features vary by device. No technical support is provided. Check AI output before relying on it. For general inquiries, contact [Neux7z SL](mailto:contacto@neux7z.com).

## License

Copyright © 2026 Neux7z SL. The original X7 Community application code is licensed under the [GNU Affero General Public License, version 3 only](LICENSE) (`AGPL-3.0-only`). It is provided without warranty to the extent allowed by law. X7 is a registered trademark of Neux7z SL.

Third-party software, models, data and fonts retain their respective licenses. See the [bundled notices](app/src/main/assets) and the [OCR notices](app/src/main/assets/tessdata). The Android app also uses [ZXing Core 3.5.3](https://github.com/zxing/zxing/tree/zxing-3.5.3) and [Tesseract4Android 4.9.0](https://github.com/adaptech-cz/Tesseract4Android/tree/4.9.0). Both use Apache 2.0. The Gradle wrapper is distributed under Apache 2.0.
