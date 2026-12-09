import type { Issue } from './types';

export interface BacklogSectionModel {
  /** `null` is the backlog itself. */
  sprintId: number | null;
  issues: Issue[];
}

/** Sprint sections and the backlog, with moves that can be undone when the site refuses them. */
export class BacklogModel {
  readonly sections: BacklogSectionModel[];

  constructor(sections: readonly BacklogSectionModel[]) {
    this.sections = sections.map((s) => ({ sprintId: s.sprintId, issues: [...s.issues] }));
  }

  sectionOf(key: string): number {
    return this.sections.findIndex((s) => s.issues.some((i) => i.key === key));
  }

  /** Replaces the copy of an issue that is already in a section, keeping its place. */
  replace(issue: Issue): boolean {
    for (const section of this.sections) {
      const index = section.issues.findIndex((i) => i.key === issue.key);
      if (index >= 0) {
        section.issues[index] = issue;
        return true;
      }
    }
    return false;
  }

  /** Moves an issue to the end of the section for a sprint and returns the sprint it left, or `undefined` when nothing moved. */
  move(key: string, sprintId: number | null): { from: number | null } | undefined {
    const from = this.sectionOf(key);
    const to = this.sections.findIndex((s) => s.sprintId === sprintId);
    const source = this.sections[from];
    const target = this.sections[to];
    if (!source || !target || from === to) return undefined;
    const index = source.issues.findIndex((i) => i.key === key);
    const [issue] = source.issues.splice(index, 1);
    if (issue) target.issues.push(issue);
    return { from: source.sprintId };
  }
}
