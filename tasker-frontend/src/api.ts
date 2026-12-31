import i18n from './i18n';
import { noteNetworkFailure, noteResponse } from './offline/offline';
import type { ContentPageSlug } from './publicConfig';
import type { Task, Category, Tag, UserSettings, SettingsOptions, CurrentPlan, OneOffEvent, TimeSlot, Stats, AiUsage } from './types';

const BASE = '/api/v1';

export const UNAUTHENTICATED_EVENT = 'auth:unauthenticated';
export const API_ERROR_EVENT = 'api:error';

export interface ApiErrorDetail {
    message: string;
    status: number;
    path: string;
}

/** Per-call client behavior, separate from fetch's `RequestInit`. */
export interface RequestConfig {
    /**
     * When false, suppress the global error toast/event on failure — the caller takes full
     * responsibility for surfacing the error itself (the rejected `ApiError` still propagates).
     * Defaults to true.
     */
    emitErrors?: boolean;
}

/** A single field-level validation failure, from a ProblemDetail's `errors` extension property. */
export interface ApiFieldError {
    field: string;
    message: string;
}

export class ApiError extends Error {
    readonly status: number;
    readonly statusText: string;
    readonly path: string;
    readonly userMessage: string;
    /** Per-field reasons for a 400 validation failure, when the server sent a ProblemDetail with `errors`. */
    readonly fieldErrors?: ApiFieldError[];
    /** Stable machine-readable error code, when the server sent one (e.g. import `code`). */
    readonly code?: string;

    constructor(opts: { status: number; statusText: string; path: string; userMessage: string; fieldErrors?: ApiFieldError[]; code?: string }) {
        super(`HTTP ${opts.status} ${opts.statusText}: ${opts.path}`);
        this.name = 'ApiError';
        this.status = opts.status;
        this.statusText = opts.statusText;
        this.path = opts.path;
        this.userMessage = opts.userMessage;
        this.fieldErrors = opts.fieldErrors;
        this.code = opts.code;
    }
}

function defaultMessageFor(status: number, statusText: string): string {
    if (status === 0)   return i18n.t('api.errors.network');
    if (status === 400) return i18n.t('api.errors.badRequest');
    if (status === 403) return i18n.t('api.errors.forbidden');
    if (status === 404) return i18n.t('api.errors.notFound');
    if (status === 409) return i18n.t('api.errors.conflict');
    if (status === 413) return i18n.t('api.errors.payloadTooLarge');
    if (status === 422) return i18n.t('api.errors.unprocessable');
    if (status === 429) return i18n.t('api.errors.rateLimited');
    if (status >= 500)  return i18n.t('api.errors.serverError');
    if (status >= 400)  return statusText || i18n.t('api.errors.requestFailed');
    return statusText || i18n.t('api.errors.generic');
}

// Spring's ProblemDetail uses `detail`/`title`; our handlers return `{error: "..."}`.
async function extractMessage(res: Response, fallback: string): Promise<string> {
    const ct = res.headers.get('Content-Type') ?? '';
    if (!ct.includes('json')) return fallback;
    try {
        const body = await res.clone().json() as Record<string, unknown>;
        const candidates = ['detail', 'message', 'error', 'title'];
        for (const key of candidates) {
            const v = body[key];
            if (typeof v === 'string' && v.trim().length > 0) return v;
        }
    } catch {
        /* fall through */
    }
    return fallback;
}

// Our endpoints may include a stable machine-readable `code` alongside the human `error` message.
async function extractCode(res: Response): Promise<string | undefined> {
    const ct = res.headers.get('Content-Type') ?? '';
    if (!ct.includes('json')) return undefined;
    try {
        const body = await res.clone().json() as Record<string, unknown>;
        return typeof body.code === 'string' && body.code.length > 0 ? body.code : undefined;
    } catch {
        return undefined;
    }
}

// Usage-limit refusals (409) get a localized line naming the limit instead of the server's English `detail`.
const LIMIT_MESSAGE_KEYS: Record<string, string> = {
    TASK_LIMIT_REACHED: 'api.errors.taskLimit',
    BOARD_LIMIT_REACHED: 'api.errors.boardLimit',
    CATEGORY_LIMIT_REACHED: 'api.errors.categoryLimit',
    TAG_LIMIT_REACHED: 'api.errors.tagLimit',
};

async function limitMessage(res: Response, code: string | undefined): Promise<string | undefined> {
    const key = code ? LIMIT_MESSAGE_KEYS[code] : undefined;
    if (!key) return undefined;
    let limit: unknown;
    try {
        limit = (await res.clone().json() as Record<string, unknown>).limit;
    } catch {
        /* the code alone is enough */
    }
    const formatted = typeof limit === 'number' ? new Intl.NumberFormat(i18n.language).format(limit) : '…';
    return i18n.t(key, { limit: formatted });
}

// RFC 7807 ProblemDetail carries our per-field validation reasons in the `errors` extension property.
async function extractFieldErrors(res: Response): Promise<ApiFieldError[] | undefined> {
    const ct = res.headers.get('Content-Type') ?? '';
    if (!ct.includes('json')) return undefined;
    try {
        const body = await res.clone().json() as { errors?: unknown };
        if (!Array.isArray(body.errors)) return undefined;
        const parsed = body.errors.filter((e): e is ApiFieldError =>
            typeof e === 'object' && e !== null &&
            typeof (e as ApiFieldError).field === 'string' &&
            typeof (e as ApiFieldError).message === 'string',
        );
        return parsed.length > 0 ? parsed : undefined;
    } catch {
        return undefined;
    }
}

