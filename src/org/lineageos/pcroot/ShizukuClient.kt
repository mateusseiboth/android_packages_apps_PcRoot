package org.lineageos.pcroot

import android.content.Context
import android.os.Bundle
import org.lineageos.pcroot.core.ShizukuState

/** The manager's side of Shizuku, for any user: every call goes to RootStateProvider, which knows the user. */
class ShizukuClient(private val context: Context) {
    fun readState(): ShizukuState {
        val result = RootCalls.call(context, RootStateProvider.METHOD_GET_SHIZUKU) ?: return ShizukuState.ABSENT
        return ShizukuState(
            result.getBoolean(RootStateProvider.KEY_INSTALLED),
            result.getBoolean(RootStateProvider.KEY_RUNNING),
            result.getBoolean(RootStateProvider.KEY_BOOT),
        )
    }

    fun start(): Boolean =
        RootCalls.call(context, RootStateProvider.METHOD_START_SHIZUKU)?.getBoolean(RootStateProvider.KEY_STARTED) ?: false

    fun setStartAtBoot(isOn: Boolean) {
        RootCalls.call(context, RootStateProvider.METHOD_SET_SHIZUKU_BOOT, Bundle().apply {
            putBoolean(RootStateProvider.KEY_BOOT, isOn)
        })
    }
}
