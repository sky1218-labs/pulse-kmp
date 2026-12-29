package dev.pulse.kmp.data

/**
 * Pure queue diff: the smallest edit script that turns one queue into
 * another, so the player can apply remove/insert/move/replace to single
 * items instead of rebuilding the whole playlist (docs/DECISIONS.md (ap)).
 * Rebuilding via setMediaItems + seek + prepare audibly pauses the current
 * track and flashes the UI even when the deleted track was not playing.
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
        fun keys(items: List<T>): List<String> {
            val seen = mutableMapOf<String, Int>()
            return items.map { item ->
                val id = idOf(item)
                val occurrence = seen.getOrElse(id) { 0 }
                seen[id] = occurrence + 1
                "$id#$occurrence"
            }
        }
        val oldKeys = keys(old)
        val newKeys = keys(new)
        val newKeySet = newKeys.toSet()
        val ops = mutableListOf<Op<T>>()
        val working = old.toMutableList()
        val workingKeys = oldKeys.toMutableList()

        // Removals first, descending so earlier indices stay valid.
        for (i in workingKeys.indices.reversed()) {
            if (workingKeys[i] !in newKeySet) {
                ops += Op.Remove(i)
                working.removeAt(i)
                workingKeys.removeAt(i)
            }
        }
        // Walk the target order: move the wanted item here, or insert it.
        for (i in new.indices) {
            if (i >= working.size) {
                ops += Op.Insert(i, new[i])
                working.add(i, new[i])
                workingKeys.add(i, newKeys[i])
                continue
            }
            if (workingKeys[i] != newKeys[i]) {
                val from = workingKeys.indexOf(newKeys[i])
                if (from > i) {
                    ops += Op.Move(from, i)
                    working.add(i, working.removeAt(from))
                    workingKeys.add(i, workingKeys.removeAt(from))
                } else {
                    ops += Op.Insert(i, new[i])
                    working.add(i, new[i])
                    workingKeys.add(i, newKeys[i])
                }
            }
            if (working[i] != new[i]) {
                ops += Op.Replace(i, new[i])
                working[i] = new[i]
            }
        }
        return ops
    }
}
