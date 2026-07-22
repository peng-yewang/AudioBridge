# AudioBridge Module Design

Version: v1.0


# 1. Overview

AudioBridge adopts a multi-module architecture.

Each module has independent responsibility.


# 2. Module Dependency


```mermaid
graph TD

common

protocol --> common

desktop-app --> protocol
desktop-app --> common

android-app --> protocol
android-app --> common
```

# 3. Common Module

Responsibility:

Provide shared components.

Contains:

* utilities
* exceptions
* models
* configuration

# 4. Protocol Module

Responsibility:

Define communication protocol.

Contains:

* packet format
* serialization
* message definition

# 5. Desktop Module

Responsibility:

Windows audio receiver.

Contains:

* JavaFX UI
* Network Receiver
* Buffer
* Audio Player

# 6. Android Module

Responsibility:

Audio sender.

Contains:

* Audio Capture
* Network Sender
* Device Discovery

# 7. Dependency Rules

Rules:

1. UI cannot contain business logic.

2. Protocol cannot depend on applications.

3. Common cannot depend on any module.

4. Platform code must stay isolated.

# End
