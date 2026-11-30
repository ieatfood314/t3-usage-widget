import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing: ~/.config/t3usage/keystore.properties (storeFile/storePassword/keyAlias/keyPassword).
val keystoreProps = Properties().apply {
    val file = file(System.getProperty("user.home") + "/.config/t3usage/keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

// Optional baked-in usage.json URL from local.properties (gitignored): defaultUrl=https://...
// Without it the widget asks you to enter the URL in the app.
val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "ca.heeney.t3usage"
    compileSdk = 35

    defaultConfig {
        applicationId = "ca.heeney.t3usage"
        minSdk = 31
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
        resValue("string", "default_url", localProps.getProperty("defaultUrl", ""))
    }

    signingConfigs {
        create("release") {
            if (keystoreProps.isNotEmpty()) {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    sourceSets["main"].kotlin.srcDir("src/main/kotlin")
    sourceSets["test"].kotlin.srcDir("src/test/kotlin")
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
