package app.openhikes.buildlogic

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.HasTestSuites
import com.android.build.api.variant.TestSuiteSourceSet
import dev.detekt.gradle.Detekt
import dev.detekt.gradle.extensions.DetektExtension
import dev.detekt.gradle.extensions.FailOnSeverity
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jlleitschuh.gradle.ktlint.KtlintExtension

class LintConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            with(pluginManager) {
                apply("org.jlleitschuh.gradle.ktlint")
                apply("dev.detekt")
            }

            extensions.configure<KtlintExtension> {
                ignoreFailures.set(false)
                filter {
                    exclude { element ->
                        val normalized = element.file.path.replace('\\', '/')
                        normalized.contains("/build/")
                    }
                }
            }

            extensions.configure<DetektExtension> {
                buildUponDefaultConfig.set(true)
                parallel.set(true)
                failOnSeverity.set(FailOnSeverity.Warning)
                config.setFrom(rootProject.files("config/detekt/detekt.yml"))
            }

            tasks.withType<Detekt>().configureEach {
                exclude("**/build/**")
            }

            val detektAll = tasks.register("detektAll") {
                group = "verification"
                description = "Runs type-resolved Detekt analysis across main and test sources."
            }

            pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
                detektAll.configure {
                    dependsOn("detektMain", "detektTest")
                }
            }

            pluginManager.withPlugin("com.android.base") {
                extensions.configure<KtlintExtension> {
                    android.set(true)
                }

                detektAll.configure {
                    dependsOn(
                        tasks.matching { task ->
                            task.name == "detektDebug" ||
                                task.name == "detektDebugUnitTest" ||
                                task.name == "detektDebugAndroidTest"
                        },
                    )
                }

                // A test-only module builds just the release-like variant it drives, no debug one.
                pluginManager.withPlugin("com.android.test") {
                    detektAll.configure {
                        dependsOn(tasks.matching { task -> task.name == "detektBenchmarkRelease" })
                    }
                }

                tasks.withType<Detekt>().configureEach {
                    if (name in TYPE_RESOLVED_DETEKT_TASKS) {
                        val suffix = name.removePrefix("detekt")
                        val kotlinCompile = tasks.withType<KotlinJvmCompile>().matching {
                            it.name == "compile${suffix}Kotlin"
                        }
                        val javaCompile = tasks.withType<JavaCompile>().matching {
                            it.name == "compile${suffix}JavaWithJavac"
                        }
                        classpath.from(
                            kotlinCompile.map { it.destinationDirectory },
                            kotlinCompile.map { it.libraries },
                            javaCompile.map { it.destinationDirectory },
                        )
                        if (suffix == "DebugUnitTest" || suffix == "DebugAndroidTest") {
                            val debugKotlinCompile = tasks.withType<KotlinJvmCompile>().matching {
                                it.name == "compileDebugKotlin"
                            }
                            val debugJavaCompile = tasks.withType<JavaCompile>().matching {
                                it.name == "compileDebugJavaWithJavac"
                            }
                            classpath.from(
                                debugKotlinCompile.map { it.destinationDirectory },
                                debugJavaCompile.map { it.destinationDirectory },
                            )
                        }
                    }
                }

                lintTestSuiteSources(detektAll)

                dependencies {
                    add("lintChecks", libs.findLibrary("compose-lint-checks").get())
                }

                extensions.configure<CommonExtension> {
                    lint.apply {
                        warningsAsErrors = true
                        abortOnError = true
                        checkReleaseBuilds = false
                        disable += setOf(
                            "GradleDependency",
                            "AndroidGradlePluginVersion",
                            "NewerVersionAvailable",
                        )
                    }
                }
            }
        }
    }

    /**
     * Brings the sources of AGP's test suites (`testOptions.screenshotTests`, `src/screenshotTest`)
     * under ktlint and detekt, which do not find them on their own: a suite is neither an entry of
     * `android.sourceSets` nor a nested component of its variant, the two places the plugins look.
     *
     * - ktlint makes its check and format tasks from `android.sourceSets` alone. Each screenshot suite
     *   adds its Kotlin directory to the `screenshotTest` entry, a name AGP reserves whenever a
     *   screenshot suite can exist (both need `android.experimental.enableScreenshotTest`), so ktlint
     *   gives it `runKtlintCheckOverScreenshotTestSourceSet` and its format twin under `ktlintCheck` and
     *   `ktlintFormat`. AGP builds nothing from that entry: the suite compiles its own sources, and the
     *   entry is read only by the legacy screenshot component, which this build never creates.
     * - detekt makes its type-resolved tasks from each variant's nested components, and its
     *   `detekt<Name>SourceSet` tasks from Kotlin source sets, which AGP leaves empty under built-in
     *   Kotlin: `detektDebugScreenshotTestSourceSet` has never read a file. So each host-jar source of a
     *   suite gets `detekt<Variant><Source>` (`detektDebugScreenshotTest`) here, reading the
     *   directories the suite compiles with the classpath and compiler options of its compilation, as
     *   `detektDebugUnitTest` has them, and `detektAll` runs it.
     */
    @Suppress("UnstableApiUsage")
    private fun Project.lintTestSuiteSources(detektAll: TaskProvider<Task>) {
        extensions.configure<CommonExtension> {
            val screenshotSuites = testOptions.screenshotTests
            screenshotSuites.configureEach {
                val suiteName = screenshotSuites.namer.determineName(this)
                sourceSets.maybeCreate(SCREENSHOT_TEST_SOURCE_SET).kotlin.directories.add("src/$suiteName/kotlin")
            }
        }

        extensions.getByType(AndroidComponentsExtension::class.java).apply {
            onVariants { variant ->
                val suites = (variant as? HasTestSuites)?.suites?.values.orEmpty()
                suites.flatMap { it.sources }.filterIsInstance<TestSuiteSourceSet.HostJar>().forEach { source ->
                    val kotlinSources = source.kotlin?.all ?: return@forEach
                    val detektSuite = registerTestSuiteDetekt(
                        component = variant.name + source.name.replaceFirstChar(Char::uppercase),
                        testedComponent = variant.name,
                        sources = kotlinSources,
                    )
                    detektAll.configure { dependsOn(detektSuite) }
                }
            }
        }
    }

    private fun Project.registerTestSuiteDetekt(
        component: String,
        testedComponent: String,
        sources: Provider<out Collection<Directory>>,
    ): TaskProvider<Detekt> {
        val suffix = component.replaceFirstChar(Char::uppercase)
        val testedSuffix = testedComponent.replaceFirstChar(Char::uppercase)
        return tasks.register<Detekt>("detekt$suffix") {
            description = "Run detekt analysis for $component classes with type resolution"
            source(sources)
            val kotlinCompile = tasks.named<KotlinJvmCompile>("compile${suffix}Kotlin")
            val javaCompile = tasks.named<JavaCompile>("compile${suffix}JavaWithJavac")
            val testedKotlinCompile = tasks.named<KotlinJvmCompile>("compile${testedSuffix}Kotlin")
            classpath.from(
                kotlinCompile.flatMap { it.destinationDirectory },
                kotlinCompile.map { it.libraries },
                javaCompile.flatMap { it.destinationDirectory },
                testedKotlinCompile.flatMap { it.destinationDirectory },
            )
            friendPaths.from(kotlinCompile.map { it.friendPaths })
            val compilerOptions = kotlinCompile.map { it.compilerOptions }
            jvmTarget.set(compilerOptions.flatMap { options -> options.jvmTarget.map { it.target } })
            languageVersion.set(compilerOptions.flatMap { options -> options.languageVersion.map { it.version } })
            apiVersion.set(compilerOptions.flatMap { options -> options.apiVersion.map { it.version } })
            freeCompilerArgs.set(compilerOptions.flatMap { it.freeCompilerArgs })
            optIn.set(compilerOptions.flatMap { it.optIn })
        }
    }

    private companion object {
        /** The `android.sourceSets` entry AGP reserves for `src/screenshotTest`. */
        const val SCREENSHOT_TEST_SOURCE_SET = "screenshotTest"

        val TYPE_RESOLVED_DETEKT_TASKS = setOf(
            "detektDebug",
            "detektDebugUnitTest",
            "detektDebugAndroidTest",
            "detektBenchmarkRelease",
        )
    }
}
