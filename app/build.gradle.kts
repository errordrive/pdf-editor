plugins {
    id("com.android.application")
}

android {
    namespace = "com.nayem.pdfeditor"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.nayem.pdfeditor"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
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

    // PdfBox-Android ships duplicate META-INF notices; keep the build clean.
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt"
            )
        }
    }
}

dependencies {
    // Only external dependency: PdfBox-Android (Apache PDFBox 2.0.27 port).
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
}
