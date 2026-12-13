package com.orion.templete

import com.orion.templete.presentation.common.BottomNavigationItem
import com.orion.templete.presentation.common.Screens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Host checks for the bottom navigation bar. These are host verified only; they say nothing
 * about how the bar looks or behaves on a phone.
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
        assertEquals(Screens.FavoritesScreen.route, items[3].route)
        assertEquals(Screens.Swipe.route, items[0].route)
        assertEquals(Screens.Profile.route, items[4].route)
    }

    @Test
    fun favouritesSlotPointsAtTheExistingFavouritesScreen() {
        // The screen already exists and is registered in Home.kt; the bar must land on it
        // rather than on a second copy of the screen.
        assertEquals("favorites_screen", Screens.FavoritesScreen.route)
        assertEquals(Screens.FavoritesScreen.route, items[3].route)
    }
}
