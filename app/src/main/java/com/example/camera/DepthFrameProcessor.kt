package com.example.camera

import android.graphics.Bitmap
import android.media.Image
import com.google.ar.core.Frame
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

internal data class MeshFrame(
    val positions: FloatArray,
    val texCoords: FloatArray,
    val indices: IntArray,
    val jpeg: ByteArray
)

private data class PlaneData(
    val bytes: ByteArray,
    val rowStride: Int,
    val pixelStride: Int
) {
    companion object {
        fun copy(plane: Image.Plane): PlaneData {
            val buffer = plane.buffer.duplicate()
            buffer.position(0)
            return PlaneData(
                ByteArray(buffer.remaining()).also { buffer.get(it) },
                plane.rowStride,
                plane.pixelStride
            )
        }
    }
}

internal class DepthFrameProcessor private constructor(
    private val depth: PlaneData,
    private val depthWidth: Int,
    private val depthHeight: Int,
    private val confidence: PlaneData,
    private val confidenceWidth: Int,
    private val confidenceHeight: Int,
    private val y: PlaneData,
    private val u: PlaneData,
    private val v: PlaneData,
    private val colorWidth: Int,
    private val colorHeight: Int,
    private val intrinsics: FloatArray,
    private val imageWidth: Int,
    private val imageHeight: Int,
    private val cameraPose: FloatArray
) {
    fun createMeshFrame(): MeshFrame? {
        val colors = createColorImage()
        val stride = max(
            1,
            max(ceil(depthWidth / 128.0).toInt(), ceil(depthHeight / 96.0).toInt())
        )
        val gridWidth = (depthWidth + stride - 1) / stride
        val gridHeight = (depthHeight + stride - 1) / stride
        val vertexMap = IntArray(gridWidth * gridHeight) { -1 }
        val depths = FloatArray(gridWidth * gridHeight)
        val positions = ArrayList<Float>(gridWidth * gridHeight * 3)
        val texCoords = ArrayList<Float>(gridWidth * gridHeight * 2)

        val scaleX = depthWidth.toFloat() / imageWidth
        val scaleY = depthHeight.toFloat() / imageHeight
        val fx = intrinsics[0] * scaleX
        val fy = intrinsics[1] * scaleY
        val cx = intrinsics[2] * scaleX
        val cy = intrinsics[3] * scaleY

        for (gridY in 0 until gridHeight) {
            val pixelY = min(depthHeight - 1, gridY * stride)
            for (gridX in 0 until gridWidth) {
                val pixelX = min(depthWidth - 1, gridX * stride)
                val confidenceX = pixelX * confidenceWidth / depthWidth
                val confidenceY = pixelY * confidenceHeight / depthHeight
                if (readConfidence(confidenceX, confidenceY) < MIN_CONFIDENCE) continue

                val meters = readDepth(pixelX, pixelY) / 1000f
                if (meters !in MIN_DEPTH_METERS..MAX_DEPTH_METERS) continue

                val cameraX = (pixelX - cx) * meters / fx
                val cameraY = (cy - pixelY) * meters / fy
                val cameraZ = -meters
                val vertexIndex = positions.size / 3
                vertexMap[gridY * gridWidth + gridX] = vertexIndex
                depths[gridY * gridWidth + gridX] = meters
                positions.add(
                    cameraPose[0] * cameraX + cameraPose[4] * cameraY +
                        cameraPose[8] * cameraZ + cameraPose[12]
                )
                positions.add(
                    cameraPose[1] * cameraX + cameraPose[5] * cameraY +
                        cameraPose[9] * cameraZ + cameraPose[13]
                )
                positions.add(
                    cameraPose[2] * cameraX + cameraPose[6] * cameraY +
                        cameraPose[10] * cameraZ + cameraPose[14]
                )
                texCoords.add(pixelX.toFloat() / depthWidth)
                texCoords.add(pixelY.toFloat() / depthHeight)
            }
        }

        val indices = ArrayList<Int>()
        for (gridY in 0 until gridHeight - 1) {
            for (gridX in 0 until gridWidth - 1) {
                val topLeft = gridY * gridWidth + gridX
                val topRight = topLeft + 1
                val bottomLeft = topLeft + gridWidth
                val bottomRight = bottomLeft + 1
                val corners = intArrayOf(topLeft, topRight, bottomLeft, bottomRight)
                if (corners.any { vertexMap[it] < 0 }) continue
                val cellDepths = corners.map { depths[it] }
                if (cellDepths.max() - cellDepths.min() > MAX_TRIANGLE_DEPTH_DELTA) continue

                indices.add(vertexMap[topLeft])
                indices.add(vertexMap[bottomLeft])
                indices.add(vertexMap[topRight])
                indices.add(vertexMap[topRight])
                indices.add(vertexMap[bottomLeft])
                indices.add(vertexMap[bottomRight])
            }
        }

        if (indices.isEmpty()) {
            colors.recycle()
            return null
        }

        val jpeg = ByteArrayOutputStream().use { output ->
            colors.compress(Bitmap.CompressFormat.JPEG, 88, output)
            output.toByteArray()
        }
        colors.recycle()
        return MeshFrame(
            positions.toFloatArray(),
            texCoords.toFloatArray(),
            indices.toIntArray(),
            jpeg
        )
    }

    private fun createColorImage(): Bitmap {
        val pixels = IntArray(colorWidth * colorHeight)
        for (pixelY in 0 until colorHeight) {
            for (pixelX in 0 until colorWidth) {
                val yValue = (y.bytes[pixelY * y.rowStride + pixelX * y.pixelStride].toInt() and 0xff)
                val chromaX = pixelX / 2
                val chromaY = pixelY / 2
                val uValue = (u.bytes[chromaY * u.rowStride + chromaX * u.pixelStride].toInt() and 0xff) - 128
                val vValue = (v.bytes[chromaY * v.rowStride + chromaX * v.pixelStride].toInt() and 0xff) - 128
                val luma = max(0, yValue - 16)
                val red = (1.164f * luma + 1.596f * vValue).toInt().coerceIn(0, 255)
                val green = (1.164f * luma - 0.392f * uValue - 0.813f * vValue)
                    .toInt().coerceIn(0, 255)
                val blue = (1.164f * luma + 2.017f * uValue).toInt().coerceIn(0, 255)
                pixels[pixelY * colorWidth + pixelX] =
                    (0xff shl 24) or (red shl 16) or (green shl 8) or blue
            }
        }
        return Bitmap.createBitmap(pixels, colorWidth, colorHeight, Bitmap.Config.ARGB_8888)
    }

    private fun readDepth(x: Int, y: Int): Int {
        val offset = y * depth.rowStride + x * depth.pixelStride
        return ByteBuffer.wrap(depth.bytes, offset, 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .getShort()
            .toInt() and 0xffff
    }

    private fun readConfidence(x: Int, y: Int): Int {
        val offset = y * confidence.rowStride + x * confidence.pixelStride
        return confidence.bytes[offset].toInt() and 0xff
    }

    companion object {
        private const val MIN_CONFIDENCE = 64
        private const val MIN_DEPTH_METERS = 0.15f
        private const val MAX_DEPTH_METERS = 4.0f
        private const val MAX_TRIANGLE_DEPTH_DELTA = 0.08f

        fun capture(frame: Frame): DepthFrameProcessor? {
            val depthImage = frame.acquireRawDepthImage16Bits()
            try {
                val confidenceImage = frame.acquireRawDepthConfidenceImage()
                try {
                    val cameraImage = frame.acquireCameraImage()
                    try {
                        val intrinsics = frame.camera.imageIntrinsics
                        val focalLength = intrinsics.focalLength
                        val principalPoint = intrinsics.principalPoint
                        val dimensions = intrinsics.imageDimensions
                        val pose = FloatArray(16)
                        frame.camera.pose.toMatrix(pose, 0)
                        return DepthFrameProcessor(
                            PlaneData.copy(depthImage.planes[0]),
                            depthImage.width,
                            depthImage.height,
                            PlaneData.copy(confidenceImage.planes[0]),
                            confidenceImage.width,
                            confidenceImage.height,
                            PlaneData.copy(cameraImage.planes[0]),
                            PlaneData.copy(cameraImage.planes[1]),
                            PlaneData.copy(cameraImage.planes[2]),
                            cameraImage.width,
                            cameraImage.height,
                            floatArrayOf(
                                focalLength[0],
                                focalLength[1],
                                principalPoint[0],
                                principalPoint[1]
                            ),
                            dimensions[0],
                            dimensions[1],
                            pose
                        )
                    } finally {
                        cameraImage.close()
                    }
                } finally {
                    confidenceImage.close()
                }
            } finally {
                depthImage.close()
            }
        }
    }
}
