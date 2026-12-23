package dev.questquill.core.engine;

import java.util.Locale;

/**
 * Why translating failed, as far as the player can do something about it. Each has a message in
 * the lang files saying what to do; the exception's own message is for the log.
 */
public enum Problem {
    /** Args: the space to free, the folder. */
    DISK_FULL,
    DOWNLOAD,
    /** The downloaded file is not the expected one. */
    BAD_DOWNLOAD,
    /** The engine's files cannot be written or read. Args: the folder. */
    FILES,
    /** The system refused to run llama-server. */
    BLOCKED,
    OUT_OF_MEMORY,
    START_FAILED,
    /** llama-server was running and is gone. */
    STOPPED,
    TIMEOUT,
    /** The player's own server does not answer. Args: its address. */
    CONNECT,
    /** The player's own server is still loading its model. */
    LOADING,
    /** The player's own server refused the request. Args: the HTTP status. */
    SERVER_ERROR,
    /** Not the answer the chosen API gives. */
    BAD_RESPONSE,
    /** Args: the address in the settings. */
    BAD_URL,
    /** Nothing better known than the exception's message. */
    OTHER;

    public String translationKey() {
        return "questquill.problem." + name().toLowerCase(Locale.ROOT);
    }
}
