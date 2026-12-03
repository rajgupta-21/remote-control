package dev.remotecontrol.ui.screens.session

import androidx.compose.runtime.Composable
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.EmptyState

// Filled in by Tasks 9–12.
@Composable fun ChangesTab(s: SessionUi, onAsk: (String) -> Unit) = EmptyState("No changes yet")
@Composable fun FilesTab(id: String) = EmptyState("Files")
