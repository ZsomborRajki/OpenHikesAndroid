package app.openhikes.buildlogic

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.TestAndroidComponentsExtension
import com.android.build.api.variant.Variant
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.configure
import org.gradle.work.DisableCachingByDefault

/**
 * The minified release journey's closed network and its certificates
 * ([ReleaseJourneyCertificates]), applied to three projects:
 * - the root project, where it registers `releaseJourneyCertificates`, which makes them once for a
 *   build, in `build/release-journey/`;
 * - `:app`, whose `benchmarkRelease` build type alone trusts the anchor, for the journey's hosts
 *   alone ([trustReleaseJourneyAnchor]);
 * - `:releasetest`, whose APK carries the server's key and chain as assets
 *   ([carryReleaseJourneyServerKey]); nothing else does.
 *
 * `release` never trusts it: `:app`'s `GooglePlayRecordTest` fails when the release manifest names a
 * network security config or allows cleartext traffic, and the release workflow's bundle check
 * (`.github/scripts/release/check_bundles.py`) fails a bundle carrying the anchor or its config.
 *
 * Nothing here is kept in the repository: a checkout has no key, and each clean build makes new
 * ones. The task runs again only when its files are gone or the hosts change, so an app and a test
 * APK built in different Gradle runs still match.
 */
class ReleaseJourneyConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            if (this == rootProject) {
                registerCertificates()
                return
            }
            pluginManager.withPlugin("com.android.application") {
                extensions.configure<ApplicationAndroidComponentsExtension> {
                    onVariants(selector().withBuildType(BUILD_TYPE)) { variant -> trustReleaseJourneyAnchor(variant) }
                }
            }
            pluginManager.withPlugin("com.android.test") {
                extensions.configure<TestAndroidComponentsExtension> {
                    onVariants { variant -> carryReleaseJourneyServerKey(variant) }
                }
            }
        }
    }

    private fun Project.registerCertificates() {
        tasks.register(CERTIFICATES_TASK, MakeReleaseJourneyCertificatesTask::class.java) {
            group = "verification"
            description = "Makes the release journey's throwaway test anchor and server certificate."
            hosts.set(ReleaseJourneyCertificates.HOSTS)
            val directory = layout.buildDirectory.dir("release-journey")
            anchor.set(directory.map { it.file("anchor.der") })
            serverChain.set(directory.map { it.file("server-chain.pem") })
            serverKey.set(directory.map { it.file("server-key.pk8") })
        }
    }

    internal companion object {
        const val CERTIFICATES_TASK = "releaseJourneyCertificates"

        /** `:app`'s release-like build type that the journeys install, and the only one trusting the anchor. */
        const val BUILD_TYPE = "benchmarkRelease"
    }
}

private fun Project.releaseJourneyCertificates(): TaskProvider<MakeReleaseJourneyCertificatesTask> =
    rootProject.tasks.named(
        ReleaseJourneyConventionPlugin.CERTIFICATES_TASK,
        MakeReleaseJourneyCertificatesTask::class.java
    )

/**
 * For `:app`'s `benchmarkRelease` variant alone: adds a network security config that trusts the
 * journey's anchor, beside Android's own certificate authorities, for the journey's hosts and no
 * other, and the anchor itself (`res/raw/release_journey_anchor.der`). The build type's manifest
 * (`app/src/benchmarkRelease/AndroidManifest.xml`) points the app at the config.
 */
internal fun Project.trustReleaseJourneyAnchor(variant: Variant) {
    val certificates = releaseJourneyCertificates()
    val trust = tasks.register(variant.taskName("releaseJourneyTrust"), WriteReleaseJourneyTrustTask::class.java) {
        anchor.set(certificates.flatMap { it.anchor })
        hosts.set(certificates.flatMap { it.hosts })
    }
    checkNotNull(variant.sources.res) { "${variant.name} has no resources" }
        .addGeneratedSourceDirectory(trust, WriteReleaseJourneyTrustTask::outputDirectory)
}

/**
 * For `:releasetest`: the journey's server key and certificate chain, as assets of the test APK
 * (`release-journey/`), which is installed only on the managed device that runs the journey. The
 * key passes from the copying task into the variant's merged and compressed assets and its APK, so
 * those tasks ([carriesServerKey]) are never cached: the key stays in this build's own folders,
 * never in a build cache CI would save. The module's other tasks (compiling, lint) never see it and
 * cache as before.
 */
