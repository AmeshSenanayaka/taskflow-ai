import type { Metadata } from "next";
import { ActivityLog } from "@/components/activity/activity-log";
import { PageHeader } from "@/components/layout/page-header";

export const metadata: Metadata = { title: "AI Activity" };

export default function ActivityPage() {
  return (
    <>
      <PageHeader
        title="AI Activity"
        description="Everything the assistant did for you: agents, tools, guardrails, budgets and approvals. Kept for 90 days."
      />
      <ActivityLog />
    </>
  );
}
