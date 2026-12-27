package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Apple Liquid Glass inspired 3D translucent water-glass card with diagonal specular rim,
 * top-edge refraction highlight, and layered depth.
 */
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(26.dp),
    accentBorder: Color? = null,
    contentPadding: Dp = 0.dp,
    content: @Composable () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val topGlass = if (isDark) Color(0x46DCEEFF) else Color(0xCCFFFFFF)
    val midGlass = if (isDark) Color(0x28152847) else Color(0x9EF2F8FF)
    val botGlass = if (isDark) Color(0x38091224) else Color(0xB8E6F2FF)

    val rimStart = accentBorder?.copy(alpha = if (isDark) 0.72f else 0.85f)
        ?: if (isDark) Color(0x66FFFFFF) else Color(0xE6FFFFFF)
    val rimMid = accentBorder?.copy(alpha = 0.25f)
        ?: if (isDark) Color(0x1EFFFFFF) else Color(0x66FFFFFF)
    val rimEnd = accentBorder?.copy(alpha = 0.42f)
        ?: if (isDark) Color(0x337DD3FC) else Color(0x6693C5FD)

    Box(
        modifier = modifier
            .shadow(
                elevation = if (isDark) 10.dp else 12.dp,
                shape = shape,
                ambientColor = if (isDark) Color(0x88000000) else Color(0x332563EB),
                spotColor = if (isDark) Color(0xAA020617) else Color(0x2E0EA5E9)
            )
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    0.0f to topGlass,
                    0.18f to midGlass,
                    1.0f to botGlass
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    0.0f to rimStart,
                    0.48f to rimMid,
                    1.0f to rimEnd
                ),
                shape = shape
            )
            .drawWithContent {
                drawContent()
                // Subtle top-edge liquid meniscus specular highlight
                val highlightH = (size.height * 0.18f).coerceIn(8f, 36f)
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color.White.copy(alpha = if (isDark) 0.16f else 0.50f),
                        1.0f to Color.Transparent
                    ),
                    topLeft = Offset.Zero,
                    size = Size(size.width, highlightH)
                )
            }
            .padding(contentPadding)
    ) {
        content()
    }
}

/**
 * True 3D Apple Liquid Glass toggle switch with spring elasticity, water-droplet thumb,
 * refraction rim, inner caustic highlight, and crisp haptic feedback.
 * Always reserves >= 48dp touch target for accessibility.
 */
