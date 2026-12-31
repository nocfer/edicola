package dev.nocfer.edicola.domain

/** Why a Feed or an Article is not there. Stored by name, so a constant is never renamed. */
enum class Failure {
    // Reaching it
    OFFLINE,

    /** The device is online, but the site could not be reached: DNS, TLS or a refused connection. */
    UNREACHABLE,
    TIMEOUT,

    /** The site answered, and said no. */
    BLOCKED,
    NOT_FOUND,
    TOO_LARGE,

    // Reading a Feed
    NOT_A_FEED,
    MALFORMED_FEED,

    // Reading an Original
    NO_LINK,

    /** Prose, but only a teaser of it. */
    TOO_SHORT,
    NO_CONTENT,

    /** A bug or a full disk: nothing the publisher did. */
    INTERNAL,

    /** What the reader typed is not a web address. */
    INVALID_ADDRESS,
}

open class EdicolaException(val failure: Failure, message: String, cause: Throwable? = null) :
    Exception(message, cause)
