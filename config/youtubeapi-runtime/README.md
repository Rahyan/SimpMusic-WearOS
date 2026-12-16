# Bounded playback JavaScript

These two source replacements are adapted from the pinned MediaServiceCore checkout. They add native V8 execution deadlines, serialize shared-runtime initialization and release the signature runtime after two minutes of inactivity. The existing project and upstream licenses apply.

The Gradle sync task verifies the normalized original file hashes, copies the upstream sources into a generated build directory and overlays these files plus the deadline helper. It leaves the submodule checkout and commit unchanged. Both Java and Kotlin compilers depend on that task.

Review the replacements and update the expected hashes when changing the upstream submodule revision. The deadline helper must close before its runtime is released, so a scheduled timeout can never act on a freed native pointer. A terminated shared runtime must be discarded before the next lookup.