@Composable
fun LiquidGlassToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    activeColor: Color = MaterialTheme.colorScheme.primary
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val progress by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.62f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "lg_toggle_pos"
    )
    val pressStretch by animateFloatAsState(
        targetValue = if (pressed && enabled) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium),
        label = "lg_toggle_press"
    )
    val trackColorStart by animateColorAsState(
        targetValue = if (checked) activeColor.copy(alpha = 0.88f)
        else if (isDark) Color(0x44334155) else Color(0x88CBD5E1),
        animationSpec = tween(220),
        label = "lg_track_c1"
    )
    val trackColorEnd by animateColorAsState(
        targetValue = if (checked) activeColor.copy(alpha = 0.58f)
        else if (isDark) Color(0x331E293B) else Color(0x6694A3B8),
        animationSpec = tween(220),
        label = "lg_track_c2"
    )

    val trackW = 60.dp
    val trackH = 34.dp
    val pad = 3.dp
    val baseThumbW = 30.dp
    val stretchW = (baseThumbW + (7.dp * pressStretch))
    val thumbH = 28.dp
    val travelRange = (trackW - pad * 2 - stretchW).coerceAtLeast(0.dp)
    val thumbOffsetX = pad + travelRange * progress

    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.48f)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = interactionSource,
                indication = null,
                onValueChange = { next ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(next)
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        // Track capsule with inner depth shadow and glass refraction border
        Box(
            modifier = Modifier
                .width(trackW)
                .height(trackH)
                .shadow(
                    elevation = if (checked) 8.dp else 3.dp,
                    shape = CircleShape,
                    ambientColor = if (checked) activeColor.copy(alpha = 0.5f) else Color.Black.copy(alpha = 0.25f),
                    spotColor = if (checked) activeColor.copy(alpha = 0.55f) else Color.Black.copy(alpha = 0.35f)
                )
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        0.0f to trackColorEnd,
                        0.55f to trackColorStart,
                        1.0f to trackColorStart
                    )
                )
                .drawBehind {
                    // Subtle inner concave top shadow for 3D groove depth
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = if (isDark) 0.34f else 0.16f),
                            0.45f to Color.Transparent
                        ),
                        cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
                    )
                    // Crisp inner water rim
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            listOf(
                                Color.White.copy(alpha = if (checked) 0.55f else 0.32f),
                                Color.White.copy(alpha = 0.08f),
                                Color.White.copy(alpha = if (checked) 0.38f else 0.22f)
                            )
                        ),
                        cornerRadius = CornerRadius(size.height / 2f, size.height / 2f),
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
        ) {
            // Subtle liquid dot indicator inside track
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 10.dp)
                    .size(width = 2.dp, height = 8.dp)
                    .alpha((progress * 0.7f).coerceIn(0f, 0.7f))
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.9f))
            )

            // 3D Glass Water-Drop Thumb
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = thumbOffsetX)
                    .width(stretchW)
                    .height(thumbH)
                    .graphicsLayer {
                        scaleY = 1f - 0.06f * pressStretch
                    }
                    .shadow(
                        elevation = if (pressed) 10.dp else 6.dp,
                        shape = CircleShape,
                        ambientColor = Color.Black.copy(alpha = 0.35f),
                        spotColor = if (checked) activeColor.copy(alpha = 0.4f) else Color.Black.copy(alpha = 0.4f)
                    )
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.White,
                            0.55f to if (pressed) Color(0xCCEEF8FF) else Color(0xF5F4FAFF),
                            1.0f to Color(0xFFD5E6F7)
                        )
                    )
                    .border(
                        width = 0.9.dp,
                        brush = Brush.verticalGradient(
                            listOf(
                                Color.White,
                                Color.White.copy(alpha = 0.45f),
                                if (checked) activeColor.copy(alpha = 0.55f) else Color(0x5594A3B8)
                            )
                        ),
                        shape = CircleShape
                    )
                    .drawBehind {
                        // Top glossy dome reflection (liquid glass meniscus)
                        drawOval(
                            brush = Brush.verticalGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.92f),
                                    Color.White.copy(alpha = 0.12f)
                                )
                            ),
                            topLeft = Offset(size.width * 0.18f, size.height * 0.08f),
                            size = Size(size.width * 0.64f, size.height * 0.44f)
                        )
                        // Subtle bottom caustic bounce when active
                        if (checked) {
                            drawOval(
                                color = activeColor.copy(alpha = 0.24f),
                                topLeft = Offset(size.width * 0.2f, size.height * 0.65f),
                                size = Size(size.width * 0.6f, size.height * 0.28f)
                            )
                        }
                    }
            )
        }
    }
}

/**
 * Reusable row pairing a label (+ optional subtitle) with a 3D Apple Liquid Glass toggle.
 */
@Composable
fun LiquidGlassToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    testTag: String? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        LiquidGlassToggle(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier
        )
    }
}

/**
 * Translucent Apple-style Liquid Glass selectable pill chip with press bounce.
 */
@Composable
fun LiquidGlassChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    testTag: String? = null
) {
    val accent = MaterialTheme.colorScheme.primary
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
        label = "chip_scale"
    )
    val bgTop = if (selected) accent.copy(alpha = 0.34f) else if (isDark) Color(0x36FFFFFF) else Color(0xBBFFFFFF)
    val bgBot = if (selected) accent.copy(alpha = 0.16f) else if (isDark) Color(0x1E0F172A) else Color(0x88E2EEFC)
    val border = if (selected) accent.copy(alpha = 0.85f) else if (isDark) Color(0x38FFFFFF) else Color(0xB3FFFFFF)

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(99.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, border),
        interactionSource = interaction,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .let { if (testTag != null) it.testTag(testTag) else it }
            .scale(scale)
            .heightIn(min = 42.dp)
            .clip(RoundedCornerShape(99.dp))
            .background(Brush.verticalGradient(listOf(bgTop, bgBot)))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (icon != null) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) (if (isDark) Color.White else accent) else MaterialTheme.colorScheme.onSurface,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

