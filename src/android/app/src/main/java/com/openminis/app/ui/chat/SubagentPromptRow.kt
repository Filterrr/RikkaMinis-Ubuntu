package com.openminis.app.ui.chat

// [feat/subagent-stack-row] V2 "task stack" row — replaces the horizontally
// scrolling capsule line that used to sit above the composer.
//
// WHY the capsule line was replaced: it never collapsed, so a chat that
// delegated six tasks carried six 168dp cards on a horizontal rail the user
// had to swipe, and finished runs stayed in that rail forever. The user could
// not see, at a glance, how many tasks were still alive, which one failed, or
// what any of them was doing.
//
// The row now has TWO states:
//   COLLAPSED (default): one ~30dp line — "Subtasks · running 1 · queued 1 ·
//     done 1 · failed 1" with a 2dp aggregate progress rail along the bottom.
//     Counters are zero-omitted; a failure is never omitted.
//   EXPANDED: one row per run — name, live activity, right-hand duration and
//     turn counter. Live runs sort first, then queued, then terminal.
//
// Every decision (which counters, what counts as failed, which activity text,
// rail aggregation) lives in the pure `SubagentStackSummary` object, tested on
// the plain JVM. This file only paints. Wording comes from string resources —
// the old capsule hard-coded English state words, so a Chinese build showed
// "Running" inside an otherwise Chinese UI.
//
// Package stays com.openminis.app.ui.chat (ChatScreen calls it unqualified
// from the same package), same as the file it replaces.

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import com.openminis.app.tools.SubagentRunRegistry
import com.openminis.app.tools.SubagentStackSummary
import com.openminis.app.ui.subagent.SubagentAccent
import com.openminis.app.ui.subagent.formatSubagentDuration
import com.openminis.app.ui.subagent.rememberRunElapsedMs
import com.openminis.app.ui.subagent.runStatusColor
import com.openminis.app.ui.theme.ChatColors
import com.openminis.app.ui.theme.LocalPorcelainStyle

// Presentation-only tokens: the default material keeps its original violet / green / red.
private val stackCornerRadius
    @Composable get() = if (LocalPorcelainStyle.current) 14.dp else 11.dp

private val stackAccent: Color
    @Composable get() = if (LocalPorcelainStyle.current) ChatColors.thinking else SubagentAccent

private val stackSuccess: Color
    @Composable get() = if (LocalPorcelainStyle.current) ChatColors.success else ToolCheckColor

private val stackError: Color
    @Composable get() = if (LocalPorcelainStyle.current) ChatColors.error else ToolErrorColor

private val stackErrorText: Color
    @Composable get() = if (LocalPorcelainStyle.current) {
        // Small failure text needs ink by day and a little moonlight by night,
        // including headers that also contain running or queued counters.
        ChatColors.primaryText.copy(alpha = if (ChatColors.isDark) 0.12f else 0.08f).compositeOver(ChatColors.error)
    } else {
        stackError
    }

private val stackSuccessText: Color
    @Composable get() = if (LocalPorcelainStyle.current && !ChatColors.isDark) {
        // #2E7A5E passes on paper, but not every tinted header. Keep the green
        // semantic while adding ink for small text (also when failure and success coexist).
        ChatColors.primaryText.copy(alpha = 0.12f).compositeOver(ChatColors.success)
    } else {
        stackSuccess
    }

/**
 * The stack row.
 *
 * [runs] is the full registry list (newest first); ordering is decided here,
 * not by the caller. [costLabel] is the chat-level delegation spend, shown on
 * the right of the collapsed line (it used to be a chip at the end of the
 * scroll rail — an unknown total is rendered as unknown, never as "0").
 *
 * Expansion is remembered per SESSION ([rememberSaveable] with the session
 * key), not globally: one chat left open while a long batch runs should not
 * force every other chat open too.
 */
