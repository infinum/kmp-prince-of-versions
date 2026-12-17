# AGENTS.md

KMP Prince of Versions is an Infinum Kotlin Multiplatform **library** (Maven Central `com.infinum:kmp-prince-of-versions`, Swift Package `PrinceOfVersions`). It checks for app updates: it loads a remote JSON configuration, compares versions and requirements, and reports a mandatory or optional update. Targets: Android, iOS (`iosX64`, `iosArm64`, `iosSimulatorArm64`) and JVM.

## Modules

| Module | Role |
| --- | --- |
| `princeofversions` | The published library. All library code and tests live here. |
| `sampleShared` | Shared Compose UI for the Android and desktop samples (Android + JVM targets). |
| `androidApp` | Android sample app. Each `*Example.kt` shows one usage pattern. |
| `desktopApp` | JVM/desktop Compose sample. |
| `iosApp` | SwiftUI sample (Xcode project) plus `iosAppTests`, the Swift and Objective-C integration tests of the framework. |

`androidApp` and `desktopApp` depend on the library with `projects.princeofversions`, and `iosApp` builds it from source (see below), so library changes show up in the samples immediately. `sampleShared` holds only UI and does not depend on the library.

## Build and verify

- Gradle needs JDK 17+. CI uses JDK 17. **Run detekt on JDK 17–21:** detekt 1.23.8 fails on JDK 25.
- CI (`.github/workflows/quality_checks.yml`) runs:
  - `./gradlew :princeofversions:detekt :princeofversions:lint`. The module has no real `lint` task: Gradle resolves `lint` to `lintAnalyzeAndroidHostTest`, which analyzes only the Android host tests and doesn't fail the build on lint issues. A passing run doesn't mean `androidMain` was linted.
  - `./gradlew allTests`
  - `./gradlew :princeofversions:assembleAndroidMain :androidApp:assembleDebug :desktopApp:compileKotlin`
  - macOS only: `./gradlew :princeofversions:iosSimulatorArm64Test`, then `xcodebuild test -project iosApp/iosApp.xcodeproj -scheme iosApp -only-testing:iosAppTests` on an iPhone simulator, then a build of the iOS sample.
- Faster per-target tests: `:princeofversions:jvmTest`, `:princeofversions:testAndroidHostTest`, `:princeofversions:iosSimulatorArm64Test`.
- The Gradle detekt task doesn't enable autoCorrect (the `autoCorrect: true` entries in the config have no effect), so fix issues by hand. Config: `config/detekt.yml` with `maxIssues: 0`. It checks only the `*Main` source sets, not tests.
- The Xcode project's build phase runs `./gradlew :princeofversions:embedAndSignAppleFrameworkForXcode`, so building `iosApp` from Xcode or `xcodebuild` also rebuilds the Kotlin framework.

## Library structure

- **`commonMain`** holds the platform-agnostic core, generic over the version type `T`: `PrinceOfVersionsBase<T>`, `BaseConfigurationParser<T>`, `BaseStorage<T>`, `BaseVersionComparator<T>`, `BaseApplicationVersionProvider<T>`, plus `CheckForUpdatesUseCase`, `UpdateInfoInteractor` and `RequirementsProcessor`.
- **Each platform source set** exposes the public API under the **same names** with a different version type, through typealiases (`PrinceOfVersions`, `UpdateResult`, `Storage`, `ConfigurationParser`, `VersionComparator`, ...):
  - Android: `Long` (version code)
  - iOS and JVM: `String`
- **Factory functions differ by platform.** Android and JVM use `PrinceOfVersions(...)`. iOS uses `createPrinceOfVersions()`, `createPrinceOfVersions(components)` (takes a `PrinceOfVersionsComponents` from its `Builder`) and `princeOfVersionsWith...(...)`, all exported to Swift and Objective-C as `makePrinceOfVersions`. Swift calls iOS top-level functions through the file's class (`IosPrinceOfVersionsKt`, `IosStorageKt`, `IosDefaultVersionComparatorKt`). Objective-C uses the same classes with the framework's `POV` prefix (`POVIosPrinceOfVersionsKt`, `POVIosStorageKt`, `POVIosDefaultVersionComparatorKt`). Renaming such a file or moving a public function to another file breaks both.
- **Platform defaults:**
  - Android: `AndroidDefaultLoader` (`HttpURLConnection`), `AndroidStorage` (DataStore Preferences), parsing with the platform's `org.json`. `AndroidStorage` imports the last notified version from the native library's SharedPreferences file whenever DataStore has no saved version, so on first use and again after a corruption reset, when the imported value can be older than the lost one (`NativeSavedVersionMigration.kt`, described in `docs/ANDROID_MIGRATION_NOTES.md`). The DataStore file name and key and the native file name and key are persisted on devices: never rename or merge them.
  - JVM: `JvmDefaultLoader` (`HttpURLConnection`), `JvmStorage` (`java.util.prefs.Preferences`), parsing with the `org.json` dependency
  - iOS: `IosDefaultLoader` (`NSURLSession`), `IosStorage` (`NSUserDefaults`), version parsing in `Version`/`VersionParser`
