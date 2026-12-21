plugins {
    id("com.android.application")
}

// `./gradlew :app:installDebug -Pdemo` builds a separate demo app (com.meshcore.voice.demo) that uses a
// simulated radio and fake Gmail, so the screens can be run and photographed without touching real data.
val demo = providers.gradleProperty("demo").isPresent

android {
    namespace = "com.meshcore.voice"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.meshcore.voice"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("boolean", "DEMO", demo.toString())
    }

    buildTypes {
        debug {
            if (demo) applicationIdSuffix = ".demo"
        }
        release {
            // Personal-use build: signed with the debug key so it matches the SHA-1 registered
            // with the Google OAuth client. A different key needs its own OAuth client.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation("com.github.mik3y:usb-serial-for-android:3.8.1")
    implementation("com.google.android.gms:play-services-auth:21.4.0")
    implementation("com.google.android.material:material:1.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
