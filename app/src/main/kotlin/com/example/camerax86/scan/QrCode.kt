package com.example.camerax86.scan

import com.google.zxing.BarcodeFormat
import com.google.zxing.Result
import com.google.zxing.client.result.ResultParser
import com.google.zxing.client.result.WifiParsedResult
import java.net.URI

/** What apps can open without doing anything by themselves. */
private val SafeSchemes = setOf("http", "https", "mailto", "tel", "sms", "smsto", "geo")

/**
 * What a QR code says.
 *
 * @param label short enough for the viewfinder. For websites it is the real address, whatever the
 *   rest of the link pretends.
 * @param link null if there is nothing to open
 * @param password of a Wi-Fi network
 */
data class QrCode(val text: String, val label: String, val link: String?, val password: String?)

fun readCode(text: String): QrCode {
    val scheme = text.substringBefore(':', "").lowercase()
    // Android only knows the schemes in lower case.
    val link = if (scheme in SafeSchemes) scheme + text.substring(scheme.length) else null
    val wifi = ResultParser.parseResult(Result(text, null, null, BarcodeFormat.QR_CODE)) as? WifiParsedResult
    val website = if (scheme == "http" || scheme == "https") runCatching { URI(text).host }.getOrNull() else null
    val label = when {
        wifi != null -> "Wi-Fi: ${wifi.ssid}"
        website != null -> website
        else -> text.trim().lineSequence().first()
    }
    return QrCode(
        text, if (label.length > 40) label.take(39) + "…" else label, link, wifi?.password?.takeIf { it.isNotEmpty() }
    )
}
