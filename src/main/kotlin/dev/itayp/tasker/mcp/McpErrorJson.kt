package dev.itayp.tasker.mcp

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper
import io.modelcontextprotocol.spec.McpError
import tools.jackson.core.JsonGenerator
import tools.jackson.databind.SerializationContext
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.module.SimpleModule
import tools.jackson.databind.ser.std.StdSerializer

/**
 * The JSON mapper for the classic transport. When it refuses a request before reading a JSON-RPC
 * message from it (unparseable body, wrong `Accept`), the SDK (2.2.1) writes the [McpError]
 * exception itself, so the default mapper sends its whole stack trace. This one writes the JSON-RPC
 * error response the client expects.
 */
internal fun mcpJsonMapper(): JacksonMcpJsonMapper = JacksonMcpJsonMapper(
    JsonMapper.builder()
        .addModule(SimpleModule().addSerializer(McpError::class.java, McpErrorSerializer))
        .build(),
)

private object McpErrorSerializer : StdSerializer<McpError>(McpError::class.java) {
    private fun readResolve(): Any = McpErrorSerializer

    override fun serialize(value: McpError, gen: JsonGenerator, ctxt: SerializationContext) {
        gen.writeStartObject()
        gen.writeStringProperty("jsonrpc", "2.0")
        // No request was read, so there is no id to answer; JSON-RPC asks for null then.
        gen.writeNullProperty("id")
        gen.writeObjectPropertyStart("error")
        gen.writeNumberProperty("code", value.jsonRpcError.code())
        gen.writeStringProperty("message", value.jsonRpcError.message())
        gen.writeEndObject()
        gen.writeEndObject()
    }
}
