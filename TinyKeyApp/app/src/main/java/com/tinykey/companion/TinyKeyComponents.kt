package com.tinykey.companion

import android.graphics.Bitmap
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Renders the exact 128x64 OLED bitmap inside the screen bezel of the White TinyKey Front photo.
 * Exact measured active OLED coordinates on 1024x1024 tinykey_white_front.jpg:
 *   left = 0.344, top = 0.360, width = 0.312, height = 0.156 (exact 2:1 ratio).
 */
@Composable
fun TinyKeyDevicePreview(
    oledBitmap: Bitmap,
    modifier: Modifier = Modifier,
    sizeDp: Dp = 250.dp
) {
    val context = LocalContext.current
    val cachedBody = remember(context) {
        (context.applicationContext as? TinyKeyApplication)?.preloadedDeviceImageBitmap
    }
    Box(
        modifier = modifier.size(sizeDp),
        contentAlignment = Alignment.TopStart
    ) {
        if (cachedBody != null) {
            Image(
                bitmap = cachedBody,
                contentDescription = "White TinyKey Device Preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Image(
                painter = painterResource(id = R.drawable.tinykey_white_front),
                contentDescription = "White TinyKey Device Preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
        Image(
            bitmap = oledBitmap.asImageBitmap(),
            contentDescription = "128x64 OLED Preview",
            filterQuality = FilterQuality.None,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier
                .offset(x = sizeDp * 0.344f, y = sizeDp * 0.360f)
                .size(width = sizeDp * 0.312f, height = sizeDp * 0.156f)
        )
    }
}

@Composable
fun SettingsListRow(
    icon: ImageVector,
    iconBg: Color,
    title: String,
    subtitle: String? = null,
    trailing: String? = null,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.985f else 1f,
        animationSpec = tween(durationMillis = 80, easing = FastOutSlowInEasing),
        label = "settingsRowScale"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clickable(
                interactionSource = interactionSource,
                indication = androidx.compose.foundation.LocalIndication.current,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (subtitle != null) {
                Text(subtitle, color = Color(0xFF8E8E93), fontSize = 12.sp)
            }
        }
        if (trailing != null) {
            Text(trailing, color = Color(0xFF8E8E93), fontSize = 13.sp)
            Spacer(Modifier.width(4.dp))
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = Color(0xFF636366),
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
fun SectionCard(
    cardColor: Color,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        color = cardColor,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(content = content)
    }
}
