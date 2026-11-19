package top.cxykevin.alkaid0.android.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException

/**
 * Read/write access to alkaid0's `config.json`. The file lives in the app
 * sandbox (`files/alkaid0/etc/config.json`) and is bind-mounted into the
 * container at `/etc/alkaid0/config.json`, the path alkaid0 uses for a
 * system-wide Linux install. The same directory holds the Python venv.
 *
 * Everything is kept as a JSON tree so unknown/future fields written by the
 * server or the user survive an edit from the app.
 */
class Alkaid0Config(private val paths: AppPaths) {
    private val json = Json {
        prettyPrint = true
        prettyPrintIndent = "    "
        ignoreUnknownKeys = true
        isLenient = true
    }

    data class Server(
        val key: String,
        val host: String,
        val port: Int,
        val path: String,
    )

    data class Model(
        val index: Int,
        val name: String,
        val modelId: String,
        val providerUrl: String,
        val providerKey: String,
        val tokenLimit: Int,
        val maxCompletionTokens: Int,
        val enableThinking: Boolean,
        val hidden: Boolean,
        val visionMaxImageDimension: Int,
    ) {
        val configured: Boolean
            get() = modelId.isNotBlank() && providerUrl.isNotBlank() && providerKey.isNotBlank()
    }

    fun exists(): Boolean = paths.configFile.isFile

    fun read(): JsonObject {
        val file = paths.configFile
        if (!file.isFile) return parse(DEFAULT_CONFIG.replace(KEY_PLACEHOLDER, "missing"))
        return try {
            parse(file.readText())
        } catch (e: Exception) {
            LogBus.append(LogBus.Source.SYSTEM, "config.json 解析失败，使用默认配置: ${e.message}")
            parse(DEFAULT_CONFIG.replace(KEY_PLACEHOLDER, "missing"))
        }
    }

    fun write(obj: JsonObject) {
        paths.configDir.mkdirs()
        val text = json.encodeToString(JsonObject.serializer(), obj)
        val tmp = File(paths.configDir, "config.json.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(paths.configFile)) {
            paths.configFile.writeText(text)
            tmp.delete()
        }
    }

    /** Creates a default config if it is missing or unparsable. */
    fun ensureDefault(serverKey: String, port: Int) {
        paths.configDir.mkdirs()
        migrateLegacyConfig()
        if (paths.configFile.isFile) {
            val ok = runCatching {
                parse(paths.configFile.readText()).let { it["Server"] != null }
            }.getOrDefault(false)
            if (ok) return
        }
        val obj = parse(DEFAULT_CONFIG.replace(KEY_PLACEHOLDER, serverKey))
            .withServerPort(port)
        write(obj)
    }

    fun ensureExists() {
        if (!paths.configFile.isFile) {
            paths.configDir.mkdirs()
            migrateLegacyConfig()
        }
        if (!paths.configFile.isFile) {
            write(parse(DEFAULT_CONFIG.replace(KEY_PLACEHOLDER, "")))
        }
    }

    fun server(): Server {
        val obj = read()
        val s = obj["Server"] as? JsonObject
        return Server(
            key = s.string("key"),
            host = s.string("host").ifBlank { "127.0.0.1" },
            port = s.int("port").takeIf { it in 1..65535 } ?: Prefs.DEFAULT_PORT,
            path = s.string("path").ifBlank { "/acp" },
        )
    }

    fun setServer(key: String? = null, port: Int? = null, host: String? = null, path: String? = null) {
        val obj = read()
        val current = (obj["Server"] as? JsonObject) ?: JsonObject(emptyMap())
        val updated = buildJsonObject {
            current.forEach { (k, v) -> put(k, v) }
            key?.let { put("key", it) }
            port?.let { put("port", it) }
            host?.let { put("host", it) }
            path?.let { put("path", it) }
        }
        write(obj.with("Server", updated))
    }