function getCookie(name: string): string | undefined {
    const match = document.cookie.split('; ').find(c => c.startsWith(`${name}=`));
    return match ? decodeURIComponent(match.slice(name.length + 1)) : undefined;
}

function emitError(detail: ApiErrorDetail): void {
    window.dispatchEvent(new CustomEvent<ApiErrorDetail>(API_ERROR_EVENT, { detail }));
}

/**
 * Surfaces a client-side message through the same global toast channel API errors use. For flows
 * that want a friendlier, action-specific message than the generic status fallback (pair with
 * `{ emitErrors: false }` on the request so only this message shows).
 */
export function notifyError(message: string): void {
    emitError({ message, status: 0, path: '' });
}

async function rawFetch(path: string, options: RequestInit = {}, emitErrors = true): Promise<Response> {
    const headers = new Headers(options.headers);
    const method = (options.method ?? 'GET').toUpperCase();
    if (method !== 'GET' && method !== 'HEAD') {
        const xsrf = getCookie('XSRF-TOKEN');
        if (xsrf) headers.set('X-XSRF-TOKEN', xsrf);
    }
    try {
        const res = await fetch(path, { ...options, headers, credentials: 'include' });
        noteResponse(res);
        return res;
    } catch {
        // Network failure (offline, DNS, CORS preflight blocked, etc.)
        noteNetworkFailure();
        const message = defaultMessageFor(0, 'Network error');
        if (emitErrors) emitError({ message, status: 0, path });
        throw new ApiError({ status: 0, statusText: 'Network error', path, userMessage: message });
    }
}

async function handle<T>(res: Response, path: string, opts: { jsonOnEmpty?: T; emitErrors?: boolean } = {}): Promise<T> {
    const emitErrors = opts.emitErrors ?? true;
    if (res.status === 401) {
        window.dispatchEvent(new Event(UNAUTHENTICATED_EVENT));
        // Don't toast — the app flips to the login page, which is the user-visible signal.
        throw new ApiError({
            status: 401,
            statusText: res.statusText,
            path,
            userMessage: i18n.t('api.errors.sessionExpired'),
        });
    }
    if (!res.ok) {
        const fallback = defaultMessageFor(res.status, res.statusText);
        const code = await extractCode(res);
        const message = await limitMessage(res, code) ?? await extractMessage(res, fallback);
        const fieldErrors = await extractFieldErrors(res);
        if (emitErrors) emitError({ message, status: res.status, path });
        throw new ApiError({ status: res.status, statusText: res.statusText, path, userMessage: message, fieldErrors, code });
    }
    if (res.status === 204) return (opts.jsonOnEmpty as T) ?? (undefined as T);
    return res.json() as Promise<T>;
}

export async function request<T>(path: string, options: RequestInit = {}, config: RequestConfig = {}): Promise<T> {
    const url = path.startsWith('/') ? path : `${BASE}${path}`;
    const emitErrors = config.emitErrors ?? true;
    const res = await rawFetch(url, options, emitErrors);
    return handle<T>(res, url, { emitErrors });
}

function apiRequest<T>(path: string, options?: RequestInit, config?: RequestConfig): Promise<T> {
    return request<T>(`${BASE}${path}`, options, config);
}

function jsonBody(body: unknown): RequestInit {
    return {
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
    };
}

// --- Static content pages (/terms, /privacy, /about, /faq, /assistants, /whats-new) ---

export interface ContentPageBody {
    /** The page text, rendered by the server from its markdown. */
    html: string;
}

/** Public. The page shows its own error, so no toast. */
export const fetchContentPage = (slug: ContentPageSlug): Promise<ContentPageBody> =>
    request<ContentPageBody>(`/api/public/content/${slug}`, {}, { emitErrors: false });

/** The signed-in user has seen the "What's new" page. Background: a failure only leaves the dot in the menu. */
export const markWhatsNewSeen = (): Promise<void> =>
    apiRequest('/whats-new/seen', { method: 'POST' }, { emitErrors: false });

// --- Boards ---

export interface Board {
    id: string;
    name: string;
    role: 'OWNER' | 'MEMBER';
    createdAt: string;
    /** Members on the board; > 1 means it's shared. */
    memberCount: number;
    /** Cosmetic mascot id (see `mascots.ts`); always a known id. */
    mascot: string;
    /** Where the user's tasks land when they don't name a board (Telegram, email, assistants). */
    isDefault: boolean;
    /** Whether the app's own AI may read the board, for every member. Set by its owners. */
    aiEnabled: boolean;
    /** The same for assistants that members connect over MCP. */
    externalAiEnabled: boolean;
    /** An owner turned AI on, and the user hasn't dismissed the notice yet. */
    aiNotice: boolean;
    /** Tasks the "To do" filter would show. Only `fetchBoards` fills it in. */
    openTaskCount?: number | null;
}

/** The user's boards, default board first, then by membership age. */
export const fetchBoards = (config?: RequestConfig): Promise<Board[]> =>
    apiRequest('/boards', {}, config);

export const createBoard = (name: string): Promise<Board> =>
    apiRequest('/boards', { method: 'POST', ...jsonBody({ name }) });

/** Copies a board's categories, tags, and tasks into a new board owned solely by the caller. */
export const duplicateBoard = (boardId: string, name: string, resetTaskStatus: boolean): Promise<Board> =>
    apiRequest(`/boards/${boardId}/duplicate`, { method: 'POST', ...jsonBody({ name, resetTaskStatus }) });

