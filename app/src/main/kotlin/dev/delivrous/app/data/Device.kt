package dev.delivrous.app.data

import android.content.Context
import android.os.Build
import dev.delivrous.core.model.Abi
import dev.delivrous.core.model.DeviceProfile

/** This phone, as the engine needs it to pick builds and splits. */
fun deviceProfile(context: Context): DeviceProfile {
    val locales = context.resources.configuration.locales
    return DeviceProfile(
        abis = Build.SUPPORTED_ABIS.mapNotNull(Abi::fromId),
        densityDpi = context.resources.displayMetrics.densityDpi,
        sdkInt = Build.VERSION.SDK_INT,
        locales = (0 until locales.size()).map { locales[it].toLanguageTag() },
    )
}
