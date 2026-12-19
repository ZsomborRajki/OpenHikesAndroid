pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "OpenHikesAndroid"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(":app")
include(":core:model")
include(":core:common")
include(":core:designsystem")
include(":core:ui")
include(":core:datastore")
include(":core:database")
include(":core:network")
include(":core:data")
include(":core:location")
include(":core:map")
include(":core:wearable")
include(":core:testing")
include(":core:testing-android")
include(":feature:community")
include(":feature:hikes")
include(":feature:map")
include(":feature:offlinemaps")
include(":feature:photos")
include(":feature:places")
include(":feature:recording")
include(":feature:routeedit")
include(":feature:settings")
include(":feature:trailmaker")
include(":feature:walks")
include(":feature:weather")
include(":wear")
include(":releasetest")

// `openhikes.lint` checks that ktlint and detekt read every screenshot-test Kotlin file of its module
// (`verifyScreenshotTestLintCoverage`). A module without it has neither tool, and nothing else would
// notice, so its build stops here instead.
@Suppress("UnstableApiUsage")
gradle.lifecycle.afterProject {
    val screenshotTests = file("src/screenshotTest")
    if (screenshotTests.isDirectory && !pluginManager.hasPlugin("openhikes.lint")) {
        val unread = screenshotTests.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(projectDir).invariantSeparatorsPath }
            .sorted()
            .toList()
        if (unread.isNotEmpty()) {
            throw GradleException(
                "$path does not apply openhikes.lint, so neither ktlint nor detekt reads its " +
                    "screenshot tests:\n" + unread.joinToString("\n") { "    $it" },
            )
        }
    }
}