/** Updates a board (owner only). Fields left out stay as they are. */
export const updateBoard = (
    boardId: string,
    payload: Partial<Pick<Board, 'name' | 'mascot' | 'aiEnabled' | 'externalAiEnabled'>>,
): Promise<Board> =>
    apiRequest(`/boards/${boardId}`, { method: 'PATCH', ...jsonBody(payload) });

/** The user has seen that an owner turned AI on. Background: a failure only shows the notice again. */
export const dismissBoardAiNotice = (boardId: string): Promise<void> =>
    apiRequest(`/boards/${boardId}/ai-notice`, { method: 'DELETE' }, { emitErrors: false });

/** Makes this the current user's default board; other members of a shared board keep their own. */
export const setDefaultBoard = (boardId: string): Promise<void> =>
    apiRequest(`/boards/${boardId}/default`, { method: 'PUT' });

export const deleteBoard = (boardId: string): Promise<void> =>
    apiRequest(`/boards/${boardId}`, { method: 'DELETE' });

// --- Members & invitations ---

export interface BoardMember {
    userId: string;
    role: 'OWNER' | 'MEMBER';
    joinedAt: string;
    displayName: string;
}

export interface PendingInvitation {
    id: string;
    createdAt: string;
    expiresAt: string;
}

export interface InvitationPreview {
    boardName: string;
    inviterName: string;
    expiresAt: string;
    aiEnabled: boolean;
    externalAiEnabled: boolean;
}

export interface AcceptedInvitation {
    boardId: string;
    boardName: string;
}

export const fetchMembers = (boardId: string): Promise<BoardMember[]> =>
    apiRequest(`/boards/${boardId}/members`);

export const setMemberRole = (boardId: string, userId: string, role: 'OWNER' | 'MEMBER'): Promise<void> =>
    apiRequest(`/boards/${boardId}/members/${userId}`, { method: 'PATCH', ...jsonBody({ role }) });

export const removeMember = (boardId: string, userId: string): Promise<void> =>
    apiRequest(`/boards/${boardId}/members/${userId}`, { method: 'DELETE' });

export const leaveBoard = (boardId: string): Promise<void> =>
    apiRequest(`/boards/${boardId}/members/leave`, { method: 'POST' });

export const fetchInvitations = (boardId: string): Promise<PendingInvitation[]> =>
    apiRequest(`/boards/${boardId}/invitations`);

export const inviteToBoard = (boardId: string, email: string): Promise<PendingInvitation> =>
    apiRequest(`/boards/${boardId}/invitations`, { method: 'POST', ...jsonBody({ email }) });

export const revokeInvitation = (boardId: string, invitationId: string): Promise<void> =>
    apiRequest(`/boards/${boardId}/invitations/${invitationId}`, { method: 'DELETE' });

export const fetchInvitationPreview = (token: string): Promise<InvitationPreview> =>
    apiRequest(`/invitations/${token}`);

export const acceptInvitation = (token: string): Promise<AcceptedInvitation> =>
    apiRequest(`/invitations/${token}/accept`, { method: 'POST' });

// --- OAuth consent for MCP clients (/connect) ---

export type OAuthScope = 'read' | 'write' | 'plan';

export interface OAuthConsentDetails {
    /** Self-asserted by the client: always shown with [clientHost]. */
    clientName: string | null;
    /** The host the access goes to; null for [localApp]. */
    clientHost: string | null;
    /** Where the client's own description is published, when that's a different host. */
    documentHost: string | null;
    /** The access goes to an app on this device, so there's no host to vouch for it. */
    localApp: boolean;
    requestedScope: OAuthScope;
    claimed: boolean;
    /** The account's setting for connected assistants; an app can't connect while it's off. */
    aiEnabled: boolean;
}

/** The page shows its own error (an expired or someone else's request is a 404), so no toast. */
export const fetchOAuthConsent = (state: string): Promise<OAuthConsentDetails> =>
    request(`/api/oauth/consent?state=${encodeURIComponent(state)}`, {}, { emitErrors: false });

/**
 * Answers the consent request: [scope] to allow, none to deny. Resolves to where the browser goes
 * next (the app's redirect URI, with a code or `access_denied`). Not a native form post: the
 * hosted CSP's `form-action 'self'` would also block the redirect to the app that follows one, so
 * the server answers this one with JSON and the page navigates itself.
 */
export async function answerOAuthConsent(clientId: string, state: string, scope?: OAuthScope): Promise<string> {
    const body = new URLSearchParams({ client_id: clientId, state });
    if (scope) body.set('scope', scope);
    const res = await fetch('/oauth2/authorize', {
        method: 'POST',
        credentials: 'include',
        headers: { Accept: 'application/json', 'Content-Type': 'application/x-www-form-urlencoded' },
        body,
    });
    if (!res.ok) throw new Error(`Consent answer failed: HTTP ${res.status}`);
    const { redirect } = await res.json() as { redirect: string };
    return redirect;
}

// --- Tasks ---

export type TaskStatusFilter = 'todo' | 'done' | 'all' | 'archived';

export const fetchTasks = (boardId: string, status: TaskStatusFilter = 'todo'): Promise<Task[]> =>
    apiRequest(`/boards/${boardId}/tasks?status=${status}`);

// --- Sync ---

