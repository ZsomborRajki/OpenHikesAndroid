plugins {
    id("openhikes.android.library")
    id("openhikes.hilt")
    id("openhikes.lint")
}

android {
    namespace = "app.openhikes.core.wearable"
}

dependencies {
    api(projects.core.common)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.play.services.basement)
    implementation(libs.play.services.wearable)
}
