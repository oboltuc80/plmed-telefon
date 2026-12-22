package pl.plmed.telefon.modules.server.routes

import pl.plmed.telefon.modules.calls.CallsService
import pl.plmed.telefon.modules.calls.domain.CallState
import pl.plmed.telefon.modules.server.domain.PostCallsRequest
import pl.plmed.telefon.modules.server.domain.PostCallsResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.post
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class CallsRoutes : KoinComponent {
    private val callsService: CallsService by inject()

    fun register(routing: Route) {
        routing.registerRoutes()
    }

    private fun Route.registerRoutes() {
//        get("") {
//            val currentCall = callsService.getCall()
//
//            call.respond(currentCall)
//        }

        post("") {
            val request = call.receive<PostCallsRequest>()

            val phoneNumber = request.call.phoneNumber
            callsService.startCall(phoneNumber)
            call.respond(HttpStatusCode.OK, PostCallsResponse(request.call))
        }

        delete("") {
            val currentCall = callsService.getCall()
            if (currentCall.state == CallState.Idle) {
                call.respond(
                    HttpStatusCode.NotFound,
                    mapOf("message" to "No ringing or active call")
                )
                return@delete
            }

            if (!callsService.endCall()) {
                throw RuntimeException("Failed to end call")
            }
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
