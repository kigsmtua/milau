import { api, STATES } from "../api";
import { useInfo } from "../App";
import { STATE_ICONS } from "../components/Icons";
import { LiveChart } from "../components/LiveChart";
import { Empty, ErrorNote, Loading, PageHeader, When } from "../components/ui";
import { formatCompact, formatDateTime, STATE_DESCRIPTIONS, STATE_LABELS } from "../format";
import { useLive } from "../live";
import { href } from "../router";
import { useAsync, useTick } from "../useAsync";

export function OverviewPage() {
  const { overview, samples } = useLive();
  const info = useInfo();

  if (!overview) return <Loading />;
  const total = STATES.reduce((sum, state) => sum + overview.jobs[state], 0);

  return (
    <>
      <PageHeader
        title="Overview"
        subtitle={
          <>
            {formatCompact(total)} jobs in storage · counts as of{" "}
            <time dateTime={overview.at} title={formatDateTime(overview.at)}>
              {new Date(overview.at).toLocaleTimeString()}
            </time>
          </>
        }
      />
      <section className="tiles" aria-label="Jobs by state">
        {STATES.map((state) => {
          const StateIcon = STATE_ICONS[state]!;
          const value = overview.jobs[state];
          return (
            <a key={state} className={`tile state-${state.toLowerCase()} ${value > 0 ? "has-jobs" : ""}`} href={href(`/jobs/${state}`)}>
              <span className="tile-label">
                <StateIcon size={16} /> {STATE_LABELS[state]}
              </span>
              <span className="tile-value">{formatCompact(value)}</span>
              <span className="tile-note muted">{STATE_DESCRIPTIONS[state]}</span>
            </a>
          );
        })}
      </section>

      <section className="card">
        <header className="card-header">
          <div>
            <h2>Waiting and running</h2>
            <p className="muted">Enqueued and processing jobs over the last five minutes, while this page is open</p>
          </div>
        </header>
        <LiveChart samples={samples} />
      </section>

      <div className="columns">
        <ServersCard count={overview.servers} />
        {info.recurringJobs && <NextRunsCard count={overview.recurringJobs ?? 0} />}
      </div>
    </>
  );
}

function ServersCard({ count }: { count: number }) {
  const tick = useTick(10_000);
  const servers = useAsync(() => api.servers(), [count, tick]);
  return (
    <section className="card">
      <header className="card-header">
        <h2>Servers</h2>
        <a href="#/servers" className="link">
          All servers
        </a>
      </header>
      {servers.error ? (
        <ErrorNote error={servers.error} />
      ) : !servers.data ? (
        <Loading />
      ) : servers.data.length === 0 ? (
        <Empty title="No servers are running">Start a BackgroundJobServer to process jobs.</Empty>
      ) : (
        <ul className="list">
          {servers.data.slice(0, 5).map((server) => (
            <li key={server.id}>
              <span className="list-main">
                <span className="strong">{server.name}</span>
                <span className="muted small">
                  {server.workerCount} workers · {server.queues.join(", ")}
                </span>
              </span>
              <span className="muted small">
                seen <When at={server.lastHeartbeatAt} />
              </span>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

function NextRunsCard({ count }: { count: number }) {
  const tick = useTick(10_000);
  const recurring = useAsync(() => api.recurringJobs(0, 100), [count, tick]);
  const next = [...(recurring.data?.items ?? [])].sort((a, b) => a.nextRunAt.localeCompare(b.nextRunAt)).slice(0, 5);
  return (
    <section className="card">
      <header className="card-header">
        <h2>Next recurring runs</h2>
        <a href="#/recurring" className="link">
          All recurring jobs
        </a>
      </header>
      {recurring.error ? (
        <ErrorNote error={recurring.error} />
      ) : !recurring.data ? (
        <Loading />
      ) : next.length === 0 ? (
        <Empty title="No recurring jobs">Create one with RecurringJobClient or @Recurring.</Empty>
      ) : (
        <ul className="list">
          {next.map((job) => (
            <li key={job.id}>
              <span className="list-main">
                <span className="strong">{job.name}</span>
                <span className="muted small mono">{job.schedule}</span>
              </span>
              <span className="muted small">
                <When at={job.nextRunAt} />
              </span>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
