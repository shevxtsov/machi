package app.machi.car

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Template
import androidx.core.content.ContextCompat
import app.machi.R
import app.machi.data.car.CarDataRepository

object CarPermissions {
    val REQUIRED = listOf(
        CarDataRepository.PERMISSION_SPEED,
        CarDataRepository.PERMISSION_FUEL,
        CarDataRepository.PERMISSION_MILEAGE,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    )

    fun missing(context: Context): List<String> = REQUIRED.filter {
        ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
    }
}

/**
 * Asks for car data and location. The system dialog appears on the phone, so the button
 * works only while parked. If the user declines, the main screen runs without car cards.
 */
class PermissionScreen(
    carContext: CarContext,
    private val permissions: List<String>,
    private val onResult: () -> Unit,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val allow = Action.Builder()
            .setTitle(carContext.getString(R.string.permission_allow))
            .setFlags(Action.FLAG_PRIMARY)
            .setOnClickListener(ParkedOnlyOnClickListener.create { request() })
            .build()
        val skip = Action.Builder()
            .setTitle(carContext.getString(R.string.permission_skip))
            .setOnClickListener { finish() }
            .build()
        return MessageTemplate.Builder(carContext.getString(R.string.permission_message))
            .setHeader(
                Header.Builder()
                    .setTitle(carContext.getString(R.string.app_name))
                    .setStartHeaderAction(Action.APP_ICON)
                    .build(),
            )
            .addAction(allow)
            .addAction(skip)
            .build()
    }

    private fun request() {
        carContext.requestPermissions(permissions) { granted, rejected ->
            Log.i(TAG, "Permissions granted=$granted rejected=$rejected")
            onResult()
            finish()
        }
    }

    private companion object {
        const val TAG = "PermissionScreen"
    }
}
