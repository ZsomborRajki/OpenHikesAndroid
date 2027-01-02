package app.openhikes.core.network

import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink

/** A body OkHttp never sends again by itself after a lost reply, when the first one may have arrived. */
internal class OneShotRequestBody(private val delegate: RequestBody) : RequestBody() {
    override fun contentType(): MediaType? = delegate.contentType()

    override fun contentLength(): Long = delegate.contentLength()

    override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)

    override fun isOneShot(): Boolean = true
}
