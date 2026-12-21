import { useEffect, useState } from "react";

// Routing uses the URL's fragment, so every page is served by the dashboard's index.html.

export type Route =
  | { page: "overview" }
  | { page: "jobs"; state: string; params: URLSearchParams }
  | { page: "job"; id: string }
  | { page: "recurring"; params: URLSearchParams }
  | { page: "servers" }
  | { page: "missing"; path: string };

export function parse(hash: string): Route {
  const raw = hash.replace(/^#/, "") || "/";
  const [path = "/", query = ""] = raw.split("?", 2);
  const params = new URLSearchParams(query);
  const parts = path.split("/").filter(Boolean).map(decodeURIComponent);
  if (parts.length === 0) return { page: "overview" };
  if (parts[0] === "jobs" && parts.length <= 2) return { page: "jobs", state: (parts[1] ?? "ENQUEUED").toUpperCase(), params };
  if (parts[0] === "job" && parts.length === 2 && parts[1]) return { page: "job", id: parts[1] };
  if (parts[0] === "recurring" && parts.length === 1) return { page: "recurring", params };
  if (parts[0] === "servers" && parts.length === 1) return { page: "servers" };
  return { page: "missing", path };
}

export function useRoute(): Route {
  const [route, setRoute] = useState(() => parse(window.location.hash));
  useEffect(() => {
    const onChange = () => {
      setRoute(parse(window.location.hash));
      window.scrollTo(0, 0);
    };
    window.addEventListener("hashchange", onChange);
    return () => window.removeEventListener("hashchange", onChange);
  }, []);
  return route;
}

export function href(path: string, params?: Record<string, string | number | undefined>): string {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(params ?? {})) {
    if (value !== undefined) query.set(key, String(value));
  }
  const text = query.toString();
  return "#" + path + (text ? "?" + text : "");
}

export function navigate(path: string, params?: Record<string, string | number | undefined>) {
  window.location.hash = href(path, params).slice(1);
}
