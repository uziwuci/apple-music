package com.applemusicstats.app.data.api

import com.applemusicstats.app.data.model.ApiErrorBody
import com.applemusicstats.app.data.model.ConfigResponse
import com.applemusicstats.app.data.model.DeleteHistoryResponse
import com.applemusicstats.app.data.model.HistoryResponse
import com.applemusicstats.app.data.model.ImportResponse
import com.applemusicstats.app.data.model.RankingSort
import com.applemusicstats.app.data.model.ScrobbleBatchRequest
import com.applemusicstats.app.data.model.ScrobbleEvent
import com.applemusicstats.app.data.model.ScrobbleResponse
import com.applemusicstats.app.data.model.StatsRange
import com.applemusicstats.app.data.model.StatsResponse
import com.applemusicstats.app.data.model.UpdateConfigRequest
import com.applemusicstats.app.data.model.UpdateConfigResponse
import com.applemusicstats.app.data.prefs.ConnectionSettings
import com.applemusicstats.app.data.prefs.SettingsRepository
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class ApiException(
    message: String,
    val httpCode: Int = 0,
    val isUnconfigured: Boolean = false,
) : Exception(message)

class ApiClient(
    private val settingsRepository: SettingsRepository,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = false
        explicitNulls = false
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val textMediaType = "text/plain; charset=utf-8".toMediaType()

    private suspend fun requireSettings(override: ConnectionSettings? = null): ConnectionSettings {
        val settings = override ?: settingsRepository.getConnectionSettings()
        if (!settings.isConfigured) {
            throw ApiException(
                message = "请先在「设置」页配置 Worker 地址和 API_SECRET",
                isUnconfigured = true,
            )
        }
        return settings
    }

    private fun buildUrl(
        settings: ConnectionSettings,
        path: String,
        queryParams: Map<String, String> = emptyMap(),
    ): String {
        val base = settings.normalizedBaseUrl()
        val parsed = "$base$path".toHttpUrlOrNull()
            ?: throw ApiException("Worker 地址格式无效：$base")
        val builder = parsed.newBuilder()
        queryParams.forEach { (k, v) ->
            if (v.isNotEmpty()) {
                builder.addQueryParameter(k, v)
            }
        }
        return builder.build().toString()
    }

    private suspend fun executeRaw(
        request: Request,
    ): String = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val parsedErr = runCatching {
                        json.decodeFromString<ApiErrorBody>(bodyStr).error
                    }.getOrNull().orEmpty()
                    val msg = when {
                        response.code == 401 -> "鉴权失败 (401)：请检查 API_SECRET 是否正确"
                        parsedErr.isNotBlank() -> "$parsedErr (HTTP ${response.code})"
                        else -> "请求失败 (HTTP ${response.code})"
                    }
                    throw ApiException(msg, httpCode = response.code)
                }
                bodyStr
            }
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            throw ApiException("网络连接失败：${e.localizedMessage ?: "请检查网络与 Worker 地址"}")
        } catch (e: Exception) {
            throw ApiException("请求异常：${e.localizedMessage ?: e.javaClass.simpleName}")
        }
    }

    suspend fun getStats(
        range: StatsRange,
        sort: RankingSort = RankingSort.PLAYS,
    ): StatsResponse {
        val settings = requireSettings()
        val url = buildUrl(
            settings = settings,
            path = "/api/stats",
            queryParams = mapOf(
                "range" to range.apiValue,
                "sort" to sort.apiValue,
            ),
        )
        val req = Request.Builder()
            .url(url)
            .header("X-API-Key", settings.apiSecret)
            .get()
            .build()
        val raw = executeRaw(req)
        return json.decodeFromString(raw)
    }

    suspend fun getHistory(
        page: Int,
        limit: Int = 30,
        query: String = "",
    ): HistoryResponse {
        val settings = requireSettings()
        val url = buildUrl(
            settings = settings,
            path = "/api/history",
            queryParams = buildMap {
                put("page", page.toString())
                put("limit", limit.toString())
                if (query.isNotBlank()) put("q", query.trim())
            },
        )
        val req = Request.Builder()
            .url(url)
            .header("X-API-Key", settings.apiSecret)
            .get()
            .build()
        val raw = executeRaw(req)
        return json.decodeFromString(raw)
    }

    suspend fun deleteHistory(id: Long): DeleteHistoryResponse {
        val settings = requireSettings()
        val url = buildUrl(settings, "/api/history/$id")
        val req = Request.Builder()
            .url(url)
            .header("X-API-Key", settings.apiSecret)
            .delete()
            .build()
        val raw = executeRaw(req)
        return json.decodeFromString(raw)
    }

    suspend fun getConfig(override: ConnectionSettings? = null): ConfigResponse {
        val settings = requireSettings(override)
        val url = buildUrl(settings, "/api/config")
        val req = Request.Builder()
            .url(url)
            .header("X-API-Key", settings.apiSecret)
            .get()
            .build()
        val raw = executeRaw(req)
        return json.decodeFromString(raw)
    }

    suspend fun updateConfig(payload: UpdateConfigRequest): UpdateConfigResponse {
        val settings = requireSettings()
        val url = buildUrl(settings, "/api/config")
        val bodyStr = json.encodeToString(payload)
        val req = Request.Builder()
            .url(url)
            .header("X-API-Key", settings.apiSecret)
            .post(bodyStr.toRequestBody(jsonMediaType))
            .build()
        val raw = executeRaw(req)
        return json.decodeFromString(raw)
    }

    suspend fun scrobbleEvents(events: List<ScrobbleEvent>): ScrobbleResponse {
        val settings = requireSettings()
        val url = buildUrl(settings, "/api/scrobble")
        val bodyStr = json.encodeToString(ScrobbleBatchRequest(events = events))
        val req = Request.Builder()
            .url(url)
            .header("X-API-Key", settings.apiSecret)
            .post(bodyStr.toRequestBody(jsonMediaType))
            .build()
        val raw = executeRaw(req)
        return json.decodeFromString(raw)
    }

    suspend fun exportHistoryJson(): String {
        val settings = requireSettings()
        val url = buildUrl(settings, "/api/export")
        val req = Request.Builder()
            .url(url)
            .header("X-API-Key", settings.apiSecret)
            .get()
            .build()
        return executeRaw(req)
    }

    suspend fun importData(content: String, isJson: Boolean): ImportResponse {
        val settings = requireSettings()
        val url = buildUrl(settings, "/api/import-csv")
        val mediaType = if (isJson) jsonMediaType else textMediaType
        val req = Request.Builder()
            .url(url)
            .header("X-API-Key", settings.apiSecret)
            .post(content.toRequestBody(mediaType))
            .build()
        val raw = executeRaw(req)
        return json.decodeFromString(raw)
    }
}
