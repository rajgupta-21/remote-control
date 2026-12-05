package dev.remotecontrol.ui.screens.session.git

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.remotecontrol.model.RepoStatus
import dev.remotecontrol.ui.components.EmptyState

@Composable
fun GitHistoryPane(st: RepoStatus, source: GitSource, actions: GitActions, onAsk: (String) -> Unit, onOpenCommit: (String) -> Unit, onOpenUrl: (String) -> Unit, modifier: Modifier) =
    Box(modifier) { EmptyState("History") }

@Composable
fun GitBranchesPane(source: GitSource, actions: GitActions, reload: Int, modifier: Modifier) = Box(modifier) { EmptyState("Branches") }

@Composable
fun GitStashesPane(source: GitSource, actions: GitActions, reload: Int, modifier: Modifier) = Box(modifier) { EmptyState("Stashes") }
