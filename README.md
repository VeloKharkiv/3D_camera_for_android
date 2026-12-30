# 3D_camera_for_android

## Build a debug APK

Install JDK 17, Android SDK platform 34, Android build-tools 34.0.0, Android NDK
26.1.10909125, and the Rust `aarch64-linux-android` target. Then run:

```sh
./gradlew assembleDebug
```

The APK is created at `app/build/outputs/apk/debug/app-debug.apk`. The current
native library and APK target `arm64-v8a`.
