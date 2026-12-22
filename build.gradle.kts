plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.protobuf) apply false
    alias(libs.plugins.room) apply false
    id("openhikes.release")
    id("openhikes.release.journey")
}

// build-logic is an included build, so `./gradlew test` would skip its tests (version numbers and
// upload signing) without this.
tasks.register("test") {
    group = "verification"
    description = "Runs build-logic's unit tests."
    dependsOn(gradle.includedBuild("build-logic").task(":convention:test"))
}
