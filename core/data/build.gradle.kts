plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.google.devtools.ksp)
}

android {
    namespace = "ru.nios.mess.core.data"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 28
    }

    testOptions.unitTests.isIncludeAndroidResources = true

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core:network"))
    api(project(":core:crypto-rust"))
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.18.1")
}

// Robolectric fetches its instrumented Android SDK outside Gradle's repository resolver.
val testSdkRepository = if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
    "https://maven-central.storage-download.googleapis.com/maven2"
} else {
    "https://repo.maven.apache.org/maven2"
}
tasks.withType<Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", testSdkRepository)
}