@Composable
fun SubagentPromptRow(
    runs: List<SubagentRunRegistry.Run>,
    activeCount: Int,
    onOpenRun: (String) -> Unit,
    modifier: Modifier = Modifier,
    costLabel: String? = null,
    /**
     * Identity used to remember the expanded state. Defaults to a single
     * shared key so a caller that has no session id still gets stable
     * behaviour.
     */
    expansionKey: String = "chat",
) {
    if (runs.isEmpty()) return

    val counts = SubagentStackSummary.counts(runs)
    if (counts.isEmpty) return

    // Default: open while work is in flight, closed once everything finished
    // (a chat full of completed runs should not keep a stack open). The value
    // is only the INITIAL state — once the user taps the header, their choice
    // is what `rememberSaveable` restores, even as runs keep arriving. Writing
    // `expanded` from composition (as an earlier draft did) would be a side
    // effect in composition and would fight the user's tap.
    // `expansionKey` is a rememberSaveable INPUT: switching chat resets this to
    // the new chat's default automatically. (Do not "fix" it with an explicit
    // lastKey comparison — writing state from composition is a side effect and
    // would fight the user's tap.)
    var expanded by rememberSaveable(expansionKey) { mutableStateOf(counts.active > 0) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        StackHeader(
            counts = counts,
            expanded = expanded,
            costLabel = costLabel,
            progress = SubagentStackSummary.aggregateProgress(runs),
            onToggle = { expanded = !expanded },
        )
        if (expanded) {
            // [feat/subagent-stack-scroll] The expanded list SCROLLS. Before
            // this it took at most three rows and turned the rest into a
            // static "3 more finished" line — the user could see that history
            // existed but had no way to reach it. The registry retains up to
            // 20 runs, so this is the one place they are all readable.
            val sections = SubagentStackSummary.sections(runs)
            val visibleRows = sections.sumOf { it.runs.size }
                .coerceAtMost(SubagentStackSummary.MAX_VISIBLE_ROWS)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(
                        max = SubagentStackSummary.EXPANDED_MAX_HEIGHT_DP.dp,
                    )
                    .background(
                        ChatColors.toolCapsuleBg.copy(alpha = if (ChatColors.isDark) 1f else 0.6f),
                        RoundedCornerShape(bottomStart = stackCornerRadius, bottomEnd = stackCornerRadius),
                    )
                    .border(0.5.dp, ChatColors.toolBorder, RoundedCornerShape(bottomStart = stackCornerRadius, bottomEnd = stackCornerRadius))
                    .verticalScroll(rememberScrollState()),
            ) {
                var rendered = 0
                sections.forEach { section ->
                    if (rendered < visibleRows) {
                        SectionHeader(
                            kind = section.kind,
                            count = section.runs.size,
                        )
                    }
                    for (run in section.runs) {
                        if (rendered >= visibleRows) break
                        StackRunRow(run = run, onOpenRun = onOpenRun)
                        rendered++
                    }
                }
                if (rendered < sections.sumOf { it.runs.size }) {
                    Text(
                        text = stringResource(
                            R.string.subagent_stack_more,
                            sections.sumOf { it.runs.size } - rendered,
                        ),
                        fontSize = 10.5.sp,
                        color = ChatColors.secondaryText,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                    )
                }
            }
        }
    }
}

/**
 * Section label inside the scrollable stack: "Working now" / "Finished".
 *
 * [feat/subagent-stack-scroll] Only rendered when that section is non-empty,
 * and only when there is more than one section — a single-section list needs
 * no label telling the user what they can already see.
 */
@Composable
private fun SectionHeader(kind: SubagentStackSummary.SectionKind, count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 11.dp, end = 11.dp, top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(
                when (kind) {
                    SubagentStackSummary.SectionKind.ACTIVE -> R.string.subagent_stack_section_active
                    SubagentStackSummary.SectionKind.FINISHED -> R.string.subagent_stack_section_finished
                },
            ),
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (kind == SubagentStackSummary.SectionKind.ACTIVE) {
                stackAccent
            } else {
                ChatColors.tertiaryText
            },
            maxLines = 1,
        )
        Text(
            text = count.toString(),
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            color = ChatColors.tertiaryText,
            maxLines = 1,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(0.5.dp)
                .background(ChatColors.toolBorder.copy(alpha = 0.6f)),
        )
    }
}

