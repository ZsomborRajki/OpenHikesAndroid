plugins {
    id("openhikes.android.feature")
    id("openhikes.android.screenshot")
}

android {
    namespace = "app.openhikes.feature.weather"
}

dependencies {
    implementation(projects.core.common)
    implementation(projects.core.data)
}
