package com.maxrave.data.mediaservice

import com.maxrave.domain.mediaservice.handler.QueueData

/** A search/share seed is already playable before its first related batch exists. */
internal fun QueueData.initializeRadioSeed(requestedId: String, playingId: String?): QueueData {
    if (queueState != QueueData.StateSource.STATE_CREATED ||
        data.listTracks.size != 1 || requestedId != playingId ||
        data.listTracks.single().videoId != requestedId) return this
    return copy(queueState = QueueData.StateSource.STATE_INITIALIZED)
}
