package com.orion.templete.presentation.favorites

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import com.orion.templete.data.model.artwork_model.ArtworkDTO
import com.orion.templete.presentation.ui.theme.TempleteTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionArtworksScreen(
    collectionId: String,
    onBackClick: () -> Unit = {},
    onArtworkClick: (ArtworkDTO) -> Unit = {},
    viewModel: CollectionViewModel = hiltViewModel(),
    modifier: Modifier = Modifier
) {
    var showMenu by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.getArtworkByFavoriteId(collectionId)
    }

    // Observe the UI state from the ViewModel
    when (val uiState = viewModel.collectionScreenUiState) {
        is CollectionScreenUiState.Loading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        is CollectionScreenUiState.Error -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Error: ${uiState.message}")
                    Button(onClick = { viewModel.refreshArtwork(collectionId) }) {
                        Text("Retry")
                    }
                }
            }
        }
        is CollectionScreenUiState.Success -> {
            val artworks = uiState.artwork
            // Create collection detail from the loaded data
            val collectionDetail =  CollectionDetail(
                id = "",
                name = "Collection", // This should come from your ViewModel
                artworkCount = artworks.size,
                artworks = artworks
            )

            CollectionContent(
                collection = collectionDetail,
                onBackClick = onBackClick,
                onArtworkClick = onArtworkClick,
                removingIds = viewModel.removingIds,
                message = viewModel.removalMessage,
                onMessageShown = viewModel::messageShown,
                onRemove = { artwork -> artwork.id?.let { viewModel.removeFromCollection(collectionId, it) } },
                modifier = modifier
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CollectionContent(
    collection: CollectionDetail,
    onBackClick: () -> Unit,
    onArtworkClick: (ArtworkDTO) -> Unit,
    removingIds: Set<String> = emptySet(),
    message: String? = null,
    onMessageShown: () -> Unit = {},
    onRemove: (ArtworkDTO) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showMenu by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf<ArtworkDTO?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            onMessageShown()
        }
    }
    confirmRemove?.let { artwork ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove from this collection?") },
            text = { Text("It will only be removed from this collection. It stays in any other collection that has it.") },
            confirmButton = { TextButton(onClick = { confirmRemove = null; onRemove(artwork) }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } }
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = collection.name,
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = "${collection.artworkCount} artworks",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More options")
                    }
                    CollectionMoreMenu(
                        showMenu = showMenu,
                        onDismiss = { showMenu = false },
                        onRename = { /* Handle rename */ },
                        onShare = { /* Handle share */ },
                        onDownload = { /* Handle download */ },
                        onAddToAlbum = { /* Handle add to album */ },
                        onRemoveFromSaved = { },
                        onDelete = { /* Show delete confirmation dialog */ }
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.surface
    ) { paddingValues ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            items(collection.artworks) { artwork ->
                ArtworkCard(
                    artwork = artwork,
                    onClick = { onArtworkClick(artwork) },
                    removing = artwork.id?.let { it in removingIds } == true,
                    onRemove = { confirmRemove = artwork }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtworkCard(
    artwork: ArtworkDTO,
    onClick: () -> Unit,
    removing: Boolean = false,
    onRemove: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var cardMenu by remember { mutableStateOf(false) }
    Card(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .alpha(if (removing) 0.5f else 1f),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        shape = MaterialTheme.shapes.medium
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AsyncImage(
                model = artwork.imageUrl,
                contentDescription = artwork.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )

            if (onRemove != null) {
                Box(modifier = Modifier.align(Alignment.TopEnd)) {
                    IconButton(onClick = { cardMenu = true }, enabled = !removing) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = "More options for " + (artwork.title ?: "artwork")
                        )
                    }
                    DropdownMenu(expanded = cardMenu, onDismissRequest = { cardMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Remove from this collection") },
                            onClick = { cardMenu = false; onRemove() }
                        )
                    }
                }
            }

            // Gradient overlay for text visibility
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)
            ) {
                Column(
                    modifier = Modifier
                        .padding(8.dp)
                ) {
                    artwork.title?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    artwork.artist?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                        )
                    }
                }
            }
        }
    }
}
