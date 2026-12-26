package com.example.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactResolverTest {

    private val sampleContacts = listOf(
        ResolvedContact(displayName = "Rahul", phoneNumber = "+919876543210", email = "rahul@example.com"),
        ResolvedContact(displayName = "Rahul Kumar", phoneNumber = "+919876543211"),
        ResolvedContact(displayName = "Ravi Sharma", phoneNumber = "+919876543212"),
        ResolvedContact(displayName = "Ravi Verma", phoneNumber = "+919876543213"),
        ResolvedContact(displayName = "Priya", phoneNumber = "+919876543214"),
        ResolvedContact(displayName = "Priya", phoneNumber = "+919876543215"),
        ResolvedContact(displayName = "Ananya", phoneNumber = "+919876543216"),
    )

    @Test
    fun `prioritizes single exact match over partial matches`() {
        val result = ContactResolver.matchContactsFromList(sampleContacts, "rahul")
        assertTrue(result is ContactLookupResult.Found)
        val found = (result as ContactLookupResult.Found).contact
        assertEquals("Rahul", found.displayName)
        assertEquals("+919876543210", found.phoneNumber)
    }

    @Test
    fun `returns Found for single partial match`() {
        val result = ContactResolver.matchContactsFromList(sampleContacts, "anan")
        assertTrue(result is ContactLookupResult.Found)
        assertEquals("Ananya", (result as ContactLookupResult.Found).contact.displayName)
    }

    @Test
    fun `returns MultipleMatches for duplicate exact names`() {
        val result = ContactResolver.matchContactsFromList(sampleContacts, "Priya")
        assertTrue(result is ContactLookupResult.MultipleMatches)
        assertEquals(2, (result as ContactLookupResult.MultipleMatches).matches.size)
    }

    @Test
    fun `returns MultipleMatches for ambiguous partial names`() {
        val result = ContactResolver.matchContactsFromList(sampleContacts, "Ravi")
        assertTrue(result is ContactLookupResult.MultipleMatches)
        assertEquals(2, (result as ContactLookupResult.MultipleMatches).matches.size)
    }

    @Test
    fun `returns NotFound for missing or blank queries`() {
        assertEquals(ContactLookupResult.NotFound, ContactResolver.matchContactsFromList(sampleContacts, "Unknown"))
        assertEquals(ContactLookupResult.NotFound, ContactResolver.matchContactsFromList(sampleContacts, "   "))
        assertEquals(ContactLookupResult.NotFound, ContactResolver.matchContactsFromList(emptyList(), "Rahul"))
    }
}
