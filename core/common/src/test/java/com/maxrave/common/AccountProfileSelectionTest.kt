package com.maxrave.common

import org.junit.Assert.*
import org.junit.Test

class AccountProfileSelectionTest {
    private val personal = AccountProfileKey("personal", null)
    private val brand = AccountProfileKey("brand", "page")
    @Test fun brandFirstDoesNotSilentlySelectIt() { assertNull(selectAccountProfile(listOf(brand, personal), null)) }
    @Test fun singleProfileCanFinishLogin() { assertEquals(0, selectAccountProfile(listOf(personal), null)) }
    @Test fun explicitPreviousPersonalChoiceWinsOverServerOrder() { assertEquals(1, selectAccountProfile(listOf(brand, personal), personal)) }
    @Test fun explicitBrandChoiceIsAlsoPreserved() { assertEquals(0, selectAccountProfile(listOf(brand, personal), brand)) }
    @Test fun anotherGoogleLoginDoesNotInheritPreviousSelection() { assertNull(selectAccountProfile(listOf(brand, personal), AccountProfileKey("other", null))) }
    @Test fun noProfilesDoesNotInventOne() { assertNull(selectAccountProfile(emptyList(), null)) }
    @Test fun profilesSharingGoogleEmailHaveDistinctStorageKeys() { assertNotEquals(profileStorageKey("same@fixture.invalid", null), profileStorageKey("same@fixture.invalid", "page")); assertEquals("same@fixture.invalid", profileIdentifier(profileStorageKey("same@fixture.invalid", "page"))) }
    @Test fun storedKeysAndBlankPersonalPagePreserveSelection() { assertEquals(0, selectAccountProfile(listOf(AccountProfileKey("person", null)), AccountProfileKey("person", ""))); assertEquals(0, selectAccountProfile(listOf(brand, personal), AccountProfileKey(profileStorageKey(brand.identifier, brand.pageId), brand.pageId))) }
}
