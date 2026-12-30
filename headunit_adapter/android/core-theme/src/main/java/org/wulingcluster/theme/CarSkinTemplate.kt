package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Derive editable slots from the OEM layer predicates, keeping their offsets and door dependencies. */
internal fun carTemplateLayers(model: String): Map<String, List<NavCarLayer>> {
    val layout = when (model) {
        "F510S" -> NavCarLayout.f510s
        "F510C" -> NavCarLayout.f510c
        else -> throw IllegalArgumentException("没有对应的内置车模")
    }
    val doors = InstrumentSignals.body.filter { it.door }
    val poses = doors.fold(listOf(0)) { poses, door -> poses + poses.map { it or door.mask } }
    val result = linkedMapOf<String, List<NavCarLayer>>()
    fun visible(word: Int) = layout.filter { it.visible(word) }
    fun base(layer: NavCarLayer) = layer.isBase
    fun variants(key: String, select: (Int) -> List<NavCarLayer>) {
        val seen = mutableSetOf<List<NavCarLayer>>()
        for (pose in poses) {
            val group = select(pose)
            if (group.isEmpty() || !seen.add(group)) continue
            val suffix = doors.filter { it.mask and pose != 0 }.joinToString("") { "+" + it.key }
            result[key + suffix] = group
        }
    }
    // F510S has two distinct underlays, F510C has a separate closed tailgate.
    variants(CarSkin.BODY) { visible(it).filter(::base) }
    val closed = visible(0).filterNot(::base)
    for (door in doors) {
        val open = visible(door.mask).filterNot(::base)
        val closing = closed - open.toSet()
        if (closing.isNotEmpty()) result[door.key + "_close"] = closing
        result[door.key + "_open"] = open - closed.toSet()
    }
    for (light in InstrumentSignals.body.filterNot { it.door }) {
        variants(light.key) { pose -> visible(pose or light.mask) - visible(pose).toSet() }
    }
    return result
}

/** Off the UI thread. Reuse the ZIP import path so a template is a normal, undoable skin edit. */
fun carSkinTemplate(model: String): ByteArrayInputStream {
    val groups = carTemplateLayers(model)
    val images = groups.values.flatten().distinct().associateWith { part ->
        val bitmap = CarSkin::class.java.getResourceAsStream(part.resource(model))?.use {
            BitmapFactory.decodeStream(it)
        }
        requireNotNull(bitmap) { "内置车模资源缺失 ${part.name}" }
    }
    val center = groups.getValue(CarSkin.BODY).first().let { images.getValue(it).width / 2 }
    val half = images.maxOf { (p, bmp) -> maxOf(center - p.x, p.x + bmp.width - center) }
    val top = images.keys.minOf { it.y }
    val bottom = images.maxOf { (p, bmp) -> p.y + bmp.height }
    val frame = Bitmap.createBitmap(half * 2, bottom - top, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(frame)
    val data = ByteArrayOutputStream()
    try {
        ZipOutputStream(data).use { zip ->
            for ((slot, layers) in groups) {
                frame.eraseColor(0)
                for (layer in layers) {
                    canvas.drawBitmap(images.getValue(layer), (half - center + layer.x).toFloat(),
                        (layer.y - top).toFloat(), null)
                }
                zip.putNextEntry(ZipEntry("$slot.png"))
                check(frame.compress(Bitmap.CompressFormat.PNG, 100, zip))
                zip.closeEntry()
            }
        }
    } finally {
        frame.recycle()
        images.values.forEach { it.recycle() }
    }
    return data.toByteArray().inputStream()
}
