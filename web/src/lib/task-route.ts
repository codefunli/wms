/** PDA screen for a task: picking, counting and replenishment have their own guided screens. */
export function taskHref(task: { id: number; taskType: string; refId?: number | null }): string {
  if (task.taskType === "PICK") return `/pda/pick/${task.id}`;
  if (task.taskType === "COUNT") return `/pda/count/${task.id}`;
  if (task.taskType === "REPLENISH") return `/pda/replenish/${task.id}`;
  return `/pda/tasks/${task.id}`;
}
