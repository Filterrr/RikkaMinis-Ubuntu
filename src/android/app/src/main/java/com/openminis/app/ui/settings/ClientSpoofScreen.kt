package com.openminis.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.logging.AppLogger
import com.openminis.app.provider.spoof.ClientSpoofCatalog
import com.openminis.app.provider.spoof.ClientSpoofFamily
import com.openminis.app.provider.spoof.ClientSpoofPrefs
import com.openminis.app.ui.components.SectionTextField

/**
 * [T-client-spoof] 客户端伪装设置页。
 *
 * 页面结构就三段：
 * 1. 开关 + 当前生效状态（一眼看出"到底有没有开"）。
 * 2. 按协议族分组的档位单选列表。
 * 3. 自定义 UA 输入（选 custom 时才展开）。
 *
 * 为什么不做成下拉：档位有 14 个，每个都带一句说明，下拉里塞说明既看不全
 * 也点不准。列表 + RadioButton 在手机上更好按，而且"当前选的是哪个"不用
 * 展开就能看见。
 */
@Composable
fun ClientSpoofScreen(onBack: () -> Unit) {
    val context = LocalContext.current

    var selectedId by remember { mutableStateOf(ClientSpoofPrefs.profileId()) }
    var customUa by remember { mutableStateOf(ClientSpoofPrefs.customUserAgent()) }

    SettingsScaffold(
        title = stringResource(R.string.client_spoof_title),
        onBack = onBack,
    ) {
        // ─── 总开关 ────────────────────────────────────────────────
        SettingsSection(
            header = stringResource(R.string.client_spoof_section_toggle),
            footer = stringResource(R.string.client_spoof_toggle_footer),
        ) {
            SettingsCardBlock {
                SettingsSwitchRow(
                    title = stringResource(R.string.client_spoof_enable),
                    subtitle = if (selectedId == ClientSpoofCatalog.ID_OFF) {
                        stringResource(R.string.client_spoof_state_off)
                    } else {
                        val name = ClientSpoofCatalog.find(selectedId)?.displayName
                            ?: stringResource(R.string.client_spoof_custom_name)
                        stringResource(R.string.client_spoof_state_on, name)
                    },
                    checked = selectedId != ClientSpoofCatalog.ID_OFF,
                    onCheckedChange = { enabled ->
                        val next = if (enabled) {
                            // 打开时如果之前没选过具体档位，默认落到 Codex ——
                            // 中转站生态里最常见的那一个，不用用户再点一次。
                            if (selectedId == ClientSpoofCatalog.ID_OFF) {
                                ClientSpoofCatalog.CODEX.id
                            } else {
                                selectedId
                            }
                        } else {
                            ClientSpoofCatalog.ID_OFF
                        }
                        selectedId = next
                        ClientSpoofPrefs.setProfileId(context, next)
                        AppLogger.info(TAG, "client spoof -> $next")
                    },
                    showDivider = false,
                )
            }
        }

        // 关着的时候不显示档位列表 —— 一屏全是不可点的东西最烦人。
        if (selectedId == ClientSpoofCatalog.ID_OFF) {
            SettingsSection(footer = stringResource(R.string.client_spoof_off_hint)) {
                SettingsCardBlock {
                    SettingsRow(
                        title = stringResource(R.string.client_spoof_off_row_title),
                        subtitle = stringResource(R.string.client_spoof_off_row_subtitle),
                        showChevron = false,
                        showDivider = false,
                    )
                }
            }
            return@SettingsScaffold
        }

        // ─── Anthropic 系 ──────────────────────────────────────────
        val anthropicProfiles = ClientSpoofCatalog.ALL.filter {
            it.family == ClientSpoofFamily.ANTHROPIC
        }
        if (anthropicProfiles.isNotEmpty()) {
            SettingsSection(
                header = stringResource(R.string.client_spoof_section_anthropic),
                footer = stringResource(R.string.client_spoof_anthropic_footer),
            ) {
                SettingsCardBlock {
                    anthropicProfiles.forEachIndexed { index, profile ->
                        SpoofProfileRow(
                            profile = profile,
                            selected = selectedId == profile.id,
                            showDivider = index != anthropicProfiles.lastIndex,
                            onClick = {
                                selectedId = profile.id
                                ClientSpoofPrefs.setProfileId(context, profile.id)
                                AppLogger.info(TAG, "client spoof -> ${profile.id}")
                            },
                        )
                    }
                }
            }
        }

        // ─── OpenAI 系 ─────────────────────────────────────────────
        val openAiProfiles = ClientSpoofCatalog.ALL.filter {
            it.family == ClientSpoofFamily.OPENAI
        }
        if (openAiProfiles.isNotEmpty()) {
            SettingsSection(
                header = stringResource(R.string.client_spoof_section_openai),
                footer = stringResource(R.string.client_spoof_openai_footer),
            ) {
                SettingsCardBlock {
                    openAiProfiles.forEachIndexed { index, profile ->
                        SpoofProfileRow(
                            profile = profile,
                            selected = selectedId == profile.id,
                            showDivider = index != openAiProfiles.lastIndex,
                            onClick = {
                                selectedId = profile.id
                                ClientSpoofPrefs.setProfileId(context, profile.id)
                                AppLogger.info(TAG, "client spoof -> ${profile.id}")
                            },
                        )
                    }
                }
            }
        }

        // ─── 双协议 ────────────────────────────────────────────────
        val bothProfiles = ClientSpoofCatalog.ALL.filter {
            it.family == ClientSpoofFamily.BOTH
        }
        if (bothProfiles.isNotEmpty()) {
            SettingsSection(
                header = stringResource(R.string.client_spoof_section_both),
                footer = stringResource(R.string.client_spoof_both_footer),
            ) {
                SettingsCardBlock {
                    bothProfiles.forEachIndexed { index, profile ->
                        SpoofProfileRow(
                            profile = profile,
                            selected = selectedId == profile.id,
                            showDivider = index != bothProfiles.lastIndex,
                            onClick = {
                                selectedId = profile.id
                                ClientSpoofPrefs.setProfileId(context, profile.id)
                                AppLogger.info(TAG, "client spoof -> ${profile.id}")
                            },
                        )
                    }
                }
            }
        }

        // ─── 自定义 ────────────────────────────────────────────────
        SettingsSection(
            header = stringResource(R.string.client_spoof_section_custom),
            footer = stringResource(R.string.client_spoof_custom_footer),
        ) {
            SettingsCardBlock {
                SettingsRow(
                    title = stringResource(R.string.client_spoof_custom_name),
                    subtitle = stringResource(R.string.client_spoof_custom_subtitle),
                    showChevron = false,
                    showDivider = selectedId == ClientSpoofCatalog.ID_CUSTOM,
                    trailing = {
                        RadioButton(
                            selected = selectedId == ClientSpoofCatalog.ID_CUSTOM,
                            onClick = {
                                selectedId = ClientSpoofCatalog.ID_CUSTOM
                                ClientSpoofPrefs.setProfileId(context, ClientSpoofCatalog.ID_CUSTOM)
                                AppLogger.info(TAG, "client spoof -> custom")
                            },
                        )
                    },
                    onClick = {
                        selectedId = ClientSpoofCatalog.ID_CUSTOM
                        ClientSpoofPrefs.setProfileId(context, ClientSpoofCatalog.ID_CUSTOM)
                    },
                )
                if (selectedId == ClientSpoofCatalog.ID_CUSTOM) {
                    Column(modifier = Modifier.padding(vertical = 8.dp)) {
                        Text(
                            text = stringResource(R.string.client_spoof_custom_ua_label),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Spacer(Modifier.height(4.dp))
                        SectionTextField(
                            value = customUa,
                            onValueChange = { customUa = it },
                            singleLine = true,
                            placeholder = "my-client/1.0.0",
                            fieldModifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        // 空 UA 存下去等于没开 —— 明说，别让用户以为设好了。
                        if (customUa.isBlank()) {
                            Text(
                                text = stringResource(R.string.client_spoof_custom_ua_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            Text(
                                text = customUa,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.client_spoof_custom_ua_save_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        androidx.compose.material3.TextButton(onClick = {
                            ClientSpoofPrefs.setCustomUserAgent(context, customUa.trim())
                            AppLogger.info(TAG, "client spoof custom UA saved len=${customUa.trim().length}")
                        }) {
                            Text(stringResource(R.string.client_spoof_custom_ua_save))
                        }
                    }
                }
            }
        }

        // ─── 说明 ──────────────────────────────────────────────────
        SettingsSection(
            header = stringResource(R.string.client_spoof_section_about),
            footer = stringResource(R.string.client_spoof_unverified_hint),
        ) {
            SettingsCardBlock {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.client_spoof_about_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * 一个档位行：左边名字 + UA + 说明，右边单选圆点。
 *
 * subtitle 有 maxLines=3 的上限，所以这里不放长文本：第一行给 UA 原文
 * （用户要核对"到底发出去的是什么"时能直接看，不用翻源码），第二行给
 * 来源说明。未核实的档位在说明前加个标记 —— 用户有权知道这串是不是
 * 从上游抠出来的。
 */
@Composable
private fun SpoofProfileRow(
    profile: com.openminis.app.provider.spoof.ClientSpoofProfile,
    selected: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
) {
    SettingsRow(
        title = profile.displayName,
        subtitle = buildString {
            append(profile.userAgent)
            if (profile.note.isNotBlank()) {
                append("\n")
                if (!profile.verified) append("⚠ ")
                append(profile.note)
            }
        },
        showChevron = false,
        showDivider = showDivider,
        minHeight = 72.dp,
        trailing = {
            RadioButton(selected = selected, onClick = onClick)
        },
        onClick = onClick,
    )
}

private const val TAG = "ClientSpoof"
