package com.zsk.zcleaner.ui

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.AndroidEmbeddedExternalSurface
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.zsk.zcleaner.graph
import com.zsk.zcleaner.remote.FarState
import com.zsk.zcleaner.remote.Spot
import kotlinx.coroutines.delay

/** A TV remote in the colors of the app. Arrows and volume go on for as long as they are held. */
@Composable
fun RemoteControl(spot: Spot, s: FarState, back: () -> Unit) {
    BackHandler(onBack = back)
    LaunchedEffect(spot) { spot.remoteControl() }
    var watching by rememberSaveable { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    val soft = RoundedCornerShape(24.dp)
    fun send(code: Int) = spot.press("$code")
    Page(s.name, back) { padding ->
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(padding), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 420.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Key(Icons.power, "Power", Modifier.weight(1f).height(60.dp), soft, c.errorContainer, c.onErrorContainer) { send(KeyEvent.KEYCODE_POWER) }
                    Key(Icons.keyboard, "Type", Modifier.weight(1f).height(60.dp), soft, if (typing) c.secondaryContainer else c.surfaceContainerHigh) { typing = !typing }
                    Key(Icons.tv, "Live picture", Modifier.weight(1f).height(60.dp), soft, if (watching) c.secondaryContainer else c.surfaceContainerHigh) { watching = !watching }
                    Key(Icons.camera, "Screenshot", Modifier.weight(1f).height(60.dp), soft) { spot.screenshot() }
                }
                if (watching) Live(spot)
                if (typing) Typing(spot)
                Box(Modifier.fillMaxWidth(.86f).aspectRatio(1f).clip(CircleShape).background(c.surfaceContainer), Alignment.Center) {
                    @Composable
                    fun arrow(name: String, code: Int, turn: Float, at: Alignment) =
                        Key(Icons.next, name, Modifier.align(at).padding(10.dp).size(84.dp).rotate(turn), CircleShape, Color.Transparent, c.onSurface, held = true) { send(code) }
                    arrow("Up", KeyEvent.KEYCODE_DPAD_UP, -90f, Alignment.TopCenter)
                    arrow("Down", KeyEvent.KEYCODE_DPAD_DOWN, 90f, Alignment.BottomCenter)
                    arrow("Left", KeyEvent.KEYCODE_DPAD_LEFT, 180f, Alignment.CenterStart)
                    arrow("Right", KeyEvent.KEYCODE_DPAD_RIGHT, 0f, Alignment.CenterEnd)
                    Key(null, "OK", Modifier.size(116.dp), RoundedCornerShape(40.dp), c.primary, c.onPrimary) { send(KeyEvent.KEYCODE_DPAD_CENTER) }
                }
                @Composable
                fun three(a: @Composable (Modifier) -> Unit, b: @Composable (Modifier) -> Unit, d: @Composable (Modifier) -> Unit) =
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) { val m = Modifier.weight(1f).height(64.dp); a(m); b(m); d(m) }
                three(
                    { Key(Icons.back, "Back", it, soft) { send(KeyEvent.KEYCODE_BACK) } },
                    { Key(Icons.home, "Home", it, soft, c.secondaryContainer, c.onSecondaryContainer) { send(KeyEvent.KEYCODE_HOME) } },
                    { Key(Icons.menu, "Menu", it, soft) { send(KeyEvent.KEYCODE_MENU) } },
                )
                three(
                    { Key(Icons.quieter, "Volume down", it, soft, held = true) { send(KeyEvent.KEYCODE_VOLUME_DOWN) } },
                    { Key(Icons.mute, "Mute", it, soft) { send(KeyEvent.KEYCODE_VOLUME_MUTE) } },
                    { Key(Icons.louder, "Volume up", it, soft, held = true) { send(KeyEvent.KEYCODE_VOLUME_UP) } },
                )
                three(
                    { Key(Icons.previous, "Previous", it, soft) { send(KeyEvent.KEYCODE_MEDIA_PREVIOUS) } },
                    { Key(Icons.play, "Play or pause", it, soft, c.secondaryContainer, c.onSecondaryContainer) { send(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) } },
                    { Key(Icons.skip, "Next", it, soft) { send(KeyEvent.KEYCODE_MEDIA_NEXT) } },
                )
                // Below the keys, so none of them moves under a finger.
                Doing(s)
            }
        }
    }
}

