plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.camera"
    compileSdk = 34
    ndkVersion = "26.1.10909125"

    defaultConfig {
        applicationId = "com.example.camera"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDir(layout.buildDirectory.dir("generated/jniLibs"))
        }
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
}

val rustTarget = "aarch64-linux-android"
val cargoRoot = rootProject.layout.projectDirectory.asFile
val rustOutputDirectory = layout.buildDirectory.dir("generated/jniLibs/arm64-v8a")
val rustLibrary = rustOutputDirectory.map { it.file("libcamera_sdk.so") }

tasks.register<Exec>("buildRustLibrary") {
    inputs.file(cargoRoot.resolve("Cargo.toml"))
    inputs.dir(cargoRoot.resolve("src"))
    outputs.file(rustLibrary)

    doFirst {
        val hostTag = when {
            System.getProperty("os.name").lowercase().contains("mac") -> "darwin-x86_64"
            System.getProperty("os.name").lowercase().contains("windows") -> "windows-x86_64"
            else -> "linux-x86_64"
        }
        val linkerName = if (hostTag.startsWith("windows")) {
            "aarch64-linux-android24-clang.cmd"
        } else {
            "aarch64-linux-android24-clang"
        }
        val linker = android.ndkDirectory.resolve(
            "toolchains/llvm/prebuilt/$hostTag/bin/$linkerName"
        )
        if (!linker.isFile) {
            throw GradleException("Android NDK linker not found: $linker")
        }
        environment("CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER", linker.absolutePath)
    }

    commandLine(
        "cargo",
        "build",
        "--manifest-path",
        cargoRoot.resolve("Cargo.toml").absolutePath,
        "--target",
        rustTarget,
        "--release"
    )

    doLast {
        val builtLibrary = cargoRoot.resolve("target/$rustTarget/release/libcamera_sdk.so")
        if (!builtLibrary.isFile) {
            throw GradleException("Rust build did not produce $builtLibrary")
        }
        val output = rustLibrary.get().asFile
        output.parentFile.mkdirs()
        builtLibrary.copyTo(output, overwrite = true)
    }
}

tasks.named("preBuild").configure {
    dependsOn("buildRustLibrary")
}