/**
 * Floating translucent Apple Liquid Glass dock bar with a spring-sliding 3D glass lens pill
 * that follows the selected tab. Respects WindowInsets.navigationBars cleanly.
 */
@Composable
fun <T> LiquidGlassNavDock(
    items: List<T>,
    selectedItem: T,
    labelOf: (T) -> String,
    iconOf: (T) -> ImageVector,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    tagOf: ((T) -> String)? = null
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val accent = MaterialTheme.colorScheme.primary
    val haptics = LocalHapticFeedback.current
    val selectedIndex = items.indexOf(selectedItem).coerceAtLeast(0)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .shadow(
                    elevation = 16.dp,
                    shape = RoundedCornerShape(34.dp),
                    ambientColor = if (isDark) Color(0xAA000000) else Color(0x330EA5E9),
                    spotColor = if (isDark) Color(0xCC020617) else Color(0x402563EB)
                )
                .clip(RoundedCornerShape(34.dp))
                .background(
                    Brush.verticalGradient(
                        if (isDark) {
                            listOf(Color(0x8A1E304F), Color(0xAA0A1326))
                        } else {
                            listOf(Color(0xECFFFFFF), Color(0xCBE7F2FF))
                        }
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = if (isDark) 0.45f else 0.95f),
                            accent.copy(alpha = 0.25f),
                            Color.White.copy(alpha = if (isDark) 0.22f else 0.72f)
                        )
                    ),
                    shape = RoundedCornerShape(34.dp)
                )
                .padding(horizontal = 5.dp, vertical = 5.dp)
        ) {
            val itemWidth = maxWidth / items.size.coerceAtLeast(1)
            val indicatorOffset by animateDpAsState(
                targetValue = itemWidth * selectedIndex,
                animationSpec = spring(
                    dampingRatio = 0.68f,
                    stiffness = Spring.StiffnessMediumLow
                ),
                label = "dock_lens_offset"
            )

            // Sliding 3D glass lens capsule under the active tab
            Box(
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(itemWidth)
                    .fillMaxHeight()
                    .padding(horizontal = 2.dp, vertical = 1.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(
                        Brush.verticalGradient(
                            if (isDark) {
                                listOf(
                                    Color.White.copy(alpha = 0.24f),
                                    accent.copy(alpha = 0.28f),
                                    accent.copy(alpha = 0.14f)
                                )
                            } else {
                                listOf(
                                    Color.White,
                                    accent.copy(alpha = 0.18f),
                                    accent.copy(alpha = 0.10f)
                                )
                            }
                        )
                    )
                    .border(
                        width = 0.9.dp,
                        brush = Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = if (isDark) 0.55f else 0.95f),
                                accent.copy(alpha = 0.35f)
                            )
                        ),
                        shape = RoundedCornerShape(28.dp)
                    )
            )

            Row(modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
                items.forEach { item ->
                    val isSelected = item == selectedItem
                    val tint by animateColorAsState(
                        targetValue = if (isSelected) (if (isDark) Color.White else accent)
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                        animationSpec = tween(180),
                        label = "dock_tint"
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .let { if (tagOf != null) it.testTag(tagOf(item)) else it }
                            .clip(RoundedCornerShape(28.dp))
                            .clickable(
                                role = Role.Tab,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                if (!isSelected) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(item)
                                }
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = iconOf(item),
                            contentDescription = labelOf(item),
                            tint = tint,
                            modifier = Modifier.size(if (isSelected) 22.dp else 20.dp)
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = labelOf(item),
                            color = tint,
                            fontSize = 10.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
