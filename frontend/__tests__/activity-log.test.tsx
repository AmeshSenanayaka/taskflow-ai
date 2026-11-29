import { screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { ActivityLog } from "@/components/activity/activity-log";
import { aiApi } from "@/lib/api/ai";
import { renderWithProviders } from "./test-utils";

vi.mock("@/lib/api/ai", () => ({ aiApi: { audit: vi.fn() } }));

describe("ActivityLog (Phase 3.5)", () => {
  it("lists the audit trail with outcomes and redacted details", async () => {
    vi.mocked(aiApi.audit).mockResolvedValue([
      { createdAt: "2026-11-09T03:31:00Z", type: "APPROVAL", name: "BULK_CHANGE", outcome: "PENDING", detail: "4 task changes",
        durationMs: null, tokens: null, conversationId: "c1", requestId: null },
      { createdAt: "2026-11-09T03:30:00Z", type: "TOOL", name: "createTask", outcome: "SUCCESS",
        detail: 'TaskAgent {"title":"Call the bank","description":"[redacted]"}', durationMs: 12, tokens: null,
        conversationId: "c1", requestId: "r1" },
    ]);

    renderWithProviders(<ActivityLog />);

    expect(await screen.findByTestId("activity-table")).toBeInTheDocument();
    expect(screen.getByText("createTask")).toBeInTheDocument();
    expect(screen.getByText("PENDING")).toBeInTheDocument();
    expect(screen.getByText(/\[redacted\]/)).toBeInTheDocument();
    expect(screen.getByText("2 most recent events")).toBeInTheDocument();
  });
});
