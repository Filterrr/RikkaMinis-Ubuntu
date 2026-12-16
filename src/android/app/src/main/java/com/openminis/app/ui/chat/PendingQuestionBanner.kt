package com.openminis.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R

/**
 * [feat/assistant-question-badges] 跨对话待答横幅。
 *
 * 只在「别的对话」有等待中的问题时出现 —— 当前会话自己的问题由尾部卡片 +
 * 跳转按钮负责，横幅再喊一遍是噪音。点一下直接开抽屉，抽屉里对应会话行带徽标。
 *
 * @param sessionCount 还有待答问题的其他会话数
 * @param questionTotal 这些会话的待答条数合计（一句话能说清"还差几题"）
 */
@Composable
internal fun PendingQuestionsBanner(
    sessionCount: Int,
    questionTotal: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (sessionCount <= 0 || questionTotal <= 0) return
    val accent = MaterialTheme.colorScheme.primary
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .background(
                color = accent.copy(alpha = 0.12f),
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(20.dp)
                .background(accent.copy(alpha = 0.18f), CircleShape),
        ) {
            Icon(
                imageVector = Icons.Default.HelpOutline,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(13.dp),
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = stringResource(
                R.string.assistant_question_other_chats,
                sessionCount,
                questionTotal,
            ),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = stringResource(R.string.assistant_question_other_chats_action),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = accent,
        )
    }
}
