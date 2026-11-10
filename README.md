# Hydrangea

Gesture overlay for Android. PoC stage: a hollow Material You ring on a dimmed
full-screen overlay. Touch it to grow and drag it; tapping outside dismisses.

## Build (Termux, on device)

    sdkmanager "platforms;android-37"
    # ~/.gradle/gradle.properties
    android.aapt2FromMavenOverride=/data/data/com.termux/files/usr/bin/aapt2

    ./gradlew assembleDebug

## Install

    adb install -r app/build/outputs/apk/debug/app-debug.apk

Grant "Display over other apps", then use the app's Show ring button.

## Known platform limits

- No blur of the app underneath. Overlay windows cannot sample other windows'
  pixels; `FLAG_BLUR_BEHIND` was removed in Android 12. The backdrop is a scrim.
- Outside taps dismiss and are consumed. Passing them through needs an
  accessibility service.
