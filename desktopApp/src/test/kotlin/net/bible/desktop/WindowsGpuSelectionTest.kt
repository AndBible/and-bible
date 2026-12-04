package net.bible.desktop

import net.bible.desktop.D3dFeatureLevel.FL_11_0
import net.bible.desktop.D3dFeatureLevel.FL_12_1
import net.bible.desktop.GpuPreference.AUTO
import net.bible.desktop.GpuPreference.DISCRETE
import net.bible.desktop.GpuPreference.INTEGRATED
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowsGpuSelectionTest {
    private val rules = SkikoDirect3dRules(isExcluded = { it == "Intel(R) HD Graphics 520" })

    private val hd520 = DxgiAdapter("Intel(R) HD Graphics 520", software = false, maxD3d12Level = FL_12_1)
    private val mx940 = DxgiAdapter("NVIDIA GeForce 940MX", software = false, maxD3d12Level = FL_11_0)
    private val uhd620 = DxgiAdapter("Intel(R) UHD Graphics 620", software = false, maxD3d12Level = FL_12_1)
    private val basicRender = DxgiAdapter("Microsoft Basic Render Driver", software = true, maxD3d12Level = FL_12_1)

    private fun orders(auto: List<DxgiAdapter>, integrated: List<DxgiAdapter>, discrete: List<DxgiAdapter>): (GpuPreference) -> List<DxgiAdapter> =
        { when (it) { AUTO -> auto; INTEGRATED -> integrated; DISCRETE -> discrete } }

    @Test
    fun `issue 4276 laptop has no adapter Skiko can run Direct3D on`() {
        // Intel HD 520 is on Skiko's Direct3D exclusion list; the 940MX passes Skiko's adapter choice (11_0) but its
        // device creation needs 12_0, so every preference ends in the OpenGL fallback.
        val selection = selectDirect3dGpu(orders(listOf(hd520, mx940, basicRender), listOf(hd520, mx940, basicRender), listOf(mx940, hd520, basicRender)), configuredPriority = null, rules)
        assertNull(selection.priority)
        assertNull(selection.direct3dAdapter)
        assertEquals(listOf("Intel(R) HD Graphics 520", "NVIDIA GeForce 940MX"), selection.unusableAdapters)
        val log = selection.log.joinToString("\n")
        assertTrue("excluded by Skiko" in log, log)
        assertTrue("11_0" in log && "12_0" in log, log)
    }

    @Test
    fun `hybrid laptop whose default pick lacks feature level 12_0 is steered to the adapter that has it`() {
        val selection = selectDirect3dGpu(orders(listOf(mx940, uhd620), listOf(uhd620, mx940), listOf(mx940, uhd620)), configuredPriority = null, rules)
        assertEquals(INTEGRATED, selection.priority)
        assertEquals("Intel(R) UHD Graphics 620", selection.direct3dAdapter)
    }

    @Test
    fun `discrete adapter is chosen when only it reaches feature level 12_0`() {
        val rtx = DxgiAdapter("NVIDIA GeForce RTX 3050", software = false, maxD3d12Level = FL_12_1)
        val old = DxgiAdapter("Intel(R) HD Graphics 4000", software = false, maxD3d12Level = FL_11_0)
        val selection = selectDirect3dGpu(orders(listOf(old, rtx), listOf(old, rtx), listOf(rtx, old)), configuredPriority = null, rules)
        assertEquals(DISCRETE, selection.priority)
        assertEquals("NVIDIA GeForce RTX 3050", selection.direct3dAdapter)
    }

    @Test
    fun `working default pick leaves Skiko's priority untouched`() {
        val selection = selectDirect3dGpu(orders(listOf(uhd620, mx940), listOf(uhd620, mx940), listOf(mx940, uhd620)), configuredPriority = null, rules)
        assertNull(selection.priority)
        assertEquals("Intel(R) UHD Graphics 620", selection.direct3dAdapter)
        assertTrue(selection.unusableAdapters.isEmpty() || "Intel(R) UHD Graphics 620" !in selection.unusableAdapters)
    }

    @Test
    fun `a priority the user configured is respected and only its order is judged`() {
        val selection = selectDirect3dGpu(orders(listOf(uhd620, mx940), listOf(uhd620, mx940), listOf(mx940, uhd620)), configuredPriority = "discrete", rules)
        assertNull(selection.priority)
        assertNull(selection.direct3dAdapter)
        assertTrue(selection.log.any { "discrete" in it && "configured" in it }, selection.log.joinToString("\n"))
    }

    @Test
    fun `software adapters are never picked`() {
        val selection = selectDirect3dGpu(orders(listOf(basicRender), listOf(basicRender), listOf(basicRender)), configuredPriority = null, rules)
        assertNull(selection.direct3dAdapter)
        assertFalse(selection.unusableAdapters.contains("Microsoft Basic Render Driver"))
    }

    @Test
    fun `no adapters at all is reported without choosing a priority`() {
        val selection = selectDirect3dGpu(orders(emptyList(), emptyList(), emptyList()), configuredPriority = null, rules)
        assertNull(selection.priority)
        assertNull(selection.direct3dAdapter)
        assertTrue(selection.unusableAdapters.isEmpty())
    }

    @Test
    fun `bundled Skiko still excludes Intel HD Graphics 520 from Direct3D`() {
        // Pins the Skiko behaviour behind #4276; when a Skiko update drops the exclusion this test fails and the
        // diagnosis (and the docs) should be revisited.
        val excluded = skikoExcludesFromDirect3d("Intel(R) HD Graphics 520")
        assertEquals(true, excluded)
        assertEquals(false, skikoExcludesFromDirect3d("NVIDIA GeForce 940MX"))
    }
}

