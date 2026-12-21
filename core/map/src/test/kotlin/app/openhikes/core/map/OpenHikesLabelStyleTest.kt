package app.openhikes.core.map

import app.openhikes.core.common.vectortile.OpenHikesLabelCategory
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesLabelStyleTest {
    @Test
    fun namesEachCategoryInAtMostOneGroupOfEveryLook() {
        // MapLibre refuses the whole name layer over one category matched twice.
        for (groups in listOf(
            OpenHikesLabelStyle.SIZE_GROUPS,
            OpenHikesLabelStyle.INK_GROUPS,
            OpenHikesLabelStyle.FACE_GROUPS,
            listOf(OpenHikesLabelStyle.LANDMARKS)
        )) {
            val named = groups.flatten()
            assertThat(named).containsNoDuplicates()
            assertThat(OpenHikesLabelCategory.entries.map { it.key }).containsAtLeastElementsIn(named)
        }
        assertThat(OpenHikesLabelStyle.DETAILS).containsNoDuplicates()
    }

    @Test
    fun writesEveryCategoryInSomeSizeAndInk() {
        val sized = OpenHikesLabelStyle.SIZE_GROUPS.flatten() + OpenHikesLabelStyle.LANDMARKS +
            OpenHikesLabelStyle.DETAILS
        val inked = OpenHikesLabelStyle.INK_GROUPS.flatten() + OpenHikesLabelStyle.PLACES +
            OpenHikesLabelStyle.MAJOR_PLACES
        for (category in OpenHikesLabelCategory.entries) {
            assertThat(sized).contains(category.key)
            assertThat(inked).contains(category.key)
        }
    }
}
