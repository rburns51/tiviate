package app.tiviate.player

import app.tiviate.data.db.ChannelEntity

/**
 * Sedate TV (reddit-fixes, report B2): applies [ExternalRoute] in [PlayerController.tune]. Kept out of the controller
 * so its own code changes by one line there.
 */
internal object ExternalHandOff {
    /** True when [channel] does not play in Tiviate's own player (it went to the other player, or waits for the viewer). */
    fun route(c: PlayerController, channel: ChannelEntity, userAgent: String?, origin: TuneOrigin): Boolean {
        val handedOut = c.handedOut?.sameAs(channel) == true
        when (ExternalRoute.decide(c.alwaysExternal, origin, handedOut)) {
            ExternalRoute.Route.INTERNAL -> {
                c.outside.value = null
                c.handedOut = null
                return false
            }
            ExternalRoute.Route.HOLD -> {
                val why = if (origin == TuneOrigin.RESUME) Outside.Why.RETURNED else Outside.Why.START
                app.tiviate.data.EventLog.note("Player", "Always open channels in another player: ${channel.name} waits for the viewer (${why.name.lowercase()}), nothing plays here")
                c.showOutside(channel, Outside(channel, why, userAgent))
                return true
            }
            ExternalRoute.Route.EXTERNAL -> {
                // A recording holds the line's last connection: the other player would knock it off (the viewer is told).
                if (c.recordingHoldsLine(channel)) return true
                c.showOutside(channel, Outside(channel, Outside.Why.OPENED, userAgent))
                if (ExternalPlayer.open(c.appContext, channel.streamUrl, channel.name, useRemembered = true)) {
                    c.handedOut = channel
                    app.tiviate.data.EventLog.note("Player", "Always open channels in another player: ${channel.name} handed to ${ExternalPlayer.remembered(c.appContext) ?: "the player picker"}")
                } else {
                    c.outside.value = Outside(channel, Outside.Why.NO_PLAYER, userAgent)
                    app.tiviate.data.EventLog.note("Player", "Always open channels in another player: no other video player is installed")
                }
                return true
            }
        }
    }

    /** The other player's name for the card's button, or null when none was picked yet (the picker then asks). */
    fun playerName(context: android.content.Context): String? {
        val pkg = ExternalPlayer.remembered(context) ?: return null
        return runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}
