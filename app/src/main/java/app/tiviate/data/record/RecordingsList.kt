package app.tiviate.data.record

import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus

/** Sedate TV: the Recordings screen's order (remembered in the settings) and its select mode for deleting several at once. */
object RecordingsList {

    enum class Sort(val english: String) {
        NEWEST("Newest"), OLDEST("Oldest"), NAME("Name"), SIZE("Size");

        fun next(): Sort = entries[(ordinal + 1) % entries.size]

        companion object {
            fun parse(name: String?): Sort = entries.firstOrNull { it.name == name } ?: NEWEST
        }
    }

    private fun active(r: RecordingEntity) = r.status == RecordingStatus.RECORDING || r.status == RecordingStatus.SCHEDULED

    /** What is recording now and what is to come stay on top, soonest first; the rest follow in [sort]'s order. */
    fun sorted(list: List<RecordingEntity>, sort: Sort): List<RecordingEntity> {
        val (now, rest) = list.partition(::active)
        val newest = compareByDescending<RecordingEntity> { it.startMs }
        val order = when (sort) {
            Sort.NEWEST -> newest
            Sort.OLDEST -> compareBy { it.startMs }
            Sort.NAME -> compareBy<RecordingEntity, String>(String.CASE_INSENSITIVE_ORDER) { it.title }.then(newest)
            Sort.SIZE -> compareByDescending<RecordingEntity> { it.bytes }.then(newest)
        }
        return now.sortedBy { it.startMs } + rest.sortedWith(order)
    }

    /** One still being made can't be ticked: it is stopped first, as its own Delete is hidden too. */
    fun selectable(r: RecordingEntity): Boolean = r.status != RecordingStatus.RECORDING

    fun toggle(selected: Set<Long>, r: RecordingEntity): Set<Long> = when {
        r.id in selected -> selected - r.id
        selectable(r) -> selected + r.id
        else -> selected
    }

    /** "Select all": ticks every one that can go; when they all are ticked already, clears. */
    fun toggleAll(selected: Set<Long>, list: List<RecordingEntity>): Set<Long> {
        val all = list.filter(::selectable).mapTo(LinkedHashSet()) { it.id }
        return if (selected.containsAll(all)) emptySet() else all
    }

    /** The ticked ones still listed and still deletable (one may have started recording meanwhile). */
    fun stillSelected(selected: Set<Long>, list: List<RecordingEntity>): Set<Long> =
        list.filter { it.id in selected && selectable(it) }.mapTo(LinkedHashSet()) { it.id }
}
