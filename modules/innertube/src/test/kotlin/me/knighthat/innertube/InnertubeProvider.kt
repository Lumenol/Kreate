package me.knighthat.innertube

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json

class InnertubeProvider private constructor(
    override val client: HttpClient
): Innertube.KtorProvider {

    override val cookies: String = ""
    override val dataSyncId: String? = null
    override val visitorData: String = Constants.CHROME_WINDOWS_VISITOR_DATA

    companion object {

        private fun HttpClientConfig<*>.configure() {
            expectSuccess = true

            install( ContentNegotiation ) {
                json( JSON )
            }
        }

        /** Sends requests to YouTube, only for tests tagged `network` */
        fun live() = InnertubeProvider( HttpClient( OkHttp ) { configure() } )

        /** Never reaches the network, [answer] returns the JSON that YouTube would send */
        fun recorded( answer: suspend (HttpRequestData) -> String ) = InnertubeProvider(
            HttpClient(
                MockEngine { request -> respondJson( answer( request ) ) }
            ) { configure() }
        )

        private fun MockRequestHandleScope.respondJson( content: String ): HttpResponseData =
            respond(
                content = content,
                headers = headersOf( HttpHeaders.ContentType, ContentType.Application.Json.toString() )
            )
    }
}
