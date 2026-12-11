package com.robustbluetoothheadsetvoicenotes

import com.facebook.react.ReactActivity
import com.facebook.react.ReactActivityDelegate
import com.facebook.react.defaults.DefaultNewArchitectureEntryPoint.fabricEnabled
import com.facebook.react.defaults.DefaultReactActivityDelegate

/** Android host. Runtime permissions are requested from explicit JS actions. */
class MainActivity : ReactActivity() {
    override fun getMainComponentName(): String = "RobustBluetoothHeadsetVoiceNotes"

    override fun createReactActivityDelegate(): ReactActivityDelegate =
        DefaultReactActivityDelegate(this, mainComponentName, fabricEnabled)
}
