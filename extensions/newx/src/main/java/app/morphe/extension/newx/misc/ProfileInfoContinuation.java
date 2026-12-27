/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Lightweight Kotlin coroutine continuation bridge for invoking NewX's authenticated Apollo
 * GraphQL client on demand from Java. At patch time, {@code MoreProfileInfoPatch} adds
 * {@code kotlin.coroutines.Continuation} to this class's interfaces and synthesizes
 * {@code getContext()Lkotlin/coroutines/CoroutineContext;} returning {@link #context}.
 */
@SuppressWarnings("unused")
public final class ProfileInfoContinuation {
    private static final Object UNSET = new Object();

    public final Object context;
    private final CountDownLatch latch = new CountDownLatch(1);
    private final AtomicReference<Object> result = new AtomicReference<>(UNSET);

    public ProfileInfoContinuation(Object context) {
        this.context = context;
    }

    public void resumeWith(Object value) {
        result.compareAndSet(UNSET, value);
        latch.countDown();
    }

    public boolean await(long timeoutMs) {
        try {
            return latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public Object getResult() {
        Object value = result.get();
        return value == UNSET ? null : value;
    }
}
