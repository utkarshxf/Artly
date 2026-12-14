package com.orion.templete.presentation.common

import com.orion.templete.R

data class BottomNavigationItem(
    val icon : Int = R.drawable.ic_profile,
    val route : String = "",
    val label : String? = null
) {
    fun bottomNavigationItems() : List<BottomNavigationItem> {
        return listOf(
            BottomNavigationItem(
                icon = R.drawable.ic_swip,
                route = Screens.Swipe.route
            ),
            BottomNavigationItem(
                icon = R.drawable.ic_reels,
                route = Screens.Reels.route
            ),
            BottomNavigationItem(
                icon = R.drawable.ic_add,
                route = Screens.UploadImageScreen.route
            ),
            BottomNavigationItem(
                icon = R.drawable.ic_save,
                route = Screens.FavoritesScreen.route,
                label = "Favorites"
            ),
            BottomNavigationItem(
                icon = R.drawable.ic_profile,
                route = Screens.Profile.route
            ),
        )
    }
}
