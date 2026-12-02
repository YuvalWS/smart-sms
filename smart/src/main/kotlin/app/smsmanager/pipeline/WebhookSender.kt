package app.smsmanager.pipeline

import app.smsmanager.data.SecretStore
import app.smsmanager.engine.forward.DeliveryOutcome
import app.smsmanager.engine.forward.RetryPolicy
import app.smsmanager.engine.forward.StrictJson
import app.smsmanager.engine.forward.WebhookSigner
import app.smsmanager.engine.forward.WebhookUrlPolicy
import app.smsmanager.engine.model.ForwardTarget
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

data class Delivery(val outcome: DeliveryOutcome, val httpCode: Int? = null, val error: String? = null)

class WebhookSender(private val secrets: SecretStore) {

    fun post(target: ForwardTarget.Webhook, payload: String): Delivery {
        WebhookUrlPolicy.problem(target.url, target.allowLan)?.let { return permanent(it) }
        if (!StrictJson.isValid(payload)) return permanent("The rendered body is not valid JSON")
        return try {
            // As bytes, so OkHttp sends exactly "application/json" and exactly the bytes that were signed.
            val request = Request.Builder().url(target.url.trim())
                .post(payload.toByteArray(Charsets.UTF_8).toRequestBody(JSON))
            for ((name, value) in target.headers) {
                request.header(name, resolve(value) ?: return permanent("The value of header $name is missing"))
            }
            target.hmacSecretRef?.let { ref ->
                val secret = resolve(ref) ?: return permanent("The signing secret is missing")
                val unix = System.currentTimeMillis() / 1000
                request.header(WebhookSigner.TIMESTAMP_HEADER, unix.toString())
                request.header(WebhookSigner.SIGNATURE_HEADER, WebhookSigner.signature(secret, unix, payload))
            }
            client.newCall(request.build()).execute().use { response ->
                val outcome = RetryPolicy.forHttp(response.code)
                val error = if (outcome == DeliveryOutcome.SUCCESS) null else "HTTP ${response.code}"
                Delivery(outcome, response.code, error)
            }
        } catch (e: IOException) {
            Delivery(DeliveryOutcome.RETRY, error = "${e.javaClass.simpleName}: ${e.message}")
        } catch (_: IllegalArgumentException) {
            // OkHttp's message may quote a header value, so it is not passed on.
            permanent("Invalid URL or header")
        }
    }

    private fun resolve(value: String): String? =
        if (value.startsWith(ForwardTarget.SECRET_PREFIX)) {
            secrets.get(value.removePrefix(ForwardTarget.SECRET_PREFIX))
        } else {
            value
        }

    private fun permanent(error: String) = Delivery(DeliveryOutcome.PERMANENT_FAILURE, error = error)

    private companion object {
        val JSON = "application/json".toMediaType()

        // Redirects are off: following one could move a signed message to plain http or another host.
        val client: OkHttpClient = OkHttpClient.Builder()
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