/**
 * One-shot staleness snapshot for an open board tab. Each `*ChangedAt` is the watermark for that
 * entity type (or null if nothing recorded); the caller keeps the last-seen values and refetches only
 * what moved. `appVersion` lets the SPA notice a backend redeploy and prompt a refresh,
 * and `whatsNewCount` (null when the page is hidden) whether that version has news for the user.
 */
export interface SyncSnapshot {
    checkedAt: string;
    tasksChangedAt: string | null;
    tagsChangedAt: string | null;
    categoriesChangedAt: string | null;
    planChangedAt: string | null;
    appVersion: string;
    whatsNewCount: number | null;
}

/** A background poll: its caller swallows failures, so it raises no toast either (a blip, or offline). */
export const fetchSync = (boardId: string): Promise<SyncSnapshot> =>
    apiRequest(`/boards/${boardId}/sync`, {}, { emitErrors: false });

// --- Current plan ---

interface RawPlanTaskResponse {
    task: Task;
    slots: TimeSlot[];
    notes?: string | null;
}
interface RawCurrentPlanResponse extends Omit<CurrentPlan, 'tasks'> {
    tasks: RawPlanTaskResponse[];
}

const mapPlan = (raw: RawCurrentPlanResponse): CurrentPlan => ({
    ...raw,
    tasks: raw.tasks.map(pt => ({
        ...pt.task,
        slots: pt.slots,
        planNotes: pt.notes ?? undefined,
    })),
});

const fetchPlanAt = async (path: string): Promise<CurrentPlan | null> => {
    const res = await rawFetch(path);
    if (res.status === 204) return null;
    return mapPlan(await handle<RawCurrentPlanResponse>(res, path));
};

/** The finalized plan for the week containing today (the board's anchor), or null if unplanned. */
export const fetchCurrentPlan = (): Promise<CurrentPlan | null> =>
    fetchPlanAt(`${BASE}/plans/current`);

/** The finalized plan for a specific week (ISO week-start date), or null if that week was never planned. */
export const fetchPlanForWeek = (weekStart: string): Promise<CurrentPlan | null> =>
    fetchPlanAt(`${BASE}/plans/week/${weekStart}`);

/** One-off events whose start falls in the user's local ISO week beginning at [weekStart]. Independent of plan presence. */
export const fetchEventsForWeek = (weekStart: string): Promise<OneOffEvent[]> =>
    apiRequest(`/plans/week/${weekStart}/events`);

/** Cancels a not-yet-started one-off event (soft-delete + calendar cancellation email). 409 if it already started. */
export const cancelEvent = (eventId: string): Promise<void> =>
    apiRequest(`/plans/events/${eventId}/cancel`, { method: 'POST' });

/** Lightweight summary of a finalized weekly plan, used to drive the drawer's week navigation. */
export interface PlanSummary {
    id: string;
    weekStart: string;
    weekEnd: string;
    status: string;
    taskCount: number;
}

/** Index of the user's finalized plans, most recent week first. */
export const fetchPlans = (): Promise<PlanSummary[]> =>
    apiRequest('/plans');

/** A found task and the board it's on. */
export interface TaskSearchHit {
    boardId: string;
    task: Task;
}

export interface TaskSearchResult {
    hits: TaskSearchHit[];
    /** More tasks matched than are listed. */
    truncated: boolean;
}

/** Every board, every status, archived included; best match first. The search dialog shows its own error. */
export const searchTasks = (query: string): Promise<TaskSearchResult> =>
    apiRequest('/task-search', { method: 'POST', ...jsonBody({ query }) }, { emitErrors: false });

/** The few tasks marked done last, on any board. */
export const fetchRecentlyDone = (): Promise<TaskSearchHit[]> =>
    apiRequest('/task-search/recent', {}, { emitErrors: false });

export const createTask = (boardId: string, payload: Omit<Task, 'id' | 'createdAt' | 'sortKey'>, config?: RequestConfig): Promise<Task> =>
    apiRequest(`/boards/${boardId}/tasks`, { method: 'POST', ...jsonBody(payload) }, config);

export const fetchTask = (boardId: string, id: string, config?: RequestConfig): Promise<Task> =>
    apiRequest(`/boards/${boardId}/tasks/${id}`, {}, config);

/** Full replace. Send the `version` the payload was built from; a stale one fails with a 409 (see `taskConflict.ts`). */
export const updateTask = (boardId: string, id: string, payload: Omit<Task, 'id' | 'createdAt' | 'sortKey'>, config?: RequestConfig): Promise<Task> =>
    apiRequest(`/boards/${boardId}/tasks/${id}`, { method: 'PUT', ...jsonBody(payload) }, config);

export const reorderTask = (boardId: string, id: string, afterId: string | null, beforeId: string | null): Promise<Task> =>
    apiRequest(`/boards/${boardId}/tasks/${id}/reorder`, { method: 'PATCH', ...jsonBody({ afterId, beforeId }) });

export const deleteTask = (boardId: string, id: string): Promise<void> =>
    apiRequest(`/boards/${boardId}/tasks/${id}`, { method: 'DELETE' });

/** Copies a task on the same board; the copy is a fresh TODO task with a " (copy)" title suffix. */
export const duplicateTask = (boardId: string, id: string): Promise<Task> =>
    apiRequest(`/boards/${boardId}/tasks/${id}/duplicate`, { method: 'POST' });

/** Moves a task to another board the user belongs to, into the given category; returns the moved task. */
export const moveTaskToBoard = (boardId: string, id: string, targetBoardId: string, categoryId: string): Promise<Task> =>
    apiRequest(`/boards/${boardId}/tasks/${id}/move`, { method: 'POST', ...jsonBody({ targetBoardId, categoryId }) });

