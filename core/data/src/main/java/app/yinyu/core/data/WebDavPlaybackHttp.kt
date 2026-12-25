package app.yinyu.core.data

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** Adds Basic authentication only for URLs inside a configured WebDAV music root. */
class WebDavPlaybackHttp(private val dao: LibraryDao, private val credentials: WebDavCredentialStore) {
    fun client(): OkHttpClient = OkHttpClient.Builder()
        .followSslRedirects(false)
        .addInterceptor { chain ->
            val url = chain.request().url
            val source = runBlocking {
                dao.webDavSources()
                    .filter { candidate ->
                        val root = candidate.baseUrl?.toHttpUrlOrNull() ?: return@filter false
                        root.scheme == url.scheme && root.host == url.host && root.port == url.port &&
                            url.encodedPath.startsWith(root.encodedPath)
                    }
                    .maxByOrNull { it.baseUrl?.length ?: 0 }
            }
            val request = if (source != null) {
                val secret = credentials.read(source.id).orEmpty()
                val custom = credentials.read("${source.id}:headers").orEmpty()
                val builder = chain.request().newBuilder()
                WebDavAuth.apply(builder, WebDavAuth.headers(source, secret, custom)).build()
            } else chain.request()
            chain.proceed(request)
        }
        .build()
}
