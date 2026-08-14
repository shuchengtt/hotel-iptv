package com.example.iptv

import java.nio.file.Files
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class ManifestLauncherTest {
    @Test
    fun `main activity supports standard and TV launchers`() {
        val manifestPath = listOf(
            Path.of("app/src/main/AndroidManifest.xml"),
            Path.of("src/main/AndroidManifest.xml"),
        ).firstOrNull(Files::exists) ?: error("AndroidManifest.xml not found")
        val document = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }.newDocumentBuilder().parse(manifestPath.toFile())
        val activities = document.getElementsByTagName("activity")
        val launcherCategories = buildSet {
            for (activityIndex in 0 until activities.length) {
                val activity = activities.item(activityIndex) as Element
                if (activity.androidName() != ".MainActivity") continue

                val filters = activity.getElementsByTagName("intent-filter")
                for (filterIndex in 0 until filters.length) {
                    val filter = filters.item(filterIndex) as Element
                    val actions = filter.getElementsByTagName("action")
                    val handlesMain = (0 until actions.length).any { index ->
                        (actions.item(index) as Element).androidName() == MAIN_ACTION
                    }
                    if (!handlesMain) continue

                    val categories = filter.getElementsByTagName("category")
                    for (categoryIndex in 0 until categories.length) {
                        add((categories.item(categoryIndex) as Element).androidName())
                    }
                }
            }
        }

        assertTrue(
            "MainActivity must appear in standard Android launchers: $launcherCategories",
            STANDARD_LAUNCHER in launcherCategories,
        )
        assertTrue(
            "MainActivity must remain visible in Android TV launchers: $launcherCategories",
            TV_LAUNCHER in launcherCategories,
        )
    }

    private fun Element.androidName(): String = getAttributeNS(ANDROID_NAMESPACE, "name")

    private companion object {
        const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
        const val MAIN_ACTION = "android.intent.action.MAIN"
        const val STANDARD_LAUNCHER = "android.intent.category.LAUNCHER"
        const val TV_LAUNCHER = "android.intent.category.LEANBACK_LAUNCHER"
    }
}
