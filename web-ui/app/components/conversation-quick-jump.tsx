import * as React from "react";
import { useTranslation } from "react-i18next";

import { getComposerHeight } from "~/lib/composer-metrics";
import { useSettingsStore } from "~/stores";
import { useStickToBottomContext } from "use-stick-to-bottom";

export function getConversationMessageAnchorId(messageId: string): string {
  return `message-anchor-${messageId}`;
}

export interface ConversationQuickJumpItem {
  id: string;
  role: string;
  preview?: string;
}

interface ConversationQuickJumpProps {
  items: ConversationQuickJumpItem[];
}

function getRoleLabel(
  role: string,
  t: (key: string, options?: Record<string, unknown>) => string,
): string {
  const normalizedRole = role.toUpperCase();
  if (normalizedRole === "USER") return t("quick_jump.role_user");
  if (normalizedRole === "ASSISTANT") return t("quick_jump.role_assistant");
  return t("quick_jump.role_message");
}

/** 滚动停手后多久把定位条淡出 */
const RAIL_HIDE_DELAY_MS = 1600;

/** 底边线再往上收一点：锚点要露出这么多像素才算「冒头」 */
const BOTTOM_LINE_INSET_PX = 24;

/**
 * 锚点偏移缓存。offsets 存的是「锚点顶部相对滚动内容原点」的距离，
 * 与 scrollTop 无关，所以只在锚点集合 / 容器尺寸变化时需要重建。
 * 换算：内容坐标 = 锚点 getBoundingClientRect().top - (滚动容器 rect.top - scrollTop)，
 * 因此滚动时只需读 scrollTop + clientHeight，就能在同一坐标系里做比较。
 */
interface AnchorOffsetCache {
  /** 测量时锚点 id 序列的签名：切换分支后 id 全变，签名不同即缓存作废 */
  key: string;
  offsets: number[];
  /** 所有锚点都量到了；有没挂载的就得退回逐个 DOM 查询 */
  complete: boolean;
}

function toAnchorKey(items: ConversationQuickJumpItem[]): string {
  return items.map((item) => item.id).join("|");
}

/** 一次性量出所有锚点相对滚动内容的偏移（未挂载记 NaN），只在重建时调用 */
function measureAnchorOffsets(
  scrollElement: HTMLElement,
  items: ConversationQuickJumpItem[],
): AnchorOffsetCache {
  const offsets: number[] = [];
  const originTop = scrollElement.getBoundingClientRect().top - scrollElement.scrollTop;
  let complete = true;

  for (const item of items) {
    const anchor = document.getElementById(getConversationMessageAnchorId(item.id));
    if (!anchor) {
      complete = false;
      offsets.push(Number.NaN);
      continue;
    }
    offsets.push(anchor.getBoundingClientRect().top - originTop);
  }

  return { key: toAnchorKey(items), offsets, complete };
}

/**
 * 保底路径：缓存缺失（锚点还没挂载 / 首帧）时逐个查。
 * 锚点可能还没挂上（懒加载 / 分支切换中），此时单调性不成立，不能二分。
 */
function resolveByLinearScan(
  items: ConversationQuickJumpItem[],
  scrollElement: HTMLElement,
): string | null {
  const scrollRect = scrollElement.getBoundingClientRect();
  const bottomLine = scrollRect.bottom - getComposerHeight() - BOTTOM_LINE_INSET_PX;
  let activeId = items[0]?.id ?? null;

  for (const item of items) {
    const element = document.getElementById(getConversationMessageAnchorId(item.id));
    if (!element) continue;
    if (element.getBoundingClientRect().top > bottomLine) break;
    activeId = item.id;
  }

  return activeId;
}

/** 共享气泡的位置：被 hover 的刻度序号 + 气泡相对外框的定位（px） */
interface JumpBubble {
  index: number;
  top: number;
  left: number;
}

