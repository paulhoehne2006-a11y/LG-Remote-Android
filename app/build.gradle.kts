plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val robolectricRuntime: Configuration by configurations.creating { isTransitive = false }
val robolectricJarDir = layout.buildDirectory.dir("robolectric-jars")
val robolectricJars = tasks.register<Sync>("robolectricJars") {
    from(robolectricRuntime)
    into(robolectricJarDir)
}

android {
    namespace = "com.modernlghub.remote"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.modernlghub.remote"
        minSdk = 29
        targetSdk = 35
        versionCode = 16
        versionName = "2.10.0"
    }

    // Stable release key for in-app updates: CI writes it from the repository secrets
    // RELEASE_KEYSTORE_B64 / RELEASE_KEYSTORE_PASSWORD (see .github/workflows/build-apk.yml).
    // Without them (local builds, forks) the release falls back to the debug key as before.
    val releaseKeystore = System.getenv("RELEASE_KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.isFile }
    val releaseKeystorePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD").orEmpty()
    signingConfigs {
        if (releaseKeystore != null && releaseKeystorePassword.isNotEmpty()) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = releaseKeystorePassword
                keyAlias = System.getenv("RELEASE_KEY_ALIAS") ?: "lgremote"
                keyPassword = releaseKeystorePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Sideload build: the stable release key when CI provides it, otherwise the debug key.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric renders the Compose screens on the JVM (see ui/ScreenshotTest).
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            // `./gradlew testDebugUnitTest -Pscreenshots` writes PNGs to docs/screenshots;
            // without the flag the same tests only compose and lay out every screen.
            test.systemProperty("roborazzi.test.record", project.hasProperty("screenshots").toString())
            test.systemProperty("screenshots.dir", rootProject.file("docs/screenshots").absolutePath)
            test.inputs.property("screenshots", project.hasProperty("screenshots"))
            test.maxHeapSize = "2g"
            // Robolectric's own downloader does not get through every proxy; Gradle fetches the
            // Android framework jar instead and Robolectric runs offline against it.
            test.dependsOn(robolectricJars)
            test.systemProperty("robolectric.offline", "true")
            test.systemProperty("robolectric.dependency.dir", robolectricJarDir.get().asFile.absolutePath)
        }
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.coil.compose)

    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    robolectricRuntime(libs.robolectric.android.all)
}
