package com.asterreader.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** 表单使用窗口约束，避免滚动内容参与弹窗窗口的反复固有尺寸测量，并提供柔和微聚焦进场。 */
@Composable
fun AsterFormDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit
) {
    val reduceMotion = LocalAsterReduceMotion.current
    val progress = remember { Animatable(if (reduceMotion) 1f else 0f) }
    LaunchedEffect(reduceMotion) {
        if (reduceMotion) progress.snapTo(1f)
        else progress.animateTo(1f, AsterMotion.fastEffectsSpec)
    }
    Dialog(onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(AsterLayout.PagePadding), contentAlignment = Alignment.Center) {
            Surface(
                Modifier
                    .widthIn(max = AsterLayout.AuthPanelMaxWidth)
                    .fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .graphicsLayer {
                        val p = progress.value.coerceIn(0f, 1f)
                        alpha = p
                        val s = 0.94f + 0.06f * p
                        scaleX = s
                        scaleY = s
                    },
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Column(Modifier.padding(AsterLayout.PagePadding), verticalArrangement = Arrangement.spacedBy(AsterLayout.GroupSpacing)) {
                    ProvideTextStyle(MaterialTheme.typography.headlineSmall, content = title)
                    Box(Modifier.weight(1f, fill = false)) { text() }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically) {
                        dismissButton()
                        Spacer(Modifier.width(AsterLayout.ControlSpacing))
                        confirmButton()
                    }
                }
            }
        }
    }
}
