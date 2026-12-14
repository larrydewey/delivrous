package dev.delivrous.engine.work

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/** Thrown when a request, or a redirect, would reach a host the user never added. */
class HostNotAllowedException : IOException("request to a host outside the user's sources")

/**
 * Lets requests reach only hosts that belong to sources the user added.
 * Install it as a network interceptor so every redirect hop is checked too.
 */
class HostGuard(private val allowed: () -> Set<String>) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val host = chain.request().url.host.lowercase()
        if (host !in allowed()) throw HostNotAllowedException()
        return chain.proceed(chain.request())
    }
}
