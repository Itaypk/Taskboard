package dev.itayp.tasker.mcp

/**
 * A few helpers for writing tools' JSON Schemas by hand. Hand-written for the same reason the
 * OpenAPI contract is: the descriptions are the documentation a model reads, so they're worth
 * writing for it rather than deriving from DTOs.
 */
internal object McpSchemas {

    fun obj(properties: Map<String, Map<String, Any>>, required: List<String> = emptyList()): Map<String, Any> =
        buildMap {
            put("type", "object")
            put("properties", properties)
            if (required.isNotEmpty()) put("required", required)
            put("additionalProperties", false)
        }

    fun string(description: String, enum: List<String>? = null, maxLength: Int? = null): Map<String, Any> =
        buildMap {
            put("type", "string")
            put("description", description)
            enum?.let { put("enum", it) }
            maxLength?.let { put("maxLength", it) }
        }

    fun integer(description: String, minimum: Int? = null, maximum: Int? = null): Map<String, Any> =
        buildMap {
            put("type", "integer")
            put("description", description)
            minimum?.let { put("minimum", it) }
            maximum?.let { put("maximum", it) }
        }

    fun boolean(description: String): Map<String, Any> = mapOf("type" to "boolean", "description" to description)

    fun array(description: String, items: Map<String, Any>): Map<String, Any> =
        mapOf("type" to "array", "description" to description, "items" to items)

    /** An object nested inside arguments: no `additionalProperties: false`, so the operations' own checks speak. */
    fun nested(description: String, properties: Map<String, Map<String, Any>>, required: List<String> = emptyList()): Map<String, Any> =
        buildMap {
            put("type", "object")
            put("description", description)
            put("properties", properties)
            if (required.isNotEmpty()) put("required", required)
        }
}
