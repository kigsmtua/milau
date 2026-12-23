// The dashboard's REST API, version 1. Every URL is relative, so the dashboard works under any context path.

export const STATES = ["SCHEDULED", "ENQUEUED", "PROCESSING", "SUCCEEDED", "FAILED", "DELETED"] as const;
export type JobState = (typeof STATES)[number];

export interface DashboardInfo {
  apiVersion: string;
  readOnly: boolean;
  recurringJobs: boolean;
  user: string | null;
}

export interface Overview {
  at: string;
  jobs: Record<JobState, number>;
  servers: number;
  recurringJobs: number | null;
}

export interface Failure {
  type: string;
  message: string;
  details: string | null;
}

export interface JobSummary {
  id: string;
  name: string;
  type: string;
  queue: string;
  state: JobState;
  labels: string[];
  attempt: number;
  maxRetries: number;
  createdAt: string;
  updatedAt: string;
  scheduledAt: string | null;
  owner: string | null;
  failure: Failure | null;
  recurringJobId: string | null;
}

export interface HistoryEntry {
  state: JobState;
  at: string;
  reason: string | null;
  scheduledAt: string | null;
  owner: string | null;
  attempt: number | null;
  failure: Failure | null;
}

export interface Progress {
  done: number;
  total: number;
  percent: number;
  at: string;
}

export interface LogLine {
  sequence: number;
  attempt: number;
  at: string;
  level: "DEBUG" | "INFO" | "WARN" | "ERROR";
  message: string;
}

export interface JobLog {
  jobId: string;
  lines: LogLine[];
}

/** What changed about a followed job: the data of the event stream's "job" events. */
export interface JobUpdate {
  id: string;
  state: JobState;
  version: number;
  progress: Progress | null;
  lines: LogLine[];
}

export interface JobDetail {
  job: JobSummary;
  args: unknown;
  metadata: Record<string, string>;
  version: number;
  leaseExpiresAt: string | null;
  progress: Progress | null;
  history: HistoryEntry[];
  canRequeue: boolean;
  canDelete: boolean;
}

export type Order = "newest" | "oldest";

export interface JobPage {
  state: JobState;
  order: Order;
  offset: number;
  limit: number;
  total: number;
  items: JobSummary[];
}

export interface RecurringJob {
  id: string;
  name: string;
  type: string;
  queue: string;
  scheduleKind: "cron" | "interval";
  schedule: string;
  zone: string | null;
  nextRunAt: string;
  missedRunPolicy: "RUN_ONCE" | "SKIP";
  labels: string[];
  maxRetries: number;
  args: unknown;
  createdAt: string;
  updatedAt: string;
}

export interface RecurringJobPage {
  offset: number;
  limit: number;
  total: number;
  items: RecurringJob[];
}

export interface Server {
  id: string;
  name: string;
  queues: string[];
  workerCount: number;
  firstHeartbeatAt: string;
  lastHeartbeatAt: string;
}

export interface ActionResult {
  id: string;
  ok: boolean;
  state: JobState | null;
  error: string | null;
}

export interface BulkResult {
  changed: number;
  refused: number;
  results: ActionResult[];
}

export interface TriggeredRun {
  recurringJobId: string;
  jobId: string;
}

/** A refusal from the API, with the HTTP status and the server's message. */
export class ApiError extends Error {
  readonly status: number;

  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

const BASE = "api/v1/";

async function call<T>(method: string, path: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = { Accept: "application/json" };
  if (method !== "GET") {
    // The server refuses changes without this header, so other sites cannot make them.
    headers["X-Milau-Dashboard"] = "1";
  }
  if (body !== undefined) {
    headers["Content-Type"] = "application/json";
  }
  const response = await fetch(BASE + path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
    credentials: "same-origin",
  });
  if (response.status === 204) {
    return undefined as T;
  }
  const text = await response.text();
  const json: unknown = text ? JSON.parse(text) : undefined;
  if (!response.ok) {
    const message =
      json && typeof json === "object" && "error" in json && typeof json.error === "string"
        ? json.error
        : `${response.status} ${response.statusText}`;
    throw new ApiError(response.status, message);
  }
  return json as T;
}

const id = encodeURIComponent;

export const api = {
  info: () => call<DashboardInfo>("GET", "info"),
  overview: () => call<Overview>("GET", "overview"),
  jobs: (state: JobState, offset: number, limit: number, order: Order) =>
    call<JobPage>("GET", `jobs?state=${state}&offset=${offset}&limit=${limit}&order=${order}`),
  job: (jobId: string) => call<JobDetail>("GET", `jobs/${id(jobId)}`),
  log: (jobId: string, after: number) => call<JobLog>("GET", `jobs/${id(jobId)}/log?after=${after}`),
  requeue: (jobId: string) => call<JobDetail>("POST", `jobs/${id(jobId)}/requeue`),
  delete: (jobId: string) => call<JobDetail>("DELETE", `jobs/${id(jobId)}`),
  requeueAll: (ids: string[]) => call<BulkResult>("POST", "jobs/requeue", { ids }),
  deleteAll: (ids: string[]) => call<BulkResult>("POST", "jobs/delete", { ids }),
  recurringJobs: (offset: number, limit: number) =>
    call<RecurringJobPage>("GET", `recurring-jobs?offset=${offset}&limit=${limit}`),
  trigger: (recurringId: string) => call<TriggeredRun>("POST", `recurring-jobs/${id(recurringId)}/trigger`),
  deleteRecurringJob: (recurringId: string) => call<void>("DELETE", `recurring-jobs/${id(recurringId)}`),
  servers: () => call<Server[]>("GET", "servers"),
};

/** The event stream's URL; with a job, the stream also follows that job from after a line of its log. */
export const eventsUrl = (job: { id: string; after: number } | null) =>
  BASE + "events" + (job ? `?job=${id(job.id)}&after=${job.after}` : "");