export const removeTaskFromPlan = (boardId: string, id: string): Promise<void> =>
    apiRequest(`/boards/${boardId}/tasks/${id}/plan-schedule`, { method: 'DELETE' });

/** Clears the seeded tutorial backlog for a board in one shot. */
export const clearTutorialTasks = (boardId: string): Promise<void> =>
    apiRequest(`/boards/${boardId}/tasks/tutorial`, { method: 'DELETE' });

/** Claim/unclaim or assign a task. `userId` null clears the assignee. */
export const setTaskAssignee = (boardId: string, id: string, userId: string | null): Promise<Task> =>
    apiRequest(`/boards/${boardId}/tasks/${id}/assignee`, { method: 'PUT', ...jsonBody({ userId }) });

export const addTaskToPlan = (taskId: string, startIso: string, endIso: string, config?: RequestConfig): Promise<void> =>
    apiRequest(`/plans/current/tasks/${taskId}`, { method: 'POST', ...jsonBody({ startIso, endIso }) }, config);

/** Reschedules an already-planned task to a new single slot in the current plan. */
export const changeTaskSlot = (taskId: string, startIso: string, endIso: string, config?: RequestConfig): Promise<void> =>
    apiRequest(`/plans/current/tasks/${taskId}/slot`, { method: 'PUT', ...jsonBody({ startIso, endIso }) }, config);

// --- Categories ---

export const fetchCategories = (boardId: string): Promise<Category[]> =>
    apiRequest(`/boards/${boardId}/categories`);

export const createCategory = (boardId: string, payload: Omit<Category, 'id'>): Promise<Category> =>
    apiRequest(`/boards/${boardId}/categories`, { method: 'POST', ...jsonBody(payload) });

export const updateCategory = (boardId: string, id: string, payload: Omit<Category, 'id'>): Promise<Category> =>
    apiRequest(`/boards/${boardId}/categories/${id}`, { method: 'PUT', ...jsonBody(payload) });

export const deleteCategory = (boardId: string, id: string): Promise<void> =>
    apiRequest(`/boards/${boardId}/categories/${id}`, { method: 'DELETE' });

// --- Tags ---

export const fetchTags = (boardId: string): Promise<Tag[]> =>
    apiRequest(`/boards/${boardId}/tags`);

export const updateTag = (boardId: string, id: string, payload: { label: string; colorId: string }): Promise<Tag> =>
    apiRequest(`/boards/${boardId}/tags/${id}`, { method: 'PUT', ...jsonBody(payload) });

export const deleteTag = (boardId: string, id: string): Promise<void> =>
    apiRequest(`/boards/${boardId}/tags/${id}`, { method: 'DELETE' });

// --- User Settings ---

type UserSettingsPayload = Pick<UserSettings, 'displayName' | 'contextBlock' | 'timeZone' | 'preferredLanguage' | 'appReminders' | 'gender' | 'agentDescription' | 'planningCron' | 'weekStartDay' | 'autoArchiveDays' | 'aiEnabled' | 'externalAiEnabled' | 'aiEnhancedReminders' | 'taskHelperEnabled' | 'dailyDigestEnabled' | 'dailyDigestDueTasks' | 'dailyDigestCron' | 'dailyDigestChannel' | 'dailyDigestBoardChanges' | 'dailyDigestBoardEdits'>;

export const fetchUserSettings = (): Promise<UserSettingsPayload & Pick<UserSettings, 'whatsNewUnseen'>> =>
    apiRequest('/settings');

export const updateUserSettings = (payload: UserSettingsPayload): Promise<UserSettingsPayload> =>
    apiRequest('/settings', { method: 'PUT', ...jsonBody(payload) });

export const fetchSettingsOptions = (): Promise<SettingsOptions> =>
    apiRequest('/settings/options');

export const fetchAiUsage = (): Promise<AiUsage> =>
    apiRequest('/settings/ai-usage');

/** Turns daily-digest reminders back on for every due task the user muted. */
export const clearDeadlineMutes = (): Promise<{ cleared: number }> =>
    apiRequest('/settings/deadline-mutes', { method: 'DELETE' });

export const requestEmailVerification = (email: string, config?: RequestConfig): Promise<void> =>
    apiRequest('/settings/email', { method: 'POST', ...jsonBody({ email }) }, config);

// --- Feedback ---

/** Sends a piece of user feedback. `replyEmail` is optional — only if the user wants a reply. */
export const sendFeedback = (message: string, replyEmail?: string, config?: RequestConfig): Promise<void> =>
    apiRequest('/feedback', { method: 'POST', ...jsonBody({ message, replyEmail: replyEmail || null }) }, config);

// --- Weekly planning (web channel) ---

export interface RenderedChoiceOption {
    id: string;
    label: string;
}

export interface RenderedMessage {
    type: 'text' | 'choice';
    text: string;
    completions: string[];
    options: RenderedChoiceOption[];
}

export interface PlanningTurn {
    sessionId: string;
    phase: string;
    messages: RenderedMessage[];
}

export interface WeekOption {
    weekStart: string;
    weekEnd: string;
}

export interface PlanningEntry {
    activeSessionId: string | null;
    revisableSessionId: string | null;
    thisWeek: WeekOption;
    nextWeek: WeekOption;
    /** False when AI is off (for the user, or for every board they're on) — disable planning controls. */
    aiAvailable: boolean;
    /** Backlog tasks the planner could actually schedule. 0 = starting a session would plan nothing. */
    plannableTaskCount: number;
}

