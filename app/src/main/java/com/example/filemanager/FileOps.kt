package com.example.filemanager

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** لا يتم استبدال أي ملف موجود: يضاف رقم للاسم */
fun uniqueFile(dir: File, name: String): File {
    var f = File(dir, name)
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    var i = 1
    while (f.exists()) f = File(dir, "${name.substring(0, dot)} (${i++})${name.substring(dot)}")
    return f
}

fun paste(src: File, dir: File, move: Boolean) {
    require(!(dir.canonicalPath + "/").startsWith(src.canonicalPath + "/")) { "لا يمكن نسخ مجلد داخل نفسه" }
    if (move && src.parentFile == dir) return
    val dst = uniqueFile(dir, src.name)
    if (move && src.renameTo(dst)) return
    check(src.copyRecursively(dst)) { "فشل النسخ" }
    if (move) check(src.deleteRecursively()) { "تم النسخ وتعذر حذف الأصل" }
}

fun zip(files: List<File>, dir: File) {
    val out = uniqueFile(dir, files.first().name + ".zip")
    ZipOutputStream(out.outputStream().buffered()).use { z ->
        files.forEach { root ->
            root.walkTopDown().filter { it != out }.forEach { f ->
                val name = f.relativeTo(root.parentFile!!).invariantSeparatorsPath
                z.putNextEntry(ZipEntry(if (f.isDirectory) "$name/" else name))
                if (f.isFile) f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
    }
}

fun unzip(file: File) {
    val target = uniqueFile(file.parentFile!!, file.nameWithoutExtension).apply { mkdirs() }
    ZipInputStream(file.inputStream().buffered()).use { z ->
        generateSequence { z.nextEntry }.forEach { e ->
            val f = File(target, e.name)
            // حماية من ثغرة Zip Slip
            require(f.canonicalPath.startsWith(target.canonicalPath + "/")) { "ملف مضغوط غير آمن" }
            if (e.isDirectory) f.mkdirs() else {
                f.parentFile?.mkdirs()
                f.outputStream().use { z.copyTo(it) }
            }
        }
    }
}
