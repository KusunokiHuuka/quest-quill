package dev.ftbqtranslate.core.runtime;

/** Which llama.cpp build to run. */
public enum Accelerator {
    /** Vulkan on Windows and Linux (any GPU vendor), Metal on macOS. */
    AUTO,
    VULKAN,
    /** NVIDIA only. Larger download (~800 MB on Windows), faster prompt processing. */
    CUDA,
    /** No GPU: slow, but works everywhere. */
    CPU
}
