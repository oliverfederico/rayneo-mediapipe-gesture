package com.google.mediapipe.examples.gesturerecognizer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import java.io.File
import kotlin.math.max

class SystemMonitor(private val context: Context) {
    var batteryTemp = 0f
        private set
    var batteryLevel = 0
        private set
    var isCharging = false
        private set
        
    var detailedCpuTemps: Map<String, Float> = emptyMap()
        private set

    private var lastCpuTemp = -1f
    private var lastGpuTemp = -1f
    private var lastCpuTempCheckTime = 0L

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            batteryLevel = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            batteryTemp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
            
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        }
    }

    fun start() {
        context.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }

    fun stop() {
        context.unregisterReceiver(batteryReceiver)
    }

    fun getThermalStatusString(): String {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return when (powerManager.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "NONE"
            PowerManager.THERMAL_STATUS_LIGHT -> "LGT"
            PowerManager.THERMAL_STATUS_MODERATE -> "MOD"
            PowerManager.THERMAL_STATUS_SEVERE -> "SEV"
            PowerManager.THERMAL_STATUS_CRITICAL -> "CRI"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "EMG"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "SD"
            else -> "UNK"
        }
    }

    fun getThrottledCpuTemperature(): Float {
        val now = System.currentTimeMillis()
        if (now - lastCpuTempCheckTime > 2000) {
            lastCpuTempCheckTime = now
            readCpuTemperatureFromSysFs()
        }
        return lastCpuTemp
    }

    fun getThrottledGpuTemperature(): Float {
        // Updated alongside CPU in the same throttled function
        return lastGpuTemp
    }

    private fun readCpuTemperatureFromSysFs() {
        var currentMaxCpuTemp = -1f
        var currentMaxGpuTemp = -1f
        val newDetailedTemps = mutableMapOf<String, Float>()
        
        try {
            val dir = File("/sys/class/thermal/")
            if (dir.exists()) {
                val zones = dir.listFiles { file -> file.name.startsWith("thermal_zone") }
                if (zones != null) {
                    for (zone in zones) {
                        val typeFile = File(zone, "type")
                        val tempFile = File(zone, "temp")
                        if (typeFile.exists() && tempFile.exists()) {
                            val type = typeFile.readText().trim().lowercase()
                            
                            val isCpu = type.startsWith("cpu")
                            val isGpu = type.startsWith("gpuss")
                            
                            // We only care about exactly cpu and gpu nodes as specified
                            if (isCpu || isGpu) {
                                val tempRaw = tempFile.readText().trim().toFloatOrNull()
                                if (tempRaw != null) {
                                    val tempC = if (tempRaw > 1000) tempRaw / 1000f else tempRaw
                                    if (tempC > 0 && tempC < 150) {
                                        if (isCpu) {
                                            currentMaxCpuTemp = max(currentMaxCpuTemp, tempC)
                                        }
                                        if (isGpu) {
                                            currentMaxGpuTemp = max(currentMaxGpuTemp, tempC)
                                        }
                                        
                                        // Save them all for the detailed view
                                        newDetailedTemps[type] = tempC
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Permission denied or file not found; ignore
        }
        
        // Sort the map keys so cpu-0 comes before gpuss-0
        detailedCpuTemps = newDetailedTemps.toSortedMap()
        lastCpuTemp = currentMaxCpuTemp
        lastGpuTemp = currentMaxGpuTemp
    }
}
