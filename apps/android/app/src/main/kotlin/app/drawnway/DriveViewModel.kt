package app.drawnway

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Retains the binding across activity recreation without retaining the activity itself. */
class DriveViewModel(
    application: Application,
) : AndroidViewModel(application),
    ServiceConnection {
    private val connection = MutableStateFlow<NavigationService?>(null)
    internal val service = connection.asStateFlow()

    init {
        application.bindService(Intent(application, NavigationService::class.java), this, Context.BIND_AUTO_CREATE)
    }

    override fun onServiceConnected(
        name: ComponentName,
        binder: IBinder,
    ) {
        connection.value = (binder as NavigationService.LocalBinder).service
    }

    override fun onServiceDisconnected(name: ComponentName) {
        connection.value = null
    }

    override fun onCleared() {
        getApplication<Application>().unbindService(this)
    }
}
