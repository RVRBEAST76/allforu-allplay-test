package com.allforu

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AllPlayPlugin : Plugin() {
    override fun load(context: Context) {
        try {
            AllPlayProvider.appContext = context.applicationContext
        } catch (_: Exception) {
        }
        try {
            openSettings = { ctx -> AllPlaySettings.show(ctx) }
        } catch (_: Exception) {
        }
        try {
            AllPlayEngine.register(MovieBoxSourceAdapter(context))
            AllPlayEngine.register(LaMovieSourceAdapter(context))
            AllPlayEngine.register(WebDiscoverySource(context))
            AllPlayEngine.register(InstalledProvidersSource(context))
            AllPlayEngine.register(VidSrcSource(context))
        } catch (_: Exception) {
        }
        registerMainAPI(AllPlayProvider())
    }
}
