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
 * and probes each one's highest Direct3D 12 feature level, through plain COM vtable calls (#4276). Windows only.
 *
 * `D3D12CreateDevice` with a null output only checks support and creates no device.
 */
internal object WindowsDxgiAdapters {
    private val IID_IDXGIFactory6 = guid("c1b6694f-ff09-44a9-b03c-77900a0a1d17")
    private val IID_IDXGIAdapter1 = guid("29038f61-3839-4626-91fd-086879011a05")
    private val IID_ID3D12Device = guid("189819f1-1db6-4b57-be54-1821339b85f7")

    private const val RELEASE = 2
    private const val ADAPTER1_GET_DESC1 = 10
    private const val FACTORY6_ENUM_ADAPTER_BY_GPU_PREFERENCE = 29
    private const val DESC1_SIZE = 320 // DXGI_ADAPTER_DESC1 is 312 bytes on x64
    private const val DESC1_FLAGS_OFFSET = 304L
    private const val DXGI_ADAPTER_FLAG_SOFTWARE = 2

    /** Adapters in [preference] order; throws when DXGI 1.6 (Windows 10 1803+) or D3D12 is unavailable. */
    fun list(preference: GpuPreference): List<DxgiAdapter> {
        val dxgi = NativeLibrary.getInstance("dxgi")
        val d3d12 = NativeLibrary.getInstance("d3d12")
        val createFactory = dxgi.getFunction("CreateDXGIFactory1")
        val createDevice = d3d12.getFunction("D3D12CreateDevice")
        val factoryRef = PointerByReference()
        check(createFactory.invokeInt(arrayOf(IID_IDXGIFactory6, factoryRef)) >= 0) { "IDXGIFactory6 unavailable" }
        val factory = factoryRef.value
        try {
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
                    val level = D3dFeatureLevel.entries.reversed().firstOrNull { level ->
                        createDevice.invokeInt(arrayOf(adapter, level.code, IID_ID3D12Device, Pointer.NULL)) >= 0
                    }
                    adapters += DxgiAdapter(
                        name = desc.getWideString(0),
                        software = desc.getInt(DESC1_FLAGS_OFFSET) and DXGI_ADAPTER_FLAG_SOFTWARE != 0,
                        maxD3d12Level = level,
                    )
                } finally {
                    call(adapter, RELEASE)
                }
                index++
            }
            return adapters
        } finally {
            call(factory, RELEASE)
        }
    }

    private fun call(obj: Pointer, slot: Int, vararg args: Any): Int {
        val vtable = obj.getPointer(0)
        val fn = Function.getFunction(vtable.getPointer(slot.toLong() * Native.POINTER_SIZE))
        return fn.invokeInt(arrayOf(obj, *args))
    }

    private fun guid(text: String): Memory {
        val uuid = UUID.fromString(text)
        val msb = uuid.mostSignificantBits
        val buffer = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt((msb ushr 32).toInt())
            .putShort((msb ushr 16).toShort())
            .putShort(msb.toShort())
            .order(ByteOrder.BIG_ENDIAN)
            .putLong(uuid.leastSignificantBits)
        return Memory(16).also { it.write(0, buffer.array(), 0, 16) }
    }
}
