package net.bible.desktop

import net.bible.desktop.D3dFeatureLevel.FL_11_0
import net.bible.desktop.D3dFeatureLevel.FL_12_0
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
        assertTrue(selection.usableAdapters.isEmpty())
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
    }

    @Test
    fun `working default pick touches no adapter Skiko would not touch`() {
        // Startup must not wake or probe the other GPU when Skiko's own choice works.
        val probed = mutableListOf<String>()
        fun adapter(name: String, max: D3dFeatureLevel) =
            DxgiAdapter(name, software = false, id = name.hashCode().toLong()) { level -> probed += "$name ${level.label}"; max >= level }
        val excluded = adapter("Intel(R) HD Graphics 520", FL_12_1)
        val first = adapter("Intel(R) UHD Graphics 620", FL_12_1)
        val other = adapter("NVIDIA GeForce RTX 3050", FL_12_1)
        val requested = mutableListOf<GpuPreference>()
        val selection = selectDirect3dGpu({ requested += it; listOf(excluded, first, other) }, configuredPriority = null, rules)
        assertEquals("Intel(R) UHD Graphics 620", selection.direct3dAdapter)
        assertEquals(listOf(AUTO), requested)
        assertEquals(listOf("Intel(R) UHD Graphics 620 11_0", "Intel(R) UHD Graphics 620 12_0"), probed)
    }

    @Test
    fun `a priority the user configured is respected and a usable adapter elsewhere is reported`() {
        val selection = selectDirect3dGpu(orders(listOf(uhd620, mx940), listOf(uhd620, mx940), listOf(mx940, uhd620)), configuredPriority = "discrete", rules)
        assertNull(selection.priority)
        assertNull(selection.direct3dAdapter)
        assertEquals(listOf("NVIDIA GeForce 940MX"), selection.unusableAdapters)
        assertEquals(listOf("Intel(R) UHD Graphics 620"), selection.usableAdapters)
        assertTrue(selection.log.any { "discrete" in it && "configured" in it }, selection.log.joinToString("\n"))
    }

    @Test
    fun `an invalid configured priority is ignored like Skiko ignores it`() {
        val selection = selectDirect3dGpu(orders(listOf(mx940, uhd620), listOf(uhd620, mx940), listOf(mx940, uhd620)), configuredPriority = "Discrete", rules)
        assertEquals(INTEGRATED, selection.priority)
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
    fun `two identical adapters stay two entries`() {
        val a = DxgiAdapter("NVIDIA GeForce 940MX", software = false, id = 1) { it <= FL_11_0 }
        val b = DxgiAdapter("NVIDIA GeForce 940MX", software = false, id = 2) { it <= FL_11_0 }
        val selection = selectDirect3dGpu({ listOf(a, b) }, configuredPriority = null, rules)
        assertEquals(listOf("NVIDIA GeForce 940MX", "NVIDIA GeForce 940MX"), selection.unusableAdapters)
    }

    @Test
    fun `feature level probes are cached per adapter`() {
        var calls = 0
        val adapter = DxgiAdapter("A", software = false, id = 1) { calls++; it <= FL_12_0 }
        repeat(3) { adapter.supports(FL_12_0) }
        assertEquals(1, calls)
        assertEquals(FL_12_0, adapter.maxD3d12Level())
    }

    @Test
    fun `bundled Skiko still excludes Intel HD Graphics 520 from Direct3D`() {
        // Pins the Skiko behaviour behind #4276; when a Skiko update drops the exclusion this test fails and the
        // diagnosis (and the docs) should be revisited.
        val excluded = skikoExcludesFromDirect3d("Intel(R) HD Graphics 520")
        assertEquals(true, excluded)
        assertEquals(false, skikoExcludesFromDirect3d("NVIDIA GeForce 940MX"))
    }

    @Test
    fun `COM interface ids use the Windows GUID byte layout`() {
        val bytes = WindowsDxgiAdapters.guidBytes("c1b6694f-ff09-44a9-b03c-77900a0a1d17")
        val expected = "4f 69 b6 c1 09 ff a9 44 b0 3c 77 90 0a 0a 1d 17".split(' ').map { it.toInt(16).toByte() }
        assertEquals(expected, bytes.toList())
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
        assertTrue(lines.first().contains("IDXGIFactory6 unavailable"), lines.joinToString())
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

class SkikoVersionPinTest {
    @Test
    fun `bundled Skiko is the version the Direct3D rules were checked against`() {
        val jar = java.io.File(org.jetbrains.skiko.SkiaLayer::class.java.protectionDomain.codeSource.location.toURI()).name
        assertTrue(
            jar.contains("0.144.6"),
            "Skiko is now '$jar', the Direct3D rules in SkikoDirect3dRules were checked against 0.144.6. Re-check " +
                "chooseAdapter and createDirectXDevice in Skiko's directXRedrawer.cc (feature levels, software and " +
                "exclusion handling), update SkikoDirect3dRules, then change the pinned version here.",
        )
    }
}

class ForcedRendererTest {
    private val adapters = listOf(DxgiAdapter("A", software = false, maxD3d12Level = D3dFeatureLevel.FL_12_1))

    private fun run(env: Map<String, String> = emptyMap(), props: Map<String, String> = emptyMap(), lines: MutableList<String>): GpuSelection? {
        var listed = false
        val result = applyDirect3dGpuSelection(
            list = { listed = true; adapters }, getProperty = props::get, setProperty = { _, _ -> },
            rules = SkikoDirect3dRules(isExcluded = { false }), log = { lines += it }, getEnv = env::get,
        )
        if (result == null) assertFalse(listed && lines.none { it.contains("failed") }, "probe ran but returned null")
        return result
    }

    @Test
    fun `forcing OpenGL or software skips the probe`() {
        for ((env, props) in listOf(
            mapOf("SKIKO_RENDER_API" to "OPENGL") to emptyMap(),
            emptyMap<String, String>() to mapOf("skiko.renderApi" to "SOFTWARE_FAST"),
            mapOf("SKIKO_RENDER_API" to "software") to emptyMap(),
        )) {
            val lines = mutableListOf<String>()
            assertNull(run(env, props, lines))
            assertTrue(lines.single().contains("probe skipped"), lines.joinToString())
        }
    }

    @Test
    fun `forcing Direct3D or nothing still probes and logs duration once`() {
        for (env in listOf(mapOf("SKIKO_RENDER_API" to "DIRECT3D"), emptyMap(), mapOf("SKIKO_RENDER_API" to " "))) {
            val lines = mutableListOf<String>()
            assertTrue(run(env, lines = lines) != null)
            assertEquals(1, lines.count { it.matches(Regex("\\[direct3d\\] probe took \\d+ ms")) }, lines.joinToString())
        }
    }
}
