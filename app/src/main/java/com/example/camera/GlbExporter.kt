package com.example.camera

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object GlbExporter {
    fun write(meshFrames: List<MeshFrame>, output: File) {
        require(meshFrames.isNotEmpty()) { "No scan geometry was captured" }

        val binary = ByteArrayOutputStream()
        val bufferViews = JSONArray()
        val accessors = JSONArray()
        val images = JSONArray()
        val textures = JSONArray()
        val materials = JSONArray()
        val primitives = JSONArray()

        fun addBufferView(data: ByteArray, target: Int? = null): Int {
            while (binary.size() % 4 != 0) binary.write(0)
            val offset = binary.size()
            binary.write(data)
            val view = JSONObject()
                .put("buffer", 0)
                .put("byteOffset", offset)
                .put("byteLength", data.size)
            if (target != null) view.put("target", target)
            bufferViews.put(view)
            return bufferViews.length() - 1
        }

        fun addAccessor(
            view: Int,
            componentType: Int,
            count: Int,
            type: String,
            minimum: JSONArray? = null,
            maximum: JSONArray? = null
        ): Int {
            val accessor = JSONObject()
                .put("bufferView", view)
                .put("componentType", componentType)
                .put("count", count)
                .put("type", type)
            if (minimum != null) accessor.put("min", minimum)
            if (maximum != null) accessor.put("max", maximum)
            accessors.put(accessor)
            return accessors.length() - 1
        }

        meshFrames.forEach { mesh ->
            val positionView = addBufferView(floatBytes(mesh.positions), ARRAY_BUFFER)
            val texCoordView = addBufferView(floatBytes(mesh.texCoords), ARRAY_BUFFER)
            val indexView = addBufferView(intBytes(mesh.indices), ELEMENT_ARRAY_BUFFER)
            val imageView = addBufferView(mesh.jpeg)

            val positionCount = mesh.positions.size / 3
            val positionMin = JSONArray()
            val positionMax = JSONArray()
            for (axis in 0..2) {
                val values = mesh.positions.asList().filterIndexed { index, _ -> index % 3 == axis }
                positionMin.put(values.min())
                positionMax.put(values.max())
            }
            val positionAccessor = addAccessor(
                positionView,
                FLOAT,
                positionCount,
                "VEC3",
                positionMin,
                positionMax
            )
            val texCoordAccessor = addAccessor(
                texCoordView,
                FLOAT,
                mesh.texCoords.size / 2,
                "VEC2"
            )
            val indexAccessor = addAccessor(
                indexView,
                UNSIGNED_INT,
                mesh.indices.size,
                "SCALAR",
                JSONArray().put(mesh.indices.min()),
                JSONArray().put(mesh.indices.max())
            )

            val imageIndex = images.length()
            images.put(
                JSONObject()
                    .put("bufferView", imageView)
                    .put("mimeType", "image/jpeg")
                    .put("name", "scan-texture-$imageIndex")
            )
            val textureIndex = textures.length()
            textures.put(JSONObject().put("sampler", 0).put("source", imageIndex))
            val materialIndex = materials.length()
            materials.put(
                JSONObject()
                    .put("doubleSided", true)
                    .put(
                        "pbrMetallicRoughness",
                        JSONObject().put(
                            "baseColorTexture",
                            JSONObject().put("index", textureIndex)
                        )
                    )
            )
            primitives.put(
                JSONObject()
                    .put(
                        "attributes",
                        JSONObject()
                            .put("POSITION", positionAccessor)
                            .put("TEXCOORD_0", texCoordAccessor)
                    )
                    .put("indices", indexAccessor)
                    .put("material", materialIndex)
                )
        }

        val binaryData = binary.toByteArray()
        val root = JSONObject()
            .put(
                "asset",
                JSONObject()
                    .put("version", "2.0")
                    .put("generator", "3D Camera ARCore Depth")
            )
            .put("scene", 0)
            .put("scenes", JSONArray().put(JSONObject().put("nodes", JSONArray().put(0))))
            .put("nodes", JSONArray().put(JSONObject().put("mesh", 0)))
            .put("meshes", JSONArray().put(JSONObject().put("primitives", primitives)))
            .put("materials", materials)
            .put("textures", textures)
            .put("images", images)
            .put("samplers", JSONArray().put(JSONObject()))
            .put("accessors", accessors)
            .put("bufferViews", bufferViews)
            .put("buffers", JSONArray().put(JSONObject().put("byteLength", binaryData.size)))

        val jsonChunk = pad(root.toString().toByteArray(Charsets.UTF_8), 0x20)
        val binaryChunk = pad(binaryData, 0)
        val totalLength = 12 + 8 + jsonChunk.size + 8 + binaryChunk.size
        output.parentFile?.mkdirs()
        output.outputStream().buffered().use { stream ->
            stream.write(littleEndianInt(GLB_MAGIC))
            stream.write(littleEndianInt(GLB_VERSION))
            stream.write(littleEndianInt(totalLength))
            stream.write(littleEndianInt(jsonChunk.size))
            stream.write(littleEndianInt(JSON_CHUNK))
            stream.write(jsonChunk)
            stream.write(littleEndianInt(binaryChunk.size))
            stream.write(littleEndianInt(BIN_CHUNK))
            stream.write(binaryChunk)
        }
    }

    private fun floatBytes(values: FloatArray): ByteArray =
        ByteBuffer.allocate(values.size * Float.SIZE_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .also { buffer -> values.forEach(buffer::putFloat) }
            .array()

    private fun intBytes(values: IntArray): ByteArray =
        ByteBuffer.allocate(values.size * Int.SIZE_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .also { buffer -> values.forEach(buffer::putInt) }
            .array()

    private fun littleEndianInt(value: Int): ByteArray =
        ByteBuffer.allocate(Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    private fun pad(data: ByteArray, value: Int): ByteArray {
        val padding = (4 - data.size % 4) % 4
        if (padding == 0) return data
        return data + ByteArray(padding) { value.toByte() }
    }

    private const val GLB_MAGIC = 0x46546C67
    private const val GLB_VERSION = 2
    private const val JSON_CHUNK = 0x4E4F534A
    private const val BIN_CHUNK = 0x004E4942
    private const val ARRAY_BUFFER = 34962
    private const val ELEMENT_ARRAY_BUFFER = 34963
    private const val FLOAT = 5126
    private const val UNSIGNED_INT = 5125
}
