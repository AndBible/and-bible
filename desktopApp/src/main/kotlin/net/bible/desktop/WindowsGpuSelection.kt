package net.bible.desktop

import org.jetbrains.skiko.GraphicsApi
import org.jetbrains.skiko.OS

/** A Direct3D feature level, as `D3D_FEATURE_LEVEL` encodes it. */
internal enum class D3dFeatureLevel(val code: Int, val label: String) {
    FL_11_0(0xb000, "11_0"), FL_11_1(0xb100, "11_1"), FL_12_0(0xc000, "12_0"), FL_12_1(0xc100, "12_1"),
}

/**
 * One DXGI adapter: its name, the software flag and an [id] (the adapter LUID). Feature levels are probed only on demand
 * through [probe] and cached, so adapters Skiko would never touch are not touched either.
 */
internal class DxgiAdapter(
    val name: String,
    val software: Boolean,
    val id: Long = 0,
    private val probe: (D3dFeatureLevel) -> Boolean,
) {
    /** A fixed adapter whose highest Direct3D 12 feature level is known ([maxD3d12Level], null: none). */
    constructor(name: String, software: Boolean, maxD3d12Level: D3dFeatureLevel?) :
        this(name, software, 0, { level -> maxD3d12Level != null && maxD3d12Level >= level })

    private val supported = mutableMapOf<D3dFeatureLevel, Boolean>()

    /** Whether a Direct3D 12 device can be created at [level]. */
    fun supports(level: D3dFeatureLevel): Boolean = supported.getOrPut(level) { probe(level) }

    /** The highest Direct3D 12 feature level, or null when the adapter has no Direct3D 12. */
    fun maxD3d12Level(): D3dFeatureLevel? = D3dFeatureLevel.entries.reversed().firstOrNull(::supports)

    override fun toString() = name
}

/** Skiko's `GpuPriority`; [dxgiValue] is the matching `DXGI_GPU_PREFERENCE`, [skikoValue] the `skiko.gpu.priority` value. */
internal enum class GpuPreference(val dxgiValue: Int, val skikoValue: String) {
    AUTO(0, "auto"), INTEGRATED(1, "integrated"), DISCRETE(2, "discrete"),
}

/**
 * How the bundled Skiko (0.144.6, `directXRedrawer.cc`) picks and opens a Direct3D adapter. `chooseAdapter` takes the
 * first adapter in the preference order that creates a D3D12 device at [chooseLevel], is not a software adapter and is
 * not on Skiko's own exclusion list ([isExcluded]). `createDirectXDevice` then needs [deviceLevel] on that one adapter;
 * when it fails Skiko does not try the next adapter but falls back to OpenGL, which WebView2 cannot show through (#4276).
 *
 * The feature levels are copied from that C++ source, not read from Skiko. Re-check `chooseAdapter` and
 * `createDirectXDevice` in Skiko's `directXRedrawer.cc` on every Skiko upgrade; `SkikoVersionPinTest` fails on a
 * version change to remind the upgrader.
 */
internal class SkikoDirect3dRules(
    val isExcluded: (String) -> Boolean,
    val chooseLevel: D3dFeatureLevel = D3dFeatureLevel.FL_11_0,
    val deviceLevel: D3dFeatureLevel = D3dFeatureLevel.FL_12_0,
) {
    fun choose(ordered: List<DxgiAdapter>): DxgiAdapter? = ordered.firstOrNull { reject(it, chooseLevel) == null }
    fun canCreateDevice(adapter: DxgiAdapter): Boolean = reject(adapter, deviceLevel) == null

    /** Why [adapter] cannot be used at [level], or null when it can. */
    fun reject(adapter: DxgiAdapter, level: D3dFeatureLevel = deviceLevel): String? = when {
        adapter.software -> "software adapter"
        isExcluded(adapter.name) -> "excluded by Skiko for Direct3D"
        !adapter.supports(level) -> adapter.maxD3d12Level()
            ?.let { "Direct3D 12 feature level ${it.label}, Skiko needs ${level.label}" } ?: "no Direct3D 12"
        else -> null
    }
}

