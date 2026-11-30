package com.example.helloworld.provider

import java.time.Duration

/**
 * The one error type providers throw. The engine reacts to the [category] (ADR 0005):
 *
 * | Category         | Engine reaction                                                   |
 * |------------------|-------------------------------------------------------------------|
 * | `AUTH_EXPIRED`   | account becomes `REAUTH_REQUIRED`; its configurations stop         |
 * | `RATE_LIMITED`   | next run after [retryAfter], or exponential backoff if none        |
 * | `TRANSIENT`      | retry with exponential backoff                                     |
 * | `NOT_FOUND`      | location becomes `REMOVED_AT_PROVIDER`                             |
 * | `PERMANENT`      | recorded, backed off, no fast retry                                |
 */
class ProviderException(
    val category: Category,
    message: String,
    val httpStatus: Int? = null,
    val retryAfter: Duration? = null,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {

    enum class Category(val retryable: Boolean) {
        AUTH_EXPIRED(false),
        RATE_LIMITED(true),
        TRANSIENT(true),
        NOT_FOUND(false),
        PERMANENT(false),
    }

    /** Stable code for `sync_errors.error_code`. */
    val errorCode: String get() = category.name
}
