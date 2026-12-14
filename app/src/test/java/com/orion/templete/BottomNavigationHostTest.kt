package com.orion.templete

import com.orion.templete.presentation.common.BottomNavigationItem
import com.orion.templete.presentation.common.Screens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Host checks for the bottom navigation bar. Host verified only; these say nothing about how the
 * bar looks or behaves on a phone.
 */
class BottomNavigationHostTest {

    private val items = BottomNavigationItem().bottomNavigationItems()

    @Test
    fun favouritesReplacesSearchInTheBottomBar() {
        val routes = items.map { it.route }
        assertTrue("Favorites route must be in the bottom bar", routes.contains(Screens.FavoritesScreen.route))
        assertFalse("Search route must no longer be in the bottom bar", routes.contains(Screens.Search.route))
    }

    @Test
    fun bottomBarKeepsFiveSlotsWithFavouritesFourth() {
        assertEquals(5, items.size)
        assertEquals(Screens.Swipe.route, items[0].route)
        assertEquals(Screens.Reels.route, items[1].route)
        assertEquals(Screens.UploadImageScreen.route, items[2].route)
        assertEquals(Screens.FavoritesScreen.route, items[3].route)
        assertEquals(Screens.Profile.route, items[4].route)
    }

    @Test
    fun favouritesSlotUsesTheSaveIconAndCarriesALabel() {
        // ic_save is the app's save/favourites icon, already used by the profile Favourites tab.
        // ic_favorite is the like heart, so it must not be reused here.
        assertEquals(R.drawable.ic_save, items[3].icon)
        assertNotNull("the favourites slot must be readable by a screen reader", items[3].label)
        assertEquals("Favorites", items[3].label)
    }

    @Test
    fun noTwoSlotsShareARoute() {
        // Home derives the bar-visible screens from this list, so a duplicate route would make
        // the bar highlight two slots at once.
        val routes = items.map { it.route }
        assertEquals(routes.size, routes.toSet().size)
    }
}
