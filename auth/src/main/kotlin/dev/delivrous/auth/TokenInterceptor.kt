package dev.delivrous.auth

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Where one stored token may go: requests whose URL starts with [prefix] (a
 * source's API, for example `https://api.github.com/` or
 * `https://git.example.com/api/v1/`) get the token stored under [key].
 */
data class TokenScope(val prefix: String, val key: String)

/**
 * Adds `Authorization: Bearer` to requests for a source's API, with that
 * source's own token and only over HTTPS. Install it as a network interceptor
 * so each redirect hop is judged on its own: a redirect to another host never
 * carries the token.
 */
class TokenInterceptor(
    private val scopes: () -> List<TokenScope>,
    private val tokenFor: (key: String) -> String?,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (!url.isHttps || request.header("Authorization") != null) return chain.proceed(request)
        val text = url.toString()
        val scope = scopes().firstOrNull { it.prefix.startsWith("https://") && it.prefix.endsWith("/") && text.startsWith(it.prefix) }
            ?: return chain.proceed(request)
        val token = tokenFor(scope.key) ?: return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("Authorization", "Bearer $token").build())
    }
}
