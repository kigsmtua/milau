import { useState } from "react";
import { api, type RecurringJob } from "../api";
import { useInfo } from "../App";
import { useFeedback } from "../components/Feedback";
import { DeletedIcon, PlayIcon, RecurringIcon } from "../components/Icons";
import { Empty, ErrorNote, Labels, Loading, PageHeader, Pagination, When } from "../components/ui";
import { formatDateTime } from "../format";
import { useLive } from "../live";
import { navigate } from "../router";
import { useAsync, useTick } from "../useAsync";

export function RecurringJobsPage({ params }: { params: URLSearchParams }) {
  const info = useInfo();
  const { overview } = useLive();
  const { confirm, toast } = useFeedback();
  const offset = Math.max(0, Number(params.get("offset") ?? 0) || 0);
  const limit = 50;
  const tick = useTick(15_000);
  const page = useAsync(() => api.recurringJobs(offset, limit), [offset, overview?.recurringJobs, tick]);
  const [busy, setBusy] = useState<string | null>(null);

  const trigger = async (job: RecurringJob) => {
    setBusy(job.id);
    try {
      const run = await api.trigger(job.id);
      toast(`Triggered ${job.name}`);
      return run;
    } catch (error) {
      toast(error instanceof Error ? error.message : String(error), "error");
    } finally {
      setBusy(null);
    }
  };

  const remove = async (job: RecurringJob) => {
    const ok = await confirm({
      title: `Delete ${job.id}?`,
      body: "No more runs are made. Runs already made are kept. If the application declares it again, for example with @Recurring, it comes back.",
      confirm: "Delete",
      danger: true,
    });
    if (!ok) return;
    setBusy(job.id);
    try {
      await api.deleteRecurringJob(job.id);
      toast(`Deleted ${job.id}`);
      page.reload();
    } catch (error) {
      toast(error instanceof Error ? error.message : String(error), "error");
    } finally {
      setBusy(null);
    }
  };

  return (
    <>
      <PageHeader title="Recurring jobs" subtitle="Jobs that run on a cron or interval schedule; the master server makes each run once" />
      <section className="card flush">
        {page.data && page.data.total > limit && (
          <div className="toolbar">
            <span />
            <Pagination offset={offset} limit={limit} total={page.data.total} onPage={(next) => navigate("/recurring", { offset: next || undefined })} />
          </div>
        )}
        {page.error ? (
          <ErrorNote error={page.error} />
        ) : !page.data ? (
          <Loading />
        ) : page.data.items.length === 0 ? (
          <Empty icon={<RecurringIcon size={28} />} title="No recurring jobs">
            Create one with RecurringJobClient.createOrUpdate or declare it with @Recurring.
          </Empty>
        ) : (
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Recurring job</th>
                  <th>Schedule</th>
                  <th>Next run</th>
                  <th>Queue</th>
                  <th>Missed runs</th>
                  {!info.readOnly && <th className="actions-head">Actions</th>}
                </tr>
              </thead>
              <tbody>
                {page.data.items.map((job) => (
                  <tr key={job.id}>
                    <td className="job-cell">
                      <span className="job-name">{job.name}</span>
                      <span className="job-meta">
                        <span className="mono muted small">{job.id}</span>
                        <Labels labels={job.labels} />
                      </span>
                    </td>
                    <td>
                      <span className="schedule">
                        <span className="chip subtle">{job.scheduleKind}</span>
                        <span className="mono">{job.schedule}</span>
                      </span>
                      {job.zone && <span className="muted small block">{job.zone}</span>}
                    </td>
                    <td>
                      <When at={job.nextRunAt} />
                      <span className="muted small block">{formatDateTime(job.nextRunAt)}</span>
                    </td>
                    <td>
                      <span className="chip queue">{job.queue}</span>
                    </td>
                    <td className="muted">{job.missedRunPolicy === "SKIP" ? "Skip" : "Run once"}</td>
                    {!info.readOnly && (
                      <td className="actions">
                        <button type="button" className="button small" disabled={busy === job.id} onClick={() => void trigger(job)}>
                          <PlayIcon size={14} /> Trigger now
                        </button>
                        <button
                          type="button"
                          className="icon-button danger"
                          aria-label={`Delete ${job.id}`}
                          title="Delete"
                          disabled={busy === job.id}
                          onClick={() => void remove(job)}
                        >
                          <DeletedIcon size={16} />
                        </button>
                      </td>
                    )}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </>
  );
}
