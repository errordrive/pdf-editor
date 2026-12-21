plugins {
    id("com.android.application")
}

android {
    namespace = "com.nayem.pdfeditor"
    compileSdk = 34
    ndkVersion = "26.3.11579264"

    defaultConfig {
        applicationId = "com.nayem.pdfeditor"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "2.0.0"

        // Native stack: Rust core (static lib, built by CI with cargo)
        // linked into the C++ JNI/color library via CMake.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++17")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { viewBinding = false }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

// No external Java dependencies: Java is only the shell.
// PDF engine = Rust (rust/fontpdf-core), JNI + color analysis = C++.
dependencies {
}
