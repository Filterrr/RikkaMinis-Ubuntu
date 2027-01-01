package com.openminis.app.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.openminis.app.R
import com.openminis.app.conversation.AnalysisOrder
import com.openminis.app.conversation.AnalysisStep
import com.openminis.app.conversation.ProjectAnalysis
import com.openminis.app.conversation.ReplyChoice
import com.openminis.app.conversation.ReplyValue
import com.openminis.app.conversation.StyleScene

/** Shared by production dialogs and the offline Android verification host. */
@Composable
internal fun localizedSteps(steps: List<AnalysisStep>): String {
    val labels = mutableListOf<String>()
    for (step in steps) labels += stringResource(when (step) {
        AnalysisStep.HISTORY -> R.string.analysis_step_history
        AnalysisStep.SOURCE -> R.string.analysis_step_source
        AnalysisStep.ASSESS -> R.string.analysis_step_assess
        AnalysisStep.MINIMAL -> R.string.analysis_step_minimal
    })
    return labels.joinToString(" → ")
}

@Composable
internal fun StyleScene.sceneLabel() = stringResource(when (this) {
    StyleScene.ANALYSIS -> R.string.style_analysis
    StyleScene.RESEARCH -> R.string.style_research
    StyleScene.PLANNING -> R.string.style_planning
    StyleScene.DIAGNOSIS -> R.string.style_diagnosis
    StyleScene.BUILD -> R.string.style_build
})

@Composable
internal fun ReplyValue.displayLabel() = when (this) {
    is ReplyChoice -> stringResource(label())
    is AnalysisOrder -> stringResource(R.string.analysis_order, localizedSteps(checkNotNull(ProjectAnalysis.steps(this))))
}

private fun ReplyChoice.label() = when (this) {
    ReplyChoice.TABLE -> R.string.reply_table
    ReplyChoice.LIST -> R.string.reply_list
    ReplyChoice.SHORT -> R.string.reply_short
    ReplyChoice.DETAILED -> R.string.reply_detailed
    ReplyChoice.CHINESE -> R.string.reply_chinese
    ReplyChoice.ENGLISH -> R.string.reply_english
    ReplyChoice.OWN_BRANCH -> R.string.reply_own_branch
    ReplyChoice.VERIFY_APK -> R.string.reply_verify_apk
    ReplyChoice.SOURCE_FIRST -> R.string.reply_source_first
    ReplyChoice.YESTERDAY_REVIEW -> R.string.reply_yesterday_review
    ReplyChoice.LATEST_REVIEW -> R.string.reply_latest_review
    ReplyChoice.PRIMARY_SOURCES -> R.string.reply_primary_sources
    ReplyChoice.REQUIREMENTS_FIRST -> R.string.reply_requirements_first
    ReplyChoice.HISTORY_ASSESS -> R.string.reply_history_assess
    ReplyChoice.SOURCE_ASSESS -> R.string.reply_source_assess
    ReplyChoice.HISTORY_SOURCE -> R.string.reply_history_source
    ReplyChoice.SOURCE_HISTORY -> R.string.reply_source_history
    ReplyChoice.HISTORY_ASSESS_MINIMAL -> R.string.reply_history_assess_minimal
    ReplyChoice.SOURCE_ASSESS_MINIMAL -> R.string.reply_source_assess_minimal
    ReplyChoice.HISTORY_SOURCE_ASSESS -> R.string.reply_history_source_assess
    ReplyChoice.SOURCE_HISTORY_ASSESS -> R.string.reply_source_history_assess
}
