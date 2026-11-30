package app.machi.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import app.machi.R

/**
 * Settings in Android Auto. M1 shows only the current city; toggles and the diagnostics
 * entry arrive in M2.
 */
class SettingsScreen(carContext: CarContext) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
            .addItem(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.settings_city))
                    .addText("Осака")
                    .build(),
            )
            .build()
        return ListTemplate.Builder()
            .setHeader(
                Header.Builder()
                    .setTitle(carContext.getString(R.string.action_settings))
                    .setStartHeaderAction(Action.BACK)
                    .build(),
            )
            .setSingleList(list)
            .build()
    }
}
