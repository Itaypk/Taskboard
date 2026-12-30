export type Priority = 'low' | 'medium' | 'high';
export type Status = 'todo' | 'done' | 'archived';

export const TAG_PALETTE = [
  { id: 'sage',   bg: '#E8F5EE', text: '#1A7A4A', border: '#BEE8D0' },
  { id: 'sky',    bg: '#EBF3FF', text: '#1D5FA8', border: '#BCD9FF' },
  { id: 'coral',  bg: '#FFF0EB', text: '#C83218', border: '#FFCAB6' },
  { id: 'amber',  bg: '#FFF8E0', text: '#A86000', border: '#FFE29A' },
  { id: 'violet', bg: '#F4EFFF', text: '#6230CC', border: '#D8C5FF' },
  { id: 'lemon',  bg: '#FDFCE0', text: '#777000', border: '#F0E888' },
  { id: 'teal',   bg: '#E4F9F8', text: '#0A7070', border: '#A6E4E2' },
  { id: 'rose',   bg: '#FFF0F5', text: '#B81850', border: '#FFBAD4' },
] as const;

export type TagColorId = typeof TAG_PALETTE[number]['id'];

export interface Tag {
  id: string;
  label: string;
  colorId: TagColorId;
  /** How many of the board's tasks carry this tag. Present on board tag lists (fetchTags),
   *  absent on tags embedded in a task. Drives popularity ordering and the manager's usage hint. */
  usageCount?: number;
}

export const PAPER_SWATCHES = [
  { id: 'sunshine', paper: '#F7E27A', edge: '#E5CE5E', ink: '#3A2F0B' },
  { id: 'blossom',  paper: '#F6B6B6', edge: '#E49898', ink: '#4A1E1E' },
  { id: 'mint',     paper: '#A8E0C2', edge: '#86C7A6', ink: '#143A27' },
  { id: 'sky',      paper: '#C6D8F2', edge: '#A4BDE0', ink: '#1B2E4D' },
  { id: 'lilac',    paper: '#E8D4F0', edge: '#CDB5DC', ink: '#3D1E47' },
  { id: 'peach',    paper: '#F5CFA4', edge: '#DFB285', ink: '#4A2A0E' },
  { id: 'cream',    paper: '#F2EAD3', edge: '#D9CFB3', ink: '#2E2814' },
  { id: 'sage',     paper: '#CFDCC3', edge: '#B0C2A0', ink: '#233118' },
  { id: 'rose',     paper: '#EFC6D1', edge: '#D7A3B2', ink: '#4A1B2E' },
  { id: 'sand',     paper: '#E8D9B8', edge: '#CEBD94', ink: '#3A2D10' },
] as const;

export type PaperSwatchId = typeof PAPER_SWATCHES[number]['id'];

export interface Category {
  id: string;
  label: string;
  swatchId: PaperSwatchId;
}

/** Interval kinds count from completion; day-of kinds follow the calendar. See docs/RECURRING-TASKS.md. */
export type RecurrenceKind = 'EVERY_N_DAYS' | 'EVERY_N_MONTHS' | 'WEEKLY' | 'MONTHLY' | 'YEARLY';

export interface Recurrence {
  kind: RecurrenceKind;
  every?: number | null;
  /** ISO weekday (1 = Monday) for WEEKLY; day of month for MONTHLY/YEARLY (31 = last day). */
  day?: number | null;
  month?: number | null;
  dueWithinDays?: number | null;
}

export interface Task {
  id: string;
  title: string;
  description?: string;
  url?: string;
  priority?: Priority;
  deadline?: string; // YYYY-MM-DD
  estimatedMinutes?: number;
  status: Status;
  categoryId: string;
  tags: Tag[];
  sortKey: string;
  createdAt: string;
  updatedAt?: string;
  lastScheduledInSessionId?: string | null;
  relevantFrom?: string; // YYYY-MM-DD
  assigneeUserId?: string | null;
  /** True for seeded tutorial tasks: editing is hidden client-side and a "clear tutorial" action is offered. */
  tutorial?: boolean;
  /** When true, the task is excluded from the AI assistant's context (planner, search, suggestions). */
  hiddenFromAssistant?: boolean;
  /**
   * Null = not recurring. Completing a recurring task keeps it `todo` and moves `relevantFrom` to the
   * next occurrence. The PUT is a full replace, so every save must send this back or recurrence stops.
   */
  recurrence?: Recurrence | null;
  /** Read-only: latest completion of a recurring task, or the completion date of a completed copy. */
  lastCompletedOn?: string | null;
  /** Read-only: set on the DONE record of one occurrence, pointing at its recurring task. */
  recurrenceSourceId?: string | null;
  /**
   * Bumped by the server on every change. Sent back on save, so an edit made from a stale copy is
   * refused (409) instead of overwriting someone else's change (#450). See `taskConflict.ts`.
   */
  version?: number;
}

