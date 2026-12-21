package com.orion.templete.presentation.chat.stickers

import android.content.ActivityNotFoundException
import android.net.Uri
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.orion.templete.data.model.chat.Sticker
import com.orion.templete.domain.repository.chat.StickerCandidate
import com.orion.templete.presentation.chat.components.ChatBlue
import com.orion.templete.presentation.chat.thread.ThreadColors
import com.orion.templete.presentation.chat.thread.ThreadIcons
import java.io.File

private const val TAG = "StickerSheet"

// What the file picker offers: pictures, and ".wastickers" packs (zip files, which most file managers report as
// one of the two generic types)
private val STICKER_FILE_TYPES = arrayOf("image/*", "application/zip", "application/octet-stream")

/**
 * The sticker panel of a chat: my collection (tap to send, touch and hold to remove) and the ways to add to it —
 * from WhatsApp's sticker folder, or from picture / pack files. Shown from the composer's sticker button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StickerSheet(
    colors: ThreadColors,
    notice: String?,
    onSend: (Sticker) -> Unit,
    onDismiss: () -> Unit,
    viewModel: StickerViewModel,
) {
    val collection by viewModel.collection.collectAsStateWithLifecycle()
    val importing by viewModel.importing.collectAsStateWithLifecycle()
    val folder by viewModel.folder.collectAsStateWithLifecycle()

    var addMenuOpen by remember { mutableStateOf(false) }
    var explainWhatsApp by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<Sticker?>(null) }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.importFiles(uris)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) viewModel.openFolder(tree, justPicked = true)
    }
    val chooseFiles: () -> Unit = {
        try {
            pickFiles.launch(STICKER_FILE_TYPES)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No file picker", e)
        }
    }
    val chooseFolder: () -> Unit = {
        try {
            pickFolder.launch(viewModel.whatsAppFolderHint())
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No folder picker", e)
        }
    }
    // The folder is asked for once; after that its stickers open directly
    val fromWhatsApp: () -> Unit = {
        val remembered = viewModel.rememberedFolder()
        if (remembered != null) viewModel.openFolder(remembered, justPicked = false) else explainWhatsApp = true
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.menuBackground,
    ) {
        // One sheet, two pages: the collection, or the stickers of the folder that was just opened
        val openFolder = folder
        if (openFolder != null) {
            StickerFolderPage(
                folder = openFolder,
                importing = importing,
                colors = colors,
                onImport = viewModel::importCandidates,
                onChooseAnother = chooseFolder,
                onBack = viewModel::closeFolder,
            )
        } else Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 12.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Stickers",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    TextButton(onClick = { addMenuOpen = true }, enabled = importing == null) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = null,
                            tint = ChatBlue,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(text = "Add", color = ChatBlue, fontWeight = FontWeight.SemiBold)
                    }
                    DropdownMenu(expanded = addMenuOpen, onDismissRequest = { addMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("From WhatsApp") },
                            onClick = {
                                addMenuOpen = false
                                fromWhatsApp()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("From files") },
                            onClick = {
                                addMenuOpen = false
                                chooseFiles()
                            },
                        )
                    }
                }
            }

            val progress = importing
            when {
                progress != null -> ImportProgressRow(progress = progress, colors = colors)
                notice != null -> Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }

            when (val state = collection) {
                StickerCollectionUi.Loading -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = colors.secondary, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                }
                is StickerCollectionUi.Error -> StickerMessage(
                    title = "Stickers",
                    text = state.message,
                    colors = colors,
                ) {
                    Button(
                        onClick = fromWhatsApp,
                        enabled = importing == null,
                        colors = ButtonDefaults.buttonColors(containerColor = ChatBlue, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Import from WhatsApp") }
                    Spacer(Modifier.height(8.dp))
                    QuietButton(
                        text = "Choose files",
                        onClick = chooseFiles,
                        enabled = importing == null,
                        colors = colors,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = viewModel::retry) { Text("Try again", color = ChatBlue) }
                }
                is StickerCollectionUi.Ready -> if (state.stickers.isEmpty()) {
                    StickerMessage(
                        title = "No stickers yet",
                        text = "Bring in the stickers you use on WhatsApp, or make stickers from pictures on your phone.",
                        colors = colors,
                    ) {
                        Button(
                            onClick = fromWhatsApp,
                            enabled = importing == null,
                            colors = ButtonDefaults.buttonColors(containerColor = ChatBlue, contentColor = Color.White),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Import from WhatsApp") }
                        Spacer(Modifier.height(8.dp))
                        QuietButton(
                            text = "Choose files",
                            onClick = chooseFiles,
                            enabled = importing == null,
                            colors = colors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else {
                    StickerGrid(
                        stickers = state.stickers,
                        onClick = onSend,
                        onLongClick = { removeTarget = it },
                    )
                    // New stickers can be used at once; this only says the copy to the account is still going
                    val saving = state.stickers.count { it.pending }
                    if (saving > 0 && importing == null) {
                        Text(
                            text = if (saving == 1) "Saving 1 sticker to your account…" else "Saving $saving stickers to your account…",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.secondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                        )
                    }
                    Text(
                        text = "Tap to send · Touch and hold to remove",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, bottom = 6.dp),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = fromWhatsApp,
                            enabled = importing == null,
                            colors = ButtonDefaults.buttonColors(containerColor = ChatBlue, contentColor = Color.White),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("From WhatsApp")
                        }
                        QuietButton(
                            text = "Choose files",
                            onClick = chooseFiles,
                            enabled = importing == null,
                            colors = colors,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    if (explainWhatsApp) {
        AlertDialog(
            onDismissRequest = { explainWhatsApp = false },
            title = { Text("Import from WhatsApp") },
            text = {
                Text(
                    "WhatsApp keeps the stickers you have sent and received in a folder on your phone.\n\n" +
                        "Android will open that folder now. Tap \"Use this folder\", then \"Allow\". " +
                        "Artistry only reads the stickers you then choose.\n\n" +
                        "If a different folder opens, go to Android › media › com.whatsapp › WhatsApp › Media › " +
                        "WhatsApp Stickers."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    explainWhatsApp = false
                    chooseFolder()
                }) { Text("Continue", color = ChatBlue, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { explainWhatsApp = false }) {
                    Text("Cancel", color = MaterialTheme.colorScheme.onSurface)
                }
            },
        )
    }

    removeTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("Remove this sticker?") },
            text = { Text("It leaves your collection. Chats you already sent it in keep it.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.remove(target)
                    removeTarget = null
                }) { Text("Remove", color = colors.error) }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) {
                    Text("Cancel", color = MaterialTheme.colorScheme.onSurface)
                }
            },
        )
    }
}

// The secondary action next to a blue button. Its colours are set here: the theme's primary is a dark maroon,
// which an outlined button would use for its label and which can't be read on the dark sheet.
@Composable
private fun QuietButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean,
    colors: ThreadColors,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
        border = BorderStroke(1.dp, colors.secondary.copy(alpha = if (enabled) 0.7f else 0.3f)),
        modifier = modifier,
    ) {
        Text(text)
    }
}

@Composable
private fun ImportProgressRow(progress: StickerImportUi, colors: ThreadColors) {
    Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
        val total = progress.total
        Text(
            text = when {
                total != null && total > 0 -> "Adding stickers… ${progress.done.coerceAtMost(total)} of $total"
                progress.done > 0 -> "Adding stickers… ${progress.done}"
                else -> "Adding stickers…"
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.secondary,
        )
        Spacer(Modifier.height(6.dp))
        if (total != null && total > 0) {
            val fraction = (progress.done.toFloat() / total).coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { fraction },
                color = ChatBlue,
                trackColor = colors.divider,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            LinearProgressIndicator(color = ChatBlue, trackColor = colors.divider, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun StickerMessage(
    title: String,
    text: String,
    colors: ThreadColors,
    actions: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = ThreadIcons.Sticker,
            contentDescription = null,
            tint = colors.secondary,
            modifier = Modifier.size(40.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.secondary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        actions()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StickerGrid(
    stickers: List<Sticker>,
    onClick: (Sticker) -> Unit,
    onLongClick: (Sticker) -> Unit,
) {
    val context = LocalContext.current
    LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 200.dp, max = 400.dp),
    ) {
        items(items = stickers, key = { it.id }) { sticker ->
            // From the file on the phone when there is one (instant, also offline), else from the account
            val request = remember(sticker.localPath, sticker.url) {
                ImageRequest.Builder(context)
                    .data(sticker.localPath?.let { File(it) } ?: sticker.url)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = "Sticker",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .aspectRatio(1f)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .combinedClickable(
                        role = Role.Button,
                        onClickLabel = "Send sticker",
                        onLongClickLabel = "Remove sticker",
                        onLongClick = { onLongClick(sticker) },
                        onClick = { onClick(sticker) },
                    )
                    .padding(4.dp),
            )
        }
    }
}

// The stickers of the folder the user opened: tick the ones to add. A page of the sticker sheet, not a dialog of
// its own: a full-screen dialog is measured against the whole display but shown below the status bar, which pushed
// its bottom (the "Add" button) off the screen. Inside the sheet the button stays above the navigation bar.
@Composable
private fun StickerFolderPage(
    folder: StickerFolderUi,
    importing: StickerImportUi?,
    colors: ThreadColors,
    onImport: (List<Uri>) -> Unit,
    onChooseAnother: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    // Starts over when another folder is listed
    var selected by remember(folder.candidates) { mutableStateOf(emptySet<Uri>()) }
    val busy = importing != null
    // Back returns to the collection instead of closing the whole sheet
    BackHandler(enabled = !busy, onBack = onBack)
    // Tall, so hundreds of stickers can be browsed, but always clear of the status bar
    val pageHeight = (LocalConfiguration.current.screenHeightDp * 0.8f).dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(pageHeight)
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, enabled = !busy) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to your stickers",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = "Choose stickers",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (folder.candidates.isNotEmpty()) {
                val all = selected.size == folder.candidates.size
                TextButton(
                    enabled = !busy,
                    onClick = { selected = if (all) emptySet() else folder.candidates.mapTo(HashSet()) { it.uri } },
                ) {
                    Text(text = if (all) "Clear" else "Select all", color = ChatBlue)
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when {
                folder.loading -> CircularProgressIndicator(
                    color = colors.secondary,
                    strokeWidth = 2.dp,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(28.dp),
                )
                folder.error != null || folder.candidates.isEmpty() -> Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = if (folder.error != null) "Couldn't open the folder" else "No stickers in this folder",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = folder.error
                            ?: "WhatsApp's stickers are in Android › media › com.whatsapp › WhatsApp › Media › " +
                            "WhatsApp Stickers. They appear there once you have sent or received some.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.secondary,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(16.dp))
                    QuietButton(text = "Choose another folder", onClick = onChooseAnother, enabled = true, colors = colors)
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    contentPadding = PaddingValues(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(items = folder.candidates, key = { it.uri.toString() }) { candidate ->
                        FolderSticker(
                            candidate = candidate,
                            selected = candidate.uri in selected,
                            enabled = !busy,
                            request = remember(candidate.uri) {
                                // Small: there can be hundreds of them
                                ImageRequest.Builder(context).data(candidate.uri).size(192).crossfade(false).build()
                            },
                            onToggle = {
                                selected = if (candidate.uri in selected) selected - candidate.uri else selected + candidate.uri
                            },
                        )
                    }
                }
            }
        }

        if (folder.candidates.isNotEmpty()) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                if (importing != null) {
                    ImportProgressRow(progress = importing, colors = colors)
                    Spacer(Modifier.height(8.dp))
                }
                Button(
                    onClick = { onImport(selected.toList()) },
                    enabled = selected.isNotEmpty() && !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = ChatBlue, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = when {
                            busy -> "Adding…"
                            selected.isEmpty() -> "Choose stickers to add"
                            selected.size == 1 -> "Add 1 sticker"
                            else -> "Add ${selected.size} stickers"
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderSticker(
    candidate: StickerCandidate,
    selected: Boolean,
    enabled: Boolean,
    request: ImageRequest,
    onToggle: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .padding(4.dp)
            .clip(shape)
            .then(if (selected) Modifier.border(2.dp, ChatBlue, shape) else Modifier)
            .clickable(enabled = enabled, role = Role.Checkbox, onClick = onToggle),
    ) {
        AsyncImage(
            model = request,
            contentDescription = candidate.name,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp),
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(ChatBlue),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = "Selected",
                    tint = Color.White,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}