/**
 * The collapsed line. ~30dp: 6dp vertical padding, 16sp line box, 12sp label.
 * The 2dp rail sits on the bottom edge and only exists while something runs.
 */
@Composable
private fun StackHeader(
    counts: SubagentStackSummary.Counts,
    expanded: Boolean,
    costLabel: String?,
    progress: Float?,
    onToggle: () -> Unit,
) {
    val shape = if (expanded) {
        RoundedCornerShape(topStart = stackCornerRadius, topEnd = stackCornerRadius)
    } else {
        RoundedCornerShape(stackCornerRadius)
    }
    val accent = stackAccent
    // A finished batch is not "live work" — drop the violet wash so a chat
    // full of completed rows does not look busy. A failure keeps a red edge
    // instead: the collapsed line is the ONLY place a failure can be seen
    // when the stack is closed, so it must be loud.
    val bg = when {
        counts.anyFailed -> stackError.copy(alpha = if (ChatColors.isDark) 0.10f else 0.05f)
        counts.active > 0 -> accent.copy(alpha = if (ChatColors.isDark) 0.10f else 0.06f)
        else -> ChatColors.inputBg
    }
    val borderColor = when {
        counts.anyFailed -> stackError.copy(alpha = 0.35f)
        counts.allClean -> stackSuccess.copy(alpha = 0.30f)
        else -> ChatColors.toolBorder
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg, shape)
            .border(0.5.dp, borderColor, shape)
            .clickable(onClick = onToggle),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 11.dp, end = 9.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StackStateGlyph(counts = counts, tint = headerTint(counts))
            Text(
                text = stringResource(R.string.subagent_stack_title),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (counts.allClean) stackSuccessText else ChatColors.primaryText,
                maxLines = 1,
            )
            // Counters: zero-omitted by the pure layer. Wrapped in a Row with
            // weight so a long counter list ellipsizes instead of pushing the
            // chevron off-screen on a narrow phone.
            Row(
                modifier = Modifier.weight(1f, fill = false),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                val parts = SubagentStackSummary.parts(counts)
                parts.forEachIndexed { index, part ->
                    if (index > 0) {
                        Text("·", fontSize = 11.sp, color = ChatColors.tertiaryText)
                    }
                    Text(
                        text = counterText(part),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontWeight = if (part.bucket == SubagentStackSummary.Bucket.RUNNING) {
                            FontWeight.SemiBold
                        } else {
                            FontWeight.Normal
                        },
                        color = bucketColor(part.bucket),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!costLabel.isNullOrBlank() && !expanded) {
                Text(
                    text = costLabel,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = ChatColors.tertiaryText,
                    maxLines = 1,
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = stringResource(
                    if (expanded) R.string.subagent_stack_collapse else R.string.subagent_stack_expand,
                ),
                tint = ChatColors.tertiaryText,
                modifier = Modifier.size(16.dp),
            )
        }
        if (progress != null) {
            // 2dp aggregate rail, hand-drawn so it is exactly 2dp everywhere.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(accent.copy(alpha = if (ChatColors.isDark) 0.18f else 0.12f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .height(2.dp)
                        .background(accent),
                )
            }
        }
    }
}

