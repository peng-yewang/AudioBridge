package io.audiobridge.androidapp.network

data class TransportConfig(
    val host: String,
    val port: Int,
    val connectTimeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
    val handshakeTimeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
) {
    init {
        require(host.isNotBlank()) { "Host must not be blank" }
        require(port in 1..65_535) { "Port must be between 1 and 65535" }
        require(connectTimeoutMillis in 1..MAX_TIMEOUT_MILLIS) {
            "Connect timeout must be between 1 and $MAX_TIMEOUT_MILLIS milliseconds"
        }
        require(handshakeTimeoutMillis in 1..MAX_TIMEOUT_MILLIS) {
            "Handshake timeout must be between 1 and $MAX_TIMEOUT_MILLIS milliseconds"
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 3_000
        const val MAX_TIMEOUT_MILLIS = 60_000
    }
}