export interface TimeSlot {
  startIso: string;
  endIso: string;
  label?: string;
}

export interface PlanTask extends Task {
  slots: TimeSlot[];
  planNotes?: string;
}

export interface RevisionNote {
  at: string;
  text: string;
}

export type PlanStatus = 'active' | 'completed' | 'abandoned';

export interface CurrentPlan {
  id: string;
  status: PlanStatus;
  startedAt: string;
  endedAt?: string | null;
  /** What the assistant noted about the week when it was planned (capacity, deferrals, constraints). */
  weekNote?: string | null;
  /** Notes appended by revise sessions, oldest first. */
  revisionNotes: RevisionNote[];
  tasks: PlanTask[];
  weekStart: string;
  weekEnd: string;
}

/** A one-off calendar event captured through /add, surfaced in the weekly plan drawer. */
export interface OneOffEvent {
  id: string;
  title: string;
  startsAt: string;
  endsAt: string;
  location?: string | null;
  notes?: string | null;
}

export type TaskFilter = 'todo' | 'plan' | 'recurring' | 'all';

/** How the board renders: the pinboard of full post-its, or the compact stack of tinted strips. */
export type ViewMode = 'board' | 'compact';

export interface LanguageOption {
  code: string;
  label: string;
}

export interface GenderOption {
  code: string;
  label: string;
}

export interface SettingsOptions {
  timeZones: string[];
  languages: LanguageOption[];
  genders: GenderOption[];
}

export type DailyDigestChannel = 'TELEGRAM' | 'EMAIL';

export interface UserSettings {
  displayName: string;
  contextBlock: string;
  timeZone: string;
  preferredLanguage: string;
  /** Read-only here: changed through `updateCalendarDelivery` (Settings › Calendar). */
  calendarDelivery: 'NONE' | 'EMAIL' | 'FEED';
  /** Opt-in for app-driven reminders (Telegram). Only delivered to users with a push channel. */
  appReminders: boolean;
  gender?: string;
  agentDescription?: string;
  planningCron?: string | null;
  weekStartDay?: string | null;
  autoArchiveDays?: number | null;
  /** Opt-out of the app's own AI. When false, all AI-driven features are hidden / disabled. */
  aiEnabled: boolean;
  /** Opt-out of assistants the user connects over MCP; independent of the app's own AI. */
  externalAiEnabled: boolean;
  /** Opt-out for AI-generated reminder copy. Only meaningful (and only shown) when aiEnabled. */
  aiEnhancedReminders: boolean;
  /** At the start of planning, offer help with a task that keeps getting stuck (#232). On by default. */
  taskHelperEnabled: boolean;
  /** Server-controlled subscription tier name; read-only on the client. */
  aiTier: string;
  /** Whether aiTier currently grants access; drives whether the aiEnabled toggle can be turned on. */
  aiTierGrantsAccess: boolean;
  /** Daily digest: today's planned blocks + due tasks outside the plan. On by default. */
  dailyDigestEnabled: boolean;
  /** Include the "due, not in your plan" section. */
  dailyDigestDueTasks: boolean;
  /** Spring cron, at most once a day: "0 <minute> <hour> * * <days>". See components/digestCron.ts. */
  dailyDigestCron: string;
  /** Where the digest goes. Strictly this one: an unreachable choice skips the day, no fallback. */
  dailyDigestChannel: DailyDigestChannel;
  /** The digest's "On your shared boards" section: what other members changed. */
  dailyDigestBoardChanges: boolean;
  /** Whether that section lists plain edits too. */
  dailyDigestBoardEdits: boolean;
  /** Read-only: the "What's new" page has entries this user hasn't seen. Opening the page clears it. */
  whatsNewUnseen: boolean;
  email: string;
  emailVerified: boolean;
  categories: Category[];
}

export interface AiUsage {
  tier: string;
  usedTokens: number;
  /** null for unlimited tiers — no budget cap. */
  limitTokens: number | null;
  /** Length of the rolling usage window, in days. */
  windowDays: number;
  /** Authoritative "does this tier grant AI access at all" bit — check this, not the tier string. */
  grantsAccess: boolean;
}

export interface Stats {
  joinedAt: string | null;
  openTasks: number;
  completedTasks: number;
  planningSessions: number;
  avgTasksCreatedPerWeek: number;
  avgTasksCompletedPerWeek: number;
  avgCompletionSeconds: number | null;
  /** Lifetime totals from the change log (survive deletion), unlike the current-snapshot counts above. */
  totalTasksCreated: number;
  totalTasksCompleted: number;
}
