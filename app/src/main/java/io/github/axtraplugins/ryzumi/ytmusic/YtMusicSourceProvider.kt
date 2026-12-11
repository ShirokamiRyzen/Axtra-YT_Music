package io.github.axtraplugins.ryzumi.ytmusic

import frb.axtra.network.NetworkSource
import frb.axtra.network.NetworkSourceProvider
import io.github.axtraplugins.ryzumi.ytmusic.config.PrefsYtMusicConfig

/**
 * Exported ContentProvider discovered by Axtra MP via `frb.axtra.network.action.SOURCE`.
 */
class YtMusicSourceProvider : NetworkSourceProvider() {
    override fun createSource(): NetworkSource {
        val appContext = requireNotNull(context).applicationContext
        val config = PrefsYtMusicConfig(appContext)
        return YtMusicNetworkSource(config)
    }
}
