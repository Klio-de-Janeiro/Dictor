plugins {
    id("com.android.application")
}

android {
    namespace = "dev.klio.dictor"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.klio.dictor"
        minSdk = 29
        targetSdk = 35
        versionCode = 5
        versionName = "1.4"
    }

    sourceSets.getByName("main").assets.directories.add("../../models")
    sourceSets.getByName("main").jniLibs.directories.add("../../build/android-tinyasr/jniLibs")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.27.0")
    testImplementation("junit:junit:4.13.2")
}