export interface TranscriptMessage {
    role: 'user' | 'assistant';
    type: 'text' | 'choice';
    text: string;
    completions: string[];
    options: RenderedChoiceOption[];
}

export interface PlanningTranscript {
    sessionId: string;
    phase: string;
    messages: TranscriptMessage[];
}

export const fetchPlanningEntry = (): Promise<PlanningEntry> =>
    apiRequest('/planning/entry');

export const fetchPlanningTranscript = (sessionId: string): Promise<PlanningTranscript> =>
    apiRequest(`/planning/${sessionId}`);

export const startPlanning = (offset: 'CURRENT' | 'NEXT'): Promise<PlanningTurn> =>
    apiRequest('/planning/start', { method: 'POST', ...jsonBody({ offset }) });

export const replyPlanning = (sessionId: string, body: { text?: string; optionId?: string }): Promise<PlanningTurn> =>
    apiRequest(`/planning/${sessionId}/reply`, { method: 'POST', ...jsonBody(body) });

export const revisePlanning = (sessionId: string): Promise<PlanningTurn> =>
    apiRequest(`/planning/${sessionId}/revise`, { method: 'POST' });

export const abandonPlanning = (sessionId: string): Promise<void> =>
    apiRequest(`/planning/${sessionId}/abandon`, { method: 'POST' });

// --- Quick-add (AI-assisted capture) ---

/** One turn of a quick-add capture: free text in, drafted tasks to confirm, adjust or cancel. */
export interface QuickAddTurn {
    /** False once the capture is over (saved, cancelled or failed). */
    active: boolean;
    /** True when the capture has written to the board, so the caller should refresh it. */
    boardChanged: boolean;
    messages: RenderedMessage[];
}

export const startQuickAdd = (boardId: string, text: string): Promise<QuickAddTurn> =>
    apiRequest(`/boards/${boardId}/quick-add/start`, { method: 'POST', ...jsonBody({ text }) });

export const replyQuickAdd = (boardId: string, body: { text?: string; optionId?: string }): Promise<QuickAddTurn> =>
    apiRequest(`/boards/${boardId}/quick-add/reply`, { method: 'POST', ...jsonBody(body) });

export const abandonQuickAdd = (boardId: string): Promise<void> =>
    apiRequest(`/boards/${boardId}/quick-add/abandon`, { method: 'POST' });

// --- Stats ---

export const fetchStats = (): Promise<Stats> =>
    apiRequest('/stats');

// --- Account ---

export const deleteAccount = (): Promise<void> =>
    apiRequest('/account', { method: 'DELETE' });

export const exportAccount = async (): Promise<void> => {
    const path = `${BASE}/account/export`;
    const res = await rawFetch(path);
    if (!res.ok) {
        await handle<void>(res, path);
        return;
    }
    const blob = await res.blob();
    const disposition = res.headers.get('Content-Disposition') ?? '';
    const filenameMatch = disposition.match(/filename="?([^"]+)"?/);
    const filename = filenameMatch?.[1] ?? 'backlog-fyi-export.json';
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    a.click();
    URL.revokeObjectURL(url);
};

export interface ImportSummary {
    categories: number;
    tags: number;
    tasks: number;
    /** Whether the exported email was adopted onto this account. */
    emailImported: boolean;
    /** Stable code when the email was skipped: 'ACCOUNT_HAS_EMAIL' | 'TAKEN'. Null otherwise. */
    emailSkipReason?: string | null;
}

export const importAccount = (payload: unknown): Promise<ImportSummary> =>
    // Suppress the global error toast: the import result dialog surfaces success and failure itself,
    // so a toast would just duplicate (and out-shout) the dialog's detailed message.
    apiRequest('/account/import', { method: 'POST', ...jsonBody(payload) }, { emitErrors: false });

// --- Task import from other apps ---

/** Formats the backend can import (`ImportFormat` in `taskimport/TaskImportParser.kt`). */
export type TaskImportFormat = 'todoist-csv';

/** Mirrors `TaskImportService.MAX_FILE_BYTES`, so an oversized file is refused before uploading it. */
export const TASK_IMPORT_MAX_FILE_BYTES = 2 * 1024 * 1024;

/** Mirrors `TaskImportService.MAX_TASKS`, for the "too many tasks" message. */
export const TASK_IMPORT_MAX_TASKS = 2000;

/** The summary (`imported: false`) or the outcome of an import; both come from the same plan. */
export interface TaskImportReport {
    imported: boolean;
    format: TaskImportFormat;
    target: 'NEW_BOARD' | 'EXISTING_BOARD';
    /** The existing board, or after an import the new one; null on a new-board summary. */
    boardId: string | null;
    boardName: string;
    /** Tasks that will be (or were) imported, duplicates excluded unless included. */
    tasks: number;
    /** Tasks already on an existing board (same title and deadline). Always 0 for a new board. */
    duplicates: number;
    /** Tasks with details kept as text in the description rather than as fields. */
    tasksWithLeftovers: number;
    /** Tasks whose title, description or labels were cut to our limits. */
    truncatedTasks: number;
    newCategories: string[];
    newTags: string[];
    /** The first 50 titles of each kind. */
    duplicateTitles: string[];
    leftoverTitles: string[];
    truncatedTitles: string[];
}

