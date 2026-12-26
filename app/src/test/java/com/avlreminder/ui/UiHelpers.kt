package com.avlreminder.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo

/** The list of a tab; the sort chips above the reminders scroll sideways. */
fun SemanticsNodeInteractionsProvider.verticalList() =
    onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))

/** Opens "Mehr" in the form (UX5). */
fun SemanticsNodeInteractionsProvider.openMore() = openFold("foldMore")

/** Opens a group of the settings (UX2): setAlarms, setPlaces, setBackup or setApp. */
fun SemanticsNodeInteractionsProvider.openFold(tag: String) {
    onNodeWithTag(tag).performScrollTo().performClick()
}
