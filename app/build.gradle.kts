plugins {
    id("com.android.application")
}

// ABIs to build native code for. Releases ship arm64 only; pass e.g.
// -PtargetAbis=x86_64 (comma-separated) to run on an x86_64 emulator.
val targetAbis = (project.findProperty("targetAbis") as String? ?: "arm64-v8a")
    .split(",").map { it.trim() }.filter { it.isNotEmpty() }

android {
    namespace = "com.ionecho.privatevoicekeyboard"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ionecho.privatevoicekeyboard"
        minSdk = 26
        targetSdk = 36
        versionCode = 53
        versionName = "0.0.53"
        ndk {
            abiFilters += targetAbis
        }
    }

    signingConfigs {
        create("release") {
            val ksFile = rootProject.file("release.keystore")
            if (ksFile.exists()) {
                storeFile = ksFile
                storePassword = System.getenv("STORE_PASS") ?: "password"
                keyAlias = System.getenv("KEY_ALIAS") ?: "release"
                keyPassword = System.getenv("KEY_PASS") ?: "password"
            }
        }
    }

    buildTypes {
        release {
            // R8 drops the unused parts of Material/AppCompat. Native code
            // calls back into Java by name; proguard-rules.pro keeps those.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    // Source sets - the Rust-built .so files land in jniLibs via cargo-ndk
    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false          // extractNativeLibs=false (16KB safe)
            // Already stripped of debug info by cargoNdkBuild; AGP's stripping
            // would also remove the function names native crash traces show.
            keepDebugSymbols += "**/*.so"
        }
    }
}

dependencies {
    // Material Components (Material 3 / Material You). Pulls in AppCompat.
    implementation("com.google.android.material:material:1.12.0")

    testImplementation("junit:junit:4.13.2")

    // Material/AppCompat transitively pull the legacy kotlin-stdlib-jdk7/jdk8:1.6.21
    // (via kotlinx-coroutines-android), whose classes were folded into
    // kotlin-stdlib in Kotlin 1.8 - causing duplicate-class build failures.
    // Align them with the resolved kotlin-stdlib (1.8.22), where they are empty
    // stubs. See https://kotlinlang.org/docs/whatsnew18.html#kotlin-stdlib
    constraints {
        implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk7:1.8.22")
        implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8:1.8.22")
    }
}

// ---------------------------------------------------------------------------
// Rust / cargo-ndk build task
// ---------------------------------------------------------------------------

val cargoNdkBuild by tasks.registering(Exec::class) {
    description = "Build Rust native code via cargo-ndk"
    group = "build"

    workingDir = rootProject.projectDir   // Cargo.toml lives at project root

    // Detect NDK path from local.properties or env
    val ndkDir = project.findProperty("ndk.dir")?.toString()
        ?: System.getenv("ANDROID_NDK_HOME")
        ?: System.getenv("ANDROID_NDK")
        ?: android.ndkDirectory.absolutePath

    environment("ANDROID_NDK_HOME", ndkDir)
    // transcribe-cpp-sys builds its C++ core through CMake, whose Android
    // platform detection needs one of these (ANDROID_NDK_HOME is not enough).
    environment("ANDROID_NDK_ROOT", ndkDir)
    environment("ANDROID_NDK", ndkDir)
    // ggml cannot autodetect the CPU when cross-compiling and falls back to
    // baseline armv8-a, losing the dotprod/fp16 kernels its quantized matmuls
    // rely on (several times slower). armv8.2-a+dotprod+fp16 is supported by
    // arm64 phones from ~2018 on; the engine refuses older CPUs with a clear
    // error at load (see check_cpu_features in src/engine.rs) instead of
    // crashing mid-inference.
    environment("TRANSCRIBE_CMAKE_ARGS", "-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16")

    val jniLibsDir = project.file("src/main/jniLibs")

    commandLine(
        listOf("cargo", "ndk") +
            targetAbis.flatMap { listOf("-t", it) } +
            listOf("-o", jniLibsDir.absolutePath, "build", "--release")
    )

    // Copy libc++_shared.so from NDK (needed because Rust links against it
    // dynamically), then drop the debug info from both libraries: the NDK's
    // libc++ alone carries 7.5 MB of it. The symbol tables stay, so native crash
    // traces keep their function names. Stripped here with the NDK's own tool,
    // not by AGP, whose stripping quietly does nothing when it doesn't find the
    // NDK it expects; builds must come out the same everywhere (F-Droid).
    doLast {
        val ndkPath = environment["ANDROID_NDK_HOME"] as String
        val triples = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")
        val llvmStrip = file("$ndkPath/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip")
        if (!llvmStrip.exists()) {
            throw GradleException("llvm-strip not found in NDK at: ${llvmStrip.absolutePath}")
        }
        targetAbis.forEach { abi ->
            val triple = triples[abi] ?: throw GradleException("Unsupported ABI: $abi")
            val libcpp = file("$ndkPath/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/$triple/libc++_shared.so")
            if (!libcpp.exists()) {
                throw GradleException("libc++_shared.so not found in NDK at: ${libcpp.absolutePath}")
            }
            val destDir = File(jniLibsDir, abi)
            destDir.mkdirs()
            libcpp.copyTo(File(destDir, "libc++_shared.so"), overwrite = true)
            println("Copied libc++_shared.so ($abi) from NDK")

            destDir.listFiles { f -> f.name.endsWith(".so") }!!.forEach { lib ->
                val exitCode = ProcessBuilder(llvmStrip.absolutePath, "--strip-debug", lib.absolutePath)
                    .inheritIO()
                    .start()
                    .waitFor()
                if (exitCode != 0) {
                    throw GradleException("llvm-strip failed on ${lib.name} (exit code $exitCode)")
                }
            }
        }
    }

    outputs.dir(jniLibsDir)
    // No input tracking - always run and let cargo's own incremental build
    // decide what to recompile (a no-op cargo invocation is fast). Without
    // this, Gradle sees unchanged outputs and skips Rust rebuilds entirely.
    outputs.upToDateWhen { false }
}

// Wire the cargo-ndk build into the Android build lifecycle
tasks.named("preBuild") {
    dependsOn(cargoNdkBuild)
}
