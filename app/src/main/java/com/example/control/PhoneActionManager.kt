package com.example.control

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Permitted Android intent workflows for SMS, Gmail/Email, Dialer calls, and WhatsApp chat handoff.
 * Never bypasses Android permissions, never sends messages silently, and never fakes call placement.
 */
object PhoneActionManager {

    private const val GMAIL_PACKAGE = "com.google.android.gm"
    private const val WHATSAPP_PACKAGE = "com.whatsapp"

    fun openSmsComposer(context: Context, phoneNumber: String?, body: String?): Boolean {
        val sanitizedNumber = phoneNumber?.replace(Regex("[^0-9+]"), "").orEmpty()
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(sanitizedNumber)}")).apply {
            if (!body.isNullOrBlank()) {
                putExtra("sms_body", body)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(intent); true }.getOrDefault(false)
    }

    fun openEmailComposer(
        context: Context,
        toEmail: String?,
        subject: String?,
        body: String?,
        attachmentUri: Uri? = null,
    ): Boolean {
        val hasAttachment = attachmentUri != null
        val intent = if (hasAttachment) {
            Intent(Intent.ACTION_SEND).apply {
                type = "*/*"
                if (!toEmail.isNullOrBlank()) {
                    putExtra(Intent.EXTRA_EMAIL, arrayOf(toEmail.trim()))
                }
                if (!subject.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
                if (!body.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, body)
                putExtra(Intent.EXTRA_STREAM, attachmentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            val mailto = buildString {
                append("mailto:")
                if (!toEmail.isNullOrBlank()) append(Uri.encode(toEmail.trim()))
                val params = mutableListOf<String>()
                if (!subject.isNullOrBlank()) params.add("subject=${Uri.encode(subject)}")
                if (!body.isNullOrBlank()) params.add("body=${Uri.encode(body)}")
                if (params.isNotEmpty()) append('?').append(params.joinToString("&"))
            }
            Intent(Intent.ACTION_SENDTO, Uri.parse(mailto)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        val gmailInstalled = context.packageManager.getLaunchIntentForPackage(GMAIL_PACKAGE) != null
        if (gmailInstalled) {
            intent.setPackage(GMAIL_PACKAGE)
            val launchedGmail = runCatching { context.startActivity(intent); true }.getOrDefault(false)
            if (launchedGmail) return true
            intent.setPackage(null)
        }
        return runCatching { context.startActivity(intent); true }.getOrDefault(false)
    }

    fun openDialer(context: Context, phoneNumber: String?): Boolean {
        val sanitized = phoneNumber?.replace(Regex("[^0-9+#*]"), "").orEmpty()
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(sanitized)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(intent); true }.getOrDefault(false)
    }

    fun openWhatsAppChat(context: Context, phoneNumber: String?, prefillText: String?): Boolean {
        val digitsOnly = phoneNumber?.replace(Regex("[^0-9]"), "").orEmpty()
        if (digitsOnly.length < 7) {
            return InstalledAppsHelper.launchApp(context, WHATSAPP_PACKAGE) != null
        }
        val url = buildString {
            append("https://api.whatsapp.com/send?phone=").append(digitsOnly)
            if (!prefillText.isNullOrBlank()) {
                append("&text=").append(Uri.encode(prefillText))
            }
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage(WHATSAPP_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(intent); true }
            .getOrElse {
                InstalledAppsHelper.launchApp(context, WHATSAPP_PACKAGE) != null
            }
    }
}
