package com.jua.colab.data.colab

import com.jua.colab.data.auth.AuthRepository
import com.jua.colab.data.local.PreferencesRepository
import com.jua.colab.domain.model.ActiveRuntime
import com.jua.colab.domain.model.RuntimeSpec
import com.jua.colab.domain.model.SubscriptionTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

class AuthExpiredException(message: String) : IOException(message)

class ColabControlApi(
    private val authRepository: AuthRepository,
    private val preferencesRepository: PreferencesRepository,
    private val accountId: String? = null
) {
    companion object {
        private const val BASE_URL = "https://colaboratory.googleapis.com"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private val authInterceptor = Interceptor { chain ->
        val original = chain.request()
        val prefs = runBlocking { preferencesRepository.preferencesFlow.first() }
        val token = runBlocking { authRepository.getValidAccessToken(forceRefresh = false, accountId = accountId) }
            ?: throw AuthExpiredException("Google OAuth credentials expired. Refresh sign-in without terminating your VM.")

        fun Request.withAuth(bearer: String): Request = newBuilder()
            .header("Authorization", "Bearer $bearer")
            .header("Accept", "application/json")
            .apply {
                if (prefs.gcpQuotaProject.isNotBlank()) {
                    header("X-Goog-User-Project", prefs.gcpQuotaProject)
                }
            }
            .build()

        val firstResp = chain.proceed(original.withAuth(token))
        if (firstResp.code != 401) {
            return@Interceptor firstResp
        }
        firstResp.close()

        val refreshed = runBlocking { authRepository.invalidateAndRefreshAccessToken(token, accountId = accountId) }
            ?: throw AuthExpiredException("Google OAuth credentials expired (401). Refresh sign-in to keep your VM connected.")

        val retryResp = chain.proceed(original.withAuth(refreshed))
        if (retryResp.code == 401) {
            retryResp.close()
            authRepository.markNeedsReauth(accountId = accountId)
            throw AuthExpiredException("Google OAuth credentials rejected (401). Please refresh your Google login.")
        }
        retryResp
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(authInterceptor)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun getSubscriptionTier(): Result<SubscriptionTier> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$BASE_URL/v1beta/subscription")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("Colab subscription error (${resp.code}): ${extractApiError(body)}")
                }
                val json = JSONObject(body)
                val tierRaw = json.optString("subscriptionTier").uppercase()
                val tier = when {
                    tierRaw.contains("PRO_PLUS") -> SubscriptionTier.PRO_PLUS
                    tierRaw.contains("PRO") -> SubscriptionTier.PRO
                    tierRaw.isNotBlank() -> SubscriptionTier.FREE
                    else -> SubscriptionTier.FREE
                }
                authRepository.updateSubscriptionTier(tier, accountId = accountId)
                tier
            }
        }
    }

    suspend fun listRuntimeSpecs(): Result<List<RuntimeSpec>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$BASE_URL/v1beta/runtimespecs")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("Colab runtimespecs error (${resp.code}): ${extractApiError(body)}")
                }
                val json = JSONObject(body)
                val specsArray = json.optJSONArray("eligibleRuntimespecs")
                    ?: json.optJSONArray("eligibleRuntimeSpecs")
                    ?: json.optJSONArray("runtimeSpecs")
                    ?: json.optJSONArray("runtimespecs")
                    ?: JSONArray()
                parseRuntimeSpecs(specsArray)
            }
        }
    }

    suspend fun createRuntime(
        accelerator: String,
        variant: String = "VARIANT_CPU",
        shape: String = "SHAPE_STANDARD"
    ): Result<ActiveRuntime> = withContext(Dispatchers.IO) {
        runCatching {
            val normAccel = normalizeAccelerator(accelerator)
            val normVariant = normalizeVariant(variant, normAccel)
            val normShape = normalizeShape(shape, variant)

            val runtimeSpecJson = JSONObject().apply {
                put("variant", normVariant)
                put("accelerator", normAccel)
                put("shape", normShape)
            }
            val payload = JSONObject().apply {
                put("runtimeSpec", runtimeSpecJson)
            }
            val requestId = UUID.randomUUID().toString()
            val req = Request.Builder()
                .url("$BASE_URL/v1beta/runtimes?requestId=$requestId")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()

            val initialJson = client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("Provisioning failed (${resp.code}): ${extractApiError(body)}")
                }
                JSONObject(body)
            }

            // Handle long-running Operation or immediate Runtime response
            val runtimeJson = if (initialJson.has("name") && initialJson.optString("name").contains("operations/")) {
                pollOperationUntilDone(initialJson.getString("name"))
            } else {
                initialJson
            }
            parseActiveRuntime(runtimeJson, normAccel, normVariant, normShape)
        }
    }

    suspend fun getRuntime(runtimeId: String): Result<ActiveRuntime> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$BASE_URL/v1beta/runtimes/$runtimeId")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("Get runtime failed (${resp.code}): ${extractApiError(body)}")
                }
                val json = JSONObject(body)
                parseActiveRuntime(
                    json,
                    json.optString("accelerator", "NONE"),
                    json.optString("variant", "DEFAULT")
                )
            }
        }
    }

    suspend fun listActiveRuntimes(): Result<List<ActiveRuntime>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$BASE_URL/v1beta/runtimes")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("List runtimes failed (${resp.code}): ${extractApiError(body)}")
                }
                val json = JSONObject(body)
                val arr = json.optJSONArray("runtimes") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val item = arr.getJSONObject(i)
                        val state = item.optString("state").uppercase()
                        if (state.contains("STOPPING") || state.contains("STOPPED") ||
                            state.contains("TERMINAT") || state.contains("DELET") ||
                            state.contains("FAILED")
                        ) {
                            continue
                        }
                        add(
                            parseActiveRuntime(
                                item,
                                item.optString("accelerator", "NONE"),
                                item.optString("variant", "DEFAULT")
                            )
                        )
                    }
                }
            }
        }
    }

    suspend fun deleteRuntime(runtimeId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$BASE_URL/v1beta/runtimes/$runtimeId")
                .delete()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful && resp.code != 404) {
                    throw IOException("Delete runtime failed (${resp.code}): ${extractApiError(body)}")
                }
            }
        }
    }

    private suspend fun pollOperationUntilDone(operationName: String): JSONObject {
        val cleanName = operationName.trimStart('/')
        repeat(90) {
            val v1BetaReq = Request.Builder()
                .url("$BASE_URL/v1beta/$cleanName")
                .get()
                .build()
            val opJson = client.newCall(v1BetaReq).execute().use { resp ->
                if (resp.code == 404) {
                    val v1Req = Request.Builder()
                        .url("$BASE_URL/v1/$cleanName")
                        .get()
                        .build()
                    client.newCall(v1Req).execute().use { v1Resp ->
                        val v1Body = v1Resp.body?.string().orEmpty()
                        if (!v1Resp.isSuccessful) {
                            throw IOException("Operation poll failed (${v1Resp.code}): ${extractApiError(v1Body)}")
                        }
                        JSONObject(v1Body)
                    }
                } else {
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IOException("Operation poll failed (${resp.code}): ${extractApiError(body)}")
                    }
                    JSONObject(body)
                }
            }
            if (opJson.optBoolean("done", false)) {
                if (opJson.has("error")) {
                    val err = opJson.getJSONObject("error")
                    throw IOException(err.optString("message", "Runtime operation failed"))
                }
                return opJson.optJSONObject("response") ?: opJson
            }
            delay(2_000L)
        }
        throw IOException("Timed out waiting for Colab runtime to become READY")
    }

    private fun parseRuntimeSpecs(array: JSONArray): List<RuntimeSpec> {
        val list = mutableListOf<RuntimeSpec>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val keyObj = obj.optJSONObject("key") ?: obj.optJSONObject("runtimeSpec") ?: obj
            val rawAccel = keyObj.optString("accelerator").ifBlank { obj.optString("accelerator", "NONE") }
            val rawVariant = keyObj.optString("variant").ifBlank { obj.optString("variant") }
            val rawShape = keyObj.optString("shape").ifBlank { obj.optString("shape", "SHAPE_STANDARD") }

            val accel = normalizeAccelerator(rawAccel)
            val variant = normalizeVariant(rawVariant, accel)
            val shape = normalizeShape(rawShape, rawVariant)

            list += RuntimeSpec(
                id = "${variant}_${accel}_${shape}",
                label = formatAcceleratorLabel(accel, shape),
                accelerator = accel,
                variant = variant,
                vramLabel = guessVramLabel(accel),
                ramLabel = if (shape == "SHAPE_HIGHMEM") "High-RAM" else "Standard RAM",
                isEligible = if (obj.has("eligible")) obj.optBoolean("eligible", true) else true,
                shape = shape
            )
        }
        return list.distinctBy { it.id }
    }

    private fun parseActiveRuntime(
        json: JSONObject,
        fallbackAccel: String,
        fallbackVariant: String,
        fallbackShape: String = "SHAPE_STANDARD"
    ): ActiveRuntime {
        val name = json.optString("name")
        val runtimeId = json.optString("runtimeId").ifBlank {
            name.substringAfterLast("/").ifBlank { "rt_${System.currentTimeMillis()}" }
        }
        val specObj = json.optJSONObject("runtimeSpec") ?: json
        val accel = normalizeAccelerator(specObj.optString("accelerator").ifBlank { fallbackAccel })
        val variant = normalizeVariant(specObj.optString("variant").ifBlank { fallbackVariant }, accel)
        val shape = normalizeShape(specObj.optString("shape").ifBlank { fallbackShape }, fallbackVariant)
        val connInfo = json.optJSONObject("connectionInfo")
            ?: json.optJSONObject("runtimeProxyInfo")
            ?: JSONObject()
        val proxyUrl = connInfo.optString("url")
            .ifBlank { connInfo.optString("endpoint") }
            .trimEnd('/')
        val proxyToken = connInfo.optString("token")
        val expireIso = connInfo.optString("expireTime")
        val expiresInSec = connInfo.optLong("tokenExpiresInSeconds", 3600L)
        val expireMs = if (expireIso.isNotBlank()) {
            runCatching { Instant.parse(expireIso).toEpochMilli() }
                .getOrDefault(System.currentTimeMillis() + expiresInSec * 1000L)
        } else {
            System.currentTimeMillis() + expiresInSec * 1000L
        }

        return ActiveRuntime(
            runtimeId = runtimeId,
            label = formatAcceleratorLabel(accel, shape),
            accelerator = accel,
            variant = variant,
            proxyUrl = proxyUrl,
            proxyToken = proxyToken,
            proxyTokenExpireTimeMs = expireMs,
            shape = shape
        )
    }

    private fun normalizeAccelerator(raw: String): String {
        return when (val up = raw.trim().uppercase()) {
            "", "NONE", "CPU" -> "NONE"
            "NVIDIA_TESLA_T4" -> "T4"
            "NVIDIA_L4" -> "L4"
            "NVIDIA_A100" -> "A100"
            "NVIDIA_H100" -> "H100"
            "TPU_V5E", "TPU_V2" -> "V5E1"
            "TPU_V6E" -> "V6E1"
            else -> up
        }
    }

    private fun normalizeVariant(raw: String, normalizedAccel: String): String {
        val up = raw.trim().uppercase()
        return when {
            up == "VARIANT_CPU" || up == "CPU" -> "VARIANT_CPU"
            up == "VARIANT_GPU" || up == "GPU" -> "VARIANT_GPU"
            up == "VARIANT_TPU" || up == "TPU" -> "VARIANT_TPU"
            normalizedAccel == "NONE" -> "VARIANT_CPU"
            normalizedAccel.startsWith("V5") || normalizedAccel.startsWith("V6") || normalizedAccel.contains("TPU") -> "VARIANT_TPU"
            else -> "VARIANT_GPU"
        }
    }

    private fun normalizeShape(rawShape: String, fallbackVariant: String): String {
        val up = rawShape.trim().uppercase()
        return when {
            up == "SHAPE_HIGHMEM" || up == "HIGHMEM" || up == "HIGH_RAM" -> "SHAPE_HIGHMEM"
            fallbackVariant.trim().uppercase() == "HIGH_RAM" -> "SHAPE_HIGHMEM"
            else -> "SHAPE_STANDARD"
        }
    }

    private fun formatAcceleratorLabel(accel: String, shape: String): String {
        val base = when (accel.uppercase()) {
            "NONE", "CPU" -> "CPU"
            "T4", "NVIDIA_TESLA_T4" -> "GPU (T4)"
            "L4", "NVIDIA_L4" -> "GPU (L4)"
            "A100", "NVIDIA_A100" -> "GPU (A100)"
            "H100", "NVIDIA_H100" -> "GPU (H100)"
            "V5E1", "TPU_V5E", "TPU_V2" -> "TPU (v5e)"
            "V6E1", "TPU_V6E" -> "TPU (v6e)"
            else -> accel
        }
        return if (shape == "SHAPE_HIGHMEM") "$base • High-RAM" else base
    }

    private fun guessVramLabel(accel: String): String = when (accel.uppercase()) {
        "T4", "NVIDIA_TESLA_T4" -> "15 GB VRAM"
        "L4", "NVIDIA_L4" -> "24 GB VRAM"
        "A100", "NVIDIA_A100" -> "40/80 GB VRAM"
        "H100", "NVIDIA_H100" -> "80 GB HBM3"
        "V5E1", "V6E1", "TPU_V5E", "TPU_V6E" -> "TPU Matrix"
        else -> "Shared CPU"
    }

    private fun extractApiError(rawBody: String): String {
        if (rawBody.isBlank()) return "Empty response"
        return runCatching {
            val obj = JSONObject(rawBody)
            obj.optJSONObject("error")?.optString("message")
                ?: obj.optString("message")
                ?: rawBody.take(180)
        }.getOrDefault(rawBody.take(180))
    }
}
