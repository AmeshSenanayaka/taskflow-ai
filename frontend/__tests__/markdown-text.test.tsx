import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { MarkdownText } from "@/components/assistant/markdown-text";

describe("MarkdownText", () => {
  it("renders headings, bold text and nested lists instead of showing the Markdown signs", () => {
    const { container } = render(
      <MarkdownText
        text={[
          "### Accepted plan",
          "",
          "1. **\"Review Architecture Document\"**",
          "   - **Priority:** HIGH",
          "",
          "2. **\"Review security documentation\"**",
          "",
          "Total: `125` minutes",
        ].join("\n")}
      />,
    );

    expect(screen.getByRole("heading", { name: "Accepted plan" })).toBeInTheDocument();
    expect(container.querySelectorAll("ol > li")).toHaveLength(2);
    expect(container.querySelector("ol li ul li")?.textContent).toBe("Priority: HIGH");
    expect(screen.getByText("\"Review Architecture Document\"").tagName).toBe("STRONG");
    expect(screen.getByText("125").tagName).toBe("CODE");
    expect(container.textContent).not.toContain("###");
    expect(container.textContent).not.toContain("**");
  });

  it("never turns text into HTML or links", () => {
    const { container } = render(
      <MarkdownText text={'Task "<img src=x onerror=alert(1)>" and [click](https://example.com)'} />,
    );

    expect(container.querySelector("img")).toBeNull();
    expect(container.querySelector("a")).toBeNull();
    expect(container.textContent).toContain("<img src=x onerror=alert(1)>");
  });
});
