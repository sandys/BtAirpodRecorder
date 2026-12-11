package com.robustbluetoothheadsetvoicenotes.rn

import com.facebook.react.ReactPackage
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.uimanager.ViewManager

/** Registers [RobustBluetoothHeadsetVoiceNotesModule] with the React Native runtime. */
class RobustBluetoothHeadsetVoiceNotesPackage : ReactPackage {
    override fun createNativeModules(
        reactContext: ReactApplicationContext,
    ): List<NativeModule> = listOf(RobustBluetoothHeadsetVoiceNotesModule(reactContext))

    override fun createViewManagers(
        reactContext: ReactApplicationContext,
    ): List<ViewManager<*, *>> = emptyList()
}
