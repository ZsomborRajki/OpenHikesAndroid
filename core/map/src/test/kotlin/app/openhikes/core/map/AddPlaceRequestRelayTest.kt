package app.openhikes.core.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AddPlaceRequestRelayTest {
    @Test
    fun startsWithNothingPending() {
        assertThat(AddPlaceRequestRelay().pendingRequest.value).isNull()
    }

    @Test
    fun eachRequestGetsAFreshTokenSoRepeatedTapsAreSeenAsNewRequests() {
        val relay = AddPlaceRequestRelay()

        relay.requestAddPlace()
        val first = checkNotNull(relay.pendingRequest.value)
        relay.consume(first)
        relay.requestAddPlace()
        val second = checkNotNull(relay.pendingRequest.value)

        assertThat(second).isNotEqualTo(first)
    }

    @Test
    fun consumingClearsOnlyTheRequestItNames() {
        val relay = AddPlaceRequestRelay()
        relay.requestAddPlace()
        val handled = checkNotNull(relay.pendingRequest.value)
        relay.requestAddPlace()
        val newer = checkNotNull(relay.pendingRequest.value)

        // A late acknowledgement of the superseded request must not swallow the newer tap.
        relay.consume(handled)
        assertThat(relay.pendingRequest.value).isEqualTo(newer)

        relay.consume(newer)
        assertThat(relay.pendingRequest.value).isNull()
    }
}
