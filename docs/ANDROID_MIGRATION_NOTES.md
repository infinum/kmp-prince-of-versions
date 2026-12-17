# Android Migration Notes: Native to KMP

Notes for apps moving from the native [Android Prince of Versions](https://github.com/infinum/android-prince-of-versions) library (4.x) to this Kotlin Multiplatform version.

## Last notified version

The version that the user was last notified about is imported from the native library automatically. You do not need to write any code for it.

- The native library kept it in the SharedPreferences file `co.infinum.princeofversions.PREF_FILE`. The KMP library reads that file the first time it opens its own storage (DataStore) in an app process, as long as DataStore has no saved version yet. It opens its storage only in an update check that finds an update, so a check that fails or finds no update does not import anything. If that update is optional, the imported version is what the library compares against, so with the `ONCE` notification type a version the user was already notified about is not reported again. With `ALWAYS`, an optional update is reported on every check whatever is saved, and the library then saves the update version over the imported one, as it does whenever it reports an update. If it is mandatory, the version is saved over the imported one. Once a version has been imported or saved, the native file is not read again. Until then it is read again on the first such check after each app restart.
- It is imported only if the KMP storage (DataStore) has no saved version yet. If DataStore already has a value, that value is kept.
- The native file is not changed or deleted. The KMP library only writes to DataStore, so anything the native library writes to its file after the import is ignored.
- If the native value cannot be read or is not a valid number, it is skipped and the app starts with no saved version.
- If the KMP storage file becomes corrupt, it is reset to empty. The native value is then imported again, so the restored version can be older than the one that was lost.

## Not covered

- Apps that pass their own `Storage` to the KMP library (`withStorage`). The import is part of the default storage (`AndroidStorage`), so a custom `Storage` gets no import and has to bring the old version over itself.
- Apps that used a custom storage in 4.x (`withStorage`), because their version is not in the native SharedPreferences file. For these apps the last notified version is not imported, so the first update check after the migration behaves as if nothing was notified before.
