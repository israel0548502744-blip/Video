package com.vidzy.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.BuildConfig
import com.vidzy.app.JobKind
import com.vidzy.app.Jobs
import com.vidzy.app.Prefs
import com.vidzy.app.engine.Packs
import com.vidzy.app.log.Device
import com.vidzy.app.log.Mem

@Composable
fun ModelsScreen() {
    val ctx = LocalContext.current
    val tick = Packs.tick.intValue
    val busy = Jobs.active
    val state = remember(tick, busy) { Packs.state(ctx, Packs.NEODRAGON) }
    val disk = remember(tick, busy) { Packs.diskBytes(ctx, Packs.NEODRAGON) }
    var url by remember { mutableStateOf(Prefs.packUrl) }
    var confirmDelete by remember { mutableStateOf(false) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) Jobs.import(ctx, uri)
    }

    Screen("מודלים") {
        Section(Modifier.enter(0)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(Icons.Rounded.Memory, inverted = state is Packs.State.Ready)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Neodragon", color = C.Text, fontSize = 18.sp)
                    Text("טקסט לווידאו · Qualcomm AI Research · מקומפל ל-Snapdragon 8 Elite", color = C.Sub, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            when (state) {
                is Packs.State.Missing -> Chip("לא מותקן", strong = true)
                is Packs.State.Partial -> {
                    Chip("הורדה חלקית", strong = true)
                    Spacer(Modifier.height(6.dp))
                    Text("${Fmt.bytes(state.haveBytes)} מתוך ${Fmt.bytes(state.totalBytes)} · חסרים ${state.missing.size} קבצים",
                        color = C.Sub, fontSize = 12.sp)
                    GlowBar(state.haveBytes.toFloat() / state.totalBytes.coerceAtLeast(1), Modifier.fillMaxWidth().padding(top = 6.dp))
                }
                is Packs.State.Ready -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Chip("מותקן"); Chip("גרסה ${state.manifest.version}")
                        if (state.manifest.qairt.isNotBlank()) Chip("QAIRT ${state.manifest.qairt}")
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("${state.manifest.graphs.size} גרפים · ${Fmt.bytes(state.bytes)}", color = C.Sub, fontSize = 12.sp)
                    if (state.manifest.license.isNotBlank()) Text("רישיון: ${state.manifest.license}", color = C.Faint, fontSize = 11.sp)
                }
            }
        }

        if (busy?.kind == JobKind.DOWNLOAD || busy?.kind == JobKind.IMPORT) JobCard()
        else {
            Section(Modifier.enter(1), title = "הורדה") {
                OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("כתובת התיקייה של החבילה", color = C.Faint) },
                    placeholder = { Text("https://…/neodragon-sm8750/", color = C.Faint) },
                    colors = fieldColors(), shape = RoundedCornerShape(16.dp))
                Spacer(Modifier.height(4.dp))
                Text("התיקייה צריכה להכיל manifest.json ואת הקבצים שהוא מונה. הורדה שנקטעה ממשיכה מאותה נקודה, וכל קובץ נבדק מול SHA-256.",
                    color = C.Faint, fontSize = 12.sp)
                Spacer(Modifier.height(10.dp))
                PrimaryButton("הורדה", Modifier.fillMaxWidth(), icon = Icons.Rounded.CloudDownload,
                    enabled = busy == null && url.isNotBlank()) {
                    Prefs.savePackUrl(url); Jobs.download(ctx, url.trim())
                }
            }
            Section(Modifier.enter(2), title = "ייבוא מהטלפון") {
                Text("אם הקבצים כבר הועתקו לטלפון (למשל ב-USB), בוחרים את התיקייה שלהם.", color = C.Sub, fontSize = 12.sp)
                Spacer(Modifier.height(10.dp))
                SoftButton("בחירת תיקייה", Modifier.fillMaxWidth(), icon = Icons.Rounded.FolderOpen, enabled = busy == null) {
                    importer.launch(null)
                }
            }
        }

        Section(Modifier.enter(3), title = "אחסון והתקן") {
            val free = ctx.filesDir.usableSpace
            InfoRow("בשימוש על ידי המודל", Fmt.bytes(disk))
            InfoRow("פנוי בטלפון", Fmt.bytes(free))
            InfoRow("זיכרון פנוי עכשיו", Fmt.mb(Mem.availMb()) + " מתוך " + Fmt.mb(Mem.totalMb()))
            InfoRow("שבב", android.os.Build.SOC_MODEL + if (Device.chip() == null) " (לא נתמך)" else "")
            InfoRow("ONNX Runtime / QNN", Device.ortVersion() + " / " + BuildConfig.QNN_VERSION)
            if (disk > 0) {
                Spacer(Modifier.height(10.dp))
                SoftButton("מחיקת המודל", Modifier.fillMaxWidth(), icon = Icons.Rounded.Delete, enabled = busy == null) { confirmDelete = true }
            }
        }
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("למחוק את Neodragon?") },
        text = { Text("יתפנו ${Fmt.bytes(disk)}. אפשר להוריד שוב אחר כך.") },
        confirmButton = { TextButton({ confirmDelete = false; Jobs.trim(0); Packs.delete(ctx, Packs.NEODRAGON) }) { Text("מחיקה", color = C.Text) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("ביטול", color = C.Sub) } },
        containerColor = C.CardHigh, titleContentColor = C.Text, textContentColor = C.Sub,
    )
}

@Composable
fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = C.Sub, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, color = C.Text, fontSize = 13.sp)
    }
}
