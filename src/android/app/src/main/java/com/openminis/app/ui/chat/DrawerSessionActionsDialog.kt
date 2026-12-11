package com.openminis.app.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.openminis.app.R
import com.openminis.app.ui.components.MinisAlertDialog

/** 长按只选动作。删除确认另走原来的对话框，返回键和点外面绝不能顺手执行动作。 */
@Composable
internal fun DrawerSessionActionsDialog(
    title: String,
    onDismissRequest: () -> Unit,
    onDelete: () -> Unit,
    onPickProject: (() -> Unit)?,
) {
    MinisAlertDialog(
        onDismissRequest = onDismissRequest,
        title = title,
        text = if (onPickProject != null) {
            stringResource(R.string.drawer_session_long_press_actions)
        } else null,
        confirmText = stringResource(R.string.delete),
        isDestructive = true,
        onConfirm = onDelete,
        dismissText = stringResource(
            if (onPickProject != null) R.string.drawer_session_add_to_project else R.string.cancel,
        ),
        onDismiss = onPickProject ?: onDismissRequest,
    )
}
