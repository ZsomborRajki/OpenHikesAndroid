package app.openhikes.buildlogic

import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.HasAndroidTestBuilder
import org.gradle.api.Project

/**
 * Builds an instrumented test APK only for a module that has a `src/androidTest` directory.
 *
 * AGP gives every module one, tests or not. An empty one costs a compile, a dex and a packaging
 * task, and gives `pixelPhoneApi36DebugAndroidTest` a module to run on the device with nothing in it.
 */
internal fun Project.buildDeviceTestsOnlyWhereThereAreAny() {
    if (file("src/androidTest").isDirectory) return
    extensions.getByType(AndroidComponentsExtension::class.java).beforeVariants { variant ->
        (variant as HasAndroidTestBuilder).enableAndroidTest = false
    }
}
