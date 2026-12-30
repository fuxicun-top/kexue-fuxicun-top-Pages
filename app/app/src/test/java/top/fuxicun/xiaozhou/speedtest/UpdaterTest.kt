package top.fuxicun.xiaozhou.speedtest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class UpdaterTest {

    @Test
    fun parseLatestRedirectVersion_extractsAppVersion() {
        assertEquals(
            "1.0.4",
            parseLatestRedirectVersion(
                "https://github.com/fuxicun-top/kexue-fuxicun-top-Pages" +
                    "/releases/tag/app-v1.0.4"
            )
        )
        assertEquals(
            "1.2.0",
            parseLatestRedirectVersion(
                "https://github.com/x/y/releases/tag/app-v1.2.0?foo=1"
            )
        )
    }

    @Test
    fun parseLatestRedirectVersion_rejectsNonAppTags() {
        assertNull(parseLatestRedirectVersion(null))
        assertNull(parseLatestRedirectVersion(""))
        assertNull(
            parseLatestRedirectVersion(
                "https://github.com/x/y/releases/tag/v1.0.4"
            )
        )
        assertNull(
            parseLatestRedirectVersion("https://github.com/x/y/releases")
        )
    }

    @Test
    fun decideUpdateResult_newerIsAvailableWithFallbackUrl() {
        val result = decideUpdateResult("1.0.4", "1.0.2")
        assertTrue(result is UpdateCheckResult.Available)
        val info = (result as UpdateCheckResult.Available).info
        assertEquals("1.0.4", info.version)
        assertEquals(
            "https://github.com/fuxicun-top/kexue-fuxicun-top-Pages" +
                "/releases/download/app-v1.0.4/xiaozhou-speedtest-v1.0.4.apk",
            info.apkUrl
        )
    }

    @Test
    fun decideUpdateResult_sameOrOlderIsUpToDate() {
        assertTrue(decideUpdateResult("1.0.2", "1.0.2") is UpdateCheckResult.UpToDate)
        assertTrue(decideUpdateResult("1.0.1", "1.0.2") is UpdateCheckResult.UpToDate)
    }

    @Test
    fun parseReleasesForUpdate_picksNewestAppRelease() {
        val json = """
            [
              {"tag_name":"app-v1.0.3","draft":false,"body":"旧",
               "html_url":"https://example.com/3",
               "assets":[{"name":"xiaozhou-speedtest-v1.0.3.apk",
                          "browser_download_url":"https://example.com/3.apk","size":100}]},
              {"tag_name":"app-v1.0.4","draft":false,"body":"新",
               "html_url":"https://example.com/4",
               "assets":[{"name":"xiaozhou-speedtest-v1.0.4.apk",
                          "browser_download_url":"https://example.com/4.apk","size":200}]},
              {"tag_name":"other-v9.9.9","draft":false,"body":"",
               "html_url":"","assets":[]}
            ]
        """.trimIndent()
        val info = parseReleasesForUpdate(json, "1.0.2")
        assertEquals("1.0.4", info?.version)
        assertEquals("https://example.com/4.apk", info?.apkUrl)
        assertNull(parseReleasesForUpdate(json, "1.0.4"))
    }

    @Test
    fun parseReleasesForUpdate_badJsonThrowsNotUpToDate() {
        try {
            parseReleasesForUpdate("not json", "1.0.2")
            fail("解析失败必须抛异常，不能当作无新版")
        } catch (e: UpdateCheckException) {
            assertTrue(e.message!!.contains("解析失败"))
        }
    }

    @Test
    fun describeUpdateError_humanReadable() {
        assertTrue(describeUpdateError(SocketTimeoutException()).contains("超时"))
        assertTrue(describeUpdateError(UnknownHostException()).contains("域名"))
        assertEquals(
            "GitHub 接口返回 HTTP 403（可能被限流）",
            describeUpdateError(
                UpdateCheckException("GitHub 接口返回 HTTP 403（可能被限流）")
            )
        )
    }
}
