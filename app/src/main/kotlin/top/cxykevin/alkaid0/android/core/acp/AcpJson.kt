package top.cxykevin.alkaid0.android.core.acp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

fun JsonObject.bool(key: String): Boolean =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false

fun JsonObject.int(key: String): Int =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0

/** Helpers for the loosely-typed ACP payloads. */
object AcpJson {
    private val pretty = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    /**
     * Concatenates the human-visible text of an ACP content value. Handles a
     * single block, an array of blocks, and alkaid0's nested `type: "content"`
     * wrapper.
     */
    fun textOf(element: JsonElement?): String = when (element) {
        null -> ""
        is JsonPrimitive -> element.contentOrNull ?: ""
        is JsonArray -> element.joinToString("") { textOf(it) }
        is JsonObject -> when (element.str("type")) {
            "text" -> element.str("text") ?: ""
            "image" -> "[图片]"
            "content" -> textOf(element["content"])
            else -> ""
        }
    }

    /** Pretty-printed tool arguments from `alk.cxykevin.top/calling_info`. */
    fun callingInfoArgs(element: JsonElement?): String? {
        val blocks = when (element) {
            is JsonArray -> element.toList()
            is JsonObject -> listOf(element)
            else -> return null
        }
        for (block in blocks) {
            val obj = block as? JsonObject ?: continue
            if (obj.str("type") != "alk.cxykevin.top/calling_info") continue
            val args = obj["args"] ?: continue
            return pretty.encodeToString(JsonElement.serializer(), args)
        }
        return null
    }

    /** All non-argument text blocks of a tool call, joined with newlines. */
    fun toolOutputText(element: JsonElement?): String {
        val blocks = when (element) {
            is JsonArray -> element.toList()
            is JsonObject -> listOf(element)
            else -> return ""
        }
        return blocks.mapNotNull { block ->
            val obj = block as? JsonObject ?: return@mapNotNull null
            when (obj.str("type")) {
                "content" -> textOf(obj["content"]).takeIf { it.isNotBlank() }
                "text" -> obj.str("text")?.takeIf { it.isNotBlank() }
                else -> null
            }
        }.distinct().joinToString("\n")
    }
}
