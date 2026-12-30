package dev.r34v.app

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import kotlinx.coroutines.*

@Composable
internal fun VideoControls(player: Player) {
    val v = LocalLibrary.current
    var visible by remember { mutableStateOf(true) }
    var playing by remember { mutableStateOf(player.isPlaying) }
    var buffering by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var length by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    var touched by remember { mutableIntStateOf(0) }
    var feedback by remember { mutableStateOf("") }
    LaunchedEffect(player) {
        var ended = false
        while (isActive) {
            if (!ended && player.playbackState == Player.STATE_ENDED) visible = true
            ended = player.playbackState == Player.STATE_ENDED
            playing = player.isPlaying
            buffering = player.playbackState == Player.STATE_BUFFERING
            length = player.duration.coerceAtLeast(0)
            position = player.currentPosition.coerceAtLeast(0)
            delay(220)
        }
    }
    LaunchedEffect(touched, visible, playing, dragging != null) {
        if (visible && playing && dragging == null) {
            delay(2850)
            visible = false
        }
    }
    LaunchedEffect(touched) {
        delay(580)
        feedback = ""
    }
    fun skip(right: Boolean): Boolean {
        if (!player.isCurrentMediaItemSeekable) return false
        val target = jumpPosition(player.currentPosition, player.duration, right)
        if (player.playbackState == Player.STATE_ENDED) player.pause()
        player.seekTo(target)
        position = target
        feedback = if (right) "+5 s" else "−5 s"
        touched++
        return true
    }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.matchParentSize()
                .semantics {
                    contentDescription = "Video controls"
                    onClick("Show or hide controls") {
                        visible = !visible
                        true
                    }
                    customActions =
                        listOf(
                            CustomAccessibilityAction("Back 5 seconds") { skip(false) },
                            CustomAccessibilityAction("Forward 5 seconds") { skip(true) },
                        )
                }
                .pointerInput(player) {
                    detectTapGestures(
                        onTap = {
                            visible = !visible
                            touched++
                        },
                        onDoubleTap = { skip(it.x > size.width / 2) },
                    )
                }
        )
        if (feedback.isNotEmpty())
            Label(
                feedback,
                15,
                Paper,
                true,
                Modifier.align(
                        if (feedback.startsWith("+")) Alignment.CenterEnd else Alignment.CenterStart
                    )
                    .padding(32.dp)
                    .background(Ink.copy(.70f), Shape12)
                    .padding(10.dp),
            )
        if (buffering)
            CircularProgressIndicator(
                Modifier.size(32.dp).align(Alignment.Center),
                color = Red,
                strokeWidth = 2.dp,
            )
        if (visible) {
            @Composable
            fun Control(
                icon: ImageVector,
                description: String,
                big: Boolean = false,
                action: () -> Unit,
            ) {
                IconButton(
                    onClick = {
                        touched++
                        action()
                    },
                    modifier = Modifier.size(if (big) 54.dp else 44.dp),
                ) {
                    Box(
                        Modifier.size(if (big) 48.dp else 30.dp)
                            .background(Color.Black.copy(.40f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            icon,
                            description,
                            Modifier.size(if (big) 29.dp else 18.dp),
                            tint = Color.White,
                        )
                    }
                }
            }
            Box(Modifier.align(Alignment.TopStart).padding(4.dp)) {
                Control(icons.KeyboardArrowDown, "Minimise") {
                    v.fullscreen = false
                    v.showPlayer = false
                }
            }
            if (!buffering)
                Box(Modifier.align(Alignment.Center)) {
                    Control(
                        if (playing) icons.Pause else icons.PlayArrow,
                        if (playing) "Pause" else "Play",
                        true,
                    ) {
                        if (player.isPlaying) player.pause()
                        else {
                            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                            player.play()
                        }
                    }
                }
            Column(Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        clock(dragging?.toLong() ?: position) + " / " + clock(length),
                        color = Color.White,
                        fontFamily = face,
                        fontSize = 12.sp,
                        style =
                            LocalTextStyle.current.copy(
                                shadow = Shadow(Color.Black, blurRadius = 6f)
                            ),
                    )
                    Spacer(Modifier.weight(1f))
                    Control(icons.Settings, "Playback settings") {
                        v.qualityPosition = player.currentPosition
                        v.dialog = Page("Playback")
                    }
                    Control(
                        if (v.fullscreen) icons.FullscreenExit else icons.Fullscreen,
                        "Full screen",
                    ) {
                        v.fullscreen = !v.fullscreen
                    }
                }
                @OptIn(ExperimentalMaterial3Api::class)
                Slider(
                    value =
                        (dragging ?: position.toFloat()).coerceIn(
                            0f,
                            length.coerceAtLeast(1).toFloat(),
                        ),
                    onValueChange = { dragging = it },
                    onValueChangeFinished = {
                        dragging?.let {
                            player.seekTo(it.toLong())
                            position = it.toLong()
                        }
                        dragging = null
                        touched++
                    },
                    enabled = length > 0 && player.isCurrentMediaItemSeekable,
                    valueRange = 0f..length.coerceAtLeast(1).toFloat(),
                    modifier =
                        Modifier.fillMaxWidth().height(28.dp).semantics {
                            contentDescription = "Seek"
                        },
                    thumb = { Box(Modifier.size(10.dp).background(Red, CircleShape)) },
                    track = { s ->
                        Box(
                            Modifier.fillMaxWidth()
                                .height(3.dp)
                                .background(Color.White.copy(.56f), CircleShape)
                        ) {
                            Box(
                                Modifier.fillMaxHeight()
                                    .fillMaxWidth(
                                        (s.value / length.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    )
                                    .background(Red, CircleShape)
                            )
                        }
                    },
                )
            }
        }
    }
}
