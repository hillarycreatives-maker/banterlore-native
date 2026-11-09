package com.banterlore.app.utils

import android.content.Context
import android.provider.ContactsContract
import org.json.JSONArray
import org.json.JSONObject

object ContactsHelper {

    data class ContactItem(
        val name: String,
        val phoneNumber: String
    )

    @JvmStatic
    fun getAddressBookContacts(context: Context): List<ContactItem> {
        val contactList = mutableListOf<ContactItem>()
        val seenPhones = mutableSetOf<String>()

        try {
            val cursor = context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )

            cursor?.use { c ->
                val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)

                while (c.moveToNext()) {
                    val name = if (nameIdx != -1) c.getString(nameIdx) ?: "Contact" else "Contact"
                    val rawNumber = if (numberIdx != -1) c.getString(numberIdx) ?: "" else ""
                    val cleanNumber = rawNumber.replace("[^0-9+]".toRegex(), "")

                    if (cleanNumber.isNotEmpty() && !seenPhones.contains(cleanNumber)) {
                        seenPhones.add(cleanNumber)
                        contactList.add(ContactItem(name = name, phoneNumber = cleanNumber))
                    }
                }
            }
        } catch (_: Exception) {}

        return contactList
    }

    @JvmStatic
    fun contactsToJsonArray(contacts: List<ContactItem>): JSONArray {
        val array = JSONArray()
        for (item in contacts) {
            val obj = JSONObject()
            obj.put("name", item.name)
            obj.put("phone", item.phoneNumber)
            array.put(obj)
        }
        return array
    }
}
