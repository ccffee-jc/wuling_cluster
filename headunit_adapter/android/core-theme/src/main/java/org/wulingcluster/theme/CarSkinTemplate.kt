package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Derive editable slots from the OEM layer predicates, keeping their offsets and door dependencies. */
internal fun carTemplateLayers(model: String): Map<String, List<NavCarLayer>> {
    val layout = when (model) {
        "F510S" -> NavCarLayout.f510s
        "F510C" -> NavCarLayout.f510c
        "F410S" -> NavCarLayout.f410s
        "EQ100" -> NavCarLayout.eq100
        else -> throw IllegalArgumentException("没有对应的内置车模")
    }
    val doors = InstrumentSignals.body.filter { it.door }
    val poses = doors.fold(listOf(0)) { poses, door -> poses + poses.map { it or door.mask } }
    val result = linkedMapOf<String, List<NavCarLayer>>()
    fun visible(word: Int) = layout.filter { it.visible(word) }
    fun base(layer: NavCarLayer) = layer === NavCarLayout.originalS || layer.name == "NomCar" ||
        (model == "EQ100" && layer.name == "NomCarDoorTail")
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
        val opening = open - closed.toSet()
        if (opening.isNotEmpty()) result[door.key + "_open"] = opening
    }
    for (light in InstrumentSignals.body.filterNot { it.door }) {
        variants(light.key) { pose -> visible(pose or light.mask) - visible(pose).toSet() }
    }
    if (model == "EQ100") {
        val ambient = InstrumentSignals.ambient
        variants(ambient.key) { pose -> visible(pose or ambient.mask) - visible(pose).toSet() }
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
    val base = images.getValue(groups.getValue(CarSkin.BODY).first())
    val center = NavCarLayout.centerX(model, base.width).toInt()
    val half = images.maxOf { (p, bmp) -> maxOf(center - p.x, p.x + bmp.width - center) }
    val top = images.keys.minOf { it.y }
    val bottom = images.maxOf { (p, bmp) -> p.y + bmp.height }
    val frame = Bitmap.createBitmap(half * 2, bottom - top, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(frame)
    val cutout = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
    val data = ByteArrayOutputStream()
    try {
        ZipOutputStream(data).use { zip ->
            for ((slot, layers) in groups) {
                frame.eraseColor(0)
                for (layer in layers) {
                    canvas.drawBitmap(images.getValue(layer), (half - center + layer.x).toFloat(),
                        (layer.y - top).toFloat(), null)
                }
                // 自定义车模固定先绘制车身。导出时去掉被车身挡住的侧门或前灯光束。
                if ((model == "EQ100" && slot.endsWith("_open")) ||
                    (model == "F410S" && (slot == "low_beam" || slot == "high_beam"))
                ) {
                    canvas.drawBitmap(base, (half - center).toFloat(), -top.toFloat(), cutout)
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
