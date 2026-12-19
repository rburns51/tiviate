package app.tiviate

import app.tiviate.data.UiStyle

/**
 * Sedate TV (gradle -Psedate) starts in the Minimalist style, from the very first frame of a fresh install; Settings →
 * Appearance → Style still offers Classic. Tiviate and TVphile builds start in Classic, as before.
 */
object SedateLook {
    /** The style when none is saved yet. */
    val DEFAULT_UI_STYLE: UiStyle = defaultUiStyle(BuildConfig.SEDATE)

    internal fun defaultUiStyle(sedate: Boolean): UiStyle = if (sedate) UiStyle.MINIMALIST else UiStyle.CLASSIC
}
