package app.drawnway

/** Whether a trip can begin from here: along the route that is open, or a [free] drive with none. */
internal fun Phase.canStart(free: Boolean): Boolean = this == if (free) Phase.Idle else Phase.Ready

/** The state of a trip that starts. A demo and a [free] drive leave the trip offered to be taken up as it is. */
internal fun UiState.started(
    demo: Boolean,
    free: Boolean,
    recording: String?,
): UiState =
    copy(
        phase = Phase.Driving,
        problem = null,
        note = null,
        signalLost = false,
        signalWeak = false,
        paused = false,
        demo = demo,
        freeDrive = free,
        recording = recording,
        driven = DrivenWay.None,
        totals = null,
        parkHere = null,
        markUnanswered = null,
        resumable = resumable.takeIf { demo || free },
    )

/** The state after the driver stopped a trip: back to the route it was on, or to the start with none. */
internal fun UiState.stopped(): UiState {
    // The route of the demo goes with it: the driver has it nowhere else.
    val sample = route?.sample == true
    return copy(
        phase = if (freeDrive || sample) Phase.Idle else Phase.Ready,
        route = route.takeUnless { sample },
        paused = false,
        breakDue = false,
        signalLost = signalLost && !freeDrive,
        freeDrive = false,
        recording = null,
    )
}

/**
 * A drive with no route never arrives, so the way driven is offered once it is stopped. The
 * answer may come after another trip began, which it says nothing about.
 */
internal fun UiState.offeringDriven(offer: Boolean): UiState = if (offer && phase == Phase.Idle) copy(driven = DrivenWay.Offered) else this
