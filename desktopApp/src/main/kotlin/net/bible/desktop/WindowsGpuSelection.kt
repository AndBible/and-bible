package net.bible.desktop

import org.jetbrains.skiko.GraphicsApi
import org.jetbrains.skiko.OS

/** A Direct3D feature level, as `D3D_FEATURE_LEVEL` encodes it. */
internal enum class D3dFeatureLevel(val code: Int, val label: String) {
    FL_11_0(0xb000, "11_0"), FL_11_1(0xb100, "11_1"), FL_12_0(0xc000, "12_0"), FL_12_1(0xc100, "12_1"),
}

/** One DXGI adapter: its name, the software flag and the highest Direct3D 12 feature level it supports (null: none). */
internal data class DxgiAdapter(val name: String, val software: Boolean, val maxD3d12Level: D3dFeatureLevel?)

/** Skiko's `GpuPriority`; [dxgiValue] is the matching `DXGI_GPU_PREFERENCE`, [skikoValue] the `skiko.gpu.priority` value. */
internal enum class GpuPreference(val dxgiValue: Int, val skikoValue: String) {
    AUTO(0, "auto"), INTEGRATED(1, "integrated"), DISCRETE(2, "discrete"),
}

/**
 * How the bundled Skiko (0.144.6, `directXRedrawer.cc`) picks and opens a Direct3D adapter. `chooseAdapter` takes the
 * first adapter in the preference order that creates a D3D12 device at [chooseLevel], is not a software adapter and is
 * not on Skiko's own exclusion list ([isExcluded]). `createDirectXDevice` then needs [deviceLevel] on that one adapter;
 * when it fails Skiko does not try the next adapter but falls back to OpenGL, which WebView2 cannot show through (#4276).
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
        adapter.maxD3d12Level == null -> "no Direct3D 12"
        adapter.maxD3d12Level < level -> "Direct3D 12 feature level ${adapter.maxD3d12Level.label}, Skiko needs ${level.label}"
        isExcluded(adapter.name) -> "excluded by Skiko for Direct3D"
        else -> null
    }
}

/**
 * The outcome of [selectDirect3dGpu]: the [priority] to set before the first window (null: leave Skiko's choice), the
 * adapter Skiko will then render with ([direct3dAdapter]; null when Skiko will not get Direct3D), the hardware adapters
 * that cannot be used, and lines for the log.
 */
internal data class GpuSelection(
    val priority: GpuPreference?,
    val direct3dAdapter: String?,
    val unusableAdapters: List<String>,
    val log: List<String>,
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
    val seen = linkedMapOf<String, DxgiAdapter>()
    fun outcome(preference: GpuPreference): DxgiAdapter? {
        val ordered = adaptersFor(preference)
        ordered.forEach { seen.putIfAbsent(it.name, it) }
        val pick = rules.choose(ordered)
        val works = pick != null && rules.canCreateDevice(pick)
        log += "gpu ${preference.skikoValue}: " + when {
            pick == null -> "no adapter Skiko accepts"
            works -> "${pick.name} (Direct3D 12 ${pick.maxD3d12Level?.label})"
            else -> "${pick.name} fails: ${rules.reject(pick)}"
        }
        return pick?.takeIf { works }
    }

    val configured = configuredPriority?.let { value -> GpuPreference.entries.firstOrNull { it.skikoValue == value } }
    val chosen: Pair<GpuPreference?, DxgiAdapter?> = if (configured != null) {
        log += "gpu priority ${configured.skikoValue} configured; not changed"
        null to outcome(configured)
    } else {
        val auto = outcome(GpuPreference.AUTO)
        if (auto != null) null to auto else {
            listOf(GpuPreference.INTEGRATED, GpuPreference.DISCRETE)
                .firstNotNullOfOrNull { pref -> outcome(pref)?.let { pref to it } } ?: (null to null)
        }
    }
    val hardware = seen.values.filter { !it.software }
    hardware.forEach { adapter -> log += "adapter ${adapter.name}: " + (rules.reject(adapter) ?: "usable for Direct3D") }
    val unusable = hardware.filter { rules.reject(it) != null }.map { it.name }
    val (priority, adapter) = chosen
    log += when {
        adapter == null -> "no adapter can run Skiko's Direct3D renderer; Skiko will fall back to OpenGL or software"
        priority != null -> "setting skiko.gpu.priority=${priority.skikoValue} to render with ${adapter.name}"
        else -> "Direct3D expected on ${adapter.name}"
    }
    return GpuSelection(priority, adapter?.name, unusable, log)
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
