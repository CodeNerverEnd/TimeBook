package com.liubishchev.timebook.ui.dialogs

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.liubishchev.timebook.util.PhotoStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 手账图片大图预览：草稿里是 URI，已保存的是本地文件名。 */
@Composable
fun PhotoViewer(
    model: Any,
    onDismiss: () -> Unit,
    onEditJournal: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var bitmap by remember(model) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(model) {
        bitmap = when (model) {
            is Uri -> PhotoStore.decodeUri(context, model, 2400)
            is String -> withContext(Dispatchers.IO) { PhotoStore.decodeFile(context, model, 2400) }
            else -> null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(Modifier.fillMaxSize().background(Color(0xFF1B1B1B))) {
            bitmap?.let { image ->
                Image(
                    bitmap = image,
                    contentDescription = "手账图片",
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.Center),
                    contentScale = ContentScale.Fit
                )
            }
            Row(Modifier.align(Alignment.BottomCenter).padding(24.dp)) {
                TextButton(
                    onClick = onDismiss,
                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
                ) { Text("关闭") }
                if (onEditJournal != null) {
                    TextButton(
                        onClick = { onDismiss(); onEditJournal() },
                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFF3C77B))
                    ) { Text("编辑手账") }
                }
            }
        }
    }
}