/** One expanded row: state rail, name + activity, right-hand meta. */
@Composable
private fun StackRunRow(
    run: SubagentRunRegistry.Run,
    onOpenRun: (String) -> Unit,
) {
    val status = if (LocalPorcelainStyle.current) {
        when {
            run.isQueued -> ChatColors.tertiaryText
            run.isExecuting -> stackAccent
            run.status == SubagentRunRegistry.RunStatus.SUCCESS -> stackSuccess
            run.status == SubagentRunRegistry.RunStatus.FAILED -> stackError
            run.status == SubagentRunRegistry.RunStatus.TIMED_OUT -> stackError
            else -> runStatusColor(run)
        }
    } else {
        runStatusColor(run)
    }
    val elapsedMs = rememberRunElapsedMs(run)
    val activity = SubagentStackSummary.activity(run)
    val turnLabel = SubagentStackSummary.turnLabel(run)
    val cost = SubagentStackSummary.costLabel(run)
    val progress = if (run.isExecuting && run.maxTurns > 0) {
        (run.turn.toFloat() / run.maxTurns.toFloat()).coerceIn(0.04f, 0.96f)
    } else {
        null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenRun(run.id) }
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        if (LocalPorcelainStyle.current) {
            StackStatusDot(tint = status, running = run.isExecuting)
        } else {
            // Default material: retain the original 3dp progress rail.
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(26.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(ChatColors.toolBorder.copy(alpha = 0.35f)),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .fillMaxHeight(progress ?: if (run.isActive) 0.08f else 1f)
                        .background(status.copy(alpha = if (run.isActive) 1f else 0.75f)),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // [fix/subagent-stack-identity] The name used to be `run.title`
                // — the model's free-form tool_title, defaulting to the literal
                // "Sub-agent". Three parallel delegations all read "Sub-agent",
                // and the built-in runtime (the most common case) showed the
                // most generic word of all even though a localized name for it
                // already exists. Now: built-in → localized name + badge;
                // skill/role → its name, with the title as the disambiguator.
                val identity = SubagentStackSummary.identity(run)
                val nameText = if (identity.builtIn) {
                    stringResource(R.string.sub_agent_builtin_name)
                } else {
                    identity.label
                }
                Text(
                    text = nameText,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ChatColors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (identity.builtIn) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.subagent_builtin_badge),
                        fontSize = 9.sp,
                        color = ChatColors.tertiaryText,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(ChatColors.toolBorder.copy(alpha = 0.35f))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
            // [fix/subagent-stack-identity] For a named agent the model's
            // title is the MISSION ("review the patch"), which is the only
            // thing telling two runs of the same agent apart — so it leads the
            // second line and the live activity follows it. For the built-in
            // runtime the title is usually the literal "Sub-agent", and then
            // the activity stands alone.
            val detail = SubagentStackSummary.identity(run).detail
            val activityLine = if (detail.isNullOrBlank()) {
                activityText(activity)
            } else {
                "$detail · ${activityText(activity)}"
            }
            Text(
                text = activityLine,
                fontSize = 10.5.sp,
                color = activityColor(activity, status),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = if (run.isQueued) "—" else formatSubagentDuration(elapsedMs),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = if (run.isActive) status else ChatColors.primaryText,
                maxLines = 1,
            )
            val meta = when {
                run.isQueued -> stringResource(R.string.subagent_stack_queued_short)
                turnLabel.isNotEmpty() -> turnLabel
                !cost.isNullOrBlank() -> cost
                else -> ""
            }
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    fontSize = 9.5.sp,
                    fontFamily = if (meta == turnLabel) FontFamily.Monospace else FontFamily.Default,
                    color = ChatColors.tertiaryText,
                    maxLines = 1,
                )
            }
        }
    }
}

/** A solid 6dp core with a 3dp outer halo; only executing runs animate. */
@Composable
private fun StackStatusDot(tint: Color, running: Boolean) {
    Box(modifier = Modifier.size(12.dp), contentAlignment = Alignment.Center) {
        if (running) {
            val halo = rememberInfiniteTransition(label = "porcelainStackHalo").animateFloat(
                initialValue = 0.14f,
                targetValue = 0.28f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1200, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "porcelainStackHaloAlpha",
            )
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .background(tint.copy(alpha = halo.value), CircleShape),
            )
        }
        Box(modifier = Modifier.size(6.dp).background(tint, CircleShape))
    }
}

