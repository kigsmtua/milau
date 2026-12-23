import { createContext, useCallback, useContext, useEffect, useRef, useState } from "react";
import { eventsUrl, type JobUpdate, type Overview } from "./api";

/** A reading of the counts, kept for the live chart. */
export interface Sample {
  at: number;
  enqueued: number;
  processing: number;
}

export interface Live {
  /** The latest counts, or null before the first event. */
  overview: Overview | null;
  /** Whether the event stream is open. */
  connected: boolean;
  /** One sample per tick while the page is open, oldest first. */
  samples: Sample[];
  /**
   * Follows a job on the event stream, from after a line of its log, until the returned function is
   * called. One job is followed at a time.
   */
  followJob: (id: string, after: number, onUpdate: (update: JobUpdate) => void) => () => void;
}

export const SAMPLE_INTERVAL_MS = 2000;
export const SAMPLE_WINDOW = 150; // five minutes

export const LiveContext = createContext<Live>({ overview: null, connected: false, samples: [], followJob: () => () => {} });

export function useLive(): Live {
  return useContext(LiveContext);
}

/**
 * Opens the server-sent event stream of overview counts, and reopens it to follow a job. The browser
 * reconnects by itself when the stream drops; the counts are sampled every tick so the chart has an
 * even time axis.
 */
export function useLiveSource(): Live {
  const [overview, setOverview] = useState<Overview | null>(null);
  const [connected, setConnected] = useState(false);
  const [samples, setSamples] = useState<Sample[]>([]);
  const [followed, setFollowed] = useState<{ id: string; after: number } | null>(null);
  const onJobUpdate = useRef<((update: JobUpdate) => void) | null>(null);

  const followJob = useCallback((id: string, after: number, onUpdate: (update: JobUpdate) => void) => {
    onJobUpdate.current = onUpdate;
    setFollowed({ id, after });
    return () => {
      if (onJobUpdate.current === onUpdate) {
        onJobUpdate.current = null;
        setFollowed(null);
      }
    };
  }, []);

  useEffect(() => {
    const source = new EventSource(eventsUrl(followed));
    source.onopen = () => setConnected(true);
    source.onerror = () => setConnected(false);
    source.addEventListener("overview", (event) => {
      setConnected(true);
      setOverview(JSON.parse((event as MessageEvent<string>).data) as Overview);
    });
    source.addEventListener("job", (event) => {
      const update = JSON.parse((event as MessageEvent<string>).data) as JobUpdate;
      if (update.id === followed?.id) onJobUpdate.current?.(update);
    });
    return () => source.close();
  }, [followed]);

  useEffect(() => {
    if (!overview) return;
    const take = () =>
      setSamples((previous) =>
        [...previous, { at: Date.now(), enqueued: overview.jobs.ENQUEUED, processing: overview.jobs.PROCESSING }].slice(
          -SAMPLE_WINDOW,
        ),
      );
    take();
    const timer = window.setInterval(take, SAMPLE_INTERVAL_MS);
    return () => window.clearInterval(timer);
  }, [overview]);

  return { overview, connected, samples, followJob };
}
