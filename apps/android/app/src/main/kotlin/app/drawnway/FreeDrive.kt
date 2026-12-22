package app.drawnway

/** Whether a trip can begin from here: along the route that is open, or a [free] drive with none. */
internal fun Phase.canStart(free: Boolean): Boolean = this == if (free) Phase.Idle else Phase.Ready

/** The state after the driver stopped a trip: back to the route it was on, or to the start with none. */
internal fun UiState.stopped(): UiState =
    copy(
        phase = if (freeDrive) Phase.Idle else Phase.Ready,
        paused = false,
        breakDue = false,
        signalLost = signalLost && !freeDrive,
        freeDrive = false,
    )

/**
 * A drive with no route never arrives, so the way driven is offered once it is stopped. The
 * answer may come after another trip began, which it says nothing about.
 */
internal fun UiState.offeringDriven(offer: Boolean): UiState = if (offer && phase == Phase.Idle) copy(driven = DrivenWay.Offered) else this
