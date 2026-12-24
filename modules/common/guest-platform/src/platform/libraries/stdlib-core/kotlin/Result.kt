/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

@file:OptIn(kotlin.contracts.ExperimentalContracts::class)

package kotlin

import kotlin.contracts.InvocationKind
import kotlin.contracts.contract

/**
 * A successful value of type [T], including null, or a failure carrying a [Throwable].
 * Widening the result preserves the original instance. Successes compare by value and
 * failures compare by exception. A successful throwable differs from a failure carrying it.
 * Use [isSuccess] to distinguish a successful null from a failure.
 *
 * ```kotlin
 * val result = runCatching { "42".toInt() }
 * println(result.getOrThrow())
 * ```
 */
public sealed interface Result<out T> {
    /** True when the operation returned normally, even if it returned null. */
    public val isSuccess: Boolean

    /** True when the operation threw an exception. */
    public val isFailure: Boolean

    /** Returns the successful value or null on failure. */
    public fun getOrNull(): T?

    /** Returns the original exception or null on success. */
    public fun exceptionOrNull(): Throwable?

    /** Factories for outcomes that are already known. */
    public companion object {
        /** Wraps [value] as a success, even when it is itself a throwable. */
        public fun <T> success(value: T): Result<T> = Outcome<T>(value, null)

        /** Retains [exception] for inspection or rethrowing. */
        public fun <T> failure(exception: Throwable): Result<T> = Outcome<T>(null, exception)
    }
}

// Compare different specializations without an unchecked cast of the payload.
private interface ResultComponents {
    val payload: Any?
    val exception: Throwable?
}

private class Outcome<T>(
    private val value: T?,
    override val exception: Throwable?,
) : Result<T>, ResultComponents {
    override val payload: Any? get() = value
    override val isSuccess: Boolean get() = exception == null
    override val isFailure: Boolean get() = exception != null

    override fun getOrNull(): T? = value

    override fun exceptionOrNull(): Throwable? = exception

    override fun equals(other: Any?): Boolean =
        other is ResultComponents && exception == other.exception && payload == other.payload

    override fun hashCode(): Int = if (isSuccess) payload.hashCode() else exception.hashCode()

    override fun toString(): String = if (isSuccess) "Success($value)" else "Failure($exception)"
}

/** Runs [block] once and captures any Guest exception it throws. */
public inline fun <R> runCatching(block: () -> R): Result<R> {
    contract { callsInPlace(block, InvocationKind.AT_MOST_ONCE) }
    return try {
        Result.success(block())
    } catch (exception: Throwable) {
        Result.failure<R>(exception)
    }
}

/** Runs [block] once with this receiver and captures any Guest exception it throws. */
public inline fun <T, R> T.runCatching(block: T.() -> R): Result<R> {
    contract { callsInPlace(block, InvocationKind.AT_MOST_ONCE) }
    return try {
        Result.success(block())
    } catch (exception: Throwable) {
        Result.failure<R>(exception)
    }
}

/** Returns the successful value or throws the original exception. */
@Suppress("UNCHECKED_CAST")
public fun <T> Result<T>.getOrThrow(): T {
    val exception = exceptionOrNull()
    if (exception != null) throw exception
    return getOrNull() as T
}

/** Returns the successful value or evaluates [onFailure] with the original exception. */
public inline fun <R, T : R> Result<T>.getOrElse(onFailure: (Throwable) -> R): R {
    val exception = exceptionOrNull()
    return if (exception == null) getOrThrow() else onFailure(exception)
}

/** Returns the successful value or [defaultValue] on failure. */
public fun <R, T : R> Result<T>.getOrDefault(defaultValue: R): R =
    if (isSuccess) getOrThrow() else defaultValue

/** Invokes exactly one of [onSuccess] and [onFailure]. The selected callback may throw. */
public inline fun <R, T> Result<T>.fold(onSuccess: (T) -> R, onFailure: (Throwable) -> R): R {
    val exception = exceptionOrNull()
    return if (exception == null) onSuccess(getOrThrow()) else onFailure(exception)
}

/** Calls [action] on success and returns the original result. Exceptions from [action] propagate. */
public inline fun <T> Result<T>.onSuccess(action: (T) -> Unit): Result<T> {
    if (isSuccess) action(getOrThrow())
    return this
}

/** Calls [action] on failure and returns the original result. Exceptions from [action] propagate. */
public inline fun <T> Result<T>.onFailure(action: (Throwable) -> Unit): Result<T> {
    val exception = exceptionOrNull()
    if (exception != null) action(exception)
    return this
}

/** Transforms a success and propagates exceptions from [transform]. */
public inline fun <R, T> Result<T>.map(transform: (T) -> R): Result<R> {
    val exception = exceptionOrNull()
    if (exception != null) return Result.failure<R>(exception)
    return Result.success(transform(getOrThrow()))
}

/** Transforms a success and captures any exception from [transform] as a failure. */
public inline fun <R, T> Result<T>.mapCatching(transform: (T) -> R): Result<R> {
    val exception = exceptionOrNull()
    if (exception != null) return Result.failure<R>(exception)
    return runCatching { transform(getOrThrow()) }
}

/** Replaces a failure with a success and propagates exceptions from [transform]. */
public inline fun <R, T : R> Result<T>.recover(transform: (Throwable) -> R): Result<R> {
    val exception = exceptionOrNull()
    if (exception == null) return Result.success<R>(getOrThrow())
    return Result.success(transform(exception))
}

/** Replaces a failure and captures any exception from [transform] as a new failure. */
public inline fun <R, T : R> Result<T>.recoverCatching(transform: (Throwable) -> R): Result<R> {
    val exception = exceptionOrNull()
    if (exception == null) return Result.success<R>(getOrThrow())
    return runCatching { transform(exception) }
}
