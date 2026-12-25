package studio.pudding.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 零外部图标库依赖的矢量图标集，统一 24dp 视图比例与柔和圆头描边。 */
enum class PuddingIcon {
    Shield,
    Terminal,
    Settings,
    Power,
    Check,
    Warn,
    Wifi,
    Key,
    Apps,
    Download,
    Bell,
    Sun,
    Info,
    ChevronRight,
    Refresh,
}

@Composable
fun PuddingGlyph(
    icon: PuddingIcon,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    tint: Color = LocalContentColor.current,
    strokeWidth: Dp = 1.9.dp,
) {
    Canvas(modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val sw = strokeWidth.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (icon) {
            PuddingIcon.Shield -> drawShield(u, tint, stroke)
            PuddingIcon.Terminal -> drawTerminal(u, tint, stroke)
            PuddingIcon.Settings -> drawSettings(u, tint, stroke)
            PuddingIcon.Power -> drawPower(u, tint, stroke)
            PuddingIcon.Check -> drawCheck(u, tint, stroke)
            PuddingIcon.Warn -> drawWarn(u, tint, stroke)
            PuddingIcon.Wifi -> drawWifi(u, tint, stroke)
            PuddingIcon.Key -> drawKey(u, tint, stroke)
            PuddingIcon.Apps -> drawApps(u, tint, stroke)
            PuddingIcon.Download -> drawDownload(u, tint, stroke)
            PuddingIcon.Bell -> drawBell(u, tint, stroke)
            PuddingIcon.Sun -> drawSun(u, tint, stroke)
            PuddingIcon.Info -> drawInfo(u, tint, stroke)
            PuddingIcon.ChevronRight -> drawChevronRight(u, tint, stroke)
            PuddingIcon.Refresh -> drawRefresh(u, tint, stroke)
        }
    }
}

private fun DrawScope.drawShield(u: Float, color: Color, stroke: Stroke) {
    val path = Path().apply {
        moveTo(12f * u, 2.5f * u)
        lineTo(4f * u, 6.2f * u)
        lineTo(4f * u, 11.8f * u)
        cubicTo(4f * u, 16.8f * u, 7.5f * u, 20.4f * u, 12f * u, 21.8f * u)
        cubicTo(16.5f * u, 20.4f * u, 20f * u, 16.8f * u, 20f * u, 11.8f * u)
        lineTo(20f * u, 6.2f * u)
        close()
    }
    drawPath(path, color, style = stroke)
}

private fun DrawScope.drawTerminal(u: Float, color: Color, stroke: Stroke) {
    drawRoundRect(
        color = color,
        topLeft = Offset(3f * u, 4.5f * u),
        size = Size(18f * u, 15f * u),
        cornerRadius = CornerRadius(3f * u, 3f * u),
        style = stroke,
    )
    val chevron = Path().apply {
        moveTo(7.5f * u, 9.5f * u)
        lineTo(10.5f * u, 12f * u)
        lineTo(7.5f * u, 14.5f * u)
    }
    drawPath(chevron, color, style = stroke)
    drawLine(color, Offset(12.5f * u, 14.5f * u), Offset(16.5f * u, 14.5f * u), stroke.width, StrokeCap.Round)
}

private fun DrawScope.drawSettings(u: Float, color: Color, stroke: Stroke) {
    drawCircle(color, radius = 3.2f * u, center = Offset(12f * u, 12f * u), style = stroke)
    drawCircle(color, radius = 7.2f * u, center = Offset(12f * u, 12f * u), style = stroke)
    for (i in 0 until 8) {
        val rad = (i * 45.0) * PI / 180.0
        val sx = 12f + (7.2f * cos(rad)).toFloat()
        val sy = 12f + (7.2f * sin(rad)).toFloat()
        val ex = 12f + (9.6f * cos(rad)).toFloat()
        val ey = 12f + (9.6f * sin(rad)).toFloat()
        drawLine(color, Offset(sx * u, sy * u), Offset(ex * u, ey * u), stroke.width, StrokeCap.Round)
    }
}

private fun DrawScope.drawPower(u: Float, color: Color, stroke: Stroke) {
    drawLine(color, Offset(12f * u, 3f * u), Offset(12f * u, 11.5f * u), stroke.width, StrokeCap.Round)
    drawArc(
        color = color,
        startAngle = -52f,
        sweepAngle = 284f,
        useCenter = false,
        topLeft = Offset(3.5f * u, 4.2f * u),
        size = Size(17f * u, 17f * u),
        style = stroke,
    )
}

private fun DrawScope.drawCheck(u: Float, color: Color, stroke: Stroke) {
    val path = Path().apply {
        moveTo(5f * u, 12.5f * u)
        lineTo(10f * u, 17.5f * u)
        lineTo(19.5f * u, 7f * u)
    }
    drawPath(path, color, style = stroke)
}

private fun DrawScope.drawWarn(u: Float, color: Color, stroke: Stroke) {
    val path = Path().apply {
        moveTo(12f * u, 3.5f * u)
        lineTo(21f * u, 19.5f * u)
        lineTo(3f * u, 19.5f * u)
        close()
    }
    drawPath(path, color, style = stroke)
    drawLine(color, Offset(12f * u, 9.5f * u), Offset(12f * u, 14f * u), stroke.width, StrokeCap.Round)
    drawCircle(color, radius = 1.1f * u, center = Offset(12f * u, 17f * u))
}

