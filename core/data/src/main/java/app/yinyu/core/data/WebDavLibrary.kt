package app.yinyu.core.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.w3c.dom.Element
import org.w3c.dom.Document
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource
import java.io.StringReader

data class WebDavDraft(
    val name: String,
    val url: String,
    val username: String,
    val password: String,
    val includeSubdirectories: Boolean,
    val allowInsecureHttp: Boolean,
    val authType: String = "basic",
    val customHeaders: String = "",
)

data class WebDavDirectory(val name: String, val url: String)

data class WebDavAddResult(val count: Int, val pending: Boolean)
data class WebDavScanResult(val count: Int, val incremental: Boolean)

data class WebDavScanProgress(
    val sourceName: String,
    val directoryUrl: String,
    val completedDirectories: Int,
    val pendingDirectories: Int,
    val foundTracks: Int,
)

/** A source URL is the selected music directory. Each PROPFIND scans one level only. */
class WebDavLibrary(private val dao: LibraryDao, private val credentials: WebDavCredentialStore) {
    private val scanMutex = Mutex()
    private val metadataReader = WebDavMetadataReader()

    suspend fun add(
        draft: WebDavDraft,
        onProgress: (WebDavScanProgress) -> Unit = {},
    ): WebDavAddResult = scanMutex.withLock {
        require(draft.name.isNotBlank()) { "请输入来源名称" }
        val root = normalizeRoot(draft.url, draft.allowInsecureHttp)
        val source = SourceEntity(
            id = "webdav:${UUID.randomUUID()}",
            name = draft.name.trim(),
            kind = "webdav",
            baseUrl = root.toString(),
            username = draft.username.trim().ifBlank { null },
            includeSubdirectories = draft.includeSubdirectories,
            allowInsecureHttp = draft.allowInsecureHttp,
            authType = draft.authType,
        )
        val headers = WebDavAuth.headers(source, draft.password, draft.customHeaders)
        // Validate the root before keeping a source that the user cannot access.
        withContext(Dispatchers.IO) {
            listDirectory(
                OkHttpClient.Builder().followSslRedirects(false).build(),
                source,
                draft.password,
                root,
                root,
                headers,
            )
        }
        withContext(Dispatchers.IO) { credentials.save(source.id, draft.password) }
        withContext(Dispatchers.IO) { credentials.save("${source.id}:headers", draft.customHeaders) }
        try {
            dao.upsertSource(source)
        } catch (error: Exception) {
            credentials.delete(source.id)
            credentials.delete("${source.id}:headers")
            throw error
        }
        try {
            WebDavAddResult(resumeScan(source, draft.password, onProgress), pending = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The source and staged directories remain, so Scan can resume this work.
            WebDavAddResult(dao.stagedDavTrackCount(source.id), pending = true)
        }
    }

    suspend fun rescanAll(
        onProgress: (WebDavScanProgress) -> Unit = {},
    ): Map<String, Result<WebDavScanResult>> = scanMutex.withLock {
        dao.webDavSources().associate { source ->
            source.name to try {
                val password = withContext(Dispatchers.IO) { credentials.read(source.id) ?: "" }
                val synced = if (dao.davScanSession(source.id) == null && source.syncToken != null)
                    tryIncrementalSync(source, password) else null
                Result.success(if (synced != null) WebDavScanResult(synced, incremental = true)
                    else WebDavScanResult(resumeScan(source, password, onProgress), incremental = false))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
        }
    }

    suspend fun browse(draft: WebDavDraft, directoryUrl: String? = null,
        existingSourceId: String? = null): List<WebDavDirectory> =
        withContext(Dispatchers.IO) {
            val root = normalizeRoot(draft.url, draft.allowInsecureHttp)
            val directory = directoryUrl?.let { normalizeRoot(it, draft.allowInsecureHttp) } ?: root
            require(directory.scheme == root.scheme && directory.host == root.host &&
                directory.port == root.port && directory.encodedPath.startsWith(root.encodedPath)) {
                "所选目录不在 WebDAV 起始目录内"
            }
            val source = SourceEntity(
                id = "browse",
                name = draft.name,
                kind = "webdav",
                baseUrl = root.toString(),
                username = draft.username.trim().ifBlank { null },
                authType = draft.authType,
            )
            val client = OkHttpClient.Builder().followSslRedirects(false).build()
            val password = draft.password.ifBlank {
                existingSourceId?.let { credentials.read(it) }.orEmpty()
            }
            val custom = draft.customHeaders.ifBlank {
                existingSourceId?.let { credentials.read("$it:headers") }.orEmpty()
            }
            listDirectory(client, source, password, root, directory,
                WebDavAuth.headers(source, password, custom))
                .asSequence()
                .filter(DavEntry::isDirectory)
                .map { entry ->
                    WebDavDirectory(
                        entry.url.pathSegments.dropLastWhile(String::isEmpty).lastOrNull().orEmpty(),
                        entry.url.toString(),
                    )
                }
                .sortedBy(WebDavDirectory::name)
                .toList()
        }

    suspend fun remove(sourceId: String) = scanMutex.withLock {
        val source = dao.sourceById(sourceId) ?: return@withLock
        require(source.kind == "webdav") { "只能移除 WebDAV 来源" }
        dao.removeWebDavSource(sourceId)
        withContext(Dispatchers.IO) { runCatching { credentials.delete(sourceId) } }
        withContext(Dispatchers.IO) { runCatching { credentials.delete("$sourceId:headers") } }
        Unit
    }

    /** Keep the source identity (and its song history) while changing its connection settings. */
    suspend fun update(sourceId: String, draft: WebDavDraft): WebDavAddResult = scanMutex.withLock {
        val previous = dao.sourceById(sourceId) ?: error("来源已不存在")
        require(previous.kind == "webdav") { "只能编辑 WebDAV 来源" }
        require(draft.name.isNotBlank()) { "请输入来源名称" }
        val root = normalizeRoot(draft.url, draft.allowInsecureHttp)
        val oldPassword = withContext(Dispatchers.IO) { credentials.read(sourceId).orEmpty() }
        val oldHeaders = withContext(Dispatchers.IO) { credentials.read("$sourceId:headers").orEmpty() }
        val password = draft.password.ifBlank { oldPassword }
        val updated = previous.copy(
            name = draft.name.trim(), baseUrl = root.toString(),
            username = draft.username.trim().ifBlank { null },
            includeSubdirectories = draft.includeSubdirectories,
            allowInsecureHttp = draft.allowInsecureHttp,
            authType = draft.authType,
        )
        val headerLines = draft.customHeaders.ifBlank { oldHeaders }
        val headers = WebDavAuth.headers(updated, password, headerLines)
        withContext(Dispatchers.IO) {
            listDirectory(OkHttpClient.Builder().followSslRedirects(false).build(),
                updated, password, root, root, headers)
        }
        if (draft.password.isNotBlank()) withContext(Dispatchers.IO) { credentials.save(sourceId, password) }
        if (draft.customHeaders.isNotBlank()) withContext(Dispatchers.IO) {
            credentials.save("$sourceId:headers", draft.customHeaders)
        }
        try {
            val directoryChanged = previous.baseUrl != updated.baseUrl ||
                previous.includeSubdirectories != updated.includeSubdirectories ||
                previous.username != updated.username || previous.authType != updated.authType ||
                draft.password.isNotBlank() || draft.customHeaders.isNotBlank()
            dao.upsertSource(if (directoryChanged) updated.copy(syncToken = null) else updated)
            if (directoryChanged) {
                dao.beginDavScan(updated)
                try {
                    WebDavAddResult(resumeScan(updated, password) {}, pending = false)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    WebDavAddResult(dao.stagedDavTrackCount(sourceId), pending = true)
                }
            } else WebDavAddResult(dao.tracksForSource(sourceId).size, pending = false)
        } catch (error: Exception) {
            if (draft.password.isNotBlank()) withContext(Dispatchers.IO) {
                credentials.save(sourceId, oldPassword)
            }
            if (draft.customHeaders.isNotBlank()) withContext(Dispatchers.IO) {
                credentials.save("$sourceId:headers", oldHeaders)
            }
            throw error
        }
    }

    private suspend fun resumeScan(
        source: SourceEntity,
        password: String,
        onProgress: (WebDavScanProgress) -> Unit,
    ): Int {
        val root = requireNotNull(source.baseUrl).toHttpUrlOrNull() ?: error("无效的 WebDAV 地址")
        val session = dao.davScanSession(source.id)
        if (session == null || session.rootUrl != source.baseUrl ||
            session.includeSubdirectories != source.includeSubdirectories) {
            dao.beginDavScan(source)
            dao.setDavScanInitialToken(source.id, tryReadSyncToken(source, password, root))
        }
        val client = OkHttpClient.Builder().followSslRedirects(false).build()
        while (true) {
            currentCoroutineContext().ensureActive()
            val next = dao.nextDavScanDirectory(source.id) ?: break
            val directory = next.url.toHttpUrlOrNull() ?: error("无效的待扫描目录")
            val entries = withContext(Dispatchers.IO) {
                listDirectory(client, source, password, root, directory)
            }
            val children = if (source.includeSubdirectories) entries
                .filter(DavEntry::isDirectory)
                .map { DavScanDirectoryEntity(source.id, it.url.toString()) }
                else emptyList()
            val sidecar = COVER_NAMES.asSequence().mapNotNull { name ->
                entries.firstOrNull { !it.isDirectory &&
                    it.url.pathSegments.last().equals(name, ignoreCase = true) }
            }.firstOrNull()
            val sidecarVersion = sidecar?.let {
                "${it.url.pathSegments.last()}:${it.etag.orEmpty()}:${it.size}:${it.modifiedSeconds}"
            }.orEmpty()
            val tracks = entries.asSequence()
                .filter { !it.isDirectory &&
                    it.url.pathSegments.last().substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS }
                .map { entry ->
                    val filename = entry.url.pathSegments.last()
                    val (title, artist) = inferFilenameMetadata(filename)
                    DavScanTrackEntity(
                        sourceId = source.id,
                        uri = entry.url.toString(),
                        title = title,
                        artist = artist,
                        mimeType = entry.mimeType,
                        sizeBytes = entry.size,
                        dateModifiedSeconds = entry.modifiedSeconds,
                        etag = entry.etag,
                        sidecarArtworkVersion = sidecarVersion,
                    )
                }.toList()
            dao.completeDavDirectory(source.id, next.url, children, tracks)
            val completed = dao.completedDavDirectories(source.id)
            val pending = dao.pendingDavDirectories(source.id)
            val found = dao.stagedDavTrackCount(source.id)
            check(completed + pending <= 100_000) { "WebDAV 文件夹过多，扫描已停止" }
            check(found <= 100_000) { "WebDAV 歌曲过多，扫描已停止" }
            onProgress(WebDavScanProgress(source.name, next.url, completed, pending, found))
        }
        check(dao.completedDavDirectories(source.id) + dao.pendingDavDirectories(source.id) <= 100_000) {
            "WebDAV 文件夹过多，扫描已停止"
        }
        check(dao.stagedDavTrackCount(source.id) <= 100_000) { "WebDAV 歌曲过多，扫描已停止" }
        return dao.commitDavScan(source)
    }

    private suspend fun tryReadSyncToken(
        source: SourceEntity,
        password: String,
        root: HttpUrl,
    ): String? {
        val body = """<?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:"><d:prop><d:sync-token/></d:prop></d:propfind>""".trimIndent()
        val request = Request.Builder().url(root)
            .header("Depth", "0")
            .header("Content-Type", "application/xml; charset=utf-8")
            .apply { WebDavAuth.apply(this, requestHeaders(source, password)) }
            .method("PROPFIND", body.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .build()
        return try {
            withContext(Dispatchers.IO) {
                OkHttpClient.Builder().followSslRedirects(false).build().newCall(request).execute().use { response ->
                    if (response.code != 207) return@use null
                    val document = parseDavDocument(readDavBody(response.body?.byteStream()))
                    val responses = document.getElementsByTagNameNS("DAV:", "response")
                    (0 until responses.length).asSequence().mapNotNull { responses.item(it) as? Element }
                        .firstOrNull { element ->
                            val url = element.directDavText("href")?.let(root::resolve)
                            url?.encodedPath?.trimEnd('/') == root.encodedPath.trimEnd('/')
                        }?.let { element ->
                            val propstats = element.getElementsByTagNameNS("DAV:", "propstat")
                            (0 until propstats.length).asSequence()
                                .mapNotNull { propstats.item(it) as? Element }
                                .firstOrNull { it.directDavText("status")?.contains(" 200 ") == true }
                                ?.davText("sync-token")?.takeIf { it.isNotBlank() && it.length <= 2048 }
                        }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun tryIncrementalSync(source: SourceEntity, password: String): Int? {
        val oldToken = source.syncToken ?: return null
        val root = source.baseUrl?.toHttpUrlOrNull() ?: return null
        val level = if (source.includeSubdirectories) "infinite" else "1"
        val body = """<?xml version="1.0" encoding="utf-8"?>
            <d:sync-collection xmlns:d="DAV:"><d:sync-token>${escapeXml(oldToken)}</d:sync-token>
            <d:sync-level>$level</d:sync-level><d:prop><d:resourcetype/>
            <d:getcontentlength/><d:getcontenttype/><d:getlastmodified/><d:getetag/>
            </d:prop></d:sync-collection>""".trimIndent()
        val request = Request.Builder().url(root)
            .header("Depth", "0")
            .header("Content-Type", "application/xml; charset=utf-8")
            .apply { WebDavAuth.apply(this, requestHeaders(source, password)) }
            .method("REPORT", body.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .build()
        val changes = try {
            withContext(Dispatchers.IO) {
                OkHttpClient.Builder().followSslRedirects(false).build().newCall(request).execute().use { response ->
                    if (response.code != 207) null else parseSyncReport(
                        readDavBody(response.body?.byteStream()), root, source.id)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return null
        return dao.applyDavSync(source, changes.token, changes.changed, changes.deletedUrls)
    }

    /** Read a WebDAV file's Tag only after the user opens that song. */
    suspend fun enrichTrack(trackId: Long): Boolean = scanMutex.withLock {
        val track = dao.trackById(trackId) ?: return@withLock false
        if (!track.sourceId.startsWith("webdav:") || track.metadataRead) return@withLock false
        val source = dao.sourceById(track.sourceId)?.takeIf { it.kind == "webdav" }
            ?: return@withLock false
        val password = withContext(Dispatchers.IO) { credentials.read(source.id) ?: "" }
        val tags = withContext(Dispatchers.IO) {
            metadataReader.read(source, requestHeaders(source, password), track)
        }
        dao.updateFileMetadata(
            id = track.id,
            title = tags.title ?: track.originalTitle,
            artist = tags.artist ?: tags.albumArtist ?: track.originalArtist,
            album = tags.album ?: track.originalAlbum,
            albumArtist = tags.albumArtist.orEmpty(),
            genre = tags.genre.orEmpty(),
            year = tags.year.orEmpty(),
            trackNumber = tags.trackNumber.orEmpty(),
            discNumber = tags.discNumber.orEmpty(),
            durationMs = tags.durationMs ?: track.durationMs,
        )
        true
    }

    /** On-demand technical details for the long-press dialog. */
    suspend fun readDetailsMetadata(trackId: Long): AudioFileMetadata? {
        val track = dao.trackById(trackId) ?: return null
        val source = dao.sourceById(track.sourceId)?.takeIf { it.kind == "webdav" } ?: return null
        return withContext(Dispatchers.IO) {
            metadataReader.read(source,
                requestHeaders(source, credentials.read(source.id) ?: ""), track,
                includeCodec = true)
        }
    }

    /** Fetch embedded artwork only for the song currently shown in the player. */
    suspend fun readArtwork(trackId: Long): ByteArray? {
        val track = dao.trackById(trackId) ?: return null
        val source = dao.sourceById(track.sourceId)?.takeIf { it.kind == "webdav" } ?: return null
        return withContext(Dispatchers.IO) {
            metadataReader.readArtwork(source,
                requestHeaders(source, credentials.read(source.id) ?: ""), track)
        }
    }

    suspend fun readSidecarLyrics(trackId: Long): String? {
        val track = dao.trackById(trackId) ?: return null
        val source = dao.sourceById(track.sourceId)?.takeIf { it.kind == "webdav" } ?: return null
        return withContext(Dispatchers.IO) {
            metadataReader.readSidecarLyrics(source,
                requestHeaders(source, credentials.read(source.id) ?: ""), track)
        }
    }

    suspend fun readEmbeddedLyrics(trackId: Long): String? {
        val track = dao.trackById(trackId) ?: return null
        val source = dao.sourceById(track.sourceId)?.takeIf { it.kind == "webdav" } ?: return null
        return withContext(Dispatchers.IO) {
            metadataReader.readEmbeddedLyrics(source,
                requestHeaders(source, credentials.read(source.id) ?: ""), track)
        }
    }

    private fun listDirectory(
        client: OkHttpClient,
        source: SourceEntity,
        password: String,
        root: HttpUrl,
        directory: HttpUrl,
        headers: Map<String, String> = requestHeaders(source, password),
    ): List<DavEntry> {
        val body = """<?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/>
            <d:getcontenttype/><d:getlastmodified/><d:getetag/></d:prop></d:propfind>""".trimIndent()
        val request = Request.Builder()
            .url(directory)
            .header("Depth", "1")
            .header("Content-Type", "application/xml; charset=utf-8")
            .apply { WebDavAuth.apply(this, headers) }
            .method("PROPFIND", body.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            check(response.code == 207) { "WebDAV 扫描失败：HTTP ${response.code}" }
            return parseDirectory(readDavBody(response.body?.byteStream()), root, directory)
        }
    }

    private fun requestHeaders(source: SourceEntity, password: String): Map<String, String> =
        WebDavAuth.headers(source, password,
            credentials.read("${source.id}:headers").orEmpty())

    private fun parseDirectory(xml: ByteArray, root: HttpUrl, directory: HttpUrl): List<DavEntry> {
        val document = parseDavDocument(xml)
        val responses = document.getElementsByTagNameNS("DAV:", "response")
        return buildList {
            for (index in 0 until responses.length) {
                val element = responses.item(index) as? Element ?: continue
                val href = element.davText("href") ?: continue
                val url = directory.resolve(href) ?: continue
                if (url.query != null || url.fragment != null) continue
                if (url.scheme != root.scheme || url.host != root.host || url.port != root.port) continue
                if (!url.encodedPath.startsWith(root.encodedPath)) continue
                if (url.encodedPath.trimEnd('/') == directory.encodedPath.trimEnd('/')) continue
                val isDirectory = element.getElementsByTagNameNS("DAV:", "collection").length > 0
                val entryUrl = if (isDirectory && !url.encodedPath.endsWith('/'))
                    url.newBuilder().addPathSegment("").build() else url
                val modified = element.davText("getlastmodified")?.let { timestamp ->
                    runCatching {
                        ZonedDateTime.parse(timestamp, DateTimeFormatter.RFC_1123_DATE_TIME)
                            .toEpochSecond()
                    }.getOrDefault(0L)
                } ?: 0L
                add(DavEntry(
                    url = entryUrl,
                    isDirectory = isDirectory,
                    size = element.davText("getcontentlength")?.toLongOrNull() ?: 0,
                    mimeType = element.davText("getcontenttype"),
                    modifiedSeconds = modified,
                    etag = element.davText("getetag"),
                ))
            }
        }
    }

    private fun parseSyncReport(xml: ByteArray, root: HttpUrl, sourceId: String): DavSyncChanges? {
        val document = parseDavDocument(xml)
        val multistatus = document.documentElement
        if (multistatus.namespaceURI != "DAV:" || multistatus.localName != "multistatus") return null
        val token = multistatus.directDavText("sync-token")
            ?.takeIf { it.isNotBlank() && it.length <= 2048 } ?: return null
        val changed = ArrayList<TrackEntity>()
        val deleted = ArrayList<String>()
        val seenUrls = HashSet<String>()
        val responses = multistatus.getElementsByTagNameNS("DAV:", "response")
        for (index in 0 until responses.length) {
            val element = responses.item(index) as? Element ?: return null
            val href = element.directDavText("href") ?: return null
            val url = root.resolve(href) ?: return null
            if (url.query != null || url.fragment != null || url.scheme != root.scheme ||
                url.host != root.host || url.port != root.port ||
                !url.encodedPath.startsWith(root.encodedPath)) return null
            if (url.encodedPath.trimEnd('/') == root.encodedPath.trimEnd('/')) return null
            if (!seenUrls.add(url.toString())) return null
            if (url.pathSegments.lastOrNull()?.lowercase() in COVER_NAMES) return null
            val status = element.directDavText("status")
            if (status != null) {
                if (!status.contains(" 404 ")) return null
                deleted += url.toString()
                continue
            }
            val propstats = element.getElementsByTagNameNS("DAV:", "propstat")
            val success = (0 until propstats.length).asSequence().mapNotNull { propstats.item(it) as? Element }
                .firstOrNull { it.directDavText("status")?.contains(" 200 ") == true } ?: return null
            if (success.getElementsByTagNameNS("DAV:", "collection").length > 0) continue
            val filename = url.pathSegments.lastOrNull().orEmpty()
            if (filename.substringAfterLast('.', "").lowercase() !in AUDIO_EXTENSIONS) continue
            if (success.getElementsByTagNameNS("DAV:", "resourcetype").length == 0) return null
            val size = success.davText("getcontentlength")?.toLongOrNull() ?: return null
            if (size < 0) return null
            val (title, artist) = inferFilenameMetadata(filename)
            val modified = success.davText("getlastmodified")?.let { timestamp ->
                runCatching { ZonedDateTime.parse(timestamp, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toEpochSecond() }.getOrDefault(0L)
            } ?: 0L
            changed += TrackEntity(
                sourceId = sourceId,
                uri = url.toString(),
                mediaStoreId = null,
                originalTitle = title,
                originalArtist = artist,
                originalAlbum = "",
                originalFileName = filename,
                durationMs = 0,
                mimeType = success.davText("getcontenttype"),
                sizeBytes = size,
                dateModifiedSeconds = modified,
                dateAddedSeconds = System.currentTimeMillis() / 1000,
                etag = success.davText("getetag"),
            )
        }
        return DavSyncChanges(token, changed, deleted)
    }

    private fun parseDavDocument(xml: ByteArray): Document {
        // Android's XML implementation does not support the Xerces DTD feature flags.
        // Parse from a UTF-8 character stream only after rejecting DTD declarations.
        val content = xml.toString(Charsets.UTF_8)
        require(!content.contains("<!DOCTYPE", ignoreCase = true) &&
            !content.contains("<!ENTITY", ignoreCase = true)) { "WebDAV 响应包含不允许的 XML 声明" }
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(InputSource(StringReader(content)))
    }

    private fun readDavBody(stream: InputStream?): ByteArray {
        val input = stream ?: error("WebDAV 返回空内容")
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            check(bytes.size() + count <= 8 * 1024 * 1024) { "WebDAV 目录响应过大" }
            bytes.write(buffer, 0, count)
        }
        return bytes.toByteArray()
    }

    private fun Element.directDavText(name: String): String? =
        (0 until childNodes.length).asSequence().mapNotNull { childNodes.item(it) as? Element }
            .firstOrNull { it.namespaceURI == "DAV:" && it.localName == name }
            ?.textContent?.trim()

    private fun escapeXml(value: String): String = value.replace("&", "&amp;")
        .replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    private fun Element.davText(name: String): String? =
        getElementsByTagNameNS("DAV:", name).item(0)?.textContent?.trim()

    private data class DavEntry(
        val url: HttpUrl,
        val isDirectory: Boolean,
        val size: Long,
        val mimeType: String?,
        val modifiedSeconds: Long,
        val etag: String?,
    )

    private data class DavSyncChanges(
        val token: String,
        val changed: List<TrackEntity>,
        val deletedUrls: List<String>,
    )

    companion object {
        private val AUDIO_EXTENSIONS = setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav")
        private val COVER_NAMES = listOf("cover.jpg", "folder.jpg", "front.jpg", "album.jpg")

        /** Filename fallback only; ordinary spaces inside artist and title are preserved. */
        internal fun inferFilenameMetadata(filename: String): Pair<String, String> {
            val stem = filename.substringBeforeLast('.', filename).trim().ifBlank { filename }
            val separator = " - "
            val index = stem.indexOf(separator)
            if (index < 0) return stem to ""
            val artist = stem.substring(0, index).trim()
            val title = stem.substring(index + separator.length).trim()
            if (artist.isBlank() || title.isBlank() || artist.all(Char::isDigit)) return stem to ""
            return title to artist
        }

        fun normalizeRoot(value: String, allowInsecureHttp: Boolean): HttpUrl {
            val url = value.trim().toHttpUrlOrNull() ?: throw IllegalArgumentException("请输入完整的 WebDAV URL")
            require(url.scheme == "https" || (url.scheme == "http" && allowInsecureHttp)) {
                "HTTP 未加密，请明确允许后再添加"
            }
            require(url.username.isEmpty() && url.password.isEmpty()) { "用户名和密码请填入独立输入框" }
            require(url.query == null && url.fragment == null) { "WebDAV 地址不能包含查询参数或片段" }
            return if (url.encodedPath.endsWith('/')) url else url.newBuilder().addPathSegment("").build()
        }
    }
}
