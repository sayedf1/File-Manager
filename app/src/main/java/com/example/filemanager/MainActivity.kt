package com.example.filemanager

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import java.io.File

class MainActivity : ComponentActivity() {
    private var granted by mutableStateOf(false)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContent {
            MaterialTheme(if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Surface(Modifier.fillMaxSize()) {
                        if (granted) Browser() else Box(Modifier.fillMaxSize(), Alignment.Center) {
                            Button(onClick = ::ask) { Text("منح إذن الوصول للملفات") }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        granted = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    private fun ask() {
        if (Build.VERSION.SDK_INT >= 30) startActivity(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        else requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Browser() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val home = Environment.getExternalStorageDirectory()
    var dir by remember { mutableStateOf(home) }
    var files by remember { mutableStateOf(listOf<File>()) }
    var selected by remember { mutableStateOf(setOf<File>()) }
    var clip by remember { mutableStateOf(listOf<File>()) }
    var moving by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableIntStateOf(0) }
    var hidden by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("") }

    LaunchedEffect(dir, query, sort, hidden, tick) {
        if (query.isNotEmpty()) delay(300)
        files = withContext(Dispatchers.IO) {
            val all = if (query.isEmpty()) dir.listFiles().orEmpty().asSequence()
            else dir.walkTopDown().drop(1).onEach { ensureActive() }.filter { it.name.contains(query, true) }
            val order = when (sort) {
                1 -> compareByDescending<File> { it.lastModified() }
                2 -> compareByDescending { it.length() }
                else -> compareBy { it.name.lowercase() }
            }
            all.filter { hidden || !it.isHidden }.take(1000).toList()
                .sortedWith(compareByDescending<File> { it.isDirectory }.then(order))
        }
    }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()
    fun run(work: () -> Unit) {
        busy = true
        selected = emptySet()
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching(work) }
            r.onFailure { toast(it.message ?: "فشلت العملية") }
            busy = false
            tick++
        }
    }
    fun go(f: File) { dir = f; query = ""; selected = emptySet() }
    fun send(f: File, action: String) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
        val i = Intent(action).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (action == Intent.ACTION_VIEW) i.setDataAndType(uri, type)
        else i.setType(type).putExtra(Intent.EXTRA_STREAM, uri)
        runCatching { ctx.startActivity(Intent.createChooser(i, f.name)) }.onFailure { toast("تعذر الفتح") }
    }

    BackHandler(selected.isNotEmpty() || query.isNotEmpty() || dir != home) {
        when {
            selected.isNotEmpty() -> selected = emptySet()
            query.isNotEmpty() -> query = ""
            else -> go(dir.parentFile ?: home)
        }
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 8.dp)) {
        Text(dir.path, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("المساحة الحرة: ${Formatter.formatFileSize(ctx, home.usableSpace)} من ${Formatter.formatFileSize(ctx, home.totalSpace)}",
            style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(query, { query = it; selected = emptySet() }, Modifier.fillMaxWidth(),
            placeholder = { Text("بحث في المجلد الحالي وفروعه") }, singleLine = true)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            @Composable fun Act(t: String, on: () -> Unit) = TextButton(on, enabled = !busy) { Text(t) }
            if (selected.isEmpty()) {
                Act("مجلد جديد") { input = ""; dialog = "new" }
                Act("ترتيب: " + listOf("الاسم", "التاريخ", "الحجم")[sort]) { sort = (sort + 1) % 3 }
                Act(if (hidden) "إخفاء المخفية" else "إظهار المخفية") { hidden = !hidden }
                if (clip.isNotEmpty()) Act("لصق (${clip.size})") {
                    val items = clip; val m = moving; val to = dir
                    if (m) clip = emptyList()
                    run { items.forEach { paste(it, to, m) } }
                }
            } else {
                Act("الكل") { selected = files.toSet() }
                Act("نسخ") { clip = selected.toList(); moving = false; selected = emptySet() }
                Act("قص") { clip = selected.toList(); moving = true; selected = emptySet() }
                Act("حذف") { dialog = "delete" }
                Act("ضغط") { val s = selected.toList(); val to = dir; run { zip(s, to) } }
                selected.singleOrNull()?.let { f ->
                    Act("إعادة تسمية") { input = f.name; dialog = "rename" }
                    if (f.isFile) Act("مشاركة") { send(f, Intent.ACTION_SEND) }
                    if (f.extension.equals("zip", true)) Act("فك الضغط") { run { unzip(f) } }
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f)) {
            items(files, key = { it.path }) { f ->
                fun toggle() { selected = if (f in selected) selected - f else selected + f }
                ListItem(
                    modifier = Modifier.combinedClickable(onLongClick = ::toggle, onClick = {
                        when {
                            selected.isNotEmpty() -> toggle()
                            f.isDirectory -> go(f)
                            else -> send(f, Intent.ACTION_VIEW)
                        }
                    }),
                    leadingContent = { Text(if (f in selected) "✅" else if (f.isDirectory) "📁" else "📄", fontSize = 24.sp) },
                    headlineContent = { Text(f.name) },
                    supportingContent = { if (f.isFile) Text(Formatter.formatFileSize(ctx, f.length())) }
                )
            }
        }
    }

    if (dialog.isNotEmpty()) AlertDialog(
        onDismissRequest = { dialog = "" },
        title = { Text(when (dialog) { "delete" -> "حذف ${selected.size} عنصر نهائياً؟"; "new" -> "مجلد جديد"; else -> "إعادة تسمية" }) },
        text = { if (dialog != "delete") OutlinedTextField(input, { input = it }, singleLine = true) },
        dismissButton = { TextButton({ dialog = "" }) { Text("إلغاء") } },
        confirmButton = {
            TextButton({
                val kind = dialog; val s = selected.toList(); val name = input.trim(); val to = dir
                dialog = ""
                run {
                    if (kind == "delete") s.forEach { check(it.deleteRecursively()) { "تعذر حذف ${it.name}" } }
                    else {
                        require(name.isNotEmpty() && '/' !in name && name != "." && name != "..") { "اسم غير صالح" }
                        if (kind == "new") check(File(to, name).mkdir()) { "تعذر إنشاء المجلد" }
                        else {
                            val dst = File(s[0].parentFile, name)
                            check(!dst.exists() && s[0].renameTo(dst)) { "تعذرت إعادة التسمية" }
                        }
                    }
                }
            }) { Text("موافق") }
        }
    )
}
