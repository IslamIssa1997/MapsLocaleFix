# MapsLocaleFix

LSPosed module for Android that fixes a bug in AOSP's
`PackageConfigPersister.updateFromImpl` where per-app locale and grammatical
gender are not persisted to disk when a per-app night mode is also set.

The visible symptom is that Google Maps (and YouTube, and anything else that
sets its own light/dark theme through `setApplicationNightMode`) resets its
app language on every reboot. Their saved config file ends up as:

```xml
<config package_name="com.google.android.apps.maps" night_mode="16" />
```

with no `locale_list` attribute, even though the locale was just set via
`cmd locale set-app-locales`.

## What the fix does

Hooks `com.android.server.wm.PackageConfigPersister.updateFromImpl` inside
`system_server`. After the original method runs, inside the same `mLock`, it
mirrors `mLocales` (and `mGrammaticalGender` when the field exists) from the
record in `mModified` into the record in `mPendingWrite`, so the file the
persister thread writes includes them.

It only acts when a write was already queued by the original method and makes
no change if there is nothing pending.

## Build

APKs are built by GitHub Actions on every push. For a local build:

```sh
./gradlew :app:assembleRelease
```

Output: `app/build/outputs/apk/release/app-release.apk`.

Requirements: JDK 21, Android SDK with platform 37 and build-tools 37.0.0.

## Install

1. Install LSPosed and the module APK.
2. Enable the module in LSPosed Manager. Scope is set statically to `android`
   (system_server) — no need to pick it manually.
3. Reboot.

## Verify

```sh
su
cmd locale set-app-locales com.google.android.apps.maps --user 0 --locales ar
sleep 3
abx2xml /data/system_ce/0/package_configs/com.google.android.apps.maps_config.xml -
```

The file should now show `locale_list="ar"` next to `night_mode="..."`. The
setting survives reboots.

Log tag: `MapsLocaleFix`.

## API

Uses [libxposed](https://github.com/libxposed/api) API `102.0.0`.
