package dev.itayp.tasker.mcp

import dev.itayp.tasker.external.ExternalApiProblem
import dev.itayp.tasker.external.toUuidOrNull
import org.springframework.http.HttpStatus
import jakarta.validation.Validator
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/**
 * A tool call's arguments, with accessors that refuse a wrong type with a detail a model can act
 * on. The SDK validates arguments against the input schema too, but this keeps the handlers honest
 * when a client skips that.
 */
class McpArguments(
    private val values: Map<String, Any?>,
    private val jsonMapper: JsonMapper,
    private val validator: Validator,
) {

    fun string(name: String): String? = when (val value = values[name]) {
        null -> null
        is String -> value
        else -> invalid("'$name' must be a string.")
    }

    fun requiredString(name: String): String = string(name) ?: invalid("'$name' is required.")

    fun uuid(name: String): UUID =
        requiredString(name).toUuidOrNull() ?: invalid("'$name' is not a valid id.")

    fun boolean(name: String): Boolean? = when (val value = values[name]) {
        null -> null
        is Boolean -> value
        else -> invalid("'$name' must be true or false.")
    }

    fun int(name: String): Int? = when (val value = values[name]) {
        null -> null
        is Number -> value.toInt().takeIf { it.toDouble() == value.toDouble() } ?: invalid("'$name' must be a whole number.")
        else -> invalid("'$name' must be a whole number.")
    }

    fun long(name: String): Long? = when (val value = values[name]) {
        null -> null
        is Number -> value.toLong().takeIf { it.toDouble() == value.toDouble() } ?: invalid("'$name' must be a whole number.")
        else -> invalid("'$name' must be a whole number.")
    }

    fun stringList(name: String): List<String> = when (val value = values[name]) {
        null -> emptyList()
        is List<*> -> value.map { it as? String ?: invalid("'$name' must be a list of strings.") }
        else -> invalid("'$name' must be a list of strings.")
    }

    /**
     * The arguments minus [exclude], bound to [type] and checked with bean validation, the way the
     * REST API binds a `@Valid` JSON body.
     */
    fun <T : Any> bind(type: Class<T>, vararg exclude: String): T {
        val bound = try {
            jsonMapper.convertValue(values - exclude.toSet(), type)
        } catch (e: IllegalArgumentException) {
            invalid("Arguments don't match the tool's schema: ${reason(e)}")
        } catch (e: tools.jackson.core.JacksonException) {
            invalid("Arguments don't match the tool's schema: ${reason(e)}")
        }
        validator.validate(bound).minByOrNull { it.propertyPath.toString() }?.let {
            invalid("'${it.propertyPath}' ${it.message}.")
        }
        return bound
    }

    /** Jackson's own message names the offending field; it describes the caller's input, nothing server-side. */
    private fun reason(e: Exception): String =
        e.message?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(200) ?: "unreadable value"

    private fun invalid(detail: String): Nothing = throw ExternalApiProblem(HttpStatus.BAD_REQUEST, detail)
}
