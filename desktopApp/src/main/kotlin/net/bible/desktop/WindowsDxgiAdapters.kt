package net.bible.desktop

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Lists the DXGI adapters the way Skiko's Direct3D redrawer enumerates them (`IDXGIFactory6::EnumAdapterByGpuPreference`)
 * and probes their Direct3D 12 feature levels on demand, through plain COM vtable calls (#4276). Windows only.
 */
internal object WindowsDxgiAdapters {
    private val IID_IDXGIFactory6 = guid("c1b6694f-ff09-44a9-b03c-77900a0a1d17")
    private val IID_IDXGIAdapter1 = guid("29038f61-3839-4626-91fd-086879011a05")
    private val IID_ID3D12Device = guid("189819f1-1db6-4b57-be54-1821339b85f7")

    private const val RELEASE = 2
    private const val ADAPTER1_GET_DESC1 = 10
    private const val FACTORY4_ENUM_ADAPTER_BY_LUID = 26
    private const val FACTORY6_ENUM_ADAPTER_BY_GPU_PREFERENCE = 29
    private const val DESC1_SIZE = 320 // DXGI_ADAPTER_DESC1 is 312 bytes on x64
    private const val DESC1_LUID_OFFSET = 296L
    private const val DESC1_FLAGS_OFFSET = 304L
    private const val DXGI_ADAPTER_FLAG_SOFTWARE = 2

    /**
     * Adapters in [preference] order, read with `GetDesc1` only; a feature level is probed when first asked for (on the
     * adapter found again by its LUID) and cached. Throws when DXGI 1.6 (Windows 10 1803+) is unavailable.
     */
    fun list(preference: GpuPreference): List<DxgiAdapter> = withFactory { factory ->
        val adapters = mutableListOf<DxgiAdapter>()
        var index = 0
        while (true) {
            val adapterRef = PointerByReference()
            val hr = call(factory, FACTORY6_ENUM_ADAPTER_BY_GPU_PREFERENCE, index, preference.dxgiValue, IID_IDXGIAdapter1, adapterRef)
            if (hr < 0) break // DXGI_ERROR_NOT_FOUND ends the list
            val adapter = adapterRef.value
            try {
                val desc = Memory(DESC1_SIZE.toLong()).also { it.clear() }
                check(call(adapter, ADAPTER1_GET_DESC1, desc) >= 0) { "GetDesc1 failed" }
                val luid = desc.getLong(DESC1_LUID_OFFSET)
                adapters += DxgiAdapter(
                    name = desc.getWideString(0),
                    software = desc.getInt(DESC1_FLAGS_OFFSET) and DXGI_ADAPTER_FLAG_SOFTWARE != 0,
                    id = luid,
                    probe = { level -> supports(luid, level) },
                )
            } finally {
                call(adapter, RELEASE)
            }
            index++
        }
        adapters
    }

    private val levelCache = mutableMapOf<Pair<Long, D3dFeatureLevel>, Boolean>()

    /** `D3D12CreateDevice(adapter, level, ID3D12Device, null)`: a support check only; no device is created. */
    private fun supports(luid: Long, level: D3dFeatureLevel): Boolean = synchronized(levelCache) {
        levelCache.getOrPut(luid to level) {
            val createDevice = NativeLibrary.getInstance("d3d12").getFunction("D3D12CreateDevice")
            withFactory { factory ->
                val adapterRef = PointerByReference()
                // LUID is an 8-byte struct, passed by value in one register on x64.
                if (call(factory, FACTORY4_ENUM_ADAPTER_BY_LUID, luid, IID_IDXGIAdapter1, adapterRef) < 0) return@withFactory false
                val adapter = adapterRef.value
                try {
                    createDevice.invokeInt(arrayOf(adapter, level.code, IID_ID3D12Device, Pointer.NULL)) >= 0
                } finally {
                    call(adapter, RELEASE)
                }
            }
        }
    }

    private fun <T> withFactory(block: (Pointer) -> T): T {
        val factoryRef = PointerByReference()
        val createFactory = NativeLibrary.getInstance("dxgi").getFunction("CreateDXGIFactory1")
        check(createFactory.invokeInt(arrayOf(IID_IDXGIFactory6, factoryRef)) >= 0) { "IDXGIFactory6 unavailable" }
        val factory = factoryRef.value
        try {
            return block(factory)
        } finally {
            call(factory, RELEASE)
        }
    }

    private fun call(obj: Pointer, slot: Int, vararg args: Any): Int {
        val vtable = obj.getPointer(0)
        val fn = Function.getFunction(vtable.getPointer(slot.toLong() * Native.POINTER_SIZE))
        return fn.invokeInt(arrayOf(obj, *args))
    }

    private fun guid(text: String): Memory = Memory(16).also { it.write(0, guidBytes(text), 0, 16) }

    /** A GUID as Windows lays it out in memory: Data1-3 little-endian, Data4 as written. */
    internal fun guidBytes(text: String): ByteArray {
        val uuid = UUID.fromString(text)
        val msb = uuid.mostSignificantBits
        val buffer = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt((msb ushr 32).toInt())
            .putShort((msb ushr 16).toShort())
            .putShort(msb.toShort())
            .order(ByteOrder.BIG_ENDIAN)
            .putLong(uuid.leastSignificantBits)
        return buffer.array()
    }
}
