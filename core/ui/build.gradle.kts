plugins {
    id("openhikes.android.library.compose")
    id("openhikes.lint")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.openhikes.core.ui"
}

// AppLanguageTest and LocaleUnitsTest read the locales the app declares, so a locale added there
// runs them again rather than passing from the build cache.
tasks.withType<Test>().configureEach {
    inputs.file(rootProject.file("app/src/main/res/xml/locales_config.xml"))
        .withPropertyName("localesConfig")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

dependencies {
    api(projects.core.designsystem)
    api(projects.core.model)
    api(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit4)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.espresso.core)
    testImplementation(libs.androidx.compose.ui.test.junit4)
}
