package app.openhikes.buildlogic

import androidx.room.gradle.RoomExtension
import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies

/**
 * Room with exported schemas: every database version the build compiles is written to the module's
 * checked-in `schemas/` directory, and the same files are the unit tests' assets, so
 * `MigrationTestHelper` can build a database at any version a hiker's phone may still hold.
 */
class AndroidRoomConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("androidx.room")
            pluginManager.apply("com.google.devtools.ksp")

            val schemaDirectory = layout.projectDirectory.dir("schemas").asFile
            extensions.configure<RoomExtension> {
                schemaDirectory(schemaDirectory.path)
            }
            extensions.configure<LibraryExtension> {
                sourceSets.getByName("test").assets.directories.add(schemaDirectory.path)
            }

            dependencies {
                add("implementation", libs.findLibrary("androidx-room-runtime").get())
                add("implementation", libs.findLibrary("androidx-room-ktx").get())
                add("ksp", libs.findLibrary("androidx-room-compiler").get())
                add("testImplementation", libs.findLibrary("androidx-room-testing").get())
            }
        }
    }
}
