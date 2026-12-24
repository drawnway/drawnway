package app.drawnway.car

import androidx.car.app.CarAppService
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.validation.HostValidator
import app.drawnway.BuildConfig
import androidx.car.app.R as CarAppR

/** The door Android Auto comes in by. The trip itself stays in the navigation service. */
class DrawnwayCarAppService : CarAppService() {
    /** A released app answers only to the hosts Google publishes. A debug build also answers test hosts. */
    override fun createHostValidator(): HostValidator =
        if (BuildConfig.DEBUG) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext).addAllowedHosts(CarAppR.array.hosts_allowlist_sample).build()
        }

    override fun onCreateSession(sessionInfo: SessionInfo): Session = CarSession()
}
