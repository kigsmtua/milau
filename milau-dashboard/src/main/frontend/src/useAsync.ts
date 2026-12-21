import { useCallback, useEffect, useRef, useState } from "react";

export interface AsyncState<T> {
  data: T | undefined;
  error: unknown;
  loading: boolean;
  reload: () => void;
}

/**
 * Loads data and loads it again whenever a dependency changes or {@code reload} is called. While it
 * reloads it keeps showing the previous data, so live refreshes do not flash.
 */
export function useAsync<T>(load: () => Promise<T>, deps: unknown[]): AsyncState<T> {
  const [data, setData] = useState<T>();
  const [error, setError] = useState<unknown>();
  const [loading, setLoading] = useState(true);
  const [generation, setGeneration] = useState(0);
  const latest = useRef(0);

  useEffect(() => {
    const call = ++latest.current;
    setLoading(true);
    load().then(
      (result) => {
        if (call === latest.current) {
          setData(result);
          setError(undefined);
          setLoading(false);
        }
      },
      (failure: unknown) => {
        if (call === latest.current) {
          setError(failure);
          setLoading(false);
        }
      },
    );
  }, [...deps, generation]);

  const reload = useCallback(() => setGeneration((n) => n + 1), []);
  return { data, error, loading, reload };
}

/** A number that goes up every {@code intervalMs}: a dependency that makes {@link useAsync} reload on a timer. */
export function useTick(intervalMs: number): number {
  const [tick, setTick] = useState(0);
  useEffect(() => {
    const timer = window.setInterval(() => setTick((n) => n + 1), intervalMs);
    return () => window.clearInterval(timer);
  }, [intervalMs]);
  return tick;
}