/** What the TV shows now, about a tenth of a second late. */
@Composable
private fun Live(spot: Spot) {
    var said by remember { mutableStateOf<String?>("Waiting for the picture") }
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(24.dp)).background(Color.Black), Alignment.Center) {
        AndroidEmbeddedExternalSurface(Modifier.fillMaxSize()) {
            onSurface { surface, _, _ -> if (!spot.live(surface) { said = null }) said = "This TV does not send its picture" }
        }
        said?.let { Text(it, color = Color.White, style = MaterialTheme.typography.bodyMedium) }
    }
    Text("Films can stay black here, since their apps forbid it.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

/** Its own vibration: Android drops the usual touch feedback when that is off for the whole phone, and a remote is used without looking. */
private fun Context.buzz(light: Boolean = false) {
    if (graph.settings.value?.buzz == false) return
    val motor = getSystemService(Vibrator::class.java) ?: return
    val effect = if (Build.VERSION.SDK_INT >= 29) VibrationEffect.createPredefined(if (light) VibrationEffect.EFFECT_TICK else VibrationEffect.EFFECT_CLICK)
        else VibrationEffect.createOneShot(if (light) 8 else 20, VibrationEffect.DEFAULT_AMPLITUDE)
    if (Build.VERSION.SDK_INT >= 33) motor.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA)) else motor.vibrate(effect)
}

/** Squares up while pressed, like the app's big button. [held]: presses again and again until let go. */
@Composable
private fun Key(
    icon: ImageVector?, name: String, modifier: Modifier, shape: Shape, color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ink: Color = MaterialTheme.colorScheme.onSurface, held: Boolean = false, onPress: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val context = LocalContext.current
    val press by rememberUpdatedState(onPress)
    val inset by animateDpAsState(if (pressed) 3.dp else 0.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "key")
    // Felt as the finger lands, like a real key.
    LaunchedEffect(pressed) { if (pressed) context.buzz() }
    // The click itself sends the first one, so TalkBack and keyboards work too.
    var repeated by remember { mutableStateOf(false) }
    if (held) LaunchedEffect(pressed) {
        if (!pressed) return@LaunchedEffect
        repeated = false
        delay(400)
        while (true) { repeated = true; context.buzz(light = true); press(); delay(130) }
    }
    Box(
        modifier.padding(inset.coerceAtLeast(0.dp)).clip(shape).background(color).clickable(source, androidx.compose.material3.ripple(), role = Role.Button) {
            if (!repeated) press()
            repeated = false
        }.semantics { contentDescription = name },
        Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides ink) {
            if (icon != null) Icon(icon, null, Modifier.size(26.dp)) else Text(name, style = MaterialTheme.typography.headlineSmall)
        }
    }
}

@Composable
private fun Typing(spot: Spot) {
    var text by rememberSaveable { mutableStateOf("") }
    fun go() { if (text.isNotEmpty()) { spot.press("t$text"); text = "" } }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        OutlinedTextField(
            text, { v -> text = v.filter { it >= ' ' }.take(200) }, Modifier.fillMaxWidth(), label = { Text("Text for the box that is open on the TV") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions { go() },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            SmallButton("Send", Modifier.weight(1f), text.isNotEmpty()) { go() }
            SmallButton("Delete", Modifier.weight(1f)) { spot.press("${KeyEvent.KEYCODE_DEL}") }
            SmallButton("Enter", Modifier.weight(1f)) { spot.press("${KeyEvent.KEYCODE_ENTER}") }
        }
    }
}
