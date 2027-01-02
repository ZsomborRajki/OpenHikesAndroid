package app.openhikes.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies

/**
 * Wear OS companion application: the same SDK floor and Kotlin settings as the phone, with Compose
 * for Wear OS Material 3 instead of the phone's Material 3 Expressive stack.
 *
 * Deliberately configures no Gradle Managed Devices, so `allDevicesDebugAndroidTest` and the
 * phone/tablet device runs never boot a watch image.
 */
class WearApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.application")
            configureComposeCompiler()

            extensions.configure<ApplicationExtension> {
                configureKotlinAndroid(this)
                defaultConfig.targetSdk = libs.findVersion("targetSdk").get().requiredVersion.toInt()
                buildFeatures.compose = true
                configureShippedLocaleFilters(this)
                configureReleaseVersion(this, FormFactor.WATCH)
                configureUploadSigning(this)
            }
            buildDeviceTestsOnlyWhereThereAreAny()
            configureGooglePlayRecordTests()

            val bom = libs.findLibrary("androidx-compose-bom").get()
            dependencies {
                add("implementation", platform(bom))
                add("testImplementation", platform(bom))
                add("androidTestImplementation", platform(bom))
                add("implementation", libs.findLibrary("androidx-compose-ui").get())
                add("implementation", libs.findLibrary("androidx-compose-ui-tooling-preview").get())
                add("implementation", libs.findLibrary("androidx-wear-compose-foundation").get())
                add("implementation", libs.findLibrary("androidx-wear-compose-material3").get())
                add("implementation", libs.findLibrary("androidx-wear-tooling-preview").get())
                add("debugImplementation", libs.findLibrary("androidx-compose-ui-tooling").get())
                add("debugImplementation", libs.findLibrary("androidx-compose-ui-test-manifest").get())
            }
        }
    }
}
