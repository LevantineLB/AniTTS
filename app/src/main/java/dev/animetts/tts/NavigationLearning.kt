package dev.animetts.tts

import java.io.ByteArrayOutputStream

/** Captures only complete, successful requests. No second inference pass or speculative replay. */
internal class NavigationLearning(val key: NavigationClipStore.Key) {
    private var data: ByteArrayOutputStream? = ByteArrayOutputStream()
    fun offer(bytes: ByteArray) {
        val out = data ?: return
        if (bytes.size > minOf(key.identity.sampleRate * 60, NavigationClipStore.MAX_CLIP_BYTES) - out.size()) {
            data = null
        } else out.write(bytes)
    }

    fun finish(store: NavigationClipStore, record: RequestRecord, limit: Long, cancelled: () -> Boolean): Boolean {
        val pcm = data ?: return false
        data = null
        if (!record.success || record.source == "Offline fallback" || pcm.size() == 0 || cancelled()) return false
        return store.put(key, NavigationClipStore.Kind.LEARNED, pcm.toByteArray(), limit,
            "instruction", "Complete instruction", cancelled)
    }

    companion object {
        const val CONTEXT = "complete-instruction-v1"
        fun key(identity: NavigationClipStore.Identity, text: String, profileSettings: String) =
            NavigationClipStore.Key(identity, NavigationClipStore.referenceIdentity(text, profileSettings), CONTEXT)
    }
}

internal fun navigationMiss(segment: NavigationSegment, pending: Boolean = false): String = when {
    pending -> "unapproved named recording"
    segment is NavigationSegment.Dynamic -> "missing named clause"
    segment.distance != null -> "missing distance clause"
    else -> "missing maneuver clause"
}
