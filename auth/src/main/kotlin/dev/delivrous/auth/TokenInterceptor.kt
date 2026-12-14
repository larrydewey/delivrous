package dev.delivrous.auth

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Adds `Authorization: Bearer` to requests for a forge's `/api/v1/` routes,
 * with that forge's own token and only over HTTPS. Install it as a network
 * interceptor so each redirect hop is judged on its own: a redirect to
 * another host never carries the token.
 */
class TokenInterceptor(private val tokenFor: (origin: String) -> String?) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (!url.isHttps || request.header("Authorization") != null || !url.encodedPath.startsWith("/api/v1/")) {
            return chain.proceed(request)
        }
        val origin = if (url.port == 443) "https://${url.host}" else "https://${url.host}:${url.port}"
        val token = tokenFor(origin) ?: return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("Authorization", "Bearer $token").build())
    }
}