/** Collapsed-line leading glyph: queued hourglass, running material-specific indicator. */
@Composable
private fun StackStateGlyph(counts: SubagentStackSummary.Counts, tint: Color) {
    when {
        counts.running > 0 -> if (LocalPorcelainStyle.current) {
            StackStatusDot(tint = tint, running = true)
        } else {
            val pulse = rememberInfiniteTransition(label = "stackPulse").animateFloat(
                initialValue = 0.55f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(900, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "stackPulseAlpha",
            )
            Icon(
                Icons.Default.Radar,
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .size(14.dp)
                    .alpha(pulse.value),
            )
        }
        counts.queued > 0 -> Icon(
            Icons.Default.HourglassEmpty,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(13.dp),
        )
        counts.anyFailed -> Icon(
            Icons.Default.Error,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(13.dp),
        )
        else -> Icon(
            Icons.Default.CheckCircle,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .size(13.dp)
                .alpha(0.85f),
        )
    }
}

@Composable
private fun headerTint(counts: SubagentStackSummary.Counts): Color = when {
    counts.anyFailed -> stackError
    counts.active > 0 -> stackAccent
    else -> stackSuccess
}

@Composable
private fun bucketColor(bucket: SubagentStackSummary.Bucket): Color = when (bucket) {
    SubagentStackSummary.Bucket.RUNNING -> stackAccent
    SubagentStackSummary.Bucket.QUEUED ->
        if (LocalPorcelainStyle.current) ChatColors.tertiaryText else ChatColors.secondaryText
    SubagentStackSummary.Bucket.COMPLETED -> stackSuccessText
    SubagentStackSummary.Bucket.FAILED -> stackErrorText
}

@Composable
private fun counterText(part: SubagentStackSummary.Part): String = when (part.bucket) {
    SubagentStackSummary.Bucket.RUNNING -> stringResource(R.string.subagent_stack_running, part.count)
    SubagentStackSummary.Bucket.QUEUED -> stringResource(R.string.subagent_stack_queued, part.count)
    SubagentStackSummary.Bucket.COMPLETED -> stringResource(R.string.subagent_stack_completed, part.count)
    SubagentStackSummary.Bucket.FAILED -> stringResource(R.string.subagent_stack_failed, part.count)
}

@Composable
private fun activityText(activity: SubagentStackSummary.Activity): String = when (activity) {
    SubagentStackSummary.Activity.WaitingForUser ->
        stringResource(R.string.subagent_stack_waiting_answer)
    is SubagentStackSummary.Activity.Queued ->
        if (activity.waitedMs > 0L) {
            stringResource(
                R.string.subagent_stack_queued_with_wait,
                formatSubagentDuration(activity.waitedMs),
            )
        } else {
            stringResource(R.string.subagent_stack_queued_waiting_slot)
        }
    is SubagentStackSummary.Activity.Working -> activity.text
    is SubagentStackSummary.Activity.Failed ->
        activity.reason ?: stringResource(
            if (activity.timedOut) R.string.subagent_stack_timed_out else R.string.subagent_stack_failed_short,
        )
    is SubagentStackSummary.Activity.Done ->
        activity.summary ?: stringResource(R.string.subagent_stack_done_short)
    SubagentStackSummary.Activity.Cancelled ->
        stringResource(R.string.subagent_stack_cancelled)
}

@Composable
private fun activityColor(activity: SubagentStackSummary.Activity, status: Color): Color = when (activity) {
    is SubagentStackSummary.Activity.Failed -> stackErrorText
    is SubagentStackSummary.Activity.Done ->
        if (LocalPorcelainStyle.current) stackSuccessText else ChatColors.secondaryText
    SubagentStackSummary.Activity.Cancelled -> ChatColors.tertiaryText
    is SubagentStackSummary.Activity.Queued -> ChatColors.tertiaryText
    else -> status
}