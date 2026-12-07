package com.github.devapro.pttdroid.features.main

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Decorative vector artwork, scaled to the content area, never intercepts touches. */
@Composable
internal fun ChildRadioBody(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val u = minOf(w, h)
        fun panel(x: Float, y: Float, width: Float, height: Float, r: Float, colors: List<Color>) {
            drawRoundRect(Brush.verticalGradient(colors, y*h, (y+height)*h),
                topLeft = Offset(x*w, y*h), size = Size(width*w, height*h),
                cornerRadius = CornerRadius(r*u))
        }
        drawRect(Color(0xFF222A30))
        panel(.008f,.004f,.984f,.992f,.07f,listOf(Color(0xFF515A60),Color(0xFF171E24)))
        panel(.036f,.009f,.928f,.969f,.065f,listOf(Color(0xFFFFE47B),Color(0xFFFFB300),Color(0xFFFFCB36)))
        panel(.062f,.105f,.876f,.78f,.055f,listOf(Color(0xFFFFD353),Color(0xFFFFE492),Color(0xFFFFC42B)))
        for (i in 0..5) {
            val y = .23f + i*.044f
            for (x in listOf(.005f,.958f)) panel(x,y,.037f,.025f,.012f,listOf(Color(0xFF12191E),Color(0xFF687078)))
        }
        for (x in listOf(.09f,.91f)) for (y in listOf(.14f,.91f)) {
            val at = Offset(x*w,y*h)
            drawCircle(Color(0xFF614512),u*.027f,at)
            drawCircle(Brush.radialGradient(listOf(Color.White,Color(0xFF717D87),Color(0xFF242B31)), center = at, radius = u*.022f),u*.022f,at)
            drawLine(Color(0xFF303840),at-Offset(u*.012f,0f),at+Offset(u*.012f,0f),u*.006f)
            drawLine(Color(0xFF303840),at-Offset(0f,u*.012f),at+Offset(0f,u*.012f),u*.006f)
        }
        panel(.17f,.91f,.66f,.053f,.025f,listOf(Color(0xFF6D4A06),Color(0xFFBE7900)))
        for (row in 0..2) for (col in 0..11) {
            val at = Offset(w*(.205f+col*.053f+(row%2)*.012f),h*(.922f+row*.014f))
            drawCircle(Color(0xFFE9B338),u*.010f,at+Offset(0f,u*.002f))
            drawCircle(Color(0xFF372B14),u*.008f,at)
        }
    }
}

@Composable
internal fun ChildRadioName(name: String) {
    if (name.isBlank()) return
    val style = TextStyle(fontWeight = FontWeight.Black, textAlign = TextAlign.Center, fontSize = 52.sp)
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(name, modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
            style = style.copy(drawStyle = Stroke(width = 9f)), color = Color.White,
            maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(18.sp,52.sp))
        Text(name, modifier = Modifier.fillMaxWidth(), style = style, color = Color(0xFF0067EC),
            maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(18.sp,52.sp))
    }
}
