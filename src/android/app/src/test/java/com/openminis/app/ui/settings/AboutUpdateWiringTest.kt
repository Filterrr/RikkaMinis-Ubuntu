package com.openminis.app.ui.settings

import com.openminis.app.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AboutUpdateWiringTest {
    private fun source(path: String) = ProductionSources.read(path)

    @Test fun settingsEntryNavigatesToAboutRoute() {
        assertTrue(source("ui/settings/SettingsScreen.kt").contains("onClick = onAboutClick"))
        val nav = source("ui/navigation/AppNavigation.kt")
        assertTrue(nav.contains("const val ABOUT = \"about\""))
        assertTrue(nav.contains("onAboutClick = { navController.safeNavigate(Routes.ABOUT) }"))
        assertTrue(nav.contains("composable(Routes.ABOUT)"))
    }

    @Test fun aboutScreenShowsVersionRepositoryAndBothCheckControls() {
        val screen = source("ui/settings/AboutScreen.kt")
        assertTrue(screen.contains("BuildConfig.VERSION_NAME"))
        assertTrue(screen.contains("UpdateChecker.REPOSITORY_URL"))
        assertTrue(screen.contains("AppUpdateManager.check(context)"))
        assertTrue(screen.contains("AppUpdateManager.setAutoCheckEnabled(context, enabled)"))
    }

    @Test fun automaticChecksAreDailyAndNeverInstallWithoutUserAction() {
        val manager = source("data/AppUpdateManager.kt")
        assertTrue(manager.contains("AutoUpdatePolicy.shouldCheck"))
        assertTrue(manager.contains("automatic && current.autoCheckEnabled"))
        assertTrue(!manager.substringAfter("suspend fun check(").contains("UpdateChecker.download("))
        assertTrue(!manager.substringAfter("suspend fun check(").contains("UpdateChecker.installApk("))
        assertTrue(source("MainActivity.kt").contains("AppUpdateManager.check(this@MainActivity, automatic = true)"))
    }

    @Test fun englishAndChineseAboutResourcesExist() {
        val root = ProductionSources.mainRoot()!!
        val appModule = root.parentFile.parentFile.parentFile.parentFile.parentFile.parentFile
        val required = setOf("about_title", "about_version", "about_github", "about_check_updates", "about_auto_check")
        for (locale in listOf("values", "values-zh")) {
            val file = File(appModule, "src/main/res/$locale/strings.xml")
            val text = file.readText()
            for (key in required) assertTrue("$locale missing $key", text.contains("name=\"$key\""))
        }
    }
}