- `RequirementChecker` is an `expect interface` with an `actual` per platform (`-Xexpect-actual-classes` is on). `provideDefaultLoader` is an `internal expect fun`.
- `explicitApi()` is on: every declaration needs an explicit visibility modifier, and public declarations need explicit return types.
- iOS consumers get the API through **SKIE**, which makes `suspend` functions callable from Swift. Objective-C callers are covered by `iosApp/iosAppTests/*.m`.
- The JSON configuration format, including the `ios2`/`android2`/`jvm` keys, requirements and the array form, is documented in `README.md` under "Configuration Format". Parsers on all three platforms must agree with it.

## Public API changes

A public API change usually touches several places. Check each one:

1. The `Base*` type in `commonMain`, if the shared contract changes.
2. The typealiases and factory functions in **all three** platform source sets (`androidMain`, `iosMain`, `jvmMain`).
3. The Swift/Objective-C surface: the `iosApp` sample and `iosAppTests` (Swift and `.m` files).
4. The samples: `androidApp`, `desktopApp`, `sampleShared`.
5. `README.md` usage snippets for every platform.

To add a parameter to a public function, add an overload instead. Swift and Objective-C callers pass every argument, so a new parameter breaks them even with a default, and on the JVM it's a binary break.

The current Android and JVM API isn't Java-friendly yet: `checkForUpdatesFromUrl` is `suspend`, takes a `Duration` (a value class) and has default arguments without `@JvmOverloads`. Don't add new Java-hostile shapes like these to API that Java callers are meant to use.

## Conventions

- Style is enforced by detekt with detekt-formatting:
  - Max line length **140**.
  - **Trailing commas** on both call sites and declaration sites.
  - `ReturnCount` max 2 per function.
  - `NamedArguments` is off.
- Dependencies come from the version catalog `gradle/libs.versions.toml`. Android SDK levels are there too (minSdk 24). Android compilations target JVM 17. The `jvm()` target pins no `jvmTarget` and no toolchain, so the JVM artifact's bytecode level matches the JDK that runs Gradle (JDK 25 produces class version 69, which Java 17 and 21 can't load). Publish with JDK 17.
- Tests:
  - `kotlin.test` and `kotlinx-coroutines-test` everywhere.
  - JVM and Android host tests use JUnit 4 (`@RunWith(JUnit4::class)` where needed) and OkHttp `MockWebServer` for loader tests. There is no Robolectric.
  - Android's built-in `org.json` is only a stub in host tests, so `androidHostTest` depends on the real `org.json` library (`libs.json`). Keep that dependency for any test that parses JSON.
  - Shared fakes live in `commonTest/.../mocks`. Reuse them before writing new ones. Platform-only fakes sit in that platform's test source set (for example `FakeSharedPreferences` in `androidHostTest`).
  - JSON fixtures are in `jvmTest/resources` and `androidHostTest/resources`.
- Releasing (see `docs/RELEASING.md`):
  - A version bump PR changes `prince-of-versions` in `gradle/libs.versions.toml` (Maven coordinates and the Android sample's `versionName`) and the install snippets in `README.md`.
  - Don't edit the URL and checksum in `Package.swift` by hand. The Release iOS workflow (`.github/workflows/release_ios.yml`, started by hand on `main`) builds the XCFramework, writes them, commits them to a `release/v<version>` branch and publishes the release. A PR from that branch brings the change into `main`.
  - The Maven artifact is published separately.
- PRs follow `.github/pull_request_template.md`. Keep them small and focused, per `CONTRIBUTING.md`.

## Don't touch

- `build/`, `.gradle/`, `.kotlin/`, `.build/`, `.swiftpm/`, `.idea/`, `*.iml`, `local.properties`
- `iosApp/iosApp.xcodeproj/project.pbxproj`: edit only when adding or removing files in `iosApp/iosAppTests`.
  - `iosApp/iosApp` and `iosApp/iosAppTests` are synchronized folders, so a new file in `iosApp/iosApp` needs no pbxproj change.
  - A new file in `iosAppTests` must be listed in both of that folder's `membershipExceptions` lists. One keeps it out of the app target, which has no XCTest. The other adds it to the `iosAppTests` target.
- Never read, print or commit signing or publishing credentials (Gradle properties in `~/.gradle`, environment variables).
