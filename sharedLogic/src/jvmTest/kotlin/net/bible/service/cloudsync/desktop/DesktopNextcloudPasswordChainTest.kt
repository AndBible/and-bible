/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */
package net.bible.service.cloudsync.desktop

import com.sun.net.httpserver.HttpServer
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import net.bible.service.cloudsync.webdav.WebDavConfig
import net.bible.service.cloudsync.webdav.nextcloudDavUrl
import net.bible.sharedcore.platform.desktop.secrets.DesktopSecretStore
import net.bible.sharedcore.platform.desktop.secrets.KeyringBackend
import net.bible.sharedcore.settings.DeviceLocalPrefs
import net.bible.sharedcore.webdav.WebDavClient
import net.bible.sharedcore.webdav.createWebDavHttpClient
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Osticket 3537 / issue 4275: the typed Nextcloud password must reach the `Authorization` header unchanged on desktop:
 * settings field value -> [DesktopSyncSettingsPlatform] -> [DesktopSecretStore] -> keyring bytes (Windows stores
 * UTF-16LE) -> [WebDavConfig] -> [WebDavClient] on the real OkHttp engine.
 */
class DesktopNextcloudPasswordChainTest {
    private class MapPrefs : DeviceLocalPrefs {
        val map = HashMap<String, String>()
        override fun getString(key: String, default: String?) = map[key] ?: default
        override fun getBoolean(key: String, default: Boolean) = map[key]?.toBoolean() ?: default
        override fun setString(key: String, value: String) { map[key] = value }
        override fun setBoolean(key: String, value: Boolean) { map[key] = value.toString() }
        override fun remove(key: String) { map.remove(key) }
    }

    /** Mimics java-keyring's Windows backend: the value is kept as UTF-16LE bytes. */
    private class Utf16Keyring : KeyringBackend {
        val blobs = HashMap<Pair<String, String>, ByteArray>()
        override fun get(service: String, account: String) = blobs[service to account]?.toString(Charsets.UTF_16LE)
        override fun set(service: String, account: String, value: String) { blobs[service to account] = value.toByteArray(Charsets.UTF_16LE) }
        override fun delete(service: String, account: String) { blobs.remove(service to account) }
    }

    private val passwords = listOf("a+b?c(d", "Pa+ss?w(0rd)_x1", "ä€öü+?(", "p%2Bq%3F r&s=t#u/v\\w;x:y", "  lead and trail  ")

    @Test fun typedPasswordReachesAuthorizationHeaderUnchanged() = runBlocking {
        val username = "chuck"
        for (password in passwords) {
            val expected = "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
            val authorizations = CopyOnWriteArrayList<String?>()
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext("/") { ex ->
                val auth = ex.requestHeaders.getFirst("Authorization")
                authorizations += auth
                if (auth != expected) {
                    ex.responseHeaders.add("WWW-Authenticate", "Basic realm=\"Nextcloud\", charset=\"UTF-8\"")
                    ex.sendResponseHeaders(401, -1)
                } else {
                    val body = """<d:multistatus xmlns:d="DAV:"><d:response><d:href>${ex.requestURI.rawPath}</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>""".toByteArray()
                    ex.sendResponseHeaders(207, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                ex.close()
            }
            server.start()
            try {
                val prefs = MapPrefs()
                val secrets = DesktopSecretStore(Utf16Keyring(), prefs)
                val platform = DesktopSyncSettingsPlatform(prefs, secrets) { "" }
                platform.setCredential("cloud_sync_username", username)
                platform.setCredential("cloud_sync_password", password)
                val config = WebDavConfig(
                    nextcloudDavUrl("http://127.0.0.1:${server.address.port}", platform.credential("cloud_sync_username")),
                    platform.credential("cloud_sync_username"), platform.credential("cloud_sync_password"), "",
                )
                assertEquals(password, config.password)
                val http = createWebDavHttpClient(OkHttp.create(), config.username, config.password)
                try {
                    WebDavClient(http, config.serverUrl, config.username, config.password, { 0 }).propfind("", 0, collection = true)
                } finally { http.close() }
                assertEquals(expected, authorizations.last(), "password of length ${password.length}")
            } finally { server.stop(0) }
        }
    }
}