/**
 * The outcome of [selectDirect3dGpu]: the [priority] to set before the first window (null: leave Skiko's choice), the
 * adapter Skiko will then render with ([direct3dAdapter]; null when Skiko will not get Direct3D) and lines for the log.
 * [unusableAdapters] and [usableAdapters] (hardware adapters that can or cannot run Skiko's Direct3D) are only assessed
 * when Skiko's own choice fails, so they are empty in the usual case.
 */
internal data class GpuSelection(
    val priority: GpuPreference?,
    val direct3dAdapter: String?,
    val unusableAdapters: List<String>,
    val log: List<String>,
    val usableAdapters: List<String> = emptyList(),
)

/**
 * Predicts which adapter Skiko's Direct3D redrawer will pick for each GPU preference and chooses a preference whose pick
 * can actually open a Direct3D 12 device. Skiko's default pick wins when it works; a priority the user set
 * (`skiko.gpu.priority`) is never overridden, only judged.
 */
internal fun selectDirect3dGpu(
    adaptersFor: (GpuPreference) -> List<DxgiAdapter>,
    configuredPriority: String?,
    rules: SkikoDirect3dRules,
): GpuSelection {
    val log = mutableListOf<String>()
    val seen = linkedMapOf<Pair<String, Long>, DxgiAdapter>()
    fun outcome(preference: GpuPreference): DxgiAdapter? {
        val ordered = adaptersFor(preference)
        ordered.forEach { seen.putIfAbsent(it.name to it.id, it) }
        val pick = rules.choose(ordered)
        val works = pick != null && rules.canCreateDevice(pick)
        log += "gpu ${preference.skikoValue}: " + when {
            pick == null -> "no adapter Skiko accepts"
            works -> "${pick.name} (Direct3D 12 feature level ${rules.deviceLevel.label} or newer)"
            else -> "${pick.name} fails: ${rules.reject(pick)}"
        }
        return pick?.takeIf { works }
    }

    // Skiko ignores values it does not know (GpuPriority.parseOrNull), so do we.
    val configured = configuredPriority?.let { value -> GpuPreference.entries.firstOrNull { it.skikoValue == value } }
    val first = configured ?: GpuPreference.AUTO
    if (configured != null) log += "gpu priority ${configured.skikoValue} configured; not changed"
    outcome(first)?.let { adapter ->
        // The usual case: Skiko's own choice works. Nothing else is probed and nothing is changed.
        log += "Direct3D expected on ${adapter.name}"
        return GpuSelection(null, adapter.name, emptyList(), log)
    }
    val steered = if (configured != null) null else listOf(GpuPreference.INTEGRATED, GpuPreference.DISCRETE)
        .firstNotNullOfOrNull { pref -> outcome(pref)?.let { pref to it } }
    val hardware = seen.values.filter { !it.software }
    val reasons = hardware.associateWith { rules.reject(it) }
    reasons.forEach { (adapter, reason) -> log += "adapter ${adapter.name}: ${reason ?: "usable for Direct3D"}" }
    val unusable = hardware.filter { reasons[it] != null }.map { it.name }
    val usable = hardware.filter { reasons[it] == null }.map { it.name }
    log += when {
        steered != null -> "setting skiko.gpu.priority=${steered.first.skikoValue} to render with ${steered.second.name}"
        usable.isEmpty() -> "no adapter can run Skiko's Direct3D renderer; Skiko will fall back to OpenGL or software"
        else -> "Skiko will not pick a usable adapter (${usable.joinToString()}); it will fall back to OpenGL or software"
    }
    return GpuSelection(steered?.first, steered?.second?.name, unusable, log, usable)
}

/**
 * Whether the bundled Skiko excludes [name] from Direct3D. Skiko keeps the list internal (`isVideoCardSupported`), so it
 * is read reflectively; null when this Skiko version does not have it.
 */
internal fun skikoExcludesFromDirect3d(name: String): Boolean? = runCatching {
    val method = Class.forName("org.jetbrains.skiko.GraphicsApi_jvmKt")
        .getMethod("isVideoCardSupported", GraphicsApi::class.java, OS::class.java, String::class.java)
    !(method.invoke(null, GraphicsApi.DIRECT3D, OS.Windows, name) as Boolean)
}.getOrNull()