    fun models(): List<Model> {
        val models = (read()["Model"] as? JsonObject)?.get("Models") as? JsonObject ?: return emptyList()
        return models.keys.mapNotNull { key -> key.toIntOrNull() }.sorted().mapNotNull { index ->
            val m = models[index.toString()] as? JsonObject ?: return@mapNotNull null
            Model(
                index = index,
                name = m.string("ModelName").ifBlank { "模型 $index" },
                modelId = m.string("ModelID"),
                providerUrl = m.string("ProviderURL"),
                providerKey = m.string("ProviderKey"),
                tokenLimit = m.int("TokenLimit").takeIf { it > 0 } ?: 131072,
                maxCompletionTokens = m.int("MaxCompletionTokens").takeIf { it > 0 } ?: 16384,
                enableThinking = m.bool("EnableThinking"),
                hidden = m.bool("Hide"),
                visionMaxImageDimension = m.int("VisionMaxImageDimension").takeIf { it > 0 } ?: 1568,
            )
        }
    }

    fun configuredModels(): List<Model> = models().filter { it.configured }

    fun defaultModelId(): Int =
        (read()["Model"] as? JsonObject)?.int("DefaultModelID") ?: 0

    fun setDefaultModel(index: Int) {
        val obj = read()
        val model = (obj["Model"] as? JsonObject) ?: JsonObject(emptyMap())
        write(obj.with("Model", model.with("DefaultModelID", JsonPrimitive(index))))
    }

    fun updateModel(model: Model) {
        val obj = read()
        val root = (obj["Model"] as? JsonObject) ?: JsonObject(emptyMap())
        val models = (root["Models"] as? JsonObject) ?: JsonObject(emptyMap())
        val old = (models[model.index.toString()] as? JsonObject) ?: JsonObject(emptyMap())
        val updated = buildJsonObject {
            old.forEach { (k, v) -> put(k, v) }
            put("ModelName", JsonPrimitive(model.name))
            put("ModelID", JsonPrimitive(model.modelId))
            put("ProviderURL", JsonPrimitive(model.providerUrl))
            put("ProviderKey", JsonPrimitive(model.providerKey))
            put("TokenLimit", JsonPrimitive(model.tokenLimit))
            put("MaxCompletionTokens", JsonPrimitive(model.maxCompletionTokens))
            put("EnableThinking", JsonPrimitive(model.enableThinking))
            put("Hide", JsonPrimitive(model.hidden))
            put("VisionMaxImageDimension", JsonPrimitive(model.visionMaxImageDimension))
        }
        val newModels = models.with(model.index.toString(), updated)
        write(obj.with("Model", root.with("Models", newModels)))
    }

    fun addModel(): Int {
        val existing = models()
        val index = (existing.maxOfOrNull { it.index } ?: -1) + 1
        updateModel(
            Model(
                index = index,
                name = "模型 $index",
                modelId = "",
                providerUrl = "",
                providerKey = "",
                tokenLimit = 131072,
                maxCompletionTokens = 16384,
                enableThinking = true,
                hidden = false,
                visionMaxImageDimension = 1568,
            ),
        )
        return index
    }

    fun removeModel(index: Int): Boolean {
        val list = models()
        if (list.size <= 1) return false
        val obj = read()
        val root = (obj["Model"] as? JsonObject) ?: return false
        val models = (root["Models"] as? JsonObject) ?: return false
        val newModels = JsonObject(models.toMutableMap().apply { remove(index.toString()) })
        var updatedRoot = root.with("Models", newModels)
        if (defaultModelId() == index) {
            val next = list.firstOrNull { it.index != index }?.index ?: 0
            updatedRoot = updatedRoot.with("DefaultModelID", JsonPrimitive(next))
        }
        write(obj.with("Model", updatedRoot))
        return true
    }

    fun rawJson(): String = json.encodeToString(JsonObject.serializer(), read())

