package com.openminis.app.ui.chat

/**
 * [T-dedup-pill-hide] 同回合去重丢掉的重复调用（ToolBlockStatus.DEDUPLICATED）
 * 只是记账，不是实际执行的工作——真正的调用已经在同一回合跑过、结果也在记录里。
 * 以前只在这条路径之外的扁平 builder（buildFlatChatItems）里过滤过它们，而
 * AGGREGATE_MESSAGE_ITEMS=true 之后聊天列表实际走的是 AssistantMessageView，
 * 于是每个被去重的调用照样画出第二颗一模一样的 pill —— 用户看到的"重复工具调用"。
 *
 * 这里放一份单一来源的判断，聚合渲染、扁平 builder、底部悬浮工具条共用，
 * 免得下次开关一翻又漂。
 */
internal fun isDedupBookkeepingBlock(block: AssistantBlock): Boolean =
    block.kind == "tool_use" && block.toolStatus == ToolBlockStatus.DEDUPLICATED

/**
 * 一条消息里真正要按顺序渲染的块：跳过同回合去重丢掉的重复 tool_use。
 * 其余块（text / thinking / info / 工具）原样、原顺序返回。
 */
internal fun visibleMessageBlocks(blocks: List<AssistantBlock>): List<AssistantBlock> =
    blocks.filterNot { isDedupBookkeepingBlock(it) }

/**
 * 只保留可显示的 tool_use pill：排除 DEDUPLICATED，排除非 tool_use 块。
 */
internal fun visibleToolPillBlocks(blocks: List<AssistantBlock>): List<AssistantBlock> =
    blocks.filter { it.kind == "tool_use" && !isDedupBookkeepingBlock(it) }
