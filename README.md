# 3D_camera_for_android

## 3D scan

The app uses ARCore's automatic depth mode to capture textured depth frames while
the user moves around an object. It combines the captured frames into a textured
GLB mesh and saves it in the app's Downloads folder; the file can be shared from
the app. Scanning requires a phone supported by ARCore Depth.

## Build a debug APK

Install JDK 17, Android SDK platform 34, Android build-tools 34.0.0, and the
Android SDK command-line tools. Then run:

```sh
./gradlew assembleDebug
```

The APK is created at `app/build/outputs/apk/debug/app-debug.apk`.
