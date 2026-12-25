package app.drawnway

/** What can be done to the whole drawing, beside its points. */
internal enum class DrawTool { Order, Return, Join, Loop }

/** Why a tool cannot be used now. */
internal enum class ToolWait { MorePoints, ThirdPoint, Full, Closed, Locked, Roads }

/** Why [tool] cannot be used on the drawing as it is, or null when it can. */
internal fun Drawing.waitOf(tool: DrawTool): ToolWait? {
    val locked = ToolWait.Locked.takeIf { trace.legs.any { it.locked } }
    val short = ToolWait.MorePoints.takeIf { trace.spots.size < 2 }
    val full = ToolWait.Full.takeIf { !canAdd }
    return when (tool) {
        DrawTool.Order -> ToolWait.ThirdPoint.takeIf { trace.spots.size <= 2 } ?: locked
        DrawTool.Return -> short ?: ToolWait.Closed.takeIf { trace.closed } ?: full
        DrawTool.Join -> short ?: ToolWait.Roads.takeIf { waiting } ?: full
        DrawTool.Loop -> locked
    }
}
