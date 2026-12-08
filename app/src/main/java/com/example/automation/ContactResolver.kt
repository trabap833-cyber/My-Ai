package com.example.automation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

data class ContactMatch(
    val displayName: String,
    val phoneNumber: String,
    val normalizedDigits: String,
    val whatsappDigits: String
)

sealed interface ContactLookupResult {
    data class Found(val contact: ContactMatch) : ContactLookupResult
    data class Ambiguous(val query: String, val matches: List<ContactMatch>) : ContactLookupResult
    data class NotFound(val query: String) : ContactLookupResult
    data object PermissionRequired : ContactLookupResult
}

/**
 * Resolves contact names and phone numbers cleanly via Android ContactsContract
 * while respecting granted permissions (never prompting if already granted).
 */
object ContactResolver {

    fun hasContactsPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun normalizePhoneDigits(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val keepPlus = trimmed.startsWith("+")
        val digitsOnly = trimmed.filter { it.isDigit() }
        if (digitsOnly.isEmpty()) return ""
        return if (keepPlus) "+$digitsOnly" else digitsOnly
    }

    /**
     * Formats phone numbers into international digits (no '+') suitable for WhatsApp click-to-chat URLs.
     * Local Pakistani 11-digit mobile numbers like `03054337813` become `923054337813`.
     */
    fun toWhatsAppDigits(raw: String, defaultCountryCallingCode: String = "92"): String {
        val trimmed = raw.trim()
        val digits = trimmed.filter { it.isDigit() }
        if (digits.isEmpty()) return ""
        return when {
            trimmed.startsWith("+") -> digits
            digits.startsWith("00") && digits.length > 4 -> digits.drop(2)
            digits.startsWith("0") && digits.length in 10..11 -> defaultCountryCallingCode + digits.drop(1)
            else -> digits
        }
    }

    fun looksLikePhoneNumber(query: String): Boolean {
        val cleaned = query.trim()
        val digits = cleaned.count { it.isDigit() }
        val nonPhoneLetters = cleaned.count { it.isLetter() }
        return digits >= 3 && nonPhoneLetters == 0
    }

    fun resolveContact(context: Context, query: String): ContactLookupResult {
        val cleanQuery = query.trim()
            .trimEnd('.', '۔', '!', '?', '؟', ',', '،', ':', ';')
            .trim()
        if (cleanQuery.isEmpty()) {
            return ContactLookupResult.NotFound(query)
        }

        if (looksLikePhoneNumber(cleanQuery)) {
            val normalized = normalizePhoneDigits(cleanQuery)
            val waDigits = toWhatsAppDigits(cleanQuery)
            return ContactLookupResult.Found(
                ContactMatch(
                    displayName = cleanQuery,
                    phoneNumber = normalized.ifEmpty { cleanQuery },
                    normalizedDigits = normalized,
                    whatsappDigits = waDigits
                )
            )
        }

        if (!hasContactsPermission(context)) {
            return ContactLookupResult.PermissionRequired
        }

        val allMatches = LinkedHashMap<String, ContactMatch>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("%$cleanQuery%")

        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext() && allMatches.size < 25) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim().orEmpty() else ""
                    val rawNum = if (numIdx >= 0) cursor.getString(numIdx)?.trim().orEmpty() else ""
                    val normalized = normalizePhoneDigits(rawNum)
                    val waDigits = toWhatsAppDigits(rawNum)
                    if (name.isNotEmpty() && waDigits.isNotEmpty()) {
                        val dedupeKey = "${name.lowercase()}|$waDigits"
                        allMatches.putIfAbsent(
                            dedupeKey,
                            ContactMatch(
                                displayName = name,
                                phoneNumber = rawNum,
                                normalizedDigits = normalized,
                                whatsappDigits = waDigits
                            )
                        )
                    }
                }
            }
        }

        val list = allMatches.values.toList()
        if (list.isEmpty()) {
            return ContactLookupResult.NotFound(cleanQuery)
        }

        val exactMatches = list.filter { it.displayName.equals(cleanQuery, ignoreCase = true) }
            .distinctBy { it.whatsappDigits }
        if (exactMatches.size == 1) {
            return ContactLookupResult.Found(exactMatches.first())
        }
        if (exactMatches.size > 1) {
            return ContactLookupResult.Ambiguous(cleanQuery, exactMatches.take(5))
        }

        val distinctPeople = list.distinctBy { it.displayName.lowercase() + "|" + it.whatsappDigits }
        return if (distinctPeople.size == 1) {
            ContactLookupResult.Found(distinctPeople.first())
        } else {
            ContactLookupResult.Ambiguous(cleanQuery, distinctPeople.take(5))
        }
    }
}
