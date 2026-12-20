package com.example.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MovieCreation
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.CREATIVE_TONES
import com.example.data.IMAGE_STYLE_PRESETS
import com.example.data.StudioTab
import com.example.data.saveBitmapToGallery
import com.example.ui.CreativeStudioState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreativeStudioSheet(
    state: CreativeStudioState,
    onDismiss: () -> Unit,
    onSelectTab: (StudioTab) -> Unit,
    onPromptChange: (String) -> Unit,
    onSelectImageStyle: (String) -> Unit,
    onSelectTone: (String) -> Unit,
    onGenerate: () -> Unit,
    onOpenPresentationPreview: () -> Unit,
    onSaveTextToChat: (String, String) -> Unit,
    onNotify: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    val isBusy = when (state.activeTab) {
        StudioTab.IMAGE -> state.isGeneratingImage
        StudioTab.VIDEO, StudioTab.WRITE -> state.isStreamingText
        StudioTab.SLIDES -> state.isGeneratingDeck
    }

    val promptHint = when (state.activeTab) {
        StudioTab.IMAGE -> stringResource(R.string.studio_image_hint)
        StudioTab.VIDEO -> stringResource(R.string.studio_video_hint)
        StudioTab.SLIDES -> stringResource(R.string.studio_slides_hint)
        StudioTab.WRITE -> stringResource(R.string.studio_write_hint)
    }

    val ctaLabel = when (state.activeTab) {
        StudioTab.IMAGE -> stringResource(R.string.studio_generate_image)
        StudioTab.VIDEO -> stringResource(R.string.studio_generate_video)
        StudioTab.SLIDES -> stringResource(R.string.studio_generate_slides)
        StudioTab.WRITE -> stringResource(R.string.studio_generate_write)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column {
                        Text(
                            text = stringResource(R.string.studio_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.studio_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.dismiss))
                }
            }

            // Studio tabs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StudioTab.entries.forEach { tab ->
                    val selected = tab == state.activeTab
                    val icon = when (tab) {
                        StudioTab.IMAGE -> Icons.Outlined.Image
                        StudioTab.VIDEO -> Icons.Outlined.MovieCreation
                        StudioTab.SLIDES -> Icons.Outlined.Slideshow
                        StudioTab.WRITE -> Icons.Outlined.EditNote
                    }
                    Surface(
                        onClick = { onSelectTab(tab) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("studio_tab_${tab.name.lowercase()}"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (selected) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // Prompt input
            OutlinedTextField(
                value = state.prompt,
                onValueChange = onPromptChange,
                placeholder = { Text(promptHint) },
                minLines = 3,
                maxLines = 6,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().testTag("studio_prompt_input"),
            )

            // Style or Tone preset pills
            val chips = if (state.activeTab == StudioTab.IMAGE) IMAGE_STYLE_PRESETS else CREATIVE_TONES
            val selectedChip = if (state.activeTab == StudioTab.IMAGE) state.selectedImageStyle else state.selectedTone
            if (state.activeTab != StudioTab.SLIDES) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    chips.forEach { preset ->
                        val selected = preset == selectedChip
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                )
                                .clickable {
                                    if (state.activeTab == StudioTab.IMAGE) onSelectImageStyle(preset)
                                    else onSelectTone(preset)
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = preset,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // Primary generate button
            Button(
                onClick = onGenerate,
                enabled = state.prompt.isNotBlank() && !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("studio_generate_button"),
                shape = RoundedCornerShape(14.dp),
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (state.activeTab == StudioTab.IMAGE) "Generating…" else "Creating…")
                } else {
                    Text(ctaLabel)
                }
            }

            // Tab-specific output panels
            when (state.activeTab) {
                StudioTab.IMAGE -> {
                    state.imageError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (state.isGeneratingImage) {
                        val pulseTransition = rememberInfiniteTransition(label = "img_shimmer")
                        val alpha by pulseTransition.animateFloat(
                            initialValue = 0.45f,
                            targetValue = 0.9f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(900),
                                repeatMode = RepeatMode.Reverse,
                            ),
                            label = "shimmer_alpha",
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .alpha(alpha)
                                .clip(RoundedCornerShape(18.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                                Text(
                                    text = stringResource(R.string.studio_generating_image),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    state.generatedBitmap?.let { bmp ->
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = state.prompt.ifBlank { "Generated AI image" },
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(18.dp))
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                                    .testTag("generated_ai_image"),
                            )
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        saveBitmapToGallery(context, bmp, state.prompt)
                                            .onSuccess { onNotify("Saved to Photos/Lumen") }
                                            .onFailure { err -> onNotify(err.message ?: "Could not save image.") }
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("save_image_gallery_button"),
                            ) {
                                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.studio_save_gallery))
                            }
                        }
                    }
                }

                StudioTab.VIDEO -> {
                    state.textError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (state.videoConceptText.isNotBlank()) {
                        StudioMarkdownResult(
                            title = "Video Concept",
                            markdown = state.videoConceptText,
                            isStreaming = state.isStreamingText,
                            copied = copied,
                            onCopy = {
                                clipboard.setText(AnnotatedString(state.videoConceptText))
                                copied = true
                            },
                            onSaveToChat = {
                                onSaveTextToChat(
                                    "Video concept: ${state.prompt.take(50)}",
                                    state.videoConceptText,
                                )
                            },
                        )
                    }
                }

                StudioTab.SLIDES -> {
                    state.deckError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    state.generatedDeck?.let { deck ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = deck.title,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (deck.subtitle.isNotBlank()) {
                                Text(
                                    text = deck.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Button(
                                    onClick = onOpenPresentationPreview,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f).height(48.dp).testTag("open_html_deck_button"),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.studio_open_deck))
                                }
                                OutlinedButton(
                                    onClick = {
                                        val md = buildString {
                                            append("# ${deck.title}\n")
                                            if (deck.subtitle.isNotBlank()) append("_${deck.subtitle}_\n\n")
                                            deck.slides.forEachIndexed { i, slide ->
                                                append("## Slide ${i + 1}: ${slide.title}\n")
                                                slide.bullets.forEach { b -> append("- $b\n") }
                                                if (slide.speakerNotes.isNotBlank()) append("> Note: ${slide.speakerNotes}\n")
                                                append("\n")
                                            }
                                        }
                                        onSaveTextToChat("Presentation: ${deck.title}", md)
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.height(48.dp),
                                ) {
                                    Icon(Icons.Rounded.SaveAlt, contentDescription = stringResource(R.string.save_as_chat))
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                deck.slides.forEachIndexed { idx, slide ->
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = "SLIDE ${idx + 1}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                            Text(
                                                text = slide.title,
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            slide.bullets.forEach { b ->
                                                Text(
                                                    text = "• $b",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                )
                                            }
                                            if (slide.speakerNotes.isNotBlank()) {
                                                Text(
                                                    text = "Note: ${slide.speakerNotes}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                StudioTab.WRITE -> {
                    state.textError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (state.creativeContentText.isNotBlank()) {
                        StudioMarkdownResult(
                            title = "Creative Content",
                            markdown = state.creativeContentText,
                            isStreaming = state.isStreamingText,
                            copied = copied,
                            onCopy = {
                                clipboard.setText(AnnotatedString(state.creativeContentText))
                                copied = true
                            },
                            onSaveToChat = {
                                onSaveTextToChat(
                                    "Creative: ${state.prompt.take(50)}",
                                    state.creativeContentText,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioMarkdownResult(
    title: String,
    markdown: String,
    isStreaming: Boolean,
    copied: Boolean,
    onCopy: () -> Unit,
    onSaveToChat: () -> Unit,
) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onCopy) {
                        Icon(
                            imageVector = if (copied) Icons.Rounded.Check else Icons.Outlined.ContentCopy,
                            contentDescription = stringResource(if (copied) R.string.copied else R.string.copy),
                            tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onSaveToChat, enabled = !isStreaming) {
                        Icon(
                            imageVector = Icons.Rounded.SaveAlt,
                            contentDescription = stringResource(R.string.save_as_chat),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }
            Box(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                MarkdownText(markdown = markdown, showStreamingCursor = isStreaming)
            }
        }
    }
}
