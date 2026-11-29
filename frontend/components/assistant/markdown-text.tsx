import { Fragment, type ReactNode } from "react";

/**
 * Renders the small Markdown subset the agents write: headings, bold, italic, inline code, bullet and numbered
 * lists (one level of nesting), horizontal rules and paragraphs.
 *
 * Built as React elements, never as HTML: model output can contain text from task titles and descriptions, which
 * are user data, so nothing in it is ever interpreted as markup or turned into a link.
 */

interface ListItem {
  text: string[];
  children: ListBlock | null;
}

interface ListBlock {
  ordered: boolean;
  start: number;
  items: ListItem[];
}

type Block =
  | { kind: "heading"; level: number; text: string }
  | { kind: "paragraph"; lines: string[] }
  | { kind: "list"; list: ListBlock }
  | { kind: "rule" };

const HEADING = /^(#{1,6})\s+(.*)$/;
const BULLET = /^(\s*)[-*•]\s+(.*)$/;
const NUMBERED = /^(\s*)(\d+)[.)]\s+(.*)$/;
const RULE = /^\s*(?:-{3,}|\*{3,}|_{3,})\s*$/;

function listItem(line: string): { indent: number; ordered: boolean; number: number; text: string } | null {
  const numbered = NUMBERED.exec(line);
  if (numbered) {
    return { indent: numbered[1].length, ordered: true, number: Number(numbered[2]), text: numbered[3] };
  }
  const bullet = BULLET.exec(line);
  if (bullet && !RULE.test(line)) {
    return { indent: bullet[1].length, ordered: false, number: 1, text: bullet[2] };
  }
  return null;
}

export function parseMarkdown(source: string): Block[] {
  const blocks: Block[] = [];
  let paragraph: string[] | null = null;
  let list: ListBlock | null = null;
  let blankSinceList = false;

  const closeParagraph = () => {
    if (paragraph) blocks.push({ kind: "paragraph", lines: paragraph });
    paragraph = null;
  };
  const closeList = () => {
    if (list) blocks.push({ kind: "list", list });
    list = null;
    blankSinceList = false;
  };

  for (const raw of source.replace(/\r\n?/g, "\n").split("\n")) {
    const line = raw.replace(/\s+$/, "");
    if (line.trim() === "") {
      closeParagraph();
      if (list) blankSinceList = true;
      continue;
    }

    const item = listItem(line);
    if (item) {
      closeParagraph();
      const current: ListBlock | null = list;
      const lastItem = current?.items.at(-1);
      if (current && lastItem && item.indent >= 2) {
        // A nested item belongs to the last top-level item.
        if (!lastItem.children || lastItem.children.ordered !== item.ordered) {
          lastItem.children = { ordered: item.ordered, start: item.number, items: [] };
        }
        lastItem.children.items.push({ text: [item.text], children: null });
      } else if (current && current.ordered === item.ordered) {
        current.items.push({ text: [item.text], children: null });
      } else {
        closeList();
        list = { ordered: item.ordered, start: item.number, items: [{ text: [item.text], children: null }] };
      }
      blankSinceList = false;
      continue;
    }

    // An indented line right under a list item continues it ("   - **Priority:** HIGH" is handled above).
    const open: ListBlock | null = list;
    if (open && !blankSinceList && /^\s{2,}/.test(line)) {
      const lastItem = open.items.at(-1)!;
      const target = lastItem.children?.items.at(-1) ?? lastItem;
      target.text.push(line.trim());
      continue;
    }

    closeList();
    const heading = HEADING.exec(line);
    if (heading) {
      closeParagraph();
      blocks.push({ kind: "heading", level: heading[1].length, text: heading[2] });
    } else if (RULE.test(line)) {
      closeParagraph();
      blocks.push({ kind: "rule" });
    } else {
      paragraph = paragraph ?? [];
      paragraph.push(line.trim());
    }
  }
  closeParagraph();
  closeList();
  return blocks;
}

const INLINE = /(\*\*[^*\n]+\*\*|__[^_\n]+__|`[^`\n]+`|\*[^*\s][^*\n]*\*)/g;

export function renderInline(text: string): ReactNode[] {
  return text.split(INLINE).map((part, index) => {
    if (part.length > 4 && ((part.startsWith("**") && part.endsWith("**")) || (part.startsWith("__") && part.endsWith("__")))) {
      return <strong key={index} className="font-semibold">{part.slice(2, -2)}</strong>;
    }
    if (part.length > 2 && part.startsWith("`") && part.endsWith("`")) {
      return (
        <code key={index} className="rounded bg-muted px-1 py-0.5 font-mono text-[0.85em]">
          {part.slice(1, -1)}
        </code>
      );
    }
    if (part.length > 2 && part.startsWith("*") && part.endsWith("*")) {
      return <em key={index}>{part.slice(1, -1)}</em>;
    }
    return <Fragment key={index}>{part}</Fragment>;
  });
}

function lines(text: string[]): ReactNode {
  return text.map((line, index) => (
    <Fragment key={index}>
      {index > 0 ? <br /> : null}
      {renderInline(line)}
    </Fragment>
  ));
}

function renderList(list: ListBlock, nested: boolean): ReactNode {
  const className = `${list.ordered ? "list-decimal" : "list-disc"} space-y-1 pl-5 ${nested ? "mt-1" : ""}`;
  const items = list.items.map((item, index) => (
    <li key={index} className="pl-0.5">
      {lines(item.text)}
      {item.children ? renderList(item.children, true) : null}
    </li>
  ));
  return list.ordered ? (
    <ol className={className} start={list.start}>
      {items}
    </ol>
  ) : (
    <ul className={className}>{items}</ul>
  );
}

export function MarkdownText({ text }: { text: string }) {
  const blocks = parseMarkdown(text);
  return (
    <div className="space-y-2" data-testid="markdown-text">
      {blocks.map((block, index) => {
        switch (block.kind) {
          case "heading":
            // Inside a chat bubble the page already has its own headings: # is level 3, ## level 4, and so on.
            return (
              <p
                key={index}
                role="heading"
                aria-level={Math.min(6, block.level + 2)}
                className={block.level <= 2 ? "pt-1 text-base font-semibold" : "pt-1 font-semibold"}
              >
                {renderInline(block.text)}
              </p>
            );
          case "list":
            return <Fragment key={index}>{renderList(block.list, false)}</Fragment>;
          case "rule":
            return <hr key={index} className="border-border" />;
          default:
            return <p key={index}>{lines(block.lines)}</p>;
        }
      })}
    </div>
  );
}
