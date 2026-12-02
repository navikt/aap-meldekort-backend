package no.nav.aap.meldekort

import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.hooks.ResponseSent
import io.ktor.server.request.httpMethod
import io.ktor.server.request.uri
import io.ktor.server.routing.RoutingPipelineCall
import io.ktor.util.AttributeKey
import net.logstash.logback.marker.Markers
import no.nav.aap.tilgang.log

private val userAttribute = AttributeKey<String>("x_user")
private val startTimeAttribute = AttributeKey<Long>("startTime")
private val loggingPerformed = AttributeKey<Boolean>("requestLoggingPerformed")

val RequestLoggerPlugin =
    createRouteScopedPlugin("ServerRequestLoggingPlugin") {
        onCall { call ->
            call.attributes.put(loggingPerformed, false)
            call.attributes.put(startTimeAttribute, System.currentTimeMillis())
        }

        on(ResponseSent) { call ->
            if (!call.attributes[loggingPerformed]) {
                val duration = call.attributes[startTimeAttribute].let { System.currentTimeMillis() - it }
                val method = call.request.httpMethod.value
                val responseCode = call.response.status()?.value
                val requestUriTemplate = extractUrlTemplate(call)

                val markers =
                    Markers.appendEntries(
                        mapOf(
                            "x_method" to method,
                            "x_response_code" to responseCode,
                            "response_time" to duration,
                            "x_request_uri" to requestUriTemplate,
                            "x_user" to (call.attributes.getOrNull(userAttribute) ?: "unknown"),
                        ),
                    )

                log.info(markers, "Processed {} {} {} in {} ms", responseCode, method, call.request.uri, duration)

                // Workaround to avoid duplicate logging due to handling of unathorized both in Authenticate-plugin and StatusPages
                call.attributes.put(loggingPerformed, true)
            }
        }
    }

/**
 * For å kunne gruppere i relevant verktøy uten unike identifikatorer, og med path params sine faktiske navn i koden.
 * - "/api/vedtak/123" -> "/api/vedtak/{vedtakId}"
 * - "/api/vedtak?fomdato=2024-01-01&noe=annet" -> "/api/vedtak?fomdato,noe"
 */
private fun extractUrlTemplate(call: ApplicationCall): String? =
    when (call) {
        is RoutingPipelineCall ->
            (call.route.parent ?: call.route) // Drop METHOD part
                .toString()
                .replace("/(authenticate \"default\")", "", true) // Alle sikrede endepunkter wrappes av authenticate
                .plus(
                    call.request.queryParameters
                        .entries()
                        .joinToString(prefix = "?", separator = ",") { it.key },
                )

        else -> null
    }
