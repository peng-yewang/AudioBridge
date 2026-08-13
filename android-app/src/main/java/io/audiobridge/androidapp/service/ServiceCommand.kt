package io.audiobridge.androidapp.service

sealed interface ServiceCommand {
    data class Start(
        val host: String,
        val port: Int,
        val resultCode: Int,
    ) : ServiceCommand

    data object Stop : ServiceCommand
}

enum class ServiceCommandRejection {
    MISSING_ACTION,
    UNKNOWN_ACTION,
    MISSING_HOST,
    INVALID_HOST,
    MISSING_PORT,
    INVALID_PORT,
    MISSING_RESULT_CODE,
    INVALID_RESULT_CODE,
    MISSING_PROJECTION_DATA,
    DUPLICATE_START,
}

sealed interface ParsedServiceCommand {
    data class Valid(val command: ServiceCommand) : ParsedServiceCommand

    data class Invalid(val reason: ServiceCommandRejection) : ParsedServiceCommand
}

object ServiceCommandParser {
    const val ACTION_START = "io.audiobridge.androidapp.action.START"
    const val ACTION_STOP = "io.audiobridge.androidapp.action.STOP"
    const val RESULT_OK = -1

    fun parse(
        action: String?,
        host: String?,
        port: Int?,
        resultCode: Int?,
        hasProjectionData: Boolean,
    ): ParsedServiceCommand =
        when (action) {
            null -> ParsedServiceCommand.Invalid(ServiceCommandRejection.MISSING_ACTION)
            ACTION_STOP -> ParsedServiceCommand.Valid(ServiceCommand.Stop)
            ACTION_START -> parseStart(host, port, resultCode, hasProjectionData)
            else -> ParsedServiceCommand.Invalid(ServiceCommandRejection.UNKNOWN_ACTION)
        }

    private fun parseStart(
        host: String?,
        port: Int?,
        resultCode: Int?,
        hasProjectionData: Boolean,
    ): ParsedServiceCommand {
        if (host == null) return ParsedServiceCommand.Invalid(ServiceCommandRejection.MISSING_HOST)
        val normalizedHost = host.trim()
        if (normalizedHost.isEmpty()) {
            return ParsedServiceCommand.Invalid(ServiceCommandRejection.INVALID_HOST)
        }
        if (port == null) return ParsedServiceCommand.Invalid(ServiceCommandRejection.MISSING_PORT)
        if (port !in 1..65_535) {
            return ParsedServiceCommand.Invalid(ServiceCommandRejection.INVALID_PORT)
        }
        if (resultCode == null) {
            return ParsedServiceCommand.Invalid(ServiceCommandRejection.MISSING_RESULT_CODE)
        }
        if (resultCode != RESULT_OK) {
            return ParsedServiceCommand.Invalid(ServiceCommandRejection.INVALID_RESULT_CODE)
        }
        if (!hasProjectionData) {
            return ParsedServiceCommand.Invalid(ServiceCommandRejection.MISSING_PROJECTION_DATA)
        }
        return ParsedServiceCommand.Valid(ServiceCommand.Start(normalizedHost, port, resultCode))
    }
}

class ServiceCommandHandler(
    private val coordinator: ServiceSessionCoordinator,
    private val onStartAccepted: (ServiceCommand.Start) -> Unit,
    private val onRejected: (ServiceCommandRejection) -> Unit,
    private val onEnterForeground: () -> Unit = {},
    private val onStartFailure: (Throwable) -> Unit = {},
) {
    fun handle(parsed: ParsedServiceCommand): Int {
        when (parsed) {
            is ParsedServiceCommand.Invalid -> {
                runCatching { onRejected(parsed.reason) }
                if (!coordinator.startClaimed) coordinator.completeWithoutController()
            }

            is ParsedServiceCommand.Valid -> when (val command = parsed.command) {
                is ServiceCommand.Start -> {
                    if (coordinator.claimStart()) {
                        var startFailure: Throwable? = try {
                            onEnterForeground()
                            null
                        } catch (failure: Throwable) {
                            failure
                        }
                        if (startFailure == null) {
                            startFailure = try {
                                onStartAccepted(command)
                                null
                            } catch (failure: Throwable) {
                                failure
                            }
                        }
                        if (startFailure != null) {
                            runCatching { onStartFailure(startFailure) }
                            coordinator.completeWithoutController()
                        }
                    } else {
                        runCatching { onRejected(ServiceCommandRejection.DUPLICATE_START) }
                    }
                }

                ServiceCommand.Stop -> {
                    coordinator.requestStop(io.audiobridge.androidapp.session.SenderStopReason.USER_REQUEST)
                    if (!coordinator.startClaimed) coordinator.completeWithoutController()
                }
            }
        }
        return START_NOT_STICKY
    }

    companion object {
        const val START_NOT_STICKY = 2
    }
}
