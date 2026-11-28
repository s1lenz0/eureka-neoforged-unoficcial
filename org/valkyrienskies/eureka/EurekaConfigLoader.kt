package org.valkyrienskies.eureka

import com.github.imifou.jsonschema.module.addon.annotation.JsonSchema
import com.google.common.primitives.Primitives
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.Path

/**
 * Backs [EurekaConfig.SERVER] with a real file: `config/vs_eureka.json`.
 *
 * VS 2.5 removed `VsiCore.registerConfigLegacy()`, so addon configs stopped being injected into
 * the VS config model and Eureka silently ran on its in-code defaults. Backing it with a
 * NeoForge ModConfigSpec built through `VSConfigApi` also did not work in practice — the spec
 * never got loaded (`spec.isLoaded()` stayed false, no TOML was ever written), so that route is
 * abandoned in favour of this small reflective loader.
 *
 * Behaviour:
 *  - first launch: write the file with every configurable field and its `@JsonSchema` description
 *    under `_descriptions`, so the file documents itself;
 *  - later launches: read it and write matching values back into `EurekaConfig.SERVER`;
 *  - anything unreadable or mistyped is skipped and reported, never fatal.
 */
object EurekaConfigLoader {
    private val GSON = GsonBuilder().setPrettyPrinting().create()

    private val SUPPORTED = setOf(
        java.lang.Float::class.java,
        java.lang.Double::class.java,
        java.lang.Integer::class.java,
        java.lang.Long::class.java,
        java.lang.Boolean::class.java,
        String::class.java
    )

    @JvmStatic
    fun load(configDir: Path) {
        val target = EurekaConfig.SERVER
        val fields = target.javaClass.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && SUPPORTED.contains(Primitives.wrap(it.type)) }
            .onEach { it.isAccessible = true }
        val file = configDir.resolve("vs_eureka.json")

        try {
            if (!Files.exists(file)) {
                val root = JsonObject()
                for (f in fields) {
                    f.isAccessible = true
                    root.add(f.name, GSON.toJsonTree(f.get(target)))
                }
                val descriptions = JsonObject()
                for (f in fields) {
                    val d = f.getAnnotation(JsonSchema::class.java)?.description
                    if (!d.isNullOrEmpty()) descriptions.addProperty(f.name, d)
                }
                root.add("_descriptions", descriptions)
                Files.createDirectories(configDir)
                Files.write(file, GSON.toJson(root).toByteArray(Charsets.UTF_8))
                println("[VS_Eureka] wrote default config -> $file (${fields.size} entries)")
                return
            }

            val root = JsonParser.parseString(Files.readString(file)).asJsonObject
            var applied = 0
            var skipped = 0
            for (f in fields) {
                val node = root.get(f.name)
                if (node == null || !node.isJsonPrimitive) {
                    skipped++
                    continue
                }
                val cur = f.get(target)
                val value: Any? = try {
                    when (cur) {
                        is Float -> node.asFloat
                        is Double -> node.asDouble
                        is Int -> node.asInt
                        is Long -> node.asLong
                        is Boolean -> node.asBoolean
                        is String -> node.asString
                        else -> null
                    }
                } catch (t: Throwable) {
                    null
                }
                if (value == null) {
                    skipped++
                } else {
                    f.isAccessible = true
                    f.set(target, value)
                    applied++
                }
            }
            println(
                "[VS_Eureka] config loaded from $file -> applied=$applied skipped=$skipped " +
                    "(maxSpeedFromEngines=${EurekaConfig.SERVER.maxSpeedFromEngines}, " +
                    "turnSpeed=${EurekaConfig.SERVER.turnSpeed}, " +
                    "maxShipBlocks=${EurekaConfig.SERVER.maxShipBlocks})"
            )
        } catch (t: Throwable) {
            System.err.println("[VS_Eureka] config handling failed, keeping in-code defaults: $t")
            t.printStackTrace()
        }
    }
}
