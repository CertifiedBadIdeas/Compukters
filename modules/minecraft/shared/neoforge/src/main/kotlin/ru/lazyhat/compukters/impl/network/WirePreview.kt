/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import ru.lazyhat.compukters.core.network.CableSpan
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Client-thread owner of the only outstanding preview. Polling never waits for a solve. */
internal class WirePreview(
    private val executor: Executor = worker,
) {
    companion object {
        private val worker =
            ThreadPoolExecutor(
                0,
                1,
                15,
                TimeUnit.SECONDS,
                ArrayBlockingQueue(1),
                { task -> Thread(task, "Compukters cable preview").apply { isDaemon = true } },
                ThreadPoolExecutor.DiscardOldestPolicy(),
            )
    }

    private var request: WireGeometry.Route.Fit? = null
    private var task: FutureTask<CableSpan?>? = null
    val current get() = request?.current() == true
    val result get() = request?.result

    fun clear() {
        task?.cancel(true)
        task = null
        request = null
    }

    fun ready(
        route: WireGeometry.Route,
        length: Double,
    ): Boolean {
        val fit = request ?: route.Fit(length).also { request = it }
        task?.let {
            if (!it.isDone) return false
            task = null
            fit.complete(it.get())
        }
        val work = fit.work ?: return true
        val next = FutureTask(work::solve)
        task = next
        executor.execute(next)
        return false
    }
}
