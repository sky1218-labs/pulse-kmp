package dev.pulse.kmp.data

/**
 * Smallest edit script between two queues, so the player applies
 * single-item remove/insert/move/replace instead of rebuilding the
 * playlist, which audibly pauses playback (DECISIONS (ap)).
 */
object QueueDiff {

    sealed interface Op<out T> {
        data class Remove(val index: Int) : Op<Nothing>
        data class Insert<T>(val index: Int, val item: T) : Op<T>
        data class Move(val fromIndex: Int, val toIndex: Int) : Op<Nothing>
        data class Replace<T>(val index: Int, val item: T) : Op<T>
    }

    /**
     * Ops that transform [old] into [new], applied in order. Items are
     * identified by [idOf]; duplicate ids are matched by occurrence, so the
     * script is still exact. An item present in both with changed fields
     * becomes a [Op.Replace]; unchanged items produce no op at all.
     */
    fun <T> diff(old: List<T>, new: List<T>, idOf: (T) -> String): List<Op<T>> {
        fun occurrenceKeys(items: List<T>): List<String> {
            val occurrenceCounts = mutableMapOf<String, Int>()
            return items.map { item ->
                val id = idOf(item)
                val occurrence = occurrenceCounts.getOrElse(id) { 0 }
                occurrenceCounts[id] = occurrence + 1
                "$id#$occurrence"
            }
        }
        val oldKeys = occurrenceKeys(old)
        val newKeys = occurrenceKeys(new)
        val newKeySet = newKeys.toSet()
        val ops = mutableListOf<Op<T>>()
        val working = old.toMutableList()
        val workingKeys = oldKeys.toMutableList()

        // Removals first, descending so earlier indices stay valid.
        for (index in workingKeys.indices.reversed()) {
            if (workingKeys[index] !in newKeySet) {
                ops += Op.Remove(index)
                working.removeAt(index)
                workingKeys.removeAt(index)
            }
        }
        // Walk the target order: move the wanted item here, or insert it.
        for (index in new.indices) {
            if (index >= working.size) {
                ops += Op.Insert(index, new[index])
                working.add(index, new[index])
                workingKeys.add(index, newKeys[index])
                continue
            }
            if (workingKeys[index] != newKeys[index]) {
                val fromIndex = workingKeys.indexOf(newKeys[index])
                if (fromIndex > index) {
                    ops += Op.Move(fromIndex, index)
                    working.add(index, working.removeAt(fromIndex))
                    workingKeys.add(index, workingKeys.removeAt(fromIndex))
                } else {
                    ops += Op.Insert(index, new[index])
                    working.add(index, new[index])
                    workingKeys.add(index, newKeys[index])
                }
            }
            if (working[index] != new[index]) {
                ops += Op.Replace(index, new[index])
                working[index] = new[index]
            }
        }
        return ops
    }
}
