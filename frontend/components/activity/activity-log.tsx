"use client";

import { RefreshCw } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Skeleton } from "@/components/ui/skeleton";
import { useApiQuery } from "@/hooks/use-api-query";
import { getErrorMessage } from "@/lib/api/client";
import { aiApi } from "@/lib/api/ai";
import { cn } from "@/lib/utils";
import type { AuditEvent } from "@/types/ai";

const OUTCOME_STYLES: Record<string, string> = {
  SUCCESS: "bg-emerald-100 text-emerald-800 dark:bg-emerald-950/50 dark:text-emerald-300",
  APPROVED: "bg-emerald-100 text-emerald-800 dark:bg-emerald-950/50 dark:text-emerald-300",
  PENDING: "bg-amber-100 text-amber-800 dark:bg-amber-950/50 dark:text-amber-300",
  ACTED: "bg-amber-100 text-amber-800 dark:bg-amber-950/50 dark:text-amber-300",
  STOPPED: "bg-amber-100 text-amber-800 dark:bg-amber-950/50 dark:text-amber-300",
  REFUSED: "bg-amber-100 text-amber-800 dark:bg-amber-950/50 dark:text-amber-300",
  FALLBACK: "bg-amber-100 text-amber-800 dark:bg-amber-950/50 dark:text-amber-300",
};

const FAILURE = "bg-red-100 text-red-800 dark:bg-red-950/50 dark:text-red-300";
const NEUTRAL = "bg-muted text-muted-foreground";

function outcomeStyle(outcome: string): string {
  if (["FAILED", "REJECTED", "EXPIRED"].includes(outcome)) return outcome === "FAILED" ? FAILURE : NEUTRAL;
  return OUTCOME_STYLES[outcome] ?? NEUTRAL;
}

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString(undefined, { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit", second: "2-digit" });
}

/** The signed-in user's AI audit trail (Phase 3.5), newest first. */
export function ActivityLog() {
  const { data, error, isLoading, refetch } = useApiQuery<AuditEvent[]>((signal) => aiApi.audit(200, signal), "audit");

  return (
    <section aria-label="AI activity" className="rounded-2xl border border-border/70 bg-card shadow-sm">
      <header className="flex items-center justify-between border-b px-4 py-3">
        <p className="text-sm text-muted-foreground">
          {data ? `${data.length} most recent event${data.length === 1 ? "" : "s"}` : "Loading…"}
        </p>
        <Button variant="outline" size="sm" onClick={refetch} disabled={isLoading}>
          <RefreshCw data-icon="inline-start" />
          Refresh
        </Button>
      </header>
      {error ? (
        <p role="alert" className="px-4 py-6 text-sm text-destructive">
          {getErrorMessage(error)}
        </p>
      ) : isLoading && !data ? (
        <div className="flex flex-col gap-2 p-4">
          {[0, 1, 2].map((row) => (
            <Skeleton key={row} className="h-8 w-full" />
          ))}
        </div>
      ) : data && data.length === 0 ? (
        <p className="px-4 py-6 text-sm text-muted-foreground">No AI activity yet. Ask the assistant something first.</p>
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full text-sm" data-testid="activity-table">
            <thead className="text-left text-xs text-muted-foreground uppercase">
              <tr className="border-b">
                <th scope="col" className="px-4 py-2 font-medium">When</th>
                <th scope="col" className="px-4 py-2 font-medium">Type</th>
                <th scope="col" className="px-4 py-2 font-medium">What</th>
                <th scope="col" className="px-4 py-2 font-medium">Outcome</th>
                <th scope="col" className="px-4 py-2 font-medium">Details</th>
              </tr>
            </thead>
            <tbody>
              {(data ?? []).map((event, index) => (
                <tr key={`${event.createdAt}-${index}`} className="border-b last:border-0 align-top">
                  <td className="px-4 py-2 whitespace-nowrap text-muted-foreground">{formatTime(event.createdAt)}</td>
                  <td className="px-4 py-2 font-mono text-xs">{event.type}</td>
                  <td className="px-4 py-2 font-medium">{event.name}</td>
                  <td className="px-4 py-2">
                    <Badge variant="secondary" className={cn("font-mono text-[11px]", outcomeStyle(event.outcome))}>
                      {event.outcome}
                    </Badge>
                  </td>
                  <td className="max-w-md px-4 py-2 font-mono text-xs break-words text-muted-foreground">
                    {[event.detail, event.durationMs != null ? `${event.durationMs} ms` : null,
                      event.tokens != null ? `${event.tokens} tokens` : null].filter(Boolean).join(" · ")}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
