# Qbook for Android

Qbook is an offline reader for EPUB, Markdown, plain text and `.qbook` files.
It supports full-text search, bookmarks, saved reading positions, math rendering
and code highlighting. Structured Qbook files can also include a question mode.

The standard build starts with an empty library. Tap **Import your first book**
to choose a file from your device. To try the reader, copy this README to your
device and import it as Markdown.

## Build and run

Open [app/](app/) in Android Studio with JDK 17 or newer and Android SDK
Platform 37 installed. Select a device or emulator running Android 8.0
(API 26) or newer and press **Run**.

On Windows, run the following command from the repository root.

```powershell
./app/build.ps1
```

On macOS or Linux, set `JAVA_HOME` and `ANDROID_HOME`, then use the Gradle wrapper.

```sh
cd app
./gradlew :app:assembleDebug
```

The debug APK is written to
`app/app/build/outputs/apk/debug/app-debug.apk` relative to the repository root.

## Tests

On Windows, `./app/build.ps1 -Test` builds the debug APK and runs JVM unit tests
and Android lint. On macOS or Linux, run
`./gradlew :app:testDebugUnitTest :app:lintDebug` from `app/`.

Run `./gradlew :app:connectedDebugAndroidTest` from `app/` with a disposable
emulator. The [device tests](app/app/src/androidTest/) reset reading preferences.
Tests that need the local book collection skip automatically when it is absent.

## Project layout

- [Reader](app/app/src/main/java/com/qbook/reader/) contains the Kotlin and Jetpack Compose code.
- [WebView assets](app/app/src/main/assets/reader/) include the offline renderer and [third-party dependencies](app/app/src/main/assets/reader/vendor/dependencies.json).
- [Unit tests](app/app/src/test/) cover imports, navigation, storage and reading state.

Keep personal libraries, signing files and local settings out of version control.
The [ignore rules](.gitignore) limit this repository to the standard reader and its tests.
