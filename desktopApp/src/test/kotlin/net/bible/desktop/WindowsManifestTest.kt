package net.bible.desktop

import java.io.File
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.w3c.dom.Element

class WindowsManifestTest {
    @Test
    fun generatedWindowsIconContainsMultipleStandardResolutions() {
        val icon = File("packaging/windows/andbible.ico")
        assertTrue(icon.isFile, "Windows MSI icon is missing")
        val bytes = icon.readBytes()
        assertTrue(bytes.size > 6, "Windows icon is truncated")
        assertEquals(0, bytes[0].toInt())
        assertEquals(1, bytes[2].toInt())
        val imageCount = (bytes[4].toInt() and 0xff) or ((bytes[5].toInt() and 0xff) shl 8)
        assertTrue(imageCount >= 5, "Windows icon needs multiple resolution variants")
        val sizes = (0 until imageCount).map { index ->
            val offset = 6 + index * 16
            (bytes[offset].toInt() and 0xff).let { if (it == 0) 256 else it }
        }.toSet()
        assertTrue(sizes.containsAll(setOf(16, 32, 48, 64, 128, 256)), "Missing standard icon dimensions: $sizes")
    }

    @Test
    fun msiAssociationsAndSigningPolicyAreGeneratedForPackaging() {
        val policy = java.util.Properties().apply {
            File("build/windows-msix/packaging-policy.properties").inputStream().use { load(it) }
        }
        val extensions = policy.getProperty("msi.extensions").split(',').filter(String::isNotBlank).toSet()
        assertTrue(extensions.isEmpty(), "MSI must not replace default handlers for generic files: $extensions")
        assertEquals(System.getProperty("expectedTimestamp"), policy.getProperty("timestamp.url"))
        assertEquals(System.getProperty("expectedTestSigning"), policy.getProperty("test.signing"))
        val expectedArgs = if (System.getProperty("expectedTestSigning") == "true") "" else
            "/tr|${System.getProperty("expectedTimestamp")}|/td|SHA256"
        assertEquals(expectedArgs, policy.getProperty("timestamp.args"))
    }

    @Test
    fun generatedManifestCarriesStoreDisplayNames() {
        val manifest = File("build/windows-msix/staging/AppxManifest.xml")
        assertTrue(manifest.isFile, "Generated Windows manifest is missing")
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val xml = factory.newDocumentBuilder().parse(manifest)
        fun elements(name: String) = xml.getElementsByTagNameNS("*", name).let { nodes ->
            (0 until nodes.length).map { nodes.item(it) as Element }
        }
        assertEquals("Sykerö Software", elements("PublisherDisplayName").single().textContent)
        assertEquals(
            "AndBible: Bible Study",
            elements("DisplayName").single { it.parentNode.localName == "Properties" }.textContent,
        )
        assertEquals("AndBible", elements("VisualElements").single().getAttribute("DisplayName"))
        assertTrue(manifest.readText(Charsets.UTF_8).contains("Sykerö Software"), "Manifest must be UTF-8 encoded")
    }

    @Test
    fun defaultPublisherIsTheStorePublisher() {
        val script = File("build.gradle.kts").readText()
        assertTrue(script.contains("orElse(\"CN=0BD0F79B-515F-4A81-8416-B8A107ED0154\")"), "Default publisher must be the Store publisher")
    }

    @Test
    fun generatedManifestHasIdentityVersionAndFileAssociations() {
        val stage = File("build/windows-msix/staging")
        val manifest = File(stage, "AppxManifest.xml")
        assertTrue(manifest.isFile, "Generated Windows manifest is missing")
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val xml = factory.newDocumentBuilder().parse(manifest)
        fun elements(name: String) = xml.getElementsByTagNameNS("*", name).let { nodes ->
            (0 until nodes.length).map { nodes.item(it) as Element }
        }
        val activator = "AD705591-F554-40C0-9EE2-0DE1C1E5C695"
        assertEquals(activator, elements("ToastNotificationActivation").single().getAttribute("ToastActivatorCLSID"))
        assertEquals(activator, elements("Class").single().getAttribute("Id"))
        assertEquals("AndBible.exe", elements("ExeServer").single().getAttribute("Executable"))
        assertEquals("-ToastActivated", elements("ExeServer").single().getAttribute("Arguments"))
        val identity = elements("Identity").single()
        assertEquals("SykerSoftware.AndBibleBibleStudy", identity.getAttribute("Name"))
        assertEquals(System.getProperty("expectedPublisher"), identity.getAttribute("Publisher"))
        assertEquals("${System.getProperty("windowsPackageVersion")}.0", identity.getAttribute("Version"))
        val capabilities = elements("Capability").map { it.getAttribute("Name") }.toSet()
        assertTrue(capabilities.containsAll(setOf("runFullTrust", "unvirtualizedResources")))
        assertEquals("disabled", elements("FileSystemWriteVirtualization").single().textContent)
        assertEquals("\"%1\"", elements("Verb").single().getAttribute("Parameters"))
        assertTrue(elements("Verb").single().textContent.isNotBlank(), "File activation verb needs a display name")

        val extensions = elements("FileType").map { it.textContent }.toSet()
        // Keep this policy independent from the build's association map so removals are caught.
        val expected = setOf(".zip", ".epub", ".csv", ".jpg", ".jpeg", ".png", ".webp", ".sqlite3")
        assertEquals(expected, extensions)
        for ((name, size) in listOf("StoreLogo" to 50, "Square150x150Logo" to 150, "Square44x44Logo" to 44)) {
            val image = assertNotNull(ImageIO.read(File(stage, "Assets/$name.png")))
            assertEquals(size, image.width)
            assertEquals(size, image.height)
        }
    }

    @Test
    fun manifestDeclaresEveryStoreListingLanguageWithEnUsFirst() {
        val manifest = File("build/windows-msix/staging/AppxManifest.xml")
        assertTrue(manifest.isFile, "Generated Windows manifest is missing")
        val xml = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(manifest)
        val nodes = xml.getElementsByTagNameNS("*", "Resource")
        val declared = (0 until nodes.length).map { (nodes.item(it) as Element).getAttribute("Language") }
        // The listing languages are the first code of each entry of the table scripts/release/ms_store_listing.py writes.
        val listing = Regex("\":\\s*\\[\\s*\"([a-z-]+)\"").findAll(File(System.getProperty("storeLocalesJson")).readText())
            .map { it.groupValues[1] }.toList()
        assertEquals(47, listing.size, "The Store listing covers 47 languages")
        assertEquals("en-us", declared.first(), "en-us is the default language and must come first")
        assertEquals(declared.size, declared.toSet().size, "Duplicate Resource languages")
        assertEquals(listing.toSet(), declared.toSet(), "Manifest languages and Store listing languages differ")
        for (tag in declared) {
            assertTrue(Regex("[a-z]{2,3}(-[a-z]{4})?(-[a-z]{2})?").matches(tag), "Not a lower-case BCP-47 tag: $tag")
        }
        assertTrue(listOf("zh-cn", "zh-tw", "sr-cyrl-rs", "he-il", "nb-no", "fil-ph", "pt-br").all { it in declared })
    }
}