    /** Returns null on success, or a human readable error. */
    fun saveRawJson(text: String): String? {
        val obj = try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: Exception) {
            return "JSON 格式错误: ${e.message}"
        }
        if (obj["Server"] == null) return "缺少 Server 段"
        if (obj["Model"] == null) return "缺少 Model 段"
        return try {
            write(obj)
            null
        } catch (e: IOException) {
            "写入失败: ${e.message}"
        }
    }

    /** Deep-merge free-form text into an existing object (used by the advanced editor). */
    fun replaceWithRaw(text: String): String? = saveRawJson(text)

    /**
     * Older builds kept config.json inside the rootfs. Copy it once into the
     * new sandbox location so models/keys survive a rootfs upgrade.
     */
    private fun migrateLegacyConfig() {
        if (paths.configFile.isFile || !paths.legacyConfigFile.isFile) return
        runCatching {
            paths.configDir.mkdirs()
            paths.legacyConfigFile.copyTo(paths.configFile, overwrite = false)
            LogBus.append(
                LogBus.Source.SYSTEM,
                "已迁移旧配置: ${paths.legacyConfigFile.absolutePath} -> ${paths.configFile.absolutePath}",
            )
        }.onFailure {
            LogBus.append(LogBus.Source.SYSTEM, "迁移旧配置失败: ${it.message}")
        }
    }

    private fun parse(text: String): JsonObject = json.parseToJsonElement(text).jsonObject

    private fun JsonObject.with(key: String, value: JsonElement): JsonObject =
        JsonObject(toMutableMap().apply { put(key, value) })

    private fun JsonObject?.string(key: String): String =
        (this?.get(key) as? JsonPrimitive)?.contentOrNullSafe() ?: ""

    private fun JsonObject?.int(key: String): Int =
        (this?.get(key) as? JsonPrimitive)?.intOrNull ?: 0

    private fun JsonObject?.bool(key: String): Boolean =
        (this?.get(key) as? JsonPrimitive)?.booleanOrNull ?: false

    private fun JsonPrimitive.contentOrNullSafe(): String =
        if (this is JsonNull) "" else this.jsonPrimitive.content

    private fun JsonObject.withServerPort(port: Int): JsonObject {
        val server = (this["Server"] as? JsonObject) ?: return this
        return with("Server", server.with("port", JsonPrimitive(port)))
    }

    companion object {
        private const val KEY_PLACEHOLDER = "__SERVER_KEY__"

        /**
         * Sensible defaults for a phone-sized deployment:
         *  * loopback-only WebSocket, random key, no stdio server
         *  * sandbox disabled — proot already isolates the filesystem and user
         *    namespaces are unavailable inside a ptrace-based container
         *  * telemetry off
         */
        val DEFAULT_CONFIG = """
        {
            "${'$'}schema": "https://raw.githubusercontent.com/cxykevin/alkaid0/refs/heads/main/docs/schemas/config.json",
            "Version": 1,
            "ThemeID": 0,
            "Model": {
                "ProviderURL": "",
                "ProviderKey": "",
                "DefaultModelID": 0,
                "Models": {
                    "0": {
                        "ModelName": "未命名模型",
                        "ModelID": "",
                        "ProviderURL": "",
                        "ProviderKey": "",
                        "EnableThinking": true,
                        "TokenLimit": 131072,
                        "MaxCompletionTokens": 16384,
                        "CompressSize": 131072,
                        "VisionMaxImageDimension": 1568,
                        "ProviderSpecificConfig": {
                            "EnableUsage": true
                        }
                    }
                }
            },
            "Agent": {
                "Agents": {},
                "IgnoreBuiltinAgents": false,
                "GlobalPrompt": "始终使用中文回答",
                "SummaryModel": 0,
                "GoalCheckModel": -1,
                "MaxCallCount": 50,
                "AutoApprove": "",
                "AutoReject": "",
                "IgnoreDefaultRules": false,
                "DisablePromptPreprocess": false,
                "UseShell": "",
                "User": "",
                "UserGroup": "",
                "TerminalEnvs": {
                    "LANG": "C.UTF-8"
                },
                "DisableSandbox": true
            },
            "ignoreSignals": false,
            "Context": {
                "LSP": {
                    "Enabled": false,
                    "IdleTimeout": 600,
                    "LanguageServers": {}
                },
                "EmbeddingModelID": -1,
                "SearchSummaryModel": 0,
                "OnlineSearch": {
                    "timeout": 30,
                    "proxy_url": "",
                    "retry_count": 3,
                    "bing": {
                        "enable": true,
                        "min_delay": 2,
                        "max_delay": 5,
                        "max_results": 10
                    }
                },
                "Codebase": {
                    "BM25Weight": 0.7,
                    "VectorMinSimilarity": 0.5,
                    "BM25RetentionScore": 0.0
                }
            },
            "Server": {
                "key": "__SERVER_KEY__",
                "path": "/acp",
                "host": "127.0.0.1",
                "port": 7433,
                "disableStdioServer": true,
                "sessionTimeout": 60
            },
            "Feedback": {
                "DisableAutoTelemetry": true
            }
        }
        """.trimIndent()
    }
}
