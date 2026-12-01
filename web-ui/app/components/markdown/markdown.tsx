import * as React from "react";
import { useTranslation } from "react-i18next";
import { Streamdown, type Components, type ExtraProps, type StreamdownProps } from "streamdown";
import { cjk } from "@streamdown/cjk";
import remarkGfm from "remark-gfm";
import remarkMath from "remark-math";
import rehypeKatex from "rehype-katex";
import rehypeRaw from "rehype-raw";
import { cn } from "~/lib/utils";
import { getCodePreviewLanguage } from "~/components/workbench/code-preview-language";
import { useOptionalWorkbench } from "~/components/workbench/workbench-context";
import { useSettingsStore } from "~/stores";
import { CodeBlock } from "./code-block";
import remarkSoftBreak from "./remark-soft-break";
import { tableComponents } from "./table-block";
import "katex/dist/katex.min.css";
// mhchem 扩展: 支持 \ce{} 等化学公式语法
import "katex/dist/contrib/mhchem.mjs";
import "./markdown.css";
import "streamdown/styles.css";

// Regex patterns for preprocessing
const INLINE_LATEX_REGEX = /\\\((.+?)\\\)/g;
const BLOCK_LATEX_REGEX = /\\\[(.+?)\\\]/gs;
const CODE_BLOCK_REGEX = /```[\s\S]*?```|`[^`\n]*`/g;

// Preprocess markdown content
function preProcess(content: string): string {
  // Find all code block positions
  const codeBlocks: { start: number; end: number }[] = [];
  let match;
  const codeBlockRegex = new RegExp(CODE_BLOCK_REGEX.source, "g");
  while ((match = codeBlockRegex.exec(content)) !== null) {
    codeBlocks.push({ start: match.index, end: match.index + match[0].length });
  }

  // Check if position is inside a code block
  const isInCodeBlock = (position: number): boolean => {
    return codeBlocks.some((range) => position >= range.start && position < range.end);
  };

  // Replace inline formulas \( ... \) to $ ... $, skip code blocks
  let result = content.replace(
    new RegExp(INLINE_LATEX_REGEX.source, "g"),
    (match, group1, offset) => {
      if (isInCodeBlock(offset)) {
        return match;
      }
      return `$${group1}$`;
    },
  );

  // Replace block formulas \[ ... \] to $$ ... $$, skip code blocks
  result = result.replace(new RegExp(BLOCK_LATEX_REGEX.source, "gs"), (match, group1, offset) => {
    if (isInCodeBlock(offset)) {
      return match;
    }
    return `$$${group1}$$`;
  });

  return result;
}

/* ---------- 模块级常量 ----------
   Streamdown 内部是 memo 组件，但它的 remarkPlugins / rehypePlugins / plugins /
   components 等 prop 每次 render 换新引用就会让 memo 失效：流式输出时每个 token
   都要把整条插件链重新跑一遍。所有不依赖 props / hooks 的东西都提到模块级。 */

/** 注意：包含 rehypeKatex 的选项对象，也必须保持引用稳定 */
const KATEX_OPTIONS = { trust: true, strict: false };

const REMARK_PLUGINS: NonNullable<StreamdownProps["remarkPlugins"]> = [
  remarkGfm,
  remarkMath,
  remarkSoftBreak,
];

/** 开启 LaTeX 渲染时交给 KaTeX；关掉时只保留 rehypeRaw，公式按源码显示 */
const REHYPE_PLUGINS_WITH_KATEX: NonNullable<StreamdownProps["rehypePlugins"]> = [
  [rehypeKatex, KATEX_OPTIONS],
  rehypeRaw,
];

const REHYPE_PLUGINS_PLAIN: NonNullable<StreamdownProps["rehypePlugins"]> = [rehypeRaw];

const STREAMDOWN_PLUGINS: NonNullable<StreamdownProps["plugins"]> = { cjk };

const STREAMDOWN_ANIMATED: NonNullable<StreamdownProps["animated"]> = {
  animation: "fadeIn",
  sep: "word",
  duration: 150,
};

// 表格自带的复制下拉 / 下载 / 全屏关掉，统一用 table-block 里那个复制按钮
const STREAMDOWN_CONTROLS: NonNullable<StreamdownProps["controls"]> = {
  code: false,
  mermaid: false,
  table: { copy: false, download: false, fullscreen: false },
};

type MarkdownProps = {
  content: string;
  className?: string;
  onClickCitation?: (id: string) => void;
  allowCodePreview?: boolean;
  isAnimating?: boolean;
};

function getNodeText(node: React.ReactNode): string {
  if (node == null || typeof node === "boolean") return "";
  if (typeof node === "string" || typeof node === "number") return String(node);
  if (Array.isArray(node)) return node.map(getNodeText).join("");
  if (React.isValidElement<{ children?: React.ReactNode }>(node)) {
    return getNodeText(node.props.children);
  }
  return "";
}

/** 代码块外层的 pre 是纯静态的：只透传 children，放模块级就不会有引用变化 */
function MarkdownPre({ children }: React.ComponentProps<"pre"> & ExtraProps) {
  return <>{children}</>;
}

const STATIC_COMPONENTS: Components = {
  ...tableComponents,
  pre: MarkdownPre,
};

interface CodeRendererOptions {
  showLineNumbers: boolean;
  wrapLines: boolean;
  canPreview: boolean;
  onPreviewCode: (language: string, code: string) => void;
}

/**
 * 生成 code 渲染器。配置（行号 / 自动换行 / 能否预览）不变时拿到的组件类型不变，
 * 流式输出期间代码块不会因为父组件重渲染而被替换、重挂载。
 */
function createCodeRenderer({
  showLineNumbers,
  wrapLines,
  canPreview,
  onPreviewCode,
}: CodeRendererOptions) {
  return function MarkdownCode({
    className,
    children,
    ...props
  }: React.ComponentProps<"code"> & ExtraProps) {
    const match = /language-([A-Za-z0-9_-]+)/.exec(className || "");
    const code = String(children).replace(/\n$/, "");
    const isBlock = code.includes("\n");

    if (match || isBlock) {
      const language = match?.[1] || "";
      return (
        <CodeBlock
          language={language}
          code={code}
          showLineNumbers={showLineNumbers}
          wrapLines={wrapLines}
          onPreview={
            canPreview
              ? () => {
                  onPreviewCode(language, code);
                }
              : undefined
          }
        />
      );
    }

    return (
      <code className="inline-code" {...props}>
        {children}
      </code>
    );
  };
}

/** 生成链接渲染器：只依赖引用角标的点击回调 */
function createAnchorRenderer(onClickCitation?: (id: string) => void) {
  return function MarkdownAnchor({
    href,
    children,
    ...props
  }: React.ComponentProps<"a"> & ExtraProps) {
    const childText = getNodeText(children).trim();

    // Citation format: [citation,domain](id)
    if (childText.startsWith("citation,")) {
      const domain = childText.substring("citation,".length);
      const id = (href || "").trim();

      if (id.length === 6) {
        return (
          <span className="citation-badge" onClick={() => onClickCitation?.(id)} title={domain}>
            {domain}
          </span>
        );
      }

      if (href) {
        return (
          <a
            className="citation-badge"
            href={href}
            target="_blank"
            rel="noopener noreferrer"
            title={domain}
            {...props}
          >
            {domain}
          </a>
        );
      }
    }

    return (
      <a href={href} target="_blank" rel="noopener noreferrer" {...props}>
        {children}
      </a>
    );
  };
}

const Markdown = React.memo(function Markdown({
  content,
  className,
  onClickCitation,
  allowCodePreview = true,
  isAnimating = false,
}: MarkdownProps) {
  const { t } = useTranslation("markdown");
  const workbench = useOptionalWorkbench();
  const displaySetting = useSettingsStore((state) => state.settings?.displaySetting);
  // 与 App 端一致：关闭 LaTeX 渲染时仍解析公式语法，但不交给 KaTeX，而是以等宽字体显示源码
  const enableLatex = displaySetting?.enableLatexRendering ?? true;
  const rehypePlugins = enableLatex ? REHYPE_PLUGINS_WITH_KATEX : REHYPE_PLUGINS_PLAIN;
  const processedContent = React.useMemo(() => preProcess(content), [content]);

  // 拆成原始值，避免 displaySetting 对象换新引用就重建渲染器
  const showLineNumbers = displaySetting?.showLineNumbers ?? false;
  const wrapLines = displaySetting?.codeBlockAutoWrap ?? false;
  const canPreview = allowCodePreview && Boolean(workbench);

  const handlePreviewCode = React.useCallback(
    (language: string, code: string) => {
      if (!allowCodePreview || !workbench) return;

      const previewLanguage = getCodePreviewLanguage(language);
      if (!previewLanguage) return;

      workbench.openPanel({
        type: "code-preview",
        title: t("markdown.code_preview_title", {
          language: previewLanguage.toUpperCase(),
        }),
        payload: {
          language: previewLanguage,
          code,
        },
      });
    },
    [allowCodePreview, t, workbench],
  );

  const CodeRenderer = React.useMemo(
    () =>
      createCodeRenderer({
        showLineNumbers,
        wrapLines,
        canPreview,
        onPreviewCode: handlePreviewCode,
      }),
    [canPreview, handlePreviewCode, showLineNumbers, wrapLines],
  );

  const AnchorRenderer = React.useMemo(
    () => createAnchorRenderer(onClickCitation),
    [onClickCitation],
  );

  const components = React.useMemo<Components>(
    () => ({
      ...STATIC_COMPONENTS,
      code: CodeRenderer,
      a: AnchorRenderer,
    }),
    [AnchorRenderer, CodeRenderer],
  );

  return (
    <div className={cn("markdown", className)}>
      <Streamdown
        remarkPlugins={REMARK_PLUGINS}
        rehypePlugins={rehypePlugins}
        plugins={STREAMDOWN_PLUGINS}
        animated={STREAMDOWN_ANIMATED}
        isAnimating={isAnimating}
        controls={STREAMDOWN_CONTROLS}
        components={components}
      >
        {processedContent}
      </Streamdown>
    </div>
  );
});

export default Markdown;
