package io.github.wellnoted.batchwise.core.state

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.modules.SerializersModule

/**
 * Lets a Json that reads changes carry on past a `kind` it has never heard of. A newer server, or an app
 * that is a version ahead, can add change kinds at any time. Without this, one unknown kind makes the
 * whole list fail to decode, which stalls sync on it for good.
 *
 * Add [module] to the `serializersModule` of every Json that reads changes from outside this build (the
 * phone's sync and its stored batches). With it an unknown kind decodes to [Change.Unknown], and encoding
 * that writes the original object back unchanged, so a stored or relayed batch is never altered.
 *
 * Only an unknown *kind* is tolerated. A known kind with a missing or invalid field still fails, since
 * that is a real mistake rather than a newer version.
 */
object ChangeJson {
    val module: SerializersModule = SerializersModule {
        polymorphicDefaultDeserializer(Change::class) { kind -> kind?.let(::UnknownDeserializer) }
        polymorphicDefaultSerializer(Change::class) { change -> (change as? Change.Unknown)?.let(::UnknownSerializer) }
    }

    /** Every kind this build knows, from the code, so a test or a diagnostic can compare it with what a server sends. */
    fun knownKinds(): Set<String> =
        Change.serializer().descriptor.getElementDescriptor(1).elementNames.toSet()
}

/** Reads the rest of an object of an unknown [kind] whole. */
private class UnknownDeserializer(private val kind: String) : DeserializationStrategy<Change> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor(kind)

    override fun deserialize(decoder: Decoder): Change {
        val json = decoder as? JsonDecoder ?: throw SerializationException("Change kind '$kind' is not known, and only JSON can carry it past")
        val raw = json.decodeJsonElement() as? JsonObject ?: throw SerializationException("Change '$kind' is not a JSON object")
        return Change.Unknown(kind, raw)
    }
}

/**
 * Writes an [Change.Unknown] as it came. The descriptor is named after its original kind and has one element
 * per original field, so the polymorphic writer puts the original `kind` first, as for any change.
 */
private class UnknownSerializer(unknown: Change.Unknown) : SerializationStrategy<Change> {
    private val fields: List<Pair<String, JsonElement>> = unknown.raw.entries.filter { it.key != "kind" }.map { it.key to it.value }

    override val descriptor: SerialDescriptor = buildClassSerialDescriptor(unknown.kind) {
        fields.forEach { (name, _) -> element(name, JsonElement.serializer().descriptor) }
    }

    override fun serialize(encoder: Encoder, value: Change) {
        val out = encoder.beginStructure(descriptor)
        fields.forEachIndexed { i, (_, v) -> out.encodeSerializableElement(descriptor, i, JsonElement.serializer(), v) }
        out.endStructure(descriptor)
    }
}
