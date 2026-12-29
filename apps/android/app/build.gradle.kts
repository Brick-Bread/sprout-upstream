plugins {
    id("com.android.application")
}

android {
    namespace = "me.zephrynis.sprout"
    compileSdk = 36

    defaultConfig {
        // Someone's own build can be installed next to the official one with its own -PapplicationId.
        applicationId = providers.gradleProperty("applicationId").getOrElse("me.zephrynis.sprout")
        minSdk = 26
        targetSdk = 36
        // Whoever publishes the app counts these up, for example with -PversionCode=12 -PversionName=0.3.0.
        versionCode = providers.gradleProperty("versionCode").map(String::toInt).getOrElse(1)
        versionName = providers.gradleProperty("versionName").getOrElse("0.1.0")
        // Where the app looks for newer versions of itself. Without -PupdateUrl it never does.
        buildConfigField("String", "UPDATE_URL", "\"${providers.gradleProperty("updateUrl").getOrElse("")}\"")
    }

    buildFeatures.buildConfig = true

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions.unitTests.isIncludeAndroidResources = true

    lint {
        warningsAsErrors = true
        // These come up when something new is published, not when something here changes.
        disable += listOf("GradleDependency", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

// The app itself uses nothing but Android.
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
