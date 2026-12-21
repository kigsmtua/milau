import { useEffect, useState } from "react";
import { api, STATES, type BulkResult, type JobState, type JobSummary, type Order } from "../api";
import { useInfo } from "../App";
import { useFeedback } from "../components/Feedback";
import { DeletedIcon, RequeueIcon, STATE_ICONS } from "../components/Icons";
import { Empty, ErrorNote, Labels, Loading, PageHeader, Pagination, When } from "../components/ui";
import { formatCompact, formatNumber, STATE_DESCRIPTIONS, STATE_LABELS } from "../format";
import { useLive } from "../live";
import { href, navigate } from "../router";
import { useAsync } from "../useAsync";

const REQUEUEABLE: JobState[] = ["SCHEDULED", "SUCCEEDED", "FAILED", "DELETED"];

export function JobsPage({ state, params }: { state: string; params: URLSearchParams }) {
  const info = useInfo();
  const { overview } = useLive();
  const { confirm, toast } = useFeedback();
  const offset = Math.max(0, Number(params.get("offset") ?? 0) || 0);
  const limit = [20, 50, 100].includes(Number(params.get("limit"))) ? Number(params.get("limit")) : 20;
  const order: Order = params.get("order") === "oldest" ? "oldest" : "newest";
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [busy, setBusy] = useState(false);
  const known = (STATES as readonly string[]).includes(state);
  const jobState = state as JobState;

  // Reload when this state's count changes, so the list follows the live counts.
  const liveCount = overview?.jobs[jobState];
  const page = useAsync(
    () => (known ? api.jobs(jobState, offset, limit, order) : Promise.reject(new Error(`There is no job state ${state}.`))),
    [state, offset, limit, order, liveCount],
  );
  useEffect(() => setSelected(new Set()), [state, offset, limit, order]);
  useEffect(() => {
    const shown = new Set((page.data?.items ?? []).map((job) => job.id));
    setSelected((current) => {
      const kept = [...current].filter((id) => shown.has(id));
      return kept.length === current.size ? current : new Set(kept);
    });
  }, [page.data]);

  const go = (changes: Record<string, string | number | undefined>) =>
    navigate(`/jobs/${state}`, { offset, limit: limit === 20 ? undefined : limit, order: order === "newest" ? undefined : order, ...changes });

  const items = page.data?.items ?? [];
  const allSelected = items.length > 0 && items.every((job) => selected.has(job.id));
  const toggleAll = () => setSelected(allSelected ? new Set() : new Set(items.map((job) => job.id)));
  const toggle = (id: string) =>
    setSelected((current) => {
      const next = new Set(current);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });

  const runBulk = async (action: "requeue" | "delete") => {
    const ids = [...selected];
    const verb = action === "delete" ? "Delete" : jobState === "FAILED" ? "Retry" : "Requeue";
    const one = ids.length === 1;
    const ok = await confirm({
      title: `${verb} ${formatNumber(ids.length)} ${one ? "job" : "jobs"}?`,
      body:
        action === "requeue"
          ? `${one ? "It moves" : "They move"} to Enqueued and ${one ? "runs" : "run"} again as soon as a server picks ${one ? "it" : "them"} up.`
          : `${one ? "It moves" : "They move"} to Deleted. Deleted jobs are kept for a while and can be requeued.`,
      confirm: verb,
      danger: action === "delete",
    });
    if (!ok) return;
    setBusy(true);
    try {
      const result: BulkResult = action === "requeue" ? await api.requeueAll(ids) : await api.deleteAll(ids);
      const past = action === "delete" ? "Deleted" : jobState === "FAILED" ? "Retried" : "Requeued";
      if (result.refused === 0) toast(`${past} ${formatNumber(result.changed)} ${result.changed === 1 ? "job" : "jobs"}`);
      else
        toast(
          `${past} ${formatNumber(result.changed)}; ${formatNumber(result.refused)} refused: ${result.results.find((r) => !r.ok)?.error ?? ""}`,
          "error",
        );
      setSelected(new Set());
      page.reload();
    } catch (error) {
      toast(error instanceof Error ? error.message : String(error), "error");
    } finally {
      setBusy(false);
    }
  };

  const canRequeue = !info.readOnly && REQUEUEABLE.includes(jobState);
  const canDelete = !info.readOnly && jobState !== "DELETED";

  return (
    <>
      <PageHeader title="Jobs" subtitle={known ? STATE_DESCRIPTIONS[state] : undefined} />
      <nav className="tabs" aria-label="Job states">
        {STATES.map((s) => {
          const StateIcon = STATE_ICONS[s]!;
          return (
            <a key={s} href={href(`/jobs/${s}`)} aria-current={s === state ? "page" : undefined} className={`tab state-${s.toLowerCase()}`}>
              <StateIcon size={15} />
              {STATE_LABELS[s]}
              {overview && <span className="count tabular">{formatCompact(overview.jobs[s])}</span>}
            </a>
          );
        })}
      </nav>

      {!known ? (
        <ErrorNote error={`There is no job state ${state}.`} />
      ) : (
        <section className="card flush">
          <div className="toolbar">
            {selected.size > 0 ? (
              <div className="bulk">
                <span className="strong">{formatNumber(selected.size)} selected</span>
                {canRequeue && (
                  <button type="button" className="button" disabled={busy} onClick={() => void runBulk("requeue")}>
                    <RequeueIcon size={15} /> {jobState === "FAILED" ? "Retry" : "Requeue"}
                  </button>
                )}
                {canDelete && (
                  <button type="button" className="button danger-outline" disabled={busy} onClick={() => void runBulk("delete")}>
                    <DeletedIcon size={15} /> Delete
                  </button>
                )}
                <button type="button" className="link-button" onClick={() => setSelected(new Set())}>
                  Clear
                </button>
              </div>
            ) : (
              <div className="segmented" role="group" aria-label="Order">
                {(["newest", "oldest"] as const).map((o) => (
                  <button key={o} type="button" aria-pressed={order === o} onClick={() => go({ order: o === "newest" ? undefined : o, offset: undefined })}>
                    {o === "newest" ? "Newest first" : "Oldest first"}
                  </button>
                ))}
              </div>
            )}
            {page.data && (
              <Pagination
                offset={offset}
                limit={limit}
                total={page.data.total}
                onPage={(next) => go({ offset: next || undefined })}
                onLimit={(size) => go({ limit: size === 20 ? undefined : size, offset: undefined })}
              />
            )}
          </div>
          {page.error ? (
            <ErrorNote error={page.error} />
          ) : !page.data ? (
            <Loading />
          ) : items.length === 0 ? (
            <Empty title={`No ${STATE_LABELS[state]?.toLowerCase()} jobs`}>
              {offset > 0 ? <a href={href(`/jobs/${state}`)}>Back to the first page</a> : STATE_DESCRIPTIONS[state]}
            </Empty>
          ) : (
            <div className="table-wrap">
              <table className="jobs-table">
                <thead>
                  <tr>
                    {(canRequeue || canDelete) && (
                      <th className="select">
                        <input type="checkbox" aria-label="Select every job on this page" checked={allSelected} onChange={toggleAll} />
                      </th>
                    )}
                    <th>Job</th>
                    <th>Queue</th>
                    <StateColumnHeads state={jobState} />
                    <th className="number">Attempts</th>
                  </tr>
                </thead>
                <tbody>
                  {items.map((job) => (
                    <tr key={job.id} className={selected.has(job.id) ? "selected" : undefined}>
                      {(canRequeue || canDelete) && (
                        <td className="select">
                          <input type="checkbox" aria-label={`Select ${job.name}`} checked={selected.has(job.id)} onChange={() => toggle(job.id)} />
                        </td>
                      )}
                      <td className="job-cell">
                        <a href={`#/job/${job.id}`} className="job-name">
                          {job.name}
                        </a>
                        <span className="job-meta">
                          <span className="mono muted small">{job.id}</span>
                          <Labels labels={job.labels} />
                        </span>
                      </td>
                      <td>
                        <span className="chip queue">{job.queue}</span>
                      </td>
                      <StateColumns job={job} />
                      <td className="number tabular">
                        {job.attempt}
                        <span className="muted"> / {job.maxRetries + 1}</span>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </section>
      )}
    </>
  );
}

function StateColumnHeads({ state }: { state: JobState }) {
  switch (state) {
    case "SCHEDULED":
      return <th>Due</th>;
    case "ENQUEUED":
      return <th>Waiting since</th>;
    case "PROCESSING":
      return (
        <>
          <th>Worker</th>
          <th>Started</th>
        </>
      );
    case "SUCCEEDED":
      return <th>Finished</th>;
    case "FAILED":
      return (
        <>
          <th>Error</th>
          <th>Failed</th>
        </>
      );
    case "DELETED":
      return <th>Deleted</th>;
  }
}

function StateColumns({ job }: { job: JobSummary }) {
  switch (job.state) {
    case "SCHEDULED":
      return <td>{job.scheduledAt && <When at={job.scheduledAt} />}</td>;
    case "PROCESSING":
      return (
        <>
          <td className="mono small">{job.owner}</td>
          <td>
            <When at={job.updatedAt} />
          </td>
        </>
      );
    case "FAILED":
      return (
        <>
          <td className="error-cell">
            {job.failure && (
              <>
                <span className="mono small strong">{job.failure.type.split(".").at(-1)}</span>
                <span className="muted small clamp">{job.failure.message}</span>
              </>
            )}
          </td>
          <td>
            <When at={job.updatedAt} />
          </td>
        </>
      );
    default:
      return (
        <td>
          <When at={job.updatedAt} />
        </td>
      );
  }
}