class ApplyDirect3dGpuSelectionTest {
    private val rules = SkikoDirect3dRules(isExcluded = { false })
    private val mx940 = DxgiAdapter("NVIDIA GeForce 940MX", software = false, maxD3d12Level = D3dFeatureLevel.FL_11_0)
    private val uhd620 = DxgiAdapter("Intel(R) UHD Graphics 620", software = false, maxD3d12Level = D3dFeatureLevel.FL_12_1)

    @Test
    fun `selected priority is set as the Skiko property before the window exists`() {
        val props = mutableMapOf<String, String>()
        val lines = mutableListOf<String>()
        val selection = applyDirect3dGpuSelection(
            list = { if (it == GpuPreference.INTEGRATED) listOf(uhd620, mx940) else listOf(mx940, uhd620) },
            getProperty = props::get, setProperty = { k, v -> props[k] = v }, rules = rules, log = { lines += it },
        )
        assertEquals("integrated", props["skiko.gpu.priority"])
        assertEquals("Intel(R) UHD Graphics 620", selection?.direct3dAdapter)
        assertTrue(lines.all { it.startsWith("[direct3d] ") } && lines.isNotEmpty(), lines.joinToString("\n"))
    }

    @Test
    fun `legacy DirectX priority property counts as configured`() {
        val props = mutableMapOf("skiko.directx.gpu.priority" to "discrete")
        applyDirect3dGpuSelection(
            list = { if (it == GpuPreference.INTEGRATED) listOf(uhd620, mx940) else listOf(mx940, uhd620) },
            getProperty = props::get, setProperty = { k, v -> props[k] = v }, rules = rules, log = {},
        )
        assertNull(props["skiko.gpu.priority"])
    }

    @Test
    fun `probe failure is logged and changes nothing`() {
        val props = mutableMapOf<String, String>()
        val lines = mutableListOf<String>()
        val selection = applyDirect3dGpuSelection(
            list = { throw IllegalStateException("IDXGIFactory6 unavailable") },
            getProperty = props::get, setProperty = { k, v -> props[k] = v }, rules = rules, log = { lines += it },
        )
        assertNull(selection)
        assertTrue(props.isEmpty())
        assertTrue(lines.single().contains("IDXGIFactory6 unavailable"), lines.joinToString())
    }

    @Test
    fun `Skiko warnings reach the log with their cause`() {
        val lines = mutableListOf<String>()
        val logger = skikoLogBridge { lines += it }
        logger.warn(RuntimeException("Failed to create DirectX12 device."), "Fallback to next API")
        logger.info("Renderer info")
        assertEquals(listOf("[skiko] Fallback to next API: java.lang.RuntimeException: Failed to create DirectX12 device."), lines)
        assertFalse(logger.isInfoEnabled)
    }
}
