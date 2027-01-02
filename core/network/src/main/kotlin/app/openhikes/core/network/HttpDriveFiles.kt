package app.openhikes.core.network

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.backup.LibraryArchiveSanitizer
import app.openhikes.core.common.sync.DriveAccessDeniedException
import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveFileMissingException
import app.openhikes.core.common.sync.DriveFiles
import app.openhikes.core.common.sync.DriveGrant
import app.openhikes.core.common.sync.DriveStorageFullException
import app.openhikes.core.model.DriveAccount
import app.openhikes.core.model.TileNetworkPurpose
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Drive v3 appDataFolder only. No account data, route or bearer token may follow a redirect,
 * enter a cache or go in a URL. Never return a partial listing as an empty Drive. A failed
 * create leaves the previous files intact, even if Drive committed it and the answer was lost.
 * A file's content is sent once per create. OkHttp would repeat it after a lost answer, and a full
 * Drive could then refuse the second copy although the first one had arrived.
 */
class HttpDriveFiles internal constructor(
    http: OkHttpClient,
    private val io: CoroutineDispatcher,
    private val base: HttpUrl,
    private val requestAllowed: suspend () -> Boolean
) : DriveFiles {
    @Inject
    constructor(
        @DownloadOkHttpClient http: OkHttpClient,
        @IoDispatcher io: CoroutineDispatcher,
        network: TileNetworkPolicy
    ) : this(http, io, "https://www.googleapis.com/".toHttpUrl(), {
        network.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed
    })

    private val client = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cache(null)
        .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    override suspend fun account(access: DriveGrant.Access): DriveAccount {
        val url = endpoint("drive/v3/about").addQueryParameter("fields", "user(permissionId,emailAddress)").build()
        val user = ask(access, url) { it.metadata<About>().user }
        if (user.permissionId.isBlank() || user.emailAddress.isBlank()) throw DriveAccessDeniedException()
        return DriveAccount(user.permissionId, user.emailAddress)
    }

    override suspend fun list(access: DriveGrant.Access): List<DriveFile> {
        val files = linkedMapOf<String, DriveFile>()
        val pages = mutableSetOf<String>()
        var pageToken: String? = null
        do {
            val url = endpoint(FILES)
                .addQueryParameter("spaces", APP_DATA)
                .addQueryParameter("q", "trashed = false and name contains '$PREFIX'")
                .addQueryParameter("fields", "nextPageToken,incompleteSearch,files(id,name)")
                .addQueryParameter("pageSize", PAGE_SIZE)
                .apply { pageToken?.let { addQueryParameter("pageToken", it) } }
                .build()
            val page = ask(access, url) { it.metadata<Page>() }
            page.requireComplete()
            for (file in page.files) {
                val entry = file.entry()
                files[entry.id] = entry
                if (files.size > MAX_FILES) throw IOException("Too many Drive files")
            }
            pageToken = page.nextPageToken?.takeIf { it.isNotBlank() }
            if (pageToken != null && (!pages.add(pageToken) || pages.size > MAX_PAGES)) {
                throw IOException("Invalid Drive pagination")
            }
        } while (pageToken != null)
        return files.values.toList()
    }

    override suspend fun read(access: DriveGrant.Access, file: DriveFile): ByteArray {
        val url = fileUrl(file).addQueryParameter("alt", "media").build()
        return ask(access, url, missing = { throw DriveFileMissingException() }) {
            it.body.boundedBytes(RECORD_LIMIT) ?: throw IOException("Drive file too large")
        }
    }

    override suspend fun newIds(access: DriveGrant.Access, count: Int): List<String> {
        val url = endpoint("$FILES/generateIds")
            .addQueryParameter("space", APP_DATA)
            .addQueryParameter("count", count.toString())
            .addQueryParameter("fields", "ids")
            .build()
        return ask(access, url) { it.metadata<NewIds>() }.ids.also { ids ->
            if (ids.size != count || !ids.all(FILE_ID::matches)) throw IOException("Invalid Drive file IDs")
        }
    }

    override suspend fun create(access: DriveGrant.Access, hikeId: String, bytes: ByteArray, id: String?): DriveFile {
        require(LibraryArchiveSanitizer.isSafeId(hikeId) && bytes.size <= RECORD_LIMIT)
        val metadata = Json.encodeToString(NewFile(PREFIX + hikeId, listOf(APP_DATA), id)).toRequestBody(JSON)
        val content = bytes.toRequestBody(BINARY)
        val result = if (bytes.size <= MULTIPART_LIMIT) {
            val body = MultipartBody.Builder().setType(RELATED)
                .addPart(metadata)
                .addPart(content)
                .build()
            ask(access, uploadUrl("multipart"), { post(OneShotRequestBody(body)) }) { it.metadata<FileInfo>() }
        } else {
            // Start a resumable upload and send the whole body in the next request.
            val location = ask(access, uploadUrl("resumable"), {
                header("X-Upload-Content-Type", BINARY.toString())
                header("X-Upload-Content-Length", bytes.size.toString())
                post(metadata)
            }) { it.header("Location") }
            val session = location?.let(base::resolve)?.takeIf(::sameOrigin)
                ?: throw IOException("Invalid Drive upload destination")
            ask(access, session, { put(OneShotRequestBody(content)) }) { it.metadata<FileInfo>() }
        }
        return result.entry().also { require(it.hikeId == hikeId && (id == null || it.id == id)) }
    }

    override suspend fun remove(access: DriveGrant.Access, file: DriveFile) {
        ask(access, fileUrl(file).build(), { delete() }, missing = {}) { }
    }

    private fun endpoint(path: String) = base.newBuilder().addPathSegments(path)

    private fun fileUrl(file: DriveFile): HttpUrl.Builder {
        require(FILE_ID.matches(file.id))
        return endpoint(FILES).addPathSegment(file.id)
    }

    private fun uploadUrl(type: String) = endpoint("upload/$FILES")
        .addQueryParameter("uploadType", type)
        .addQueryParameter("fields", "id,name")
        .build()

    private fun sameOrigin(url: HttpUrl) = url.scheme == base.scheme && url.host == base.host && url.port == base.port

    private suspend fun <T> ask(
        access: DriveGrant.Access,
        url: HttpUrl,
        method: Request.Builder.() -> Unit = {},
        missing: (() -> T)? = null,
        read: (Response) -> T
    ): T = withContext(io) {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${access.token}")
            .apply(method)
            .build()
        // A listing or resumable upload may span multiple requests on different networks.
        if (!requestAllowed()) throw IOException("Drive request blocked by network policy")
        client.executeCancellably(request) { response ->
            when {
                response.code == UNAUTHORIZED -> throw DriveAccessDeniedException()
                response.code == NOT_FOUND && missing != null -> missing()
                response.isSuccessful -> read(response)
                else -> throw response.refusal()
            }
        }
    }

    /** Rate limits are a 403 as well, so only the reason tells a full account from a busy one. */
    private fun Response.refusal(): IOException {
        val reasons = if (code == FORBIDDEN) {
            try {
                metadata<Refusal>().error.errors.map { it.reason }
            } catch (_: IllegalArgumentException) {
                // No body, or not Drive's JSON.
                emptyList()
            }
        } else {
            emptyList()
        }
        return if (STORAGE_FULL in reasons) {
            DriveStorageFullException()
        } else {
            IOException("Drive request failed ($code)")
        }
    }

    private inline fun <reified T> Response.metadata(): T {
        val bytes = body.boundedBytes(METADATA_LIMIT) ?: throw IOException("Drive response too large")
        return JSON_READER.decodeFromString(bytes.decodeToString())
    }

    @Serializable
    private data class About(val user: User)

    @Serializable
    private data class User(val permissionId: String, val emailAddress: String)

    @Serializable
    private data class NewFile(val name: String, val parents: List<String>, val id: String? = null)

    @Serializable
    private data class Refusal(val error: Details) {
        @Serializable
        data class Details(val errors: List<Cause> = emptyList())

        @Serializable
        data class Cause(val reason: String? = null)
    }

    @Serializable
    private data class NewIds(val ids: List<String>)

    @Serializable
    private data class Page(
        val files: List<FileInfo>,
        val nextPageToken: String? = null,
        val incompleteSearch: Boolean = false
    ) {
        fun requireComplete() {
            if (incompleteSearch) throw IOException("Incomplete Drive listing")
        }
    }

    @Serializable
    private data class FileInfo(val id: String, val name: String) {
        fun entry(): DriveFile {
            val hikeId = name.removePrefix(PREFIX)
            require(name.startsWith(PREFIX) && LibraryArchiveSanitizer.isSafeId(hikeId) && FILE_ID.matches(id))
            return DriveFile(id, hikeId)
        }
    }

    private companion object {
        const val APP_DATA = "appDataFolder"
        const val PREFIX = "openhikes-hike-v1-"
        const val FILES = "drive/v3/files"
        const val PAGE_SIZE = "1000"
        const val MAX_FILES = LibraryArchiveLimits.STANDARD_MAX_ENTRIES
        const val MAX_PAGES = 1_000
        const val MULTIPART_LIMIT = 5_000_000
        const val RECORD_LIMIT = LibraryArchiveLimits.STANDARD_MAX_HIKE_RECORD_BYTES
        const val METADATA_LIMIT = 1024L * 1024L
        const val TIMEOUT_SECONDS = 120L
        const val UNAUTHORIZED = 401
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val STORAGE_FULL = "storageQuotaExceeded"
        val FILE_ID = Regex("[A-Za-z0-9_-]{1,256}")
        val JSON_READER = Json { ignoreUnknownKeys = true }
        val RELATED = "multipart/related".toMediaType()
        val BINARY = "application/octet-stream".toMediaType()
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
