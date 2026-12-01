package me.rerere.ai.provider.stream

import java.io.IOException

/**
 * SSE 连接正常关闭，但协议层从头到尾没给出结束信号（`[DONE]`、`finish_reason`、
 * `response.completed` 之类）时，判定这次流被中途截断。
 *
 * 典型场景是服务端或中间的网络设备把长连接掐了：socket 干净关闭，读循环正常退出，
 * 于是 `onClosed` 被调用。此时如果直接当成结束，用户看到的就是「回复说一半就没了」，
 * 既不报错也不重试。抛 [IOException] 可以并入既有的自动重试 / 错误提示流程。
 *
 * 目前没有任何 provider 实现会在「正常结束」时缺少这些标记，所以这里不设兼容开关；
 * 若将来遇到确实不发结束标记的服务，应该在那一路的实现里显式放行，而不是关掉整体校验。
 */
internal fun truncatedStream(provider: String): IOException =
    IOException("$provider 的流在收到结束标记前就关闭了，回复可能不完整")
