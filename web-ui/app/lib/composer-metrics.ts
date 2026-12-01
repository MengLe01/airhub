/**
 * 桌面端输入区（composer）的实测高度，单位 px。
 *
 * 输入区是浮在消息列表之上的绝对定位层，消息列表要按它的高度补底部留白，
 * 消息定位条也要用它算出「视口底边」。这个值本来是通过 CSS 变量
 * `--composer-height` 写在容器上的，但读 CSS 变量只能走 `getComputedStyle`，
 * 滚动时每帧读一次会强制样式/布局计算。
 *
 * 所以写入方（conversations.tsx 的 ResizeObserver）除了写变量，再同步写一份到这里，
 * 读取方（消息定位条）直接取数字即可，不碰 DOM。
 *
 * SSR（react-router 的 server build）下没有 ResizeObserver，默认值 0。
 */

let composerHeight = 0;

/** 写入输入区高度，非法值（NaN / 负数）按 0 处理 */
export function setComposerHeight(height: number): void {
  composerHeight = Number.isFinite(height) && height > 0 ? height : 0;
}

/** 读取输入区高度，还没测量过（或 SSR）时返回 0 */
export function getComposerHeight(): number {
  return composerHeight;
}
