package dev.itayp.tasker.mcp

import org.yaml.snakeyaml.Yaml

/**
 * The tools' output schemas, taken from the external API's OpenAPI contract
 * (`static/external-api/openapi.yaml`). The tools return the REST API's own DTOs, so the contract
 * already describes them, descriptions included; copying them here would be a second copy to keep
 * in step. `McpOutputSchemaTest` checks real tool results against them, strictly, so a field the
 * DTOs gain and the contract lacks fails the build rather than going unadvertised.
 *
 * Each schema is self-contained: the component it names, plus the components it refers to under
 * `$defs` (refs rewritten from `#/components/schemas/X` to `#/$defs/X`). OpenAPI 3.1 schemas are
 * JSON Schema 2020-12, the dialect MCP assumes.
 */
internal object McpOutputSchemas {

    private const val CONTRACT = "static/external-api/openapi.yaml"
    private const val COMPONENT_REF = "#/components/schemas/"
    private const val DEFS_REF = "#/\$defs/"

    @Suppress("UNCHECKED_CAST")
    private val components: Map<String, Any> by lazy {
        val stream = requireNotNull(McpOutputSchemas::class.java.classLoader.getResourceAsStream(CONTRACT)) { "$CONTRACT missing" }
        val document = stream.use { Yaml().load<Map<String, Any>>(it) }
        (document["components"] as Map<String, Any>)["schemas"] as Map<String, Any>
    }

    /** The result is the component itself, e.g. `Task`. */
    @Suppress("UNCHECKED_CAST")
    fun component(name: String): Map<String, Any> = withDefs(rewrite(componentSchema(name)) as Map<String, Any>)

    /** The result is `{property: [component, …]}`, the shape of the list tools. */
    fun listOf(property: String, component: String, description: String): Map<String, Any> =
        withDefs(
            mapOf(
                "type" to "object",
                "required" to listOf(property),
                "properties" to mapOf(
                    property to mapOf("type" to "array", "description" to description, "items" to mapOf("\$ref" to DEFS_REF + component)),
                ),
            ),
        )

    private fun componentSchema(name: String): Any = requireNotNull(components[name]) { "No component '$name' in $CONTRACT" }

    /** Adds every component [schema] refers to, directly or not, under `$defs`. */
    private fun withDefs(schema: Map<String, Any>): Map<String, Any> {
        val needed = linkedSetOf<String>()
        val queue = ArrayDeque(refs(schema))
        while (queue.isNotEmpty()) {
            val name = queue.removeFirst()
            if (needed.add(name)) queue.addAll(refs(componentSchema(name)))
        }
        if (needed.isEmpty()) return schema
        return schema + ("\$defs" to needed.associateWith { rewrite(componentSchema(it)) })
    }

    /** Refs in [schema] are already rewritten to `$defs` (a root) or still `#/components/…` (a component). */
    private fun refs(node: Any?): List<String> = when (node) {
        is Map<*, *> -> node.entries.flatMap { (key, value) ->
            if (key == "\$ref" && value is String) listOf(value.removePrefix(COMPONENT_REF).removePrefix(DEFS_REF))
            else refs(value)
        }
        is List<*> -> node.flatMap(::refs)
        else -> emptyList()
    }

    private fun rewrite(node: Any?): Any? = when (node) {
        is Map<*, *> -> node.entries.associate { (key, value) ->
            key as String to if (key == "\$ref" && value is String) value.replace(COMPONENT_REF, DEFS_REF) else rewrite(value)
        }
        is List<*> -> node.map(::rewrite)
        else -> node
    }
}
