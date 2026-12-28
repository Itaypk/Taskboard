package dev.itayp.tasker.model.request

import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.deser.std.StdDeserializer

/**
 * Reads an integer field, refusing a fraction. By default Jackson truncates one (1.5 becomes 1), so
 * the caller is told the write succeeded with a value it never sent. `1.0` is still an integer.
 */
class WholeNumberDeserializer : StdDeserializer<Int>(Int::class.javaObjectType) {

    override fun deserialize(p: JsonParser, ctxt: DeserializationContext): Int {
        if (p.currentToken() == JsonToken.VALUE_NUMBER_FLOAT) {
            val value = p.doubleValue
            if (value != value.toInt().toDouble()) {
                return ctxt.reportInputMismatch(this, "'%s' must be a whole number.", p.currentName())
            }
            return value.toInt()
        }
        return _parseIntPrimitive(p, ctxt)
    }
}
