package io.github.axtraplugins.ryzumi.ytmusic

import frb.axtra.network.NetworkSource
import frb.axtra.network.NetworkSourceProvider
import io.github.axtraplugins.ryzumi.ytmusic.config.PrefsYtMusicConfig
import io.github.axtraplugins.ryzumi.ytmusic.update.PluginUpdateNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Exported ContentProvider discovered by Axtra MP via `frb.axtra.network.action.SOURCE`.
 */
class YtMusicSourceProvider : NetworkSourceProvider() {
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun createSource(): NetworkSource {
        val appContext = requireNotNull(context).applicationContext
        backgroundScope.launch {
            runCatching { PluginUpdateNotifier.checkAndNotifyInBackground(appContext) }
        }
        val config = PrefsYtMusicConfig(appContext)
        return YtMusicNetworkSource(config)
    }
}
