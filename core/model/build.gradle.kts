plugins {
    id("openhikes.jvm.library")
    id("openhikes.lint")
    alias(libs.plugins.kotlin.serialization)
}

// LegalLinksTest holds every locale the app declares to its pages, so a locale added there runs it
// again rather than passing from the build cache.
tasks.withType<Test>().configureEach {
    inputs.file(rootProject.file("app/src/main/res/xml/locales_config.xml"))
        .withPropertyName("localesConfig")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

dependencies {
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit4)
    testImplementation(libs.truth)
}
