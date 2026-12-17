# REVIEW.md

Instructions for AI reviewers of pull requests in this repo. Read `AGENTS.md` first for the module layout, build commands and conventions. This file says what to look for and how to report it.

KMP Prince of Versions is a published library. Apps move to it from the native libraries ([Android-Prince-of-Versions](https://github.com/infinum/Android-Prince-of-Versions) 4.x, [ios-prince-of-versions](https://github.com/infinum/ios-prince-of-versions)). A wrong answer from an update check either blocks users with a false mandatory update or hides a real one, so behaviour bugs matter more than code style.

## How to review

- Review the diff, but read the code around it. Most bugs here sit between platforms: a fix in `androidMain` that `jvmMain` and `iosMain` still lack, or a Kotlin change that Swift sees differently.
- Report only what you can back with a concrete failure: an input, a state or a call sequence that gives a wrong result, a crash or a broken build. If you can't name one, leave the comment out, or ask a short question.
- Check a claim before you post it. Open the file, follow the call, read the test. Don't infer behaviour from names.
- One finding per issue. Give `path:line`, what goes wrong, and a suggested fix. Add a code suggestion only when the fix is local and obvious.
- If the PR is clean, say so in one line. Don't invent findings to fill a review.

### Severity

| Label | Use for |
| --- | --- |
| **Blocking** | Wrong update result, crash, data loss (saved notification state), a silent break for apps migrating from native, a public API break not marked as breaking, a platform that no longer compiles or links |
| **Should fix** | Missing edge case with a realistic trigger, platform behaviour drift, a missing test for changed logic, docs that no longer match the code |
| **Nit** | Naming, clarity, small simplifications. At most 3 per review, and none if there are blocking findings |

Tools with fixed levels: report **Blocking** and **Should fix** as Important (🔴), and say which in the title. Report problems in code the PR didn't touch as Pre-existing (🟣), and only when the PR's change depends on that code.

A claim about behaviour needs a `path:line` citation of the code that does it, not an inference from a name. When you aren't sure a problem exists, ask a question instead of reporting a finding.

### Don't flag

- Formatting, import order, trailing commas, line length, `ReturnCount` and other detekt rules. CI runs detekt with `maxIssues: 0`.
- Missing visibility modifiers. `explicitApi()` fails the build.
- Generated or local files: `build/`, `.gradle/`, `.kotlin/`, `.build/`, `.swiftpm/`, `.idea/`, `local.properties`, `iosApp/iosApp.xcodeproj/project.pbxproj` changes caused by adding or removing files.
- Renovate version bumps, unless the bump changes a runtime dependency of the library (see "Dependencies").
- The known gaps listed at the end of this file, unless the PR makes one of them worse.

## 1. Migration from the native libraries (highest priority)

An app that swaps the native library for this one must keep working: same config file, same decisions, same saved state, or a difference that is written down. For every behaviour change, ask: **does an app migrating from native 4.x or native iOS now get a different result, and is that difference documented**? Android differences go in `docs/ANDROID_MIGRATION_NOTES.md`, with a link from `README.md`. JVM has no native counterpart, so its behaviour goes in `README.md`. iOS differences go in `docs/IOS_MIGRATION_GUIDE.md`.

### Must match native

These describe native Android and native iOS, and KMP must match them. Treat a change that breaks one as **Blocking**. `main` doesn't match all of them yet. The rules it currently breaks are listed under "Current divergences from native" at the end of this file. Don't assume KMP already behaves as described here: check the code.

**Server config (the same JSON file must keep working)**

- Root keys:
  - Android reads `android2`, and falls back to `android`.
  - Native iOS uses `ios` when it decodes as an array of updates, and falls back to `ios2` otherwise.
  - JVM reads `jvm`. It has no native counterpart.
- Native Android treats a key whose value is JSON `null` the same as a missing key (`isNull`, not `has`). Native iOS ignores a key whose value doesn't decode.
- Per-update keys: `required_version`, `last_version_available`, `notify_last_version_frequency`, `requirements`, `meta`.
- The platform value can be an object or an array. With an array, the first entry whose requirements all pass is used.
- `notify_last_version_frequency` is `ONCE` or `ALWAYS`, matched case-insensitively. Missing means `ONCE`.
- Metadata is the root `meta` merged with the chosen entry's `meta`. The entry's value wins on a key clash.
- Unknown keys are ignored, not errors.

**Requirements**

- A requirement key with no registered checker fails that entry. It isn't skipped.
- A checker that throws counts as "not satisfied". It doesn't fail the whole check.
- On Android and iOS, `required_os_version` is checked against the device OS version by default. JVM has no native counterpart; its default checker is `required_jvm_version`.
- A requirement whose value is JSON `null` is dropped, as in native Android.
- When no entry satisfies its requirements, the check fails with `RequirementsNotSatisfiedException`, which carries the root metadata.

**Update decision** (`UpdateInfoInteractor`, `CheckForUpdatesUseCase`)

- Mandatory when `required_version` > installed version. The reported version is the higher of `required_version` and `last_version_available`.
- Optional when `last_version_available` > installed version, and either the frequency is `ALWAYS` or that version wasn't already notified.
- An optional update that was already notified with `ONCE` returns no update, with the update's version.
- Both versions missing is a configuration error, not "no update".
- The update's version is saved whenever a mandatory or optional update is reported, as in native Android (`CheckForUpdatesUseCase`).

**Versions**

- Android compares version codes as `Long`. Native used `int`, so any value native accepted must still work.
- iOS compares `CFBundleShortVersionString` plus `CFBundleVersion` as `major.minor.patch-build`. Missing segments are 0.
- Native iOS turns a build it can't parse into 0 and doesn't throw. A valid installed app version must never make the check fail. Apple allows dotted build numbers (`45.1`, `2026.12.02`), and date-based builds can be longer than `Int`.
- A version in the server config that fails to parse is a configuration error, not "no update".

**Saved notification state**

Losing it shows a `ONCE` optional update again after the app migrates.

- Native Android stores it in SharedPreferences: file `co.infinum.princeofversions.PREF_FILE`, key `PrinceOfVersions_LastNotifiedUpdate`, value `String.valueOf(int)`. The value can be the string `"null"`.
  - KMP uses DataStore with the same name, which is a different file. `NativeSavedVersionMigration` (a DataStore migration in `AndroidStorage`) imports the native value. A change to it must keep these rules, and `docs/ANDROID_MIGRATION_NOTES.md` must still match:
    - parse with `toLongOrNull()` and skip bad values, and never throw, since a failing migration fails every DataStore read;
    - never delete or rewrite the native file, which the planned Java module and remaining native users still read;
    - run only while DataStore has no saved value, so a newer KMP value is never overwritten;
    - never change the native file name and key or the DataStore file name and key. They are persisted on devices.
  - Create only one DataStore per file in the process. Two instances for the same file throw.
- Native iOS stores one `Bool` per version in `NSUserDefaults.standardUserDefaults`, under `co.infinum.prince-of-versions.version-<major>.<minor>.<patch>-<build>`. KMP's `IosStorage` stores one string under `last_notified_version`. Flag any change to `IosStorage` that doesn't consider the native keys.

### Accepted differences (don't flag unless a PR changes them)

These are intended. Not all of them are documented yet.

- Public API shape. Coroutines instead of callbacks or completion handlers, `com.infinum` coordinates, a different package, the status names `MANDATORY`/`OPTIONAL`/`NO_UPDATE`, and errors thrown instead of a `Result`. Android minSdk is 24 (native: 15). The README documents the API and minSdk 24, but not the comparison with native.
- Android parses a version given as a string (`"245"`); native rejected it. Not documented yet.
- With `keepDefaultCheckers = true`, an app's own `required_os_version` checker wins over the default one. In native Android the default always won. Not documented yet.
- iOS prefers `ios2` over `ios` when both are present, the same order as `android2` over `android`. Native iOS prefers `ios`, so a config with a valid array under both keys picks a different entry. `README.md` documents the KMP order, but `docs/IOS_MIGRATION_GUIDE.md` doesn't mention the difference yet.

A PR that touches one of the undocumented items should document it. Don't ask for that in unrelated PRs.

A new difference from native, or a change to one of the above, needs a line in the migration docs and the PR's "breaking change" box ticked. Missing either is **Should fix**. It's **Blocking** if the difference changes an update result silently.

## 2. Same API on every platform

Users write the same code on Android, iOS and JVM, with only the version type changing (`Long` on Android, `String` on iOS and JVM).

- A public addition or change in one of `androidMain`, `iosMain` or `jvmMain` needs the same name and shape in the other two. If that isn't possible, the README must say why. Walk through the "Public API changes" checklist in `AGENTS.md`.
- Same input, same outcome on every platform. That covers config parsing, null handling, exception types, defaults (timeouts, checkers, frequency), and when state is saved. A fix applied to only one of the parallel copies (the Android and JVM loaders and parsers, the iOS parser) is **Should fix**. Check whether the same bug exists in the other copies.
- Prefer logic in `commonMain`. New code that duplicates platform logic needs a reason.
- Tests should cover the changed behaviour on every platform it affects, not only the one the author uses.

### What Swift and Objective-C see

Kotlin is exported through the Objective-C header and SKIE. When public `iosMain` or `commonMain` API changes, check:

- **Value classes** (including `kotlin.time.Duration`) and inline types are exported as their raw backing value. `Duration` becomes a bit-encoded `Int64`, not milliseconds. Don't put them in a signature Swift calls. Take seconds as `Double` or milliseconds as `Long`, and name the unit.
- **Exceptions.** A Kotlin exception that leaves a Swift-callable function without a matching `@Throws` terminates the app. This includes `suspend` functions: without `@Throws`, only `CancellationException` is passed to Swift. Flag public iOS API that can throw (parsing, network, requirements) without `@Throws` covering those types. Swift sees `NSError`, and the type check is `(error as NSError).kotlinException is T`.
- **Catch order in error mapping.** `CancellationException` and `RequirementsNotSatisfiedException` both extend `IllegalStateException`. A `catch (e: IllegalStateException)` placed before them swallows them. Rethrow `CancellationException` first, then catch specific types before their supertypes. Don't wrap an exception that is already the right type a second time.
- **Default arguments** aren't exported to Objective-C, and SKIE doesn't add them by default. Swift callers pass every argument, so a new parameter breaks them. Provide an overload instead.
- **Generics** survive only on classes, not on interfaces or functions. A generic return type becomes optional in Swift unless it's bounded by `T : Any`.
- **Names.** Top-level functions appear as `<FileName>Kt`. Name clashes get mangled (`checkForUpdates_`), and the same simple name in two packages gets an unstable rename. Use `@ObjCName` for names Swift calls, and `internal` or `@HiddenFromObjC` for anything Swift shouldn't see.
- **Enums.** A new entry breaks exhaustive `switch` statements in Swift.
- **Samples.** Check that the iOS sample and `iosAppTests` (Swift and `.m`) still compile and still exercise the changed path.
- **Main thread.** A suspend function called from Swift on the main actor must not block it.

### What Java sees (Android and JVM)

- `suspend` functions, typealiases, value classes and default arguments without `@JvmOverloads` are unusable or awkward from Java. Don't add new Java-hostile shapes to API that Java callers are meant to use. Top-level functions compile to `<File>Kt` unless `@file:JvmName` is set.

## 3. Bugs and edge cases

For changed logic, walk through these inputs and say which ones the PR handles or tests.

- **Versions:** equal versions; only a build-number difference; missing minor or patch; leading zeros; whitespace; non-numeric or dotted build; values above `Int.MAX_VALUE`; empty string.
- **Config:** missing key; key present with JSON `null`; wrong type (number vs string, object vs array); empty array; no entry satisfies its requirements; unknown keys; nested `meta` values; invalid UTF-8 or JSON; a root that isn't an object.
- **Storage:** first run with nothing saved; a value saved by an older version or by native; a corrupt store; concurrent checks writing at the same time.
- **Network (default loaders):** non-2xx status; redirect; empty body; timeout, with its unit checked end to end from the public parameter to the platform API; headers and basic auth together; non-HTTP URL; cancellation during a slow response.
- **Coroutines:**
  - A `suspend` function must not do blocking I/O on the caller's thread. Use `withContext(Dispatchers.IO)` on Android and JVM, so a call from the main thread doesn't throw `NetworkOnMainThreadException` or freeze the UI. The default loaders break this today (see "Known gaps").
  - Cancellation must stop the work. A blocking `HttpURLConnection` read ignores interrupts, so it has to be closed.
  - Never swallow `CancellationException`. That includes `catch (e: Exception)`, `catch (e: Throwable)`, `runCatching` around suspend calls, and `catch (e: IllegalStateException)`. Report a cancellation as cancellation, not as `IoException`.
  - Don't hard-code `Dispatchers.Main`. It isn't available in JVM tests or every desktop setup.
  - Don't use `GlobalScope`, or a scope the library starts but never cancels.
- **Errors.** These are the exception types each platform currently throws:
  - All platforms: when no entry satisfies its requirements, the check throws `RequirementsNotSatisfiedException`, unwrapped, from both `checkForUpdates` and `checkForUpdatesFromUrl`. On iOS, `checkForUpdatesMappingErrors` must keep rethrowing it before its `IllegalStateException` catch.
  - Android and iOS: network failures throw `IoException`.
  - JVM: network failures throw a raw `java.io.IOException`. `JvmDefaultLoader` doesn't wrap it, and `JvmPrinceOfVersionsTest` expects it for an HTTP 404.
  - iOS: other failures are wrapped in `ConfigurationException`, which exists only in `iosMain`.
  - Android and JVM: config errors throw `IllegalArgumentException`, `IllegalStateException` or a raw `JSONException` from the parser. There is no `ConfigurationException` on these platforms.

  Don't ask an Android or JVM PR to throw `ConfigurationException`. Do flag a new failure path that lets a raw `NumberFormatException` or `ClassCastException` escape, lets a raw `JSONException` escape from somewhere other than the parsers, or lets a raw `java.io.IOException` escape on Android.
- **Android:** keep only the application `Context`, never an Activity. No main-thread disk or network I/O. Read `longVersionCode` correctly on API levels below and above 28.
- **Kotlin:** no `!!` in library code; no `lateinit` that can be read before it's set; `toInt()` on unbounded input; platform `Map`/`NSDictionary` values cast without a type check.

## 4. Library and API hygiene

- **Breaking changes.** These break callers:
  - removing or renaming a public declaration;
  - changing a parameter list or return type;
  - adding a parameter to a public function, even with a default (binary break; add an overload instead);
  - adding a property to a public `data class` (changes `copy` and `componentN`);
  - adding an enum entry or a subtype that callers match on exhaustively;
  - narrowing nullability;
  - changing a default value that changes behaviour.

  Each needs the PR's "breaking change" box ticked and a deprecation path where practical: `@Deprecated` with a message and `ReplaceWith` at `WARNING`, then `ERROR`, then `HIDDEN` or removal, over several releases. Not marking it as breaking is **Blocking**.
- **Public surface.** Prefer `internal`. Every new public type is a long-term commitment and has to work in Kotlin, Swift, Objective-C and Java. Public KDoc must match what the code does, including threading and the exceptions it throws.
- **expect/actual.** Keep `expect` declarations small, with the same semantics in every `actual`. An `actual` that silently does nothing, or behaves differently on one platform, must be documented.
- **Dependencies.** A new runtime dependency, or a bump of one, reaches every app.
  - Use `implementation`, not `api`, unless its types are in the public API.
  - Check the minimums it forces on apps: compileSdk and AGP from the AAR metadata, minSdk, iOS deployment target, and the JVM bytecode level (the JVM artifact must stay Java 17 compatible).
  - Versions come from `gradle/libs.versions.toml`.
  - If it uses reflection, it may need consumer R8 rules (`consumerProguardFiles`). Those rules must keep only specific classes. No package-wide `-keep` and no global options such as `-dontobfuscate`.
- **Versions and release.** A version bump PR must update `prince-of-versions` in `libs.versions.toml` and the `README.md` install snippets. It must not change the URL and checksum in `Package.swift`: the Release iOS workflow writes them on a `release/v<version>` branch (see `docs/RELEASING.md`). Flag hand edits to them outside such a release branch. The minimum iOS version in `README.md` and the platforms in `Package.swift` must agree.
- **Samples and docs.** If API used in `README.md`, `docs/IOS_MIGRATION_GUIDE.md`, `docs/ANDROID_MIGRATION_NOTES.md` or a sample changes, those must change too. Code snippets in docs must compile against this PR's API, not an older one.

## 5. Tests

- Changed logic needs a test that fails without the change. Look for the assertion that would catch a regression, not just that a test file was touched.
- Reuse the fakes in `commonTest/.../mocks`. Android host tests need the real `org.json` dependency to parse JSON.
- Storage, version parsing and error mapping have historically had little coverage. A PR that changes them without tests is **Should fix**.
- Tests must be deterministic: no real network (use `MockWebServer` or a fake `Loader`), no sleeps, no shared on-disk state between tests, and no reopening a DataStore file before the previous instance's scope has finished.
- A behaviour that must match native deserves a test that names the native behaviour it pins.

## Known gaps (don't flag unless the PR makes them worse)

- No App Store version check and no macOS target. Native iOS has both.
- No ABI or binary-compatibility check in CI. Review public API changes by hand, using section 4. If a PR adds one (KGP `abiValidation` or binary-compatibility-validator), review the committed API dump line by line. A dump regenerated only to make CI pass hides breaking changes.
- Large parts of the Android and JVM code are parallel copies. Keep them in sync, but don't ask for the full merge in an unrelated PR.
- detekt doesn't lint tests or samples.
- Android and JVM have no shared config-error type (see "Errors" in section 3).
- The JVM default loader throws a raw `java.io.IOException` for network failures, not `IoException` like Android and iOS. README.md's "Network errors are thrown as `IoException` across all platforms" is wrong for JVM. Don't flag it in an unrelated PR. A PR that wraps it changes the JVM exception contract and must update `JvmPrinceOfVersionsTest`.
- `AndroidDefaultLoader` and `JvmDefaultLoader` run `HttpURLConnection` on the caller's thread, with no `withContext`, so an Android call from the main thread throws `NetworkOnMainThreadException`. PR #70 fixes this. Until it merges, don't flag it in an unrelated PR, but do flag new blocking I/O.
- `meta` values that are JSON `null` differ by platform. Android keeps them as `null` entries (`AndroidConfigurationParser.jsonObjectToMap`). JVM and iOS drop them. Don't flag it in an unrelated PR. A PR that changes one parser's handling should align all three.

### Current divergences from native

`main` currently breaks these "Must match native" rules. Don't report them as findings in an unrelated PR. Do flag a PR that copies one of them into new code, or that changes the code without fixing it. A PR that fixes one should remove it from this list.

- iOS selects the root key by whether it is present and not `NSNull`, not by whether it decodes (`IosConfigurationParser.parseRoot`, `hasNonNull`). A value of the wrong type counts as present, so `{"ios2": "x", "ios": [...]}` fails instead of using `ios`. Native iOS ignores a key that doesn't decode.
- iOS saved notification state isn't migrated from native. `IosStorage` reads only `last_notified_version`, not the native per-version keys.
- iOS: `checkForUpdatesFromUrl` takes `networkTimeout: Duration`, which Swift sees as a bit-encoded `Int64` (see "What Swift and Objective-C see"). `docs/IOS_MIGRATION_GUIDE.md` and the iOS sample (`iosApp/iosApp/Constants.swift`) pass milliseconds, so their timeouts are wrong too. PR #68 fixes this by taking seconds.