export interface TaskImportOptions {
    format: TaskImportFormat;
    /** Import into this existing board; omitted means a new board. */
    boardId?: string;
    /** The new board's name; omitted means the name the file suggests. */
    boardName?: string;
    includeDuplicates?: boolean;
    /** False asks for the summary only; nothing is written. */
    confirm: boolean;
}

/**
 * Uploads another app's export. Stateless: the summary and the import are two uploads of the same
 * file. Errors are left to the import dialogs, like the account import.
 */
export const importTasks = (file: File, options: TaskImportOptions): Promise<TaskImportReport> => {
    const form = new FormData();
    form.append('file', file);
    form.append('format', options.format);
    if (options.boardId) form.append('boardId', options.boardId);
    if (options.boardName) form.append('boardName', options.boardName);
    form.append('includeDuplicates', String(options.includeDuplicates ?? false));
    form.append('confirm', String(options.confirm));
    return apiRequest('/imports', { method: 'POST', body: form }, { emitErrors: false });
};

// --- Task export to other apps ---

/** Formats a board can be exported as (`ExportFormat` in `taskexport/TaskExportWriter.kt`). */
export type TaskExportFormat = 'todoist-csv';

/** Something the format can't carry over as it is (`ExportWarningCode`). */
export type TaskExportWarningCode =
    | 'CLOSED_TASKS_LEFT_OUT'
    | 'TOO_MANY_TASKS'
    | 'TAGS_RENAMED'
    | 'TITLE_READ_AS_LABEL'
    | 'RECURRENCE_DUE_DAY_CHANGED';

export interface TaskExportWarning {
    code: TaskExportWarningCode;
    count: number;
    /** The first 20 task titles or tag labels concerned; empty when listing them wouldn't help. */
    examples: string[];
}

export interface TaskExportSummary {
    format: TaskExportFormat;
    fileName: string;
    /** Tasks the file will hold. */
    tasks: number;
    warnings: TaskExportWarning[];
}

/** What exporting the board would produce, before downloading it. */
export const fetchTaskExportSummary = (boardId: string, format: TaskExportFormat): Promise<TaskExportSummary> =>
    apiRequest(`/boards/${boardId}/export/summary?format=${encodeURIComponent(format)}`);

/** The download itself: a plain same-origin link, so the browser saves the file under the server's name. */
export const taskExportUrl = (boardId: string, format: TaskExportFormat): string =>
    `${BASE}/boards/${boardId}/export?format=${encodeURIComponent(format)}`;

// --- Agent API tokens ---

export type ApiTokenScope = 'read' | 'write' | 'plan';

export interface ApiToken {
    id: string;
    name: string;
    /** Non-secret leading fragment, e.g. `blf_a1b2c3d4` — enough to tell two tokens apart. */
    prefix: string;
    scope: ApiTokenScope;
    createdAt: string;
    lastUsedAt: string | null;
    expiresAt: string | null;
}

export interface CreatedApiToken {
    /** The plaintext secret. Returned only here, only once — it is never recoverable. */
    token: string;
    apiToken: ApiToken;
}

export const fetchApiTokens = (): Promise<ApiToken[]> =>
    apiRequest('/api-tokens');

/** [expiresInDays] null mints a token that never expires. */
export const createApiToken = (
    name: string,
    scope: ApiTokenScope,
    expiresInDays: number | null,
): Promise<CreatedApiToken> =>
    apiRequest('/api-tokens', { method: 'POST', ...jsonBody({ name, scope, expiresInDays }) });

export const revokeApiToken = (id: string): Promise<void> =>
    apiRequest(`/api-tokens/${id}`, { method: 'DELETE' });

/** An MCP client the user connected by signing in (OAuth), from Settings → Connected apps. */
export interface ConnectedApp {
    id: string;
    clientName: string | null;
    /** The host the app's access goes to; null for an app on the user's own device. */
    clientHost: string | null;
    localApp: boolean;
    scope: ApiTokenScope;
    connectedAt: string;
    lastUsedAt: string | null;
    /** Set once the connection stopped working (it lapsed unused, or was cut off after a token replay). */
    endedAt: string | null;
}

export const fetchConnectedApps = (): Promise<ConnectedApp[]> =>
    apiRequest('/connected-apps');

export const disconnectConnectedApp = (id: string): Promise<void> =>
    apiRequest(`/connected-apps/${id}`, { method: 'DELETE' });

// --- Inbound email address ---

/** Both null when the user has no address (never created, or turned off). */
export interface InboundMailAddress {
    address: string | null;
    createdAt: string | null;
}

/** How planned blocks reach the user's calendar; changed through `updateCalendarDelivery`, not the settings form. */
export type CalendarDelivery = 'NONE' | 'EMAIL' | 'FEED';

export interface CalendarFeedLink {
    /** `https://…/calendar/<token>.ics`, for "Copy link". */
    url: string;
    /** The same with `webcal:`, which Apple Calendar and Outlook open as a subscription. */
    webcalUrl: string;
    /** Google Calendar's add-by-URL page, pre-filled. */
    googleUrl: string;
    createdAt: string;
    /** When a calendar app last fetched the feed (stamped at most every few minutes). */
    lastFetchedAt: string | null;
}

export interface CalendarDeliveryState {
    delivery: CalendarDelivery;
    /** Invitations need email on this instance and a verified address. */
    emailAvailable: boolean;
    /** Present while delivery is FEED. */
    feed: CalendarFeedLink | null;
}

