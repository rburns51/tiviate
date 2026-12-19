package app.tiviate

/**
 * The app's name: Tiviate, or TVphile in the Google Play build (gradle -Pplay: the same code under Play's own name, icon
 * and package). The texts say "Tiviate"; [branded] puts the build's own name in, in every language.
 */
val APP_NAME: String = if (BuildConfig.PLAY) "TVphile" else if (BuildConfig.SEDATE) SedateText.NAME else "Tiviate"

/** Sedate TV: the name in backups, their folder and the User-Agent stays Tiviate's, so data and requests are unchanged. */
val DATA_NAME: String = if (BuildConfig.PLAY) "TVphile" else "Tiviate"

/** Every name the app has had: a backup from any of them restores (Couchwave TV was the Play build's first name). */
val APP_NAMES = listOf("Tiviate", "TVphile", "Couchwave")

fun branded(text: String, english: String = text): String = if (BuildConfig.PLAY) text.replace("Tiviate", APP_NAME)
    else if (BuildConfig.SEDATE) SedateText.brand(text, english, app.tiviate.ui.I18n.current) else text
