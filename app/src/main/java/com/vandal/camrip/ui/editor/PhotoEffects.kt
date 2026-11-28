package com.vandal.camrip.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.vandal.camrip.data.EffectItem
import jp.co.cyberagent.android.gpuimage.GPUImage
import jp.co.cyberagent.android.gpuimage.filter.GPUImageBrightnessFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageContrastFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageEmbossFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageFilterGroup
import jp.co.cyberagent.android.gpuimage.filter.GPUImageGaussianBlurFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageGrayscaleFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageHueFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageMonochromeFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImagePixelationFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImagePosterizeFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageSaturationFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageSepiaToneFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageSharpenFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageSketchFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageToonFilter
import jp.co.cyberagent.android.gpuimage.filter.GPUImageVignetteFilter
import java.io.File
import java.io.FileOutputStream

fun isPhotoEffectType(type: String): Boolean = type.startsWith("photo_")

fun EffectItem.toGpuImageFilter(): GPUImageFilter? = when (type) {
    "photo_sepia" -> GPUImageSepiaToneFilter(intensity.coerceIn(0f, 2f))
    "photo_vignette" -> GPUImageVignetteFilter()
    "photo_sketch" -> GPUImageSketchFilter()
    "photo_toon" -> GPUImageToonFilter()
    "photo_emboss" -> GPUImageEmbossFilter(intensity.coerceIn(0f, 4f))
    "photo_pixel" -> GPUImagePixelationFilter().apply { setPixel(intensity.coerceIn(0.05f, 1f) * 40f) }
    "photo_posterize" -> GPUImagePosterizeFilter((2 + (intensity * 20f).toInt()).coerceIn(1, 256))
    "photo_sharpen" -> GPUImageSharpenFilter((intensity - 0.5f) * 4f)
    "photo_monochrome" -> GPUImageMonochromeFilter(intensity.coerceIn(0f, 1f), floatArrayOf(0.6f, 0.45f, 0.3f, 1f))
    "photo_saturation" -> GPUImageSaturationFilter((intensity * 2f).coerceIn(0f, 2f))
    "photo_hue" -> GPUImageHueFilter(intensity.coerceIn(0f, 1f) * 360f)
    "photo_brightness" -> GPUImageBrightnessFilter((intensity - 0.5f).coerceIn(-1f, 1f))
    "photo_contrast" -> GPUImageContrastFilter((intensity * 4f).coerceIn(0f, 4f))
    "photo_blur" -> GPUImageGaussianBlurFilter((intensity * 3f).coerceIn(0f, 3f))
    "photo_grayscale" -> GPUImageGrayscaleFilter()
    else -> null
}

fun applyPhotoEffectsToBitmap(context: Context, source: Bitmap, effects: List<EffectItem>): Bitmap {
    val filters = effects.mapNotNull { it.toGpuImageFilter() }
    if (filters.isEmpty()) return source
    val gpu = GPUImage(context)
    gpu.setFilter(if (filters.size == 1) filters.first() else GPUImageFilterGroup(filters))
    return gpu.getBitmapWithFilterApplied(source) ?: source
}

fun applyPhotoEffectsToUri(context: Context, uri: Uri, effects: List<EffectItem>): Uri? {
    val photoEffects = effects.filter { isPhotoEffectType(it.type) }
    if (photoEffects.isEmpty()) return null
    return try {
        val input = context.contentResolver.openInputStream(uri) ?: return null
        val bitmap = input.use { BitmapFactory.decodeStream(it) } ?: return null
        val out = applyPhotoEffectsToBitmap(context, bitmap, photoEffects)
        val file = File(context.cacheDir, "photo_fx_${System.currentTimeMillis()}.jpg")
        FileOutputStream(file).use { out.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        if (out != bitmap) out.recycle()
        bitmap.recycle()
        Uri.fromFile(file)
    } catch (_: Throwable) { null }
}
