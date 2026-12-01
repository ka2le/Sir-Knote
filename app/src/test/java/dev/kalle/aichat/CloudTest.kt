package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

class CloudProtocolTest {
    private fun rejects(block: ()->Unit) { try { block(); fail("Expected rejection") } catch(_: IllegalArgumentException) {} catch(_: IllegalStateException) {} }
    @Test fun pkceUsesRfc7636Vector() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",CloudProtocol.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        assertTrue(CloudProtocol.random().matches(Regex("[A-Za-z0-9_-]{43}")))
        assertNotEquals(CloudProtocol.random(),CloudProtocol.random())
    }
    @Test fun callbackBindsStateClientAndPath() {
        assertEquals("code" to "issued",CloudProtocol.callback("/auth/callback?code=code&state=s&client_id=issued","s",null))
        assertEquals("code" to "issued",CloudProtocol.callback("/auth/callback?code=code&state=s","s","issued"))
        listOf("/auth/callback?code=c&state=wrong&client_id=i","/callback?code=c&state=s&client_id=i",
            "/auth/callback?code=c&state=s","/auth/callback?code=c&state=s&client_id=dynamic_agent_client",
            "/auth/callback?code=c&state=s&state=s&client_id=i","/auth/callback?error=access_denied&state=s",
            "http://evil/auth/callback?code=c&state=s&client_id=i").forEach { target -> rejects { CloudProtocol.callback(target,"s",null) } }
        rejects { CloudProtocol.callback("/auth/callback?code=c&state=s&client_id=other","s","issued") }
    }
    private val pair=KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private fun encode(bytes: ByteArray)=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun token(claims: JSONObject, alg: String="RS256"): String {
        val unsigned=encode(JSONObject().put("alg",alg).put("kid","test").toString().toByteArray())+"."+encode(claims.toString().toByteArray())
        val sig=Signature.getInstance("SHA256withRSA").apply { initSign(pair.private); update(unsigned.toByteArray()) }.sign()
        return "$unsigned.${encode(sig)}"
    }
    private fun claims()=JSONObject().put("iss",CloudProtocol.ISSUER).put("aud","client").put("sub","subject").put("exp",2000).put("iat",900).put("nonce","nonce")
    private fun jwks(): JSONObject {
        val pub=pair.public as RSAPublicKey
        fun unsigned(bytes: ByteArray)=if(bytes[0]==0.toByte()) bytes.copyOfRange(1,bytes.size) else bytes
        return JSONObject().put("keys",JSONArray().put(JSONObject().put("kty","RSA").put("kid","test").put("use","sig").put("n",encode(unsigned(pub.modulus.toByteArray()))).put("e",encode(unsigned(pub.publicExponent.toByteArray())))))
    }
    @Test fun identityRequiresSignatureIssuerAudienceNonceTimeAndSubject() {
        val valid=token(claims())
        assertEquals("subject",CloudProtocol.validateIdentity(valid,jwks(),"client","nonce","subject",1000).getString("sub"))
        listOf(claims().put("iss","https://evil"),claims().put("aud","other"),claims().put("exp",999),claims().put("nonce","wrong"),claims().put("sub","other"),claims().put("nbf",1200),claims().put("iat",1200),claims().put("aud",JSONArray(listOf("client","other")))).forEach {
            rejects { CloudProtocol.validateIdentity(token(it),jwks(),"client","nonce","subject",1000) }
        }
        rejects { CloudProtocol.validateIdentity(token(claims(),"none"),jwks(),"client","nonce",now=1000) }
        val segments=valid.split('.')
        rejects { CloudProtocol.validateIdentity(segments[0]+"."+encode(claims().put("sub","forged").toString().toByteArray())+"."+segments[2],jwks(),"client","nonce",now=1000) }
    }
    @Test fun accountCatalogFiltersHiddenAndPreservesOrder() {
        val models=CloudProtocol.models(JSONObject("""{"models":[{"slug":"sol","display_name":"Sol","visibility":"list"},{"slug":"hidden","display_name":"Hidden","visibility":"hide"},{"slug":"gpt-6-luna","display_name":"Luna","visibility":"list"}]}"""))
        assertEquals(listOf("sol","gpt-6-luna"),models.map { it.slug })
    }
    @Test fun requestsCarryContextAndOnlySupportedPreviewFields() {
        val body=CloudProtocol.request("gpt-6-luna",listOf(CloudMessage("user","hello"),CloudMessage("assistant","hi"),CloudMessage("user","again")))
        assertEquals(setOf("model","input","instructions","store","stream","reasoning"),body.keys().asSequence().toSet())
        assertEquals("none",body.getJSONObject("reasoning").getString("effort"))
        assertFalse(body.getBoolean("store")); assertTrue(body.getBoolean("stream"))
        assertEquals(3,body.getJSONArray("input").length())
        rejects { CloudProtocol.request("x",listOf(CloudMessage("system","unsafe"))) }
        rejects { CloudProtocol.request("x",listOf(CloudMessage("assistant","partial","stopped"))) }
        val longHistory=List(60) { CloudMessage(if(it%2==0) "user" else "assistant", "Turn $it · " + "x".repeat(2000)) }
        val longRequest=CloudProtocol.request("gpt-6-luna",longHistory)
        assertEquals(60,longRequest.getJSONArray("input").length())
        assertEquals(longHistory.first().text,longRequest.getJSONArray("input").getJSONObject(0).getString("content"))
        assertEquals(longHistory.last().text,longRequest.getJSONArray("input").getJSONObject(59).getString("content"))
        assertEquals(32001,CloudProtocol.request("x",listOf(CloudMessage("user","x".repeat(32001))))
            .getJSONArray("input").getJSONObject(0).getString("content").length)
    }
    @Test fun thinkingIsOffForReasoningRequestsAndAbsentForNonReasoningModels() {
        for(model in listOf("gpt-6-luna","gpt-5.5","gpt-6.2-sol"))
            assertEquals("none",CloudProtocol.request(model,listOf(CloudMessage("user","Hello"))).getJSONObject("reasoning").getString("effort"))
        for(model in listOf("gpt-4o","gpt-4.1-mini","gpt-3.5-turbo","chatgpt-4o-latest"))
            assertFalse(CloudProtocol.request(model,listOf(CloudMessage("user","Hello"))).has("reasoning"))
    }
    @Test fun streamNeedsExplicitCompletionAndHandlesCrLfAndMultiline() {
        val events=mutableListOf<String>()
        val parser=CloudEvents { events+=it.getString("type") }
        listOf(": keepalive","event: response.output_text.delta","data: {\"type\":","data: \"response.output_text.delta\",\"delta\":\"Hi\"}","","data: {\"type\":\"response.completed\"}","").forEach(parser::line)
        parser.finish(); assertTrue(parser.completed)
        assertEquals(listOf("response.output_text.delta","response.completed"),events)
        rejects { CloudEvents {}.finish() }
        val partial=CloudEvents {}; partial.line("data: {\"type\":\"response.output_text.delta\",\"delta\":\"Partial\"}"); partial.line("")
        rejects { partial.finish() }
    }
    @Test fun failureIncompleteAndOversizedEventsNeverSucceed() {
        listOf("response.failed","response.incomplete","error").forEach { type ->
            val parser=CloudEvents {}; parser.line("data: {\"type\":\"$type\"}"); parser.line("")
            assertTrue(parser.terminal); assertFalse(parser.completed); rejects { parser.finish() }
        }
        rejects { CloudEvents {}.line("data: "+"x".repeat(262144)) }
    }
}
