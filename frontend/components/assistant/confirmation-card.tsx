"use client";

import { Check, ListChecks, ShieldAlert, Trash2, X } from "lucide-react";
import { Button } from "@/components/ui/button";
import type { ConfirmationState } from "@/hooks/use-assistant";
import { cn } from "@/lib/utils";
import type { PendingConfirmation } from "@/types/ai";

interface ConfirmationCardProps {
  confirmation: PendingConfirmation;
  state: ConfirmationState;
  disabled?: boolean;
  onApprove: () => void;
  onReject: () => void;
}

const STATE_LABELS: Record<Exclude<ConfirmationState, "pending">, string> = {
  approved: "Approved",
  rejected: "Kept",
  expired: "No longer valid",
  failed: "Not applied: nothing was changed",
};

/**
 * Changes the assistant prepared but did not make (Phase 3.5): a delete, or more task changes in one message than it
 * may make on its own. The backend stored exactly these changes; Approve sends the opaque id back and the backend
 * applies them once, all or nothing. Nothing happens until the user clicks here.
 */
export function ConfirmationCard({ confirmation, state, disabled, onApprove, onReject }: ConfirmationCardProps) {
  const pending = state === "pending";
  const isDelete = confirmation.operation === "DELETE_TASK";
  const changes = confirmation.changes ?? [];
  return (
    <div
      role="group"
      aria-label="Confirmation required"
      data-testid="confirmation-card"
      className={cn(
        "w-full rounded-xl border p-3 text-sm shadow-sm",
        pending ? (isDelete ? "border-destructive/40 bg-destructive/5" : "border-amber-300/60 bg-amber-50/60 dark:bg-amber-950/20")
          : "border-border/70 bg-muted/40",
      )}
    >
      <div className="flex items-start gap-2">
        {isDelete ? (
          <ShieldAlert className="mt-0.5 size-4 shrink-0 text-destructive" aria-hidden="true" />
        ) : (
          <ListChecks className="mt-0.5 size-4 shrink-0 text-amber-700 dark:text-amber-300" aria-hidden="true" />
        )}
        <div className="min-w-0 flex-1">
          <p className="font-medium">{isDelete ? "Delete this task?" : `Apply ${confirmation.summary ?? "these changes"}?`}</p>
          {isDelete ? (
            <p className="mt-0.5 truncate text-muted-foreground">“{confirmation.taskTitle}”</p>
          ) : (
            <ul className="mt-1 list-disc space-y-0.5 pl-4 text-muted-foreground">
              {changes.map((change) => (
                <li key={change}>{change}</li>
              ))}
            </ul>
          )}
          {pending ? (
            <p className="mt-1 text-xs text-muted-foreground">
              {isDelete
                ? "This cannot be undone. Nothing is deleted until you approve it here."
                : "Nothing is changed until you approve it here. All changes are applied together, or none."}
            </p>
          ) : (
            <p className="mt-1 text-xs font-medium text-muted-foreground">{STATE_LABELS[state]}</p>
          )}
        </div>
      </div>
      {pending ? (
        <div className="mt-3 flex gap-2">
          <Button size="sm" variant={isDelete ? "destructive" : "default"} onClick={onApprove} disabled={disabled}>
            {isDelete ? <Trash2 data-icon="inline-start" /> : <Check data-icon="inline-start" />}
            {isDelete ? "Approve deletion" : "Approve changes"}
          </Button>
          <Button size="sm" variant="outline" onClick={onReject} disabled={disabled}>
            <X data-icon="inline-start" />
            {isDelete ? "Keep task" : "Reject"}
          </Button>
        </div>
      ) : state === "approved" ? (
        <p className="mt-2 inline-flex items-center gap-1 text-xs text-emerald-700 dark:text-emerald-300">
          <Check className="size-3.5" aria-hidden="true" /> {isDelete ? "Deleted" : "Applied"}
        </p>
      ) : null}
    </div>
  );
}
