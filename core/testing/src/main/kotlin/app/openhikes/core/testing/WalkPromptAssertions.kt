package app.openhikes.core.testing

import app.openhikes.core.model.EndWalkForRecordingPromptState

val EndWalkForRecordingPromptState.isShowingDialog: Boolean
    get() = askedWalk != null && (isAsking || isRefused)
