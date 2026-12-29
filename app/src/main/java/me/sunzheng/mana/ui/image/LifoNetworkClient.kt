package me.sunzheng.mana.ui.image

import coil3.network.NetworkClient
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse

/**
 * [NetworkClient] decorator that gates outgoing image network requests through a
 * [LifoPermitScheduler], ensuring visible requests run before stale off-screen ones.
 */
internal class LifoNetworkClient(
    private val delegate: NetworkClient,
    private val scheduler: LifoPermitScheduler,
) : NetworkClient {

    override suspend fun <T> executeRequest(
        request: NetworkRequest,
        block: suspend (response: NetworkResponse) -> T,
    ): T = scheduler.withPermit {
        delegate.executeRequest(request, block)
    }
}
