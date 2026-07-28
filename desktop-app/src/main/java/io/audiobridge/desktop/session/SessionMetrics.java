package io.audiobridge.desktop.session;

import io.audiobridge.desktop.audio.pipeline.AudioPipelineMetrics;
import io.audiobridge.desktop.audio.renderer.RendererMetrics;

public record SessionMetrics(
        String sessionId,
        SessionState state,
        long connectedAtNanos,
        long lastActivityNanos,
        long handshakePacketCount,
        long audioPacketCount,
        long audioBytes,
        long heartbeatPacketCount,
        long ignoredControlPacketCount,
        long protocolErrorCount,
        long pipelineErrorCount,
        String failureReason,
        AudioPipelineMetrics pipeline,
        RendererMetrics renderer
) {
}