internal fun Project.carryReleaseJourneyServerKey(variant: Variant) {
    val carrying = carriesServerKey(variant)
    tasks.configureEach {
        if (name in carrying) outputs.doNotCacheIf("It carries the release journey's throwaway server key") { true }
    }
    val certificates = releaseJourneyCertificates()
    val assets = tasks.register(
        variant.taskName("releaseJourneyServerKey"),
        CopyReleaseJourneyServerKeyTask::class.java
    ) {
        serverChain.set(certificates.flatMap { it.serverChain })
        serverKey.set(certificates.flatMap { it.serverKey })
    }
    checkNotNull(variant.sources.assets) { "${variant.name} has no assets" }
        .addGeneratedSourceDirectory(assets, CopyReleaseJourneyServerKeyTask::outputDirectory)
}

/**
 * The names of [variant]'s tasks whose outputs hold the server key: the copy into generated assets,
 * AGP's merging and compressing of the assets, and the packaging of the APK.
 */
internal fun carriesServerKey(variant: Variant): Set<String> {
    val variantName = variant.name.replaceFirstChar(Char::uppercaseChar)
    return setOf(
        variant.taskName("releaseJourneyServerKey"),
        "merge${variantName}Assets",
        "compress${variantName}Assets",
        "package$variantName"
    )
}

private fun Variant.taskName(action: String): String = action + name.replaceFirstChar(Char::uppercaseChar)

@DisableCachingByDefault(because = "Makes a new throwaway key pair each time; a cached one would outlive its build")
abstract class MakeReleaseJourneyCertificatesTask : DefaultTask() {
    @get:Input
    abstract val hosts: ListProperty<String>

    @get:OutputFile
    abstract val anchor: RegularFileProperty

    @get:OutputFile
    abstract val serverChain: RegularFileProperty

    @get:OutputFile
    abstract val serverKey: RegularFileProperty

    @TaskAction
    fun make() {
        val certificates = ReleaseJourneyCertificates.make(hosts.get())
        anchor.get().asFile.apply { parentFile.mkdirs() }.writeBytes(certificates.anchor)
        serverChain.get().asFile.writeText(certificates.serverChainPem)
        serverKey.get().asFile.writeBytes(certificates.serverKeyPkcs8)
        // The key is never printed; only that there is a new one.
        logger.lifecycle("Made a new release journey anchor and server certificate for ${hosts.get().joinToString()}")
    }
}

@DisableCachingByDefault(because = "Writes two small files")
abstract class WriteReleaseJourneyTrustTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val anchor: RegularFileProperty

    @get:Input
    abstract val hosts: ListProperty<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun write() {
        val root = outputDirectory.get().asFile.apply {
            deleteRecursively()
            mkdirs()
        }
        anchor.get().asFile.copyTo(root.resolve("raw/release_journey_anchor.der"), overwrite = true)
        root.resolve("xml/release_journey_network_security_config.xml").apply { parentFile.mkdirs() }
            .writeText(networkSecurityConfig(hosts.get()))
    }

    // Every other host keeps the defaults: Android's own certificate authorities, no cleartext.
    private fun networkSecurityConfig(hosts: List<String>): String = buildString {
        appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
        appendLine("<!-- Made by build-logic's ReleaseJourneyConventionPlugin, for benchmarkRelease alone. -->")
        appendLine("<network-security-config>")
        appendLine("""    <domain-config cleartextTrafficPermitted="false">""")
        hosts.forEach { host -> appendLine("""        <domain includeSubdomains="false">$host</domain>""") }
        appendLine("        <trust-anchors>")
        appendLine("""            <certificates src="system" />""")
        appendLine("""            <certificates src="@raw/release_journey_anchor" />""")
        appendLine("        </trust-anchors>")
        appendLine("    </domain-config>")
        appendLine("</network-security-config>")
    }
}

@DisableCachingByDefault(because = "Carries a private key, which never goes into a build cache")
abstract class CopyReleaseJourneyServerKeyTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val serverChain: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val serverKey: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun copy() {
        val root = outputDirectory.get().asFile.apply {
            deleteRecursively()
            mkdirs()
        }
        serverChain.get().asFile.copyTo(root.resolve("release-journey/server-chain.pem"), overwrite = true)
        serverKey.get().asFile.copyTo(root.resolve("release-journey/server-key.pk8"), overwrite = true)
    }
}