export function ConversationQuickJump({ items }: ConversationQuickJumpProps) {
  const { t } = useTranslation();
  const { scrollRef, stopScroll } = useStickToBottomContext();
  const showMessageJumper = useSettingsStore(
    (state) => state.settings?.displaySetting?.showMessageJumper ?? true,
  );
  const [activeMessageId, setActiveMessageId] = React.useState<string | null>(null);
  const [railVisible, setRailVisible] = React.useState(false);
  const [bubble, setBubble] = React.useState<JumpBubble | null>(null);
  // 三轮以内不值得给定位条：条目太少，挑不出位置感，反而挡住内容
  const canQuickJump = showMessageJumper && items.length > 3 && items.length <= 128;

  // 流式输出时 items / 解析函数每次 render 都会换新引用，
  // 通过 ref 交给 effect，监听才不会被每个 token 拆掉重挂
  const itemsRef = React.useRef(items);
  itemsRef.current = items;
  // 锚点 id 序列的签名：只有轮次集合真的变了（新增一轮 / 切换分支）才需要重建缓存，
  // 上游已经把 items 的引用在流式期间固定住，这里再算一次 join 的代价可忽略
  const anchorKey = React.useMemo(() => toAnchorKey(items), [items]);
  const anchorKeyRef = React.useRef(anchorKey);
  anchorKeyRef.current = anchorKey;
  const offsetCacheRef = React.useRef<AnchorOffsetCache | null>(null);
  const wrapperRef = React.useRef<HTMLDivElement>(null);
  const railRef = React.useRef<HTMLDivElement>(null);

  const resolveActiveMessageId = React.useCallback((): string | null => {
    const currentItems = itemsRef.current;
    if (currentItems.length === 0) return null;

    const scrollElement = scrollRef.current;
    if (!scrollElement) {
      return currentItems[currentItems.length - 1]?.id ?? null;
    }

    // 每帧只读 scrollTop / clientHeight（一次布局），之后的比较全在缓存数组上做
    const composerHeight = getComposerHeight();
    const bottomLine =
      scrollElement.scrollTop + scrollElement.clientHeight - composerHeight - BOTTOM_LINE_INSET_PX;

    const cache = offsetCacheRef.current;
    // 缓存和当前锚点集合对不上（还没测 / 刚换了分支）时退回逐个 DOM 查询
    if (!cache || !cache.complete || cache.key !== anchorKeyRef.current) {
      return resolveByLinearScan(currentItems, scrollElement);
    }

    // 以「视口底边」为准：高亮的是刚刚从底部冒出头来的那一轮。
    // 读屏幕时视线落在下方，跟手感比按顶部切更自然。
    // 输入区浮在列表底部，用输入区高度把它让出来，
    // 否则最后几轮永远落在输入区后面、判成「没冒头」。
    // 锚点按 items 顺序排列，「顶部是否已经越过了底边线」也是单调的，
    // 二分找最后一个仍在底边线之上（即已经露头）的项。
    let low = 0;
    let high = cache.offsets.length - 1;
    let activeIndex = -1;

    while (low <= high) {
      const mid = (low + high) >> 1;

      if (cache.offsets[mid] <= bottomLine) {
        activeIndex = mid;
        low = mid + 1;
      } else {
        high = mid - 1;
      }
    }

    // 一条都没露头（例如刚打开、还没滚动）时高亮第一条
    return (currentItems[activeIndex] ?? currentItems[0])?.id ?? null;
  }, [scrollRef]);

  const resolveRef = React.useRef(resolveActiveMessageId);
  resolveRef.current = resolveActiveMessageId;
  // 给「条目数量变化」那条 effect 用的重建入口
  const rebuildRef = React.useRef<() => void>(() => {});

  React.useEffect(() => {
    if (!canQuickJump) {
      setActiveMessageId(null);
      setRailVisible(false);
      setBubble(null);
      return;
    }

    const scrollElement = scrollRef.current;
    offsetCacheRef.current = null;
    if (!scrollElement) {
      setActiveMessageId(resolveRef.current());
      return;
    }

    let frameId: number | null = null;
    let rebuildFrameId: number | null = null;
    let hideTimer: number | null = null;
    let lastWidth = scrollElement.clientWidth;
    let lastHeight = scrollElement.clientHeight;

    const updateActive = () => {
      frameId = null;
      const nextActiveId = resolveRef.current();
      setActiveMessageId((prev) => (prev === nextActiveId ? prev : nextActiveId));
    };
    const scheduleUpdate = () => {
      if (frameId !== null) return;
      frameId = window.requestAnimationFrame(updateActive);
    };

    // 重建要读所有锚点的 rect，包一层 rAF 合并掉连续触发，避免一帧内反复测量
    const scheduleRebuild = () => {
      if (rebuildFrameId !== null) return;
      rebuildFrameId = window.requestAnimationFrame(() => {
        rebuildFrameId = null;
        offsetCacheRef.current = measureAnchorOffsets(scrollElement, itemsRef.current);
        scheduleUpdate();
      });
    };
    rebuildRef.current = scheduleRebuild;

    // 一次滚动只挂一个监听：高亮走 rAF，显隐走定时器，都在同一个回调里派发
    const handleScroll = () => {
      scheduleUpdate();
      setRailVisible(true);
      if (hideTimer !== null) window.clearTimeout(hideTimer);
      hideTimer = window.setTimeout(() => {
        setRailVisible(false);
        // 滚停后再校一次锚点位置：容器尺寸没变但内容被你手动改高（展开代码块、
        // 图片加载完成）时，缓存会偏，滚停后重量一次代价很低
        scheduleRebuild();
      }, RAIL_HIDE_DELAY_MS);
    };

    // 容器尺寸变化（侧边栏开合、输入区变高、面板拖动）才需要重量锚点位置；
    // 内容高度变化不影响已有锚点相对内容原点的偏移，滚动由 scroll 监听处理
    const resizeObserver = new ResizeObserver(() => {
      const width = scrollElement.clientWidth;
      const height = scrollElement.clientHeight;
      const sizeChanged = Math.abs(width - lastWidth) >= 1 || Math.abs(height - lastHeight) >= 1;
      lastWidth = width;
      lastHeight = height;

      if (sizeChanged) {
        scheduleRebuild();
      } else {
        scheduleUpdate();
      }
    });

    scheduleRebuild();
    scheduleUpdate();
    resizeObserver.observe(scrollElement);
    scrollElement.addEventListener("scroll", handleScroll, { passive: true });

    return () => {
      scrollElement.removeEventListener("scroll", handleScroll);
      resizeObserver.disconnect();
      rebuildRef.current = () => {};
      if (frameId !== null) window.cancelAnimationFrame(frameId);
      if (rebuildFrameId !== null) window.cancelAnimationFrame(rebuildFrameId);
      if (hideTimer !== null) window.clearTimeout(hideTimer);
    };
  }, [canQuickJump, scrollRef]);

  // 锚点集合变化（新的一轮进来 / 切换分支）才重建缓存。
  // 依赖签名而不是 items 引用：流式 token 更新既不会重建监听，也不会重建缓存。
  React.useEffect(() => {
    rebuildRef.current();
    // 刻度换了，之前 hover 的气泡位置和序号都失效了，直接收掉
    setBubble(null);
  }, [anchorKey]);

  const handleQuickJump = React.useCallback(
    (messageId: string) => {
      // 先停掉「贴底跟随」，否则 smooth 滚动途中会被库的贴底动画拽回底部
      stopScroll();

      const anchor = document.getElementById(getConversationMessageAnchorId(messageId));
      if (!anchor) return;

      setActiveMessageId(messageId);
      anchor.scrollIntoView({ behavior: "smooth", block: "start" });
    },
    [stopScroll],
  );

  // 气泡的位置按被 hover 刻度的实际矩形算：rail 自带 translateY(-50%)、right 还是 clamp 出来的，
  // 直接读 rect 比自己拼算术稳妥（hover 是低频事件，读一次 rect 没有性能问题）
  const handleBubbleShow = React.useCallback((index: number, element: HTMLElement) => {
    const wrapper = wrapperRef.current;
    const rail = railRef.current;
    if (!wrapper || !rail) return;

    const wrapperRect = wrapper.getBoundingClientRect();
    const railRect = rail.getBoundingClientRect();
    const itemRect = element.getBoundingClientRect();
    setBubble({
      index,
      top: itemRect.top - wrapperRect.top + itemRect.height / 2,
      // 气泡右边缘贴到 rail 左边缘再留 8px，靠 CSS 的 translateX(-100%) 往左展开
      left: railRect.left - wrapperRect.left - 8,
    });
  }, []);

  const handleBubbleHide = React.useCallback(() => {
    setBubble(null);
  }, []);

  if (!canQuickJump) {
    return null;
  }

  const bubbleItem = bubble ? items[bubble.index] : undefined;

  return (
    <div
      ref={wrapperRef}
      className="ds-quick-jump pointer-events-none absolute inset-y-0 right-0 z-20 hidden lg:block"
    >
      <div
        ref={railRef}
        className="ds-quick-jump-rail pointer-events-auto absolute top-1/2"
        data-visible={railVisible}
        onMouseEnter={() => setRailVisible(true)}
      >
        {items.map((item, index) => {
          const isActive = activeMessageId === item.id;
          const roleLabel = getRoleLabel(item.role, t);

          return (
            <button
              key={`quick-jump-${item.id}`}
              type="button"
              className="ds-quick-jump-item"
              data-active={isActive}
              aria-label={t("quick_jump.jump_to_message", {
                index: index + 1,
                role: roleLabel,
              })}
              onClick={() => {
                handleQuickJump(item.id);
              }}
              onMouseEnter={(event) => handleBubbleShow(index, event.currentTarget)}
              onMouseLeave={handleBubbleHide}
              onFocus={(event) => handleBubbleShow(index, event.currentTarget)}
              onBlur={handleBubbleHide}
            >
              <span className="ds-quick-jump-mark" />
            </button>
          );
        })}
      </div>
      {/* 共享气泡：整条 rail 只有一个，替代原先每刻度一个 Radix Tooltip */}
      {bubble && bubbleItem ? (
        <div
          aria-hidden="true"
          className="ds-quick-jump-bubble"
          style={{ top: bubble.top, left: bubble.left }}
        >
          <div className="text-[11px] text-muted-foreground">
            {bubble.index + 1}/{items.length} · {getRoleLabel(bubbleItem.role, t)}
          </div>
          <div>{bubbleItem.preview?.trim() || t("quick_jump.no_preview")}</div>
        </div>
      ) : null}
    </div>
  );
}
