package dev.amepaper.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.amepaper.data.K
import dev.amepaper.data.Library
import dev.amepaper.data.Look
import dev.amepaper.data.Prefs
import dev.amepaper.data.get
import dev.amepaper.wallpaper.StaticWall
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Look tab: the default look every picture uses unless it has its own. */
@Composable
fun LookTab() {
    val ctx = LocalContext.current
    val sp = remember { Prefs.sp(ctx) }
    var look by remember { mutableStateOf(Look.defaults(sp)) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        LivePreviewCard("Live preview · home screen")
        Text(
            "Your default look. Any picture can have its own instead: long-press it in the Library, or tap Look in the editor.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, top = 12.dp, end = 4.dp),
        )
        LookControls(look, showRain = false) {
            look = it
            Look.saveDefaults(sp, it)
        }
        TextButton(onClick = {
            look = Look()
            Look.saveDefaults(sp, look)
        }, modifier = Modifier.padding(top = 8.dp)) { Text("Reset look") }
        Spacer(Modifier.height(24.dp))
    }
}

/** One picture's look: the default, or its own (with its own rain switch). */
@Composable
fun LookScreen(albumId: String, imageId: String, pop: () -> Unit) {
    val ctx = LocalContext.current
    val sp = remember { Prefs.sp(ctx) }
    val albums by Library.albums.collectAsState()
    val img = albums.firstOrNull { it.id == albumId }?.images?.firstOrNull { it.id == imageId }
    if (img == null) {
        LaunchedEffect(Unit) { pop() }
        return
    }
    var own by remember { mutableStateOf(img.look != null) }
    var look by remember { mutableStateOf(img.look ?: Look.defaults(sp)) }

    // save shortly after changes settle (sliders send many updates); nothing to save on open
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(own, look) {
        if (!opened) {
            opened = true
            return@LaunchedEffect
        }
        delay(160)
        Library.setLook(albumId, imageId, if (own) look else null)
        if (StaticWall.enabled(sp)) StaticWall.applySoon(ctx)
    }
    BackHandler { pop() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Look for this picture") },
                navigationIcon = {
                    IconButton(onClick = pop) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            LivePreviewCard("Preview · this picture", pinned = imageId)
            Spacer(Modifier.height(10.dp))
            GroupCard {
                SwitchRow(
                    "Use my default look",
                    if (own) "Off: this picture has its own look below" else "Follows the Look tab. Turn off to give it its own.",
                    !own,
                ) { useDefault ->
                    if (!useDefault && !own) look = Look.defaults(sp)
                    own = !useDefault
                }
            }
            if (own) {
                LookControls(look, showRain = true) { look = it }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Every look setting. [showRain] adds the per-picture rain switch. */
@Composable
fun LookControls(look: Look, showRain: Boolean, onChange: (Look) -> Unit) {
    if (showRain) {
        SectionLabel("Rain")
        GroupCard {
            SwitchRow(
                "Rain on this picture",
                if (look.rain) "Uses your Rain tab settings" else "No rain while this picture is up",
                look.rain,
            ) { onChange(look.copy(rain = it)) }
        }
    }

    SectionLabel("Widget shade")
    GroupCard {
        Spacer(Modifier.height(8.dp))
        LookSlider("Top", look.shadeTop) { onChange(look.copy(shadeTop = it)) }
        LookSlider("Bottom", look.shadeBottom) { onChange(look.copy(shadeBottom = it)) }
        LookSlider("Reach", look.reach, 0.1f..0.6f) { onChange(look.copy(reach = it)) }
        RowDivider()
        SwitchRow(
            "Auto",
            "Only shades where the picture is bright, so dark wallpapers stay untouched",
            look.autoShade,
        ) { onChange(look.copy(autoShade = it)) }
    }

    SectionLabel("Pop")
    GroupCard {
        Spacer(Modifier.height(8.dp))
        LookSlider("Pop", look.pop) { onChange(look.copy(pop = it)) }
        Hint("Richer colours and more depth: lifts dull colours, adds local contrast and a gentle curve.")
    }

    SectionLabel("Frosted glass")
    GroupCard {
        Spacer(Modifier.height(8.dp))
        LookSlider("Frost", look.frost) { onChange(look.copy(frost = it)) }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("all" to "Whole screen", "top" to "Strip at top", "edges" to "Top & bottom").forEach { (id, name) ->
                FilterChip(
                    selected = look.frostArea == id,
                    onClick = { onChange(look.copy(frostArea = id)) },
                    label = { Text(name) },
                )
            }
        }
        if (look.frostArea != "all") {
            LookSlider("Strip height", look.strip, 0.1f..0.5f) { onChange(look.copy(strip = it)) }
        }
        Hint("A frosted strip sits behind your clock and widgets and keeps the rest crisp. Raindrops stay clear on frost.")
    }

    SectionLabel("Depth blur")
    GroupCard {
        Spacer(Modifier.height(8.dp))
        LookSlider("Strength", look.depth) { onChange(look.copy(depth = it)) }
        LookSlider("Top", look.depthTop) { onChange(look.copy(depthTop = it)) }
        LookSlider("Bottom", look.depthBottom) { onChange(look.copy(depthBottom = it)) }
        LookSlider("Reach", look.depthReach, 0.1f..1f) { onChange(look.copy(depthReach = it)) }
        LookSlider("Smoothness", look.depthSmooth) { onChange(look.copy(depthSmooth = it)) }
        Hint(
            "Softens the top and bottom so the middle stands out, like a camera's focus. Reach is how far " +
                "towards the middle it goes (100% = all the way). Smoothness: high fades in gradually, " +
                "low gives a firmer edge.",
        )
    }

    SectionLabel("Ambient")
    GroupCard {
        SwitchRow(
            "Cherry blossoms",
            "Petals drifting down slowly behind the glass",
            look.petals == "sakura",
        ) { onChange(look.copy(petals = if (it) "sakura" else "off")) }
        if (look.petals == "sakura") {
            LookSlider("How many", look.petalAmt) { onChange(look.copy(petalAmt = it)) }
        }
        RowDivider()
        Spacer(Modifier.height(8.dp))
        LookSlider("Fireflies", look.fireflies) { onChange(look.copy(fireflies = it)) }
        LookSlider("Light specks", look.specks) { onChange(look.copy(specks = it)) }
        Hint("Soft and out of focus on purpose: they float by quietly instead of grabbing attention.")
        RowDivider()
        Spacer(Modifier.height(8.dp))
        LookSlider("Drifting mist", look.mist) { onChange(look.copy(mist = it)) }
        LookSlider("Dust in light", look.dust) { onChange(look.copy(dust = it)) }
        LookSlider("Breathing glow", look.breath) { onChange(look.copy(breath = it)) }
        Hint("Mist rolls slowly along the bottom. Dust floats only through the bright parts. The glow brightens and dims like passing clouds.")
        RowDivider()
        SwitchRow(
            "Shooting stars",
            "Now and then, a streak across the dark parts of the sky",
            look.stars,
        ) { onChange(look.copy(stars = it)) }
        RowDivider()
        SwitchRow(
            "Time of day",
            "Warmer around sunset, cooler and dimmer at night (uses your weather location if set)",
            look.dayTint,
        ) { onChange(look.copy(dayTint = it)) }
    }

    SectionLabel("Movement")
    GroupCard {
        Spacer(Modifier.height(8.dp))
        LookSlider("Tilt parallax", look.parallax) { onChange(look.copy(parallax = it)) }
        Hint("The picture shifts a little behind the glass as you tilt the phone, so it feels 3D.")
        RowDivider()
        SwitchRow(
            "Slow drift",
            "A very slow zoom and pan behind the glass",
            look.drift,
        ) { onChange(look.copy(drift = it)) }
    }

    SectionLabel("Film")
    GroupCard {
        Spacer(Modifier.height(8.dp))
        LookSlider("Cinematic grain", look.grain) { onChange(look.copy(grain = it)) }
        Hint("Fine, soft grain like a film camera. Even at 100% it stays subtle.")
    }
}

@Composable
private fun LookSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    onChange: (Float) -> Unit,
) {
    var local by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            val pct = ((local - range.start) / (range.endInclusive - range.start) * 100).roundToInt()
            Text("$pct%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = local,
            onValueChange = {
                local = it
                onChange(it)
            },
            valueRange = range,
        )
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
    )
}
