package app.tiviate.data.account

/**
 * The hand-written part of one settings catalog entry (docs/BOX_SETTINGS.md in the server repo): what the code cannot
 * say by itself. The key, its scope, its type and its default come from the code (see [SettingsCatalog]).
 *
 * [group] and [label]: the English words the Settings screen uses (its section, and the row's title). [hint]: one short
 * sentence or empty. [min] and [max]: the range a number may take, when it has one. [restart]: when a change takes
 * effect ("none": at once, "channel": at the next channel or programme, "app": when Sedate TV starts again).
 * [copy]: false for settings a preset must not carry to another box (folders, recording rules, this box's own state).
 * [enumEntries]: the Kotlin enum a string setting stores the name of; the options come from its entries, labelled by
 * their English words when the enum is [app.tiviate.data.Labelled], else by [optionLabels], else by the name.
 * [optionLabels]: labels by stored value, for an enum without English words or a string that takes a fixed set of values.
 * [json]: a structured value the manager shows as read-only text.
 */
internal class CatalogMeta(
    val group: String,
    val label: String,
    val hint: String = "",
    val min: Number? = null,
    val max: Number? = null,
    val restart: String = RESTART_NONE,
    val copy: Boolean = true,
    val enumEntries: List<Enum<*>>? = null,
    val optionLabels: Map<String, String>? = null,
    val json: Boolean = false,
) {
    companion object {
        const val RESTART_NONE = "none"
        const val RESTART_CHANNEL = "channel"
        const val RESTART_APP = "app"
    }
}
