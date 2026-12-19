plugins {
    id("openhikes.jvm.library")
    id("openhikes.lint")
    id("openhikes.recomposition.trace")
}

dependencies {
    api(projects.core.common)
    api(projects.core.model)
    implementation(libs.kotlinx.serialization.json)
    api(libs.junit4)
    api(libs.truth)
    api(libs.turbine)
    api(libs.kotlinx.coroutines.test)
}