private fun DrawScope.drawWifi(u: Float, color: Color, stroke: Stroke) {
    drawArc(
        color = color,
        startAngle = -140f,
        sweepAngle = 100f,
        useCenter = false,
        topLeft = Offset(2f * u, 6f * u),
        size = Size(20f * u, 20f * u),
        style = stroke,
    )
    drawArc(
        color = color,
        startAngle = -135f,
        sweepAngle = 90f,
        useCenter = false,
        topLeft = Offset(6f * u, 10.5f * u),
        size = Size(12f * u, 12f * u),
        style = stroke,
    )
    drawCircle(color, radius = 1.4f * u, center = Offset(12f * u, 19.2f * u))
}

private fun DrawScope.drawKey(u: Float, color: Color, stroke: Stroke) {
    drawCircle(color, radius = 4f * u, center = Offset(8f * u, 15.5f * u), style = stroke)
    drawLine(color, Offset(11f * u, 12.5f * u), Offset(19.5f * u, 4f * u), stroke.width, StrokeCap.Round)
    drawLine(color, Offset(16.5f * u, 7f * u), Offset(19.5f * u, 10f * u), stroke.width, StrokeCap.Round)
    drawLine(color, Offset(14.2f * u, 9.3f * u), Offset(16.8f * u, 11.9f * u), stroke.width, StrokeCap.Round)
}

private fun DrawScope.drawApps(u: Float, color: Color, stroke: Stroke) {
    val r = CornerRadius(2f * u, 2f * u)
    val s = Size(6.5f * u, 6.5f * u)
    drawRoundRect(color, Offset(3.5f * u, 3.5f * u), s, r, style = stroke)
    drawRoundRect(color, Offset(14f * u, 3.5f * u), s, r, style = stroke)
    drawRoundRect(color, Offset(3.5f * u, 14f * u), s, r, style = stroke)
    drawRoundRect(color, Offset(14f * u, 14f * u), s, r, style = stroke)
}

private fun DrawScope.drawDownload(u: Float, color: Color, stroke: Stroke) {
    drawLine(color, Offset(12f * u, 3.5f * u), Offset(12f * u, 15.5f * u), stroke.width, StrokeCap.Round)
    val arrow = Path().apply {
        moveTo(7.5f * u, 11.5f * u)
        lineTo(12f * u, 16f * u)
        lineTo(16.5f * u, 11.5f * u)
    }
    drawPath(arrow, color, style = stroke)
    val tray = Path().apply {
        moveTo(4.5f * u, 16.5f * u)
        lineTo(4.5f * u, 19.5f * u)
        lineTo(19.5f * u, 19.5f * u)
        lineTo(19.5f * u, 16.5f * u)
    }
    drawPath(tray, color, style = stroke)
}

private fun DrawScope.drawBell(u: Float, color: Color, stroke: Stroke) {
    val path = Path().apply {
        moveTo(6f * u, 16.5f * u)
        lineTo(6f * u, 10.5f * u)
        cubicTo(6f * u, 6.8f * u, 8.7f * u, 4f * u, 12f * u, 4f * u)
        cubicTo(15.3f * u, 4f * u, 18f * u, 6.8f * u, 18f * u, 10.5f * u)
        lineTo(18f * u, 16.5f * u)
        lineTo(20f * u, 18f * u)
        lineTo(4f * u, 18f * u)
        close()
    }
    drawPath(path, color, style = stroke)
    drawArc(
        color = color,
        startAngle = 15f,
        sweepAngle = 150f,
        useCenter = false,
        topLeft = Offset(9.5f * u, 17.5f * u),
        size = Size(5f * u, 3.8f * u),
        style = stroke,
    )
}

private fun DrawScope.drawSun(u: Float, color: Color, stroke: Stroke) {
    drawCircle(color, radius = 4f * u, center = Offset(12f * u, 12f * u), style = stroke)
    for (i in 0 until 8) {
        val rad = (i * 45.0) * PI / 180.0
        val sx = 12f + (6.8f * cos(rad)).toFloat()
        val sy = 12f + (6.8f * sin(rad)).toFloat()
        val ex = 12f + (9.2f * cos(rad)).toFloat()
        val ey = 12f + (9.2f * sin(rad)).toFloat()
        drawLine(color, Offset(sx * u, sy * u), Offset(ex * u, ey * u), stroke.width, StrokeCap.Round)
    }
}

private fun DrawScope.drawInfo(u: Float, color: Color, stroke: Stroke) {
    drawCircle(color, radius = 9f * u, center = Offset(12f * u, 12f * u), style = stroke)
    drawLine(color, Offset(12f * u, 11f * u), Offset(12f * u, 16.2f * u), stroke.width, StrokeCap.Round)
    drawCircle(color, radius = 1.1f * u, center = Offset(12f * u, 8f * u))
}

private fun DrawScope.drawChevronRight(u: Float, color: Color, stroke: Stroke) {
    val path = Path().apply {
        moveTo(9.5f * u, 6.5f * u)
        lineTo(15f * u, 12f * u)
        lineTo(9.5f * u, 17.5f * u)
    }
    drawPath(path, color, style = stroke)
}

private fun DrawScope.drawRefresh(u: Float, color: Color, stroke: Stroke) {
    drawArc(
        color = color,
        startAngle = -50f,
        sweepAngle = 290f,
        useCenter = false,
        topLeft = Offset(4f * u, 4f * u),
        size = Size(16f * u, 16f * u),
        style = stroke,
    )
    val arrow = Path().apply {
        moveTo(15.5f * u, 4.2f * u)
        lineTo(19.2f * u, 5.2f * u)
        lineTo(18.2f * u, 9f * u)
    }
    drawPath(arrow, color, style = stroke)
}
