/** PDA screen for a task: picking and counting have their own guided screens. */
export function taskHref(task: { id: number; taskType: string; refId?: number | null }): string {
  if (task.taskType === "PICK") return `/pda/pick/${task.id}`;
  if (task.taskType === "COUNT") return `/pda/count/${task.id}`;
  return `/pda/tasks/${task.id}`;
}
