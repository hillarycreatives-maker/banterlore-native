package com.banterlore.app.utils

import android.content.Context
import android.provider.ContactsContract
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

object ContactsHelper {

    private const val TAG = "ContactsHelper"

    data class ContactEntry(val name: String, val phoneNumber: String)

    /**
     * Reads contacts from ContactsContract to match address book contacts with registered BanterLore users.
     */
    fun getAddressBookContacts(context: Context): List<ContactEntry> {
        val contacts = mutableListOf<ContactEntry>()
        val contentResolver = context.contentResolver
        val cursor = contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            null,
            null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
        )

        cursor?.use {
            val nameIndex = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numberIndex = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)

            while (it.moveToNext()) {
                val name = if (nameIndex != -1) it.getString(nameIndex) ?: "" else ""
                val rawNumber = if (numberIndex != -1) it.getString(numberIndex) ?: "" else ""
                val cleanNumber = rawNumber.replace("[^0-9+]".toRegex(), "")
                if (cleanNumber.isNotEmpty()) {
                    contacts.add(ContactEntry(name, cleanNumber))
                }
            }
        }

        Log.d(TAG, "Read ${contacts.size} contacts for BanterLore friend matching")
        return contacts
    }

    fun contactsToJsonArray(contacts: List<ContactEntry>): JSONArray {
        val array = JSONArray()
        for (c in contacts) {
            array.put(JSONObject().apply {
                put("name", c.name)
                put("phone", c.phoneNumber)
            })
        }
        return array
    }
}
