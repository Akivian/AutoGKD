package li.gkd.app.agent.harness

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A regular JsonObject silently keeps the last action or target when keys repeat. */
object DecisionFields : DeserializationStrategy<JsonObject> {
    override val descriptor =
        MapSerializer(String.serializer(), JsonPrimitive.serializer()).descriptor

    override fun deserialize(decoder: Decoder): JsonObject =
        decoder.decodeStructure(descriptor) {
            val fields = mutableMapOf<String, JsonPrimitive>()
            while (true) {
                val index = decodeElementIndex(descriptor)
                if (index == CompositeDecoder.DECODE_DONE) break
                val key = decodeStringElement(descriptor, index)
                if (key in fields) throw SerializationException("Duplicate decision key")
                val valueIndex = decodeElementIndex(descriptor)
                if (valueIndex != index + 1) throw SerializationException("Missing decision value")
                fields[key] =
                    decodeSerializableElement(descriptor, valueIndex, JsonPrimitive.serializer())
            }
            JsonObject(fields)
        }
}
