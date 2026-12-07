package dev.caraalink.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.caraalink.R
import dev.caraalink.settings.CarCatalog
import dev.caraalink.settings.CarPaint
import dev.caraalink.settings.CarProfile
import dev.caraalink.ui.theme.Dash

private enum class PickStep { BRAND, MODEL, PAINT }

/**
 * "Tu carro": brand, then model, then paint. Shown once after setup and from the gear menu.
 * [onDone] runs after saving or after "Ahora no".
 */
@Composable
fun CarPickerScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val saved = CarProfile.get(context)
    var step by rememberSaveable { mutableStateOf(PickStep.BRAND) }
    var brandId by rememberSaveable { mutableStateOf(saved?.brandId) }
    var modelId by rememberSaveable { mutableStateOf(saved?.modelId) }
    var paintId by rememberSaveable { mutableStateOf(saved?.paintId) }
    val model = CarCatalog.model(brandId, modelId)
    val skip = { CarProfile.setAsked(context); onDone() }
    val back = {
        when (step) {
            PickStep.BRAND -> skip()
            PickStep.MODEL -> step = PickStep.BRAND
            PickStep.PAINT -> step = if (brandId == CarCatalog.OTHER) PickStep.BRAND else PickStep.MODEL
        }
    }
    BackHandler { back() }

    Column(Modifier.fillMaxSize().dashGlow(Dash.GlowIdle).systemBarsPadding().padding(horizontal = 22.dp)) {
        Spacer(Modifier.height(18.dp))
        Text(
            stringResource(R.string.car_pick_step, step.ordinal + 1),
            color = Dash.Blue, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(
                when (step) {
                    PickStep.BRAND -> R.string.car_pick_brand
                    PickStep.MODEL -> R.string.car_pick_model
                    PickStep.PAINT -> R.string.car_pick_paint
                },
            ),
            style = MaterialTheme.typography.headlineMedium, color = Dash.Text,
        )
        Spacer(Modifier.height(16.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (step) {
                PickStep.BRAND -> {
                    CarCatalog.brands.forEach { b ->
                        Choice(b.name, null, brandId == b.id) {
                            if (brandId != b.id) { modelId = null; paintId = null }
                            brandId = b.id
                        }
                    }
                    Choice(stringResource(R.string.car_other_brand), null, brandId == CarCatalog.OTHER) {
                        brandId = CarCatalog.OTHER; modelId = CarCatalog.OTHER; paintId = null
                    }
                }
                PickStep.MODEL -> {
                    CarCatalog.brand(brandId)?.models?.forEach { m ->
                        Choice(m.name, stringResource(m.kind), modelId == m.id) {
                            if (modelId != m.id) paintId = null
                            modelId = m.id
                        }
                    }
                    Choice(stringResource(R.string.car_other_model), null, modelId == CarCatalog.OTHER) {
                        modelId = CarCatalog.OTHER; paintId = null
                    }
                }
                PickStep.PAINT -> {
                    val paints = model?.paints.orEmpty()
                    val paint = paints.firstOrNull { it.id == paintId }
                    CarPicture(paint, Modifier.fillMaxWidth())
                    Text(
                        paint?.let { stringResource(it.name) } ?: stringResource(R.string.car_pick_paint_hint),
                        color = if (paint == null) Dash.Muted else Dash.Text,
                        style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Swatches(paints, paintId) { paintId = it }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        val ready = when (step) {
            PickStep.BRAND -> brandId != null
            PickStep.MODEL -> modelId != null
            PickStep.PAINT -> paintId != null
        }
        if (ready) {
            GlowButton(stringResource(if (step == PickStep.PAINT) R.string.car_pick_done else R.string.car_pick_next), {
                when (step) {
                    PickStep.BRAND -> step = if (brandId == CarCatalog.OTHER) PickStep.PAINT else PickStep.MODEL
                    PickStep.MODEL -> step = PickStep.PAINT
                    PickStep.PAINT -> {
                        CarProfile.save(context, CarProfile(brandId!!, modelId ?: CarCatalog.OTHER, paintId!!))
                        onDone()
                    }
                }
            })
        } else {
            Text(stringResource(R.string.car_pick_choose), color = Dash.Muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 17.dp))
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
            DashLink(stringResource(if (step == PickStep.BRAND) R.string.car_pick_skip else R.string.car_pick_back), back)
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Choice(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) Dash.Blue.copy(alpha = 0.12f) else Dash.Tile)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) Dash.Blue else Dash.TileBorder, shape)
            .semantics { this.selected = selected }
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Dash.Text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            subtitle?.let { Text(it, color = Dash.Muted, style = MaterialTheme.typography.bodyMedium) }
        }
        Box(
            Modifier.size(22.dp).clip(CircleShape)
                .border(2.dp, if (selected) Dash.Blue else Dash.Muted, CircleShape)
                .padding(5.dp).clip(CircleShape)
                .background(if (selected) Dash.Blue else Color.Transparent),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Swatches(paints: List<CarPaint>, selectedId: String?, onPick: (String) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        paints.forEach { p ->
            val selected = p.id == selectedId
            val name = stringResource(p.name)
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .border(2.5.dp, if (selected) Dash.Blue else Color.Transparent, CircleShape)
                    .padding(5.dp)
                    .clip(CircleShape)
                    .background(Color(p.argb))
                    .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                    .semantics { contentDescription = name; this.selected = selected }
                    .clickable(role = Role.RadioButton) { onPick(p.id) },
            )
        }
    }
}

/** The driver's car: the picture of their model and paint, or the car icon in their colour. */
@Composable
fun CarPicture(paint: CarPaint?, modifier: Modifier = Modifier, framed: Boolean = true) {
    Box(
        if (framed) {
            modifier.aspectRatio(2f).clip(RoundedCornerShape(24.dp))
                .background(Brush.radialGradient(listOf(Color(0xFF1F2A44), Dash.Tile), radius = 700f))
        } else {
            // A soft blue pool of light under the car instead of the card.
            modifier.aspectRatio(2f).drawBehind {
                // A circle squashed flat whose gradient reaches transparent at its edge: no visible rim.
                val c = Offset(size.width / 2, size.height * 0.86f)
                val r = size.width * 0.48f
                scale(1f, 0.2f, pivot = c) {
                    drawCircle(Brush.radialGradient(listOf(Color(0x704C7DFF), Color(0x204C7DFF), Color.Transparent), center = c, radius = r), radius = r, center = c)
                }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        val image = paint?.image
        if (image != null) {
            Image(painterResource(image), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(if (framed) 6.dp else 0.dp))
        } else {
            Icon(
                painterResource(R.drawable.ic_car), contentDescription = null,
                tint = paint?.let { Color(it.argb) } ?: Dash.Muted, modifier = Modifier.size(110.dp),
            )
        }
    }
}
