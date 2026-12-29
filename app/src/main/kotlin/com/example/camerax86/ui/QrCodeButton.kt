package com.example.camerax86.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.camerax86.photo.whenUnlocked
import com.example.camerax86.scan.QrCode
import com.example.camerax86.scan.QrScanner

/** What the QR code in the viewfinder says. Nothing is opened before the whole text was on screen. */
@Composable
fun QrCodeButton(scanner: QrScanner) {
    var opened by remember { mutableStateOf<QrCode?>(null) }
    scanner.found?.let { code ->
        Pill(
            code.label,
            Modifier.padding(12.dp).clip(CircleShape).clickable(onClickLabel = "Show the QR code") { opened = code },
            MaterialTheme.colorScheme.primary
        )
    }
    opened?.let { QrCodeDialog(it, onDismiss = { opened = null }) }
}

@Composable
private fun QrCodeDialog(code: QrCode, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(code.label) },
        text = { SelectionContainer(Modifier.verticalScroll(rememberScrollState())) { Text(code.text) } },
        confirmButton = {
            if (code.link != null) TextButton(onClick = {
                onDismiss()
                context.whenUnlocked { context.open(code.link) }
            }) { Text("Open") }
        },
        dismissButton = {
            Row {
                if (code.password != null) TextButton(onClick = {
                    onDismiss()
                    context.copy(code.password, secret = true)
                }) { Text("Copy password") }
                TextButton(onClick = {
                    onDismiss()
                    context.copy(code.text, secret = code.password != null)
                }) { Text("Copy") }
            }
        }
    )
}

private fun Context.open(link: String) = try {
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
} catch (_: ActivityNotFoundException) {
    Toast.makeText(this, "No app can open this", Toast.LENGTH_SHORT).show()
}

/** @param secret keeps it out of the preview that Android 13 and newer show */
private fun Context.copy(text: String, secret: Boolean) {
    val clip = ClipData.newPlainText("QR code", text)
    if (secret) clip.description.extras = PersistableBundle().apply {
        putBoolean("android.content.extra.IS_SENSITIVE", true) // ClipDescription.EXTRA_IS_SENSITIVE, from Android 13
    }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
