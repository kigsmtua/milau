import { Fragment, useEffect, useLayoutEffect, useRef, useState } from "react";
import { api, type JobState, type JobUpdate, type LogLine, type Progress } from "../api";
import { formatClock, formatDateTime, formatNumber } from "../format";
import { useLive } from "../live";
import { CopyButton, ErrorNote, Loading, When } from "./ui";

/** The most lines the server keeps, and so the most shown. */
const MAX_LINES = 1000;

export interface JobLogState {
  /** The log's lines, oldest first, or null while they load. */
  lines: LogLine[] | null;
  error: unknown;
}

/**
 * Loads a job's log, then follows the job on the event stream: new lines are added as they come, and
 * every update is passed on.
 */
export function useJobLog(id: string, onUpdate: (update: JobUpdate) => void): JobLogState {
  const { followJob } = useLive();
  const [state, setState] = useState<JobLogState>({ lines: null, error: undefined });

  useEffect(() => {
    let current = true;
    let unfollow = () => {};
    setState({ lines: null, error: undefined });
    const follow = (loaded: LogLine[]) => {
      unfollow = followJob(id, loaded.at(-1)?.sequence ?? 0, (update) => {
        setState((previous) => ({ lines: append(previous.lines ?? [], update.lines), error: undefined }));
        onUpdate(update);
      });
    };
    api.log(id, 0).then(
      ({ lines }) => {
        if (!current) return;
        setState({ lines, error: undefined });
        follow(lines);
      },
      (error: unknown) => {
        if (!current) return;
        setState({ lines: null, error });
        follow([]); // the stream brings the whole log once the server can read it again
      },
    );
    return () => {
      current = false;
      unfollow();
    };
  }, [id, followJob, onUpdate]);

  return state;
}

/** Adds the lines not there yet: a reconnected stream may repeat some. */
function append(lines: LogLine[], added: LogLine[]): LogLine[] {
  const last = lines.at(-1)?.sequence ?? 0;
  const fresh = added.filter((line) => line.sequence > last);
  return fresh.length === 0 ? lines : [...lines, ...fresh].slice(-MAX_LINES);
}

export function ProgressBar({ progress, state }: { progress: Progress; state: JobState }) {
  const { done, total, percent, at } = progress;
  return (
    <section className={`card progress-card state-${state.toLowerCase()}`}>
      <div className="progress-head">
        <h2>Progress</h2>
        <span className="strong tabular">{percent}%</span>
        {total !== 100 && (
          <span className="muted tabular">
            {formatNumber(done)} of {formatNumber(total)}
          </span>
        )}
        <span className="muted small">
          reported <When at={at} />
        </span>
      </div>
      <div
        className="progress-track"
        role="progressbar"
        aria-label="Job progress"
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={percent}
      >
        <div className="progress-fill" style={{ width: `${percent}%` }} />
      </div>
    </section>
  );
}

export function JobLogCard({ log, running }: { log: JobLogState; running: boolean }) {
  const { lines, error } = log;
  const box = useRef<HTMLDivElement>(null);
  const atEnd = useRef(true);

  // Keep the newest line in view, unless the reader has scrolled up.
  useLayoutEffect(() => {
    if (box.current && atEnd.current) box.current.scrollTop = box.current.scrollHeight;
  }, [lines]);

  const dropped = lines?.length ? lines[0]!.sequence - 1 : 0;
  const attempts = new Set(lines?.map((line) => line.attempt)).size;
  return (
    <section className="card">
      <header className="card-header">
        <div className="log-title">
          <h2>Log</h2>
          {lines && lines.length > 0 && (
            <span className="muted small">{lines.length === 1 ? "1 line" : `${formatNumber(lines.length)} lines`}</span>
          )}
        </div>
        {lines && lines.length > 0 && <CopyButton text={lines.map(asText).join("\n")} label="Copy the log" />}
      </header>
      {error && !lines ? (
        <ErrorNote error={error} />
      ) : !lines ? (
        <Loading />
      ) : lines.length === 0 ? (
        <p className="muted">{running ? "This job has not logged anything yet." : "This job logged nothing."}</p>
      ) : (
        <div
          ref={box}
          className="log"
          role="log"
          aria-label="Job log"
          tabIndex={0}
          onScroll={({ currentTarget: el }) => {
            atEnd.current = el.scrollHeight - el.scrollTop - el.clientHeight < 24;
          }}
        >
          {dropped > 0 && (
            <p className="log-note">
              {dropped === 1 ? "1 earlier line was" : `${formatNumber(dropped)} earlier lines were`} dropped: a job
              keeps its latest {formatNumber(MAX_LINES)}.
            </p>
          )}
          {lines.map((line, index) => (
            <Fragment key={line.sequence}>
              {attempts > 1 && line.attempt !== lines[index - 1]?.attempt && (
                <p className="log-attempt">Attempt {line.attempt}</p>
              )}
              <div className={`log-line log-${line.level.toLowerCase()}`}>
                <time dateTime={line.at} title={formatDateTime(line.at)}>
                  {formatClock(line.at)}
                </time>
                <span className="log-level">{line.level}</span>
                <span className="log-message">{line.message}</span>
              </div>
            </Fragment>
          ))}
        </div>
      )}
    </section>
  );
}

const asText = (line: LogLine) => `${line.at} ${line.level} ${line.message}`;
