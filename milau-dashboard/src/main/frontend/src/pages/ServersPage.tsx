import { api } from "../api";
import { AlertIcon, ServerIcon, SucceededIcon } from "../components/Icons";
import { Empty, ErrorNote, Loading, PageHeader, When } from "../components/ui";
import { formatDateTime, formatDuration } from "../format";
import { useLive } from "../live";
import { useAsync, useTick } from "../useAsync";

/** A server that has not been heard from for this long is shown as late. */
const LATE_AFTER_MS = 60_000;

export function ServersPage() {
  const { overview } = useLive();
  const tick = useTick(10_000);
  const servers = useAsync(() => api.servers(), [overview?.servers, tick]);
  const now = Date.now();

  const workers = servers.data?.reduce((sum, server) => sum + server.workerCount, 0) ?? 0;
  return (
    <>
      <PageHeader
        title="Servers"
        subtitle={servers.data ? `${servers.data.length} background job servers, ${workers} workers in all` : "Background job servers"}
      />
      {servers.error ? (
        <ErrorNote error={servers.error} />
      ) : !servers.data ? (
        <Loading />
      ) : servers.data.length === 0 ? (
        <section className="card">
          <Empty icon={<ServerIcon size={28} />} title="No servers are running">
            Jobs wait in their queues until a BackgroundJobServer starts.
          </Empty>
        </section>
      ) : (
        <div className="server-grid">
          {servers.data.map((server) => {
            const silent = now - new Date(server.lastHeartbeatAt).getTime();
            const late = silent > LATE_AFTER_MS;
            return (
              <section key={server.id} className="card server-card">
                <header className="card-header">
                  <div>
                    <h2>{server.name}</h2>
                    <p className="mono muted small">{server.id}</p>
                  </div>
                  <span className={`status ${late ? "status-warning" : "status-good"}`}>
                    {late ? <AlertIcon size={14} /> : <SucceededIcon size={14} />}
                    {late ? "Late" : "Healthy"}
                  </span>
                </header>
                <dl className="facts">
                  <dt>Workers</dt>
                  <dd className="tabular">{server.workerCount}</dd>
                  <dt>Queues</dt>
                  <dd>
                    <span className="labels">
                      {server.queues.map((queue) => (
                        <span key={queue} className="chip queue">
                          {queue}
                        </span>
                      ))}
                    </span>
                  </dd>
                  <dt>Up for</dt>
                  <dd title={`Since ${formatDateTime(server.firstHeartbeatAt)}`}>
                    {formatDuration(now - new Date(server.firstHeartbeatAt).getTime())}
                  </dd>
                  <dt>Last heartbeat</dt>
                  <dd>
                    <When at={server.lastHeartbeatAt} />
                  </dd>
                </dl>
              </section>
            );
          })}
        </div>
      )}
    </>
  );
}
