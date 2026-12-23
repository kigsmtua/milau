import { useEffect, useRef, useState } from "react";
import { api, type HistoryEntry, type JobDetail, type JobUpdate } from "../api";
import { useFeedback } from "../components/Feedback";
import { JobLogCard, ProgressBar, useJobLog } from "../components/JobOutput";
import { ArrowLeftIcon, DeletedIcon, RequeueIcon, STATE_ICONS } from "../components/Icons";
import { CopyButton, ErrorNote, Labels, Loading, PageHeader, StateBadge, When } from "../components/ui";
import { formatDateTime, formatDuration, STATE_LABELS } from "../format";
import { useLive } from "../live";
import { href } from "../router";
import { useAsync } from "../useAsync";

export function JobDetailPage({ id }: { id: string }) {
  const { overview } = useLive();
  const { confirm, toast } = useFeedback();
  // Follow the job live while it is waiting or running.
  const job = useAsync(() => api.job(id), [id, overview?.at]);
  const version = useRef(0);
  version.current = job.data?.version ?? 0;
  const [update, setUpdate] = useState<JobUpdate | null>(null);
  const log = useJobLog(id, setUpdate);
  useEffect(() => {
    if (update && update.version > version.current) job.reload();
  }, [update, job.reload]);
  const [busy, setBusy] = useState(false);

  if (job.error && !job.data) return <ErrorNote error={job.error} />;
  if (!job.data) return <Loading />;
  const detail = job.data;
  const summary = detail.job;
  // The stream is ahead of the last reload while the job runs; a reload can be ahead after a retry.
  const progress = update?.id === id && update.version >= detail.version ? update.progress : detail.progress;
  const failure = [...detail.history].reverse().find((entry) => entry.failure)?.failure;

  const act = async (action: "requeue" | "delete") => {
    const ok = await confirm(
      action === "requeue"
        ? {
            title: summary.state === "FAILED" ? "Retry this job?" : "Requeue this job?",
            body: "It moves to Enqueued and runs as soon as a server picks it up.",
            confirm: summary.state === "FAILED" ? "Retry" : "Requeue",
          }
        : {
            title: "Delete this job?",
            body:
              summary.state === "PROCESSING"
                ? "Its server stops it at the next lease renewal. Deleted jobs are kept for a while and can be requeued."
                : "Deleted jobs are kept for a while and can be requeued.",
            confirm: "Delete",
            danger: true,
          },
    );
    if (!ok) return;
    setBusy(true);
    try {
      await (action === "requeue" ? api.requeue(id) : api.delete(id));
      toast(action === "requeue" ? "Job requeued" : "Job deleted");
      job.reload();
    } catch (error) {
      toast(error instanceof Error ? error.message : String(error), "error");
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <a className="back" href={href(`/jobs/${summary.state}`)}>
        <ArrowLeftIcon size={15} /> {STATE_LABELS[summary.state]} jobs
      </a>
      <PageHeader
        title={
          <span className="title-with-badge">
            {summary.name} <StateBadge state={summary.state} />
          </span>
        }
        subtitle={
          <span className="id-line">
            <span className="mono">{summary.id}</span>
            <CopyButton text={summary.id} label="Copy the job id" />
          </span>
        }
        actions={
          <>
            {detail.canRequeue && (
              <button type="button" className="button primary" disabled={busy} onClick={() => void act("requeue")}>
                <RequeueIcon size={15} /> {summary.state === "FAILED" ? "Retry" : "Requeue"}
              </button>
            )}
            {detail.canDelete && (
              <button type="button" className="button danger-outline" disabled={busy} onClick={() => void act("delete")}>
                <DeletedIcon size={15} /> Delete
              </button>
            )}
          </>
        }
      />

      {summary.state === "FAILED" && failure && (
        <section className="card failure-card" aria-label="Why the job failed">
          <FailureBlock type={failure.type} message={failure.message} details={failure.details} open />
        </section>
      )}

      {progress && <ProgressBar progress={progress} state={summary.state} />}

      <div className="detail-grid">
        <section className="card">
          <header className="card-header">
            <h2>Details</h2>
          </header>
          <dl className="facts">
            <dt>Type</dt>
            <dd className="mono">{summary.type}</dd>
            <dt>Queue</dt>
            <dd>
              <span className="chip queue">{summary.queue}</span>
            </dd>
            <dt>Attempts</dt>
            <dd>
              {summary.attempt} of {summary.maxRetries + 1}
              <span className="muted"> ({summary.maxRetries === 1 ? "1 retry" : `${summary.maxRetries} retries`})</span>
            </dd>
            <dt>Created</dt>
            <dd>
              {formatDateTime(summary.createdAt)} <span className="muted">(<When at={summary.createdAt} />)</span>
            </dd>
            {summary.scheduledAt && (
              <>
                <dt>Due</dt>
                <dd>
                  {formatDateTime(summary.scheduledAt)} <span className="muted">(<When at={summary.scheduledAt} />)</span>
                </dd>
              </>
            )}
            {summary.owner && (
              <>
                <dt>Worker</dt>
                <dd className="mono">{summary.owner}</dd>
              </>
            )}
            {detail.leaseExpiresAt && (
              <>
                <dt>Lease expires</dt>
                <dd>
                  <When at={detail.leaseExpiresAt} />
                </dd>
              </>
            )}
            {summary.recurringJobId && (
              <>
                <dt>Recurring job</dt>
                <dd>
                  <a href="#/recurring" className="mono">
                    {summary.recurringJobId}
                  </a>
                </dd>
              </>
            )}
            {summary.labels.length > 0 && (
              <>
                <dt>Labels</dt>
                <dd>
                  <Labels labels={summary.labels} />
                </dd>
              </>
            )}
            <dt>Version</dt>
            <dd className="tabular">{detail.version}</dd>
          </dl>
        </section>

        <section className="card">
          <header className="card-header">
            <h2>Arguments</h2>
            <CopyButton text={JSON.stringify(detail.args, null, 2)} label="Copy the arguments" />
          </header>
          <pre className="code">{JSON.stringify(detail.args, null, 2)}</pre>
          {Object.keys(detail.metadata).length > 0 && (
            <>
              <h3 className="subheading">Metadata</h3>
              <dl className="facts compact">
                {Object.entries(detail.metadata).map(([key, value]) => (
                  <div key={key} className="fact-row">
                    <dt className="mono">{key}</dt>
                    <dd className="mono">{value}</dd>
                  </div>
                ))}
              </dl>
            </>
          )}
        </section>
      </div>

      <JobLogCard log={log} running={summary.state === "PROCESSING"} />

      <section className="card">
        <header className="card-header">
          <h2>History</h2>
          <span className="muted small">{detail.history.length} state changes, newest first</span>
        </header>
        <Timeline detail={detail} />
      </section>
    </>
  );
}

function Timeline({ detail }: { detail: JobDetail }) {
  const entries = detail.history.map((entry, index) => ({ entry, next: detail.history[index + 1] })).reverse();
  return (
    <ol className="timeline">
      {entries.map(({ entry, next }, index) => {
        const StateIcon = STATE_ICONS[entry.state]!;
        const spent = next ? new Date(next.at).getTime() - new Date(entry.at).getTime() : null;
        return (
          <li key={`${entry.at}-${index}`} className={`timeline-item state-${entry.state.toLowerCase()}`}>
            <span className="timeline-marker">
              <StateIcon size={14} />
            </span>
            <div className="timeline-body">
              <div className="timeline-head">
                <span className="strong">{STATE_LABELS[entry.state]}</span>
                <time dateTime={entry.at} className="muted small" title={entry.at}>
                  {formatDateTime(entry.at)}
                </time>
                {spent !== null && <span className="chip subtle">{verbFor(entry)} {formatDuration(spent)}</span>}
              </div>
              <EntryFacts entry={entry} />
            </div>
          </li>
        );
      })}
    </ol>
  );
}

function verbFor(entry: HistoryEntry): string {
  return entry.state === "PROCESSING" ? "ran" : entry.state === "SCHEDULED" ? "waited" : entry.state === "ENQUEUED" ? "queued" : "for";
}

function EntryFacts({ entry }: { entry: HistoryEntry }) {
  switch (entry.state) {
    case "SCHEDULED":
      return (
        <p className="muted small">
          {entry.reason} · due {entry.scheduledAt && formatDateTime(entry.scheduledAt)}
        </p>
      );
    case "PROCESSING":
      return (
        <p className="muted small">
          Attempt {entry.attempt} on <span className="mono">{entry.owner}</span>
        </p>
      );
    case "FAILED":
      return entry.failure ? <FailureBlock type={entry.failure.type} message={entry.failure.message} details={entry.failure.details} /> : null;
    case "SUCCEEDED":
      return null;
    default:
      return entry.reason ? <p className="muted small">{entry.reason}</p> : null;
  }
}

function FailureBlock({ type, message, details, open = false }: { type: string; message: string; details: string | null; open?: boolean }) {
  return (
    <div className="failure">
      <p className="failure-title">
        <span className="mono strong">{type}</span>
        {message && <span>: {message}</span>}
      </p>
      {details && (
        <details open={open}>
          <summary>Stack trace</summary>
          <div className="code-wrap">
            <CopyButton text={details} label="Copy the stack trace" />
            <pre className="code">{details}</pre>
          </div>
        </details>
      )}
    </div>
  );
}
