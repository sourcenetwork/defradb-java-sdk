plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.defraapp"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.defraapp"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    // Local DefraDB Android library. A file dependency does NOT pull in
    // transitive deps - add any the .aar needs here explicitly.
    implementation(files("libs/defradb-release.aar"))
}
