# Android Migration Notes: Native to KMP

Notes for apps moving from the native [Android Prince of Versions](https://github.com/infinum/android-prince-of-versions) library (4.x) to this Kotlin Multiplatform version.

## Last notified version

The version that the user was last notified about is imported from the native library automatically. You do not need to write any code for it.

- The native library kept it in the SharedPreferences file `co.infinum.princeofversions.PREF_FILE`. The KMP library reads it from there the first time it reads its own storage in an app process, as long as that storage has no saved version yet. In practice that is the first update check after the migration. Once a version has been imported or saved, the native file is not read again. Until then, it is checked again on the first update check after each app restart.
- It is imported only if the KMP storage (DataStore) has no saved version yet. If DataStore already has a value, that value is kept.
- The native file is not changed or deleted. The KMP library only writes to DataStore, so anything the native library writes to its file after the import is ignored.
- If the native value cannot be read or is not a valid number, it is skipped and the app starts with no saved version.
- If the KMP storage file becomes corrupt, it is reset to empty. The native value is then imported again, so the restored version can be older than the one that was lost.

## Not covered

- Apps that used a custom storage in 4.x (`withStorage`), because their version is not in the native SharedPreferences file. For these apps the last notified version is not imported, so the first update check after the migration behaves as if nothing was notified before.