export interface CalendarDeliverySwitchPreview {
    invitationsToCancel: number;
    invitationsToSend: number;
}

export const fetchCalendarDelivery = (): Promise<CalendarDeliveryState> =>
    apiRequest('/calendar-delivery');

/** What switching would do to invitations, so the UI can confirm first. */
export const previewCalendarDeliverySwitch = (delivery: CalendarDelivery): Promise<CalendarDeliverySwitchPreview> =>
    apiRequest(`/calendar-delivery/switch-preview?delivery=${delivery}`);

/** Saves at once, cancelling or sending invitations as the switch requires. */
export const updateCalendarDelivery = (delivery: CalendarDelivery): Promise<CalendarDeliveryState> =>
    apiRequest('/calendar-delivery', { method: 'PUT', ...jsonBody({ delivery }) });

/** Replaces the feed link: the old one stops working at once. */
export const rotateCalendarFeed = (): Promise<CalendarDeliveryState> =>
    apiRequest('/calendar-delivery/feed/rotate', { method: 'POST' });

/** How much of a connected calendar the planner sees (GitHub issue #347). */
export type CalendarSourceDetail = 'TITLES' | 'BUSY';

/** Why reading a calendar address failed; the SPA shows one localized line per code. */
export type CalendarSourceError =
    | 'NOT_HTTPS' | 'BLOCKED_ADDRESS' | 'NOT_FOUND' | 'UNAUTHORIZED' | 'NOT_A_CALENDAR'
    | 'TOO_LARGE' | 'TIMEOUT' | 'UNREACHABLE' | 'PARSE_ERROR';

/** A calendar the planner reads. The secret address itself is never sent back, only its host. */
export interface CalendarSource {
    id: string;
    label: string;
    host: string;
    detail: CalendarSourceDetail;
    createdAt: string;
    lastAttemptAt: string | null;
    lastSuccessAt: string | null;
    /** Set when the latest read failed. */
    lastError: CalendarSourceError | null;
    /** Events in the next 7 days, as of the latest successful read. */
    lastEventCount: number | null;
}

export const fetchCalendarSources = (): Promise<CalendarSource[]> =>
    apiRequest('/calendar-sources');

/** Reads the calendar once before saving; a broken address fails with an `ApiError` whose `code` says why. */
export const addCalendarSource = (url: string, label: string | null, detail: CalendarSourceDetail): Promise<CalendarSource> =>
    apiRequest('/calendar-sources', { method: 'POST', ...jsonBody({ url, label, detail }) }, { emitErrors: false });

export const updateCalendarSource = (id: string, changes: { label?: string; detail?: CalendarSourceDetail }): Promise<CalendarSource> =>
    apiRequest(`/calendar-sources/${id}`, { method: 'PATCH', ...jsonBody(changes) });

export const deleteCalendarSource = (id: string): Promise<void> =>
    apiRequest(`/calendar-sources/${id}`, { method: 'DELETE' });

/** Reads the calendar again now, skipping the cache. */
export const refreshCalendarSource = (id: string): Promise<CalendarSource> =>
    apiRequest(`/calendar-sources/${id}/refresh`, { method: 'POST' });

/** Public holiday calendars the planner reads (GitHub issue #413): ISO 3166 region codes. */
export interface HolidayRegions {
    regions: string[];
    /** Every region the instance has a holiday calendar for. */
    available: string[];
    /** A region guessed from the user's time zone, or null. Never turned on by itself. */
    suggested: string | null;
}

export const fetchHolidayRegions = (): Promise<HolidayRegions> =>
    apiRequest('/holiday-regions');

/** Replaces the user's regions (at most three). */
export const updateHolidayRegions = (regions: string[]): Promise<HolidayRegions> =>
    apiRequest('/holiday-regions', { method: 'PUT', ...jsonBody({ regions }) });

export const fetchInboundMailAddress = (): Promise<InboundMailAddress> =>
    apiRequest('/inbound-mail-address');

/** Creates the address, or replaces the current one: the old address stops working at once. */
export const rotateInboundMailAddress = (): Promise<InboundMailAddress> =>
    apiRequest('/inbound-mail-address', { method: 'POST' });

export const revokeInboundMailAddress = (): Promise<void> =>
    apiRequest('/inbound-mail-address', { method: 'DELETE' });

// --- Messaging apps (chat accounts linked for quick-add) ---

export interface LinkedChatAccount {
    /** Already masked by the server, e.g. "•••• 0978". */
    display: string | null;
    linkedAt: string;
}

export interface ChannelLink {
    /** The channel's id, e.g. "whatsapp". */
    channel: string;
    /** False for a channel the user linked that this instance no longer runs: it can only be disconnected. */
    offered: boolean;
    link: LinkedChatAccount | null;
}

export interface ChannelLinkCode {
    /** Sent to the bot from the chat app to prove the account is the user's. */
    code: string;
    expiresAt: string;
    /** Opens the chat with the bot with the code prefilled, when the platform allows it. */
    url: string | null;
}

export const fetchChannelLinks = (): Promise<{ channels: ChannelLink[] }> =>
    apiRequest('/channel-links');

/** Issues a link code, replacing any earlier one. 403 for an account with no sign-in method yet. */
export const startChannelLink = (channel: string): Promise<ChannelLinkCode> =>
    apiRequest(`/channel-links/${channel}/token`, { method: 'POST' });

export const unlinkChannel = (channel: string): Promise<void> =>
    apiRequest(`/channel-links/${channel}`, { method: 'DELETE' });
