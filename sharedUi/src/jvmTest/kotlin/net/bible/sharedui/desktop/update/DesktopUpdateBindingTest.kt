package net.bible.sharedui.desktop.update

import java.nio.file.Files
import kotlinx.coroutines.cancel
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.desktop.DesktopAppEnvironment
import net.bible.sharedcore.platform.desktop.DesktopDeviceSettings
import net.bible.sharedcore.platform.desktop.DesktopPaths
import net.bible.sharedcore.platform.secrets.SecretStore
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedui.app.ports.ExternalLinks
import net.bible.sharedui.assembly.HostStringTableHolder
import net.bible.sharedui.assembly.hostStringTable
import net.bible.sharedui.desktop.assembly.desktopMiscModule
import net.bible.sharedui.settings.DesktopBetaUpdateSetting
import net.bible.sharedui.settings.DesktopUpdateCheckSetting
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DesktopUpdateBindingTest {
    @Test fun eligiblePackageResolvesUpdaterAndDevDoesNotBindIt() {
        val keys = listOf("compose.application.resources.dir", "andbible.releaseKind", "andbible.version", "jpackage.app-path")
        val previous = keys.associateWith(System::getProperty)
        val root = Files.createTempDirectory("update-binding")
        val paths = DesktopPaths({ null }, "Linux", root)
        val prefs = DesktopDeviceSettings(root.resolve("settings"))
        val secrets = object : SecretStore {
            override fun get(key: String): String? = null
            override fun put(key: String, value: String) = Unit
            override fun remove(key: String) = Unit
        }
        val scope = AppCoroutineScope()
        val dependencies = module {
            single { prefs }
            single { scope }
            single<AppEnvironment> { DesktopAppEnvironment(paths, secrets, prefs, initialized = { false }) }
            single { AppDialogController() }
            single { HostStringTableHolder(hostStringTable("en")) }
            single<ExternalLinks> { object : ExternalLinks {
                override val askBeforeOpening = false
                override fun open(url: String) = Unit
            } }
        }
        try {
            System.setProperty("compose.application.resources.dir", root.toString())
            System.setProperty("andbible.version", "6.0.1230")
            System.clearProperty("jpackage.app-path")
            System.setProperty("andbible.releaseKind", "test")
            val eligible = koinApplication { modules(dependencies, desktopMiscModule()) }
            try { assertNotNull(eligible.koin.get<DesktopUpdateCheckSetting>()); assertNull(eligible.koin.getOrNull<DesktopBetaUpdateSetting>()) } finally { eligible.close() }
            System.setProperty("andbible.releaseKind", "beta")
            val beta = koinApplication { modules(dependencies, desktopMiscModule()) }
            try {
                assertNotNull(beta.koin.get<DesktopUpdateCheckSetting>())
                val offer = beta.koin.get<DesktopBetaUpdateSetting>()
                assertEquals(true, offer.enabled)
                offer.setEnabled(false)
                assertEquals("no", prefs.getString("desktop_update_offer_beta"))
                assertEquals(false, offer.enabled)
            } finally { beta.close() }
            System.setProperty("andbible.releaseKind", "production")
            val production = koinApplication { modules(dependencies, desktopMiscModule()) }
            try {
                val offer = production.koin.get<DesktopBetaUpdateSetting>()
                prefs.remove("desktop_update_offer_beta")
                assertEquals(false, offer.enabled)
                offer.setEnabled(true)
                assertEquals(true, offer.enabled)
            } finally { production.close() }
            // The same production package inside a snap: the Snap Store updates it, so neither the check nor the
            // beta offer is bound (the settings screen hides the switch when the binding is absent).
            val snap = koinApplication { modules(dependencies, desktopMiscModule(env = mapOf("SNAP_NAME" to "andbible"))) }
            try { assertNull(snap.koin.getOrNull<DesktopUpdateCheckSetting>()); assertNull(snap.koin.getOrNull<DesktopBetaUpdateSetting>()) } finally { snap.close() }
            System.setProperty("andbible.releaseKind", "dev")
            val dev = koinApplication { modules(desktopMiscModule()) }
            try { assertNull(dev.koin.getOrNull<DesktopUpdateCheckSetting>()); assertNull(dev.koin.getOrNull<DesktopBetaUpdateSetting>()) } finally { dev.close() }
        } finally {
            scope.cancel()
            previous.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
            root.toFile().deleteRecursively()
        }
    }
}
