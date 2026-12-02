plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    // The streaming player is a coroutine state machine, and lives here so it
    // can be tested on a plain JVM without a phone or a Spotify account.
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
}
