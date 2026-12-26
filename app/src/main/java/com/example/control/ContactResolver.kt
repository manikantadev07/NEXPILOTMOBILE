package com.example.control

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.util.Locale

data class ResolvedContact(
    val displayName: String,
    val phoneNumber: String? = null,
    val email: String? = null,
)

sealed interface ContactLookupResult {
    data class Found(val contact: ResolvedContact) : ContactLookupResult
    data class MultipleMatches(val matches: List<ResolvedContact>) : ContactLookupResult
    data object NotFound : ContactLookupResult
    data object PermissionRequired : ContactLookupResult
}

/**
 * Permission-aware contact lookup using Android ContactsContract.
 * Enforces exact match priority and explicitly returns [ContactLookupResult.MultipleMatches]
 * when duplicate names exist so NexPilot never messages or calls the wrong person.
 */
object ContactResolver {

    fun hasPermission(context: Context): Boolean = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_CONTACTS,
    ) == PackageManager.PERMISSION_GRANTED

    fun findContact(context: Context, query: String): ContactLookupResult {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return ContactLookupResult.NotFound
        if (!hasPermission(context)) return ContactLookupResult.PermissionRequired

        val all = mutableListOf<ResolvedContact>()
        val seen = HashSet<String>()

        // Phone contacts matching name
        runCatching {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
            )
            val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
            val args = arrayOf("%$cleaned%")
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                args,
                null,
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext() && all.size < 20) {
                    val name = if (nameCol >= 0) cursor.getString(nameCol)?.trim().orEmpty() else ""
                    val num = if (numCol >= 0) cursor.getString(numCol)?.trim().orEmpty() else ""
                    if (name.isEmpty()) continue
                    val key = "${name.lowercase(Locale.ROOT)}|${num.replace(Regex("[^0-9+]"), "")}"
                    if (seen.add(key)) {
                        all.add(ResolvedContact(displayName = name, phoneNumber = num.ifBlank { null }))
                    }
                }
            }
        }

        // Email contacts matching name
        runCatching {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Email.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Email.ADDRESS,
            )
            val selection = "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME} LIKE ?"
            val args = arrayOf("%$cleaned%")
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                projection,
                selection,
                args,
                null,
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.DISPLAY_NAME)
                val emailCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
                while (cursor.moveToNext() && all.size < 25) {
                    val name = if (nameCol >= 0) cursor.getString(nameCol)?.trim().orEmpty() else ""
                    val email = if (emailCol >= 0) cursor.getString(emailCol)?.trim().orEmpty() else ""
                    if (name.isEmpty() || email.isEmpty()) continue
                    val existingIdx = all.indexOfFirst { it.displayName.equals(name, ignoreCase = true) && it.email == null }
                    if (existingIdx >= 0) {
                        all[existingIdx] = all[existingIdx].copy(email = email)
                    } else {
                        all.add(ResolvedContact(displayName = name, email = email))
                    }
                }
            }
        }

        return matchContactsFromList(all, cleaned)
    }

    internal fun matchContactsFromList(
        candidates: List<ResolvedContact>,
        query: String,
    ): ContactLookupResult {
        val norm = query.trim().lowercase(Locale.ROOT)
        if (norm.isEmpty() || candidates.isEmpty()) return ContactLookupResult.NotFound

        val exact = candidates.filter { it.displayName.trim().lowercase(Locale.ROOT) == norm }
        if (exact.size == 1) return ContactLookupResult.Found(exact.first())
        if (exact.size > 1) return ContactLookupResult.MultipleMatches(exact)

        val partial = candidates.filter { it.displayName.trim().lowercase(Locale.ROOT).contains(norm) }
        if (partial.size == 1) return ContactLookupResult.Found(partial.first())
        if (partial.size > 1) return ContactLookupResult.MultipleMatches(partial)

        return ContactLookupResult.NotFound
    }
}