/** Skiko reads the GPU priority from these properties, first one set wins (the last two for backward compatibility). */
private val SKIKO_GPU_PRIORITY_PROPERTIES = listOf("skiko.gpu.priority", "skiko.metal.gpu.priority", "skiko.directx.gpu.priority")

/**
 * Probes the adapters through [list], logs what Skiko's Direct3D renderer will do with them and, when another GPU
 * preference than Skiko's default reaches Direct3D, sets `skiko.gpu.priority`. Must run before the first Compose window:
 * Skiko reads the property when it creates the window's layer. A failed probe is logged and changes nothing (null).
 */
internal fun applyDirect3dGpuSelection(
    list: (GpuPreference) -> List<DxgiAdapter>,
    getProperty: (String) -> String?,
    setProperty: (String, String) -> Unit,
    rules: SkikoDirect3dRules,
    log: (String) -> Unit,
    getEnv: (String) -> String? = System::getenv,
    nanoTime: () -> Long = System::nanoTime,
): GpuSelection? {
    forcedNonDirect3dRenderer(getProperty, getEnv)?.let {
        log("[direct3d] probe skipped: renderer forced to $it")
        return null
    }
    val start = nanoTime()
    try {
        return probeAndApply(list, getProperty, setProperty, rules, log)
    } finally {
        log("[direct3d] probe took ${(nanoTime() - start) / 1_000_000} ms")
    }
}

/** The renderer the user forced (`SKIKO_RENDER_API` or `skiko.renderApi`) when it is not Direct3D, else null. */
internal fun forcedNonDirect3dRenderer(getProperty: (String) -> String?, getEnv: (String) -> String?): String? =
    (getEnv("SKIKO_RENDER_API") ?: getProperty("skiko.renderApi"))?.trim()?.takeIf { it.isNotEmpty() }
        ?.takeUnless { it.equals("DIRECT3D", ignoreCase = true) }

private fun probeAndApply(
    list: (GpuPreference) -> List<DxgiAdapter>,
    getProperty: (String) -> String?,
    setProperty: (String, String) -> Unit,
    rules: SkikoDirect3dRules,
    log: (String) -> Unit,
): GpuSelection? {
    val configured = SKIKO_GPU_PRIORITY_PROPERTIES.firstNotNullOfOrNull(getProperty)
    val selection = try {
        selectDirect3dGpu(list, configured, rules)
    } catch (e: Throwable) {
        log("[direct3d] adapter probe failed: ${e.message ?: e}")
        return null
    }
    selection.log.forEach { log("[direct3d] $it") }
    selection.priority?.let { setProperty(SKIKO_GPU_PRIORITY_PROPERTIES.first(), it.skikoValue) }
    return selection
}

/**
 * A Skiko logger that sends warnings and errors to [sink]. Skiko's default logger prints to stdout, which a packaged
 * Windows app has not got, so its reason for leaving Direct3D (`Fallback to next API`) was lost (#4276).
 */
internal fun skikoLogBridge(sink: (String) -> Unit): org.jetbrains.skiko.SkikoLoggerInterface =
    object : org.jetbrains.skiko.SkikoLoggerInterface {
        override val isTraceEnabled = false
        override val isDebugEnabled = false
        override val isInfoEnabled = false
        override val isWarnEnabled = true
        override val isErrorEnabled = true
        override fun trace(message: String) = Unit
        override fun debug(message: String) = Unit
        override fun info(message: String) = Unit
        override fun trace(t: Throwable, message: String) = Unit
        override fun debug(t: Throwable, message: String) = Unit
        override fun info(t: Throwable, message: String) = Unit
        override fun warn(message: String) = sink("[skiko] $message")
        override fun error(message: String) = sink("[skiko] $message")
        override fun warn(t: Throwable, message: String) = sink("[skiko] $message: $t")
        override fun error(t: Throwable, message: String) = sink("[skiko] $message: $t")
    }
