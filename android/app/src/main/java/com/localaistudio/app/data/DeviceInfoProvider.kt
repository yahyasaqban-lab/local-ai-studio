package com.localaistudio.app.data

import android.app.ActivityManager
import android.content.Context
import android.os.StatFs

class DeviceInfoProvider(private val context: Context) {

    fun getDeviceSpecs(): DeviceSpecs {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)

        val statFs = StatFs(context.filesDir.absolutePath)
        val freeStorage = statFs.availableBytes

        return DeviceSpecs(
            totalRamBytes = memInfo.totalMem,
            availableRamBytes = memInfo.availMem,
            cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
            freeStorageBytes = freeStorage
        )
    }
}
