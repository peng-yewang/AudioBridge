package io.audiobridge.desktop.session;

public sealed interface HandshakeProgress
        permits HandshakeDecision, PendingHandshake {}
