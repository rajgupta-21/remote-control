package dev.remotecontrol.ui.screens.session

import androidx.compose.runtime.Composable
import dev.remotecontrol.model.PermissionRequest
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.EmptyState

// Filled in by Tasks 9–12.
@Composable fun AgentsTab(s: SessionUi) = EmptyState("No sub-agents in this session yet")
@Composable fun ChangesTab(s: SessionUi, onAsk: (String) -> Unit) = EmptyState("No changes yet")
@Composable fun FilesTab(id: String) = EmptyState("Files")
@Composable fun ApprovalDock(req: PermissionRequest, onAnswer: (String) -> Unit) = EmptyState(req.title)
