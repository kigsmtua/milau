import { createContext, useContext, useEffect, useState } from "react";
import { api, STATES, type DashboardInfo } from "./api";
import { FeedbackProvider } from "./components/Feedback";
import {
  LockIcon,
  MenuIcon,
  MoonIcon,
  OverviewIcon,
  RecurringIcon,
  ServerIcon,
  STATE_ICONS,
  SunIcon,
} from "./components/Icons";
import { ErrorNote, Loading } from "./components/ui";
import { formatCompact, STATE_LABELS } from "./format";
import { LiveContext, useLive, useLiveSource } from "./live";
import { JobDetailPage } from "./pages/JobDetailPage";
import { JobsPage } from "./pages/JobsPage";
import { OverviewPage } from "./pages/OverviewPage";
import { RecurringJobsPage } from "./pages/RecurringJobsPage";
import { ServersPage } from "./pages/ServersPage";
import { href, useRoute, type Route } from "./router";

const InfoContext = createContext<DashboardInfo>({ apiVersion: "v1", readOnly: true, recurringJobs: false, user: null });
export const useInfo = () => useContext(InfoContext);

type Theme = "light" | "dark";

function useTheme(): [Theme, () => void] {
  const [theme, setTheme] = useState<Theme>(() => {
    const stored = localStorage.getItem("milau-theme");
    if (stored === "light" || stored === "dark") return stored;
    return window.matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light";
  });
  useEffect(() => {
    document.documentElement.dataset.theme = theme;
  }, [theme]);
  const toggle = () =>
    setTheme((current) => {
      const next = current === "dark" ? "light" : "dark";
      localStorage.setItem("milau-theme", next);
      return next;
    });
  return [theme, toggle];
}

export function App() {
  const [info, setInfo] = useState<DashboardInfo>();
  const [error, setError] = useState<unknown>();
  const live = useLiveSource();

  useEffect(() => {
    api.info().then(setInfo, setError);
  }, []);

  if (error) {
    return (
      <div className="boot">
        <ErrorNote error={error} />
      </div>
    );
  }
  if (!info) {
    return (
      <div className="boot">
        <Loading />
      </div>
    );
  }
  return (
    <InfoContext.Provider value={info}>
      <LiveContext.Provider value={live}>
        <FeedbackProvider>
          <Shell />
        </FeedbackProvider>
      </LiveContext.Provider>
    </InfoContext.Provider>
  );
}

function Shell() {
  const route = useRoute();
  const info = useInfo();
  const [theme, toggleTheme] = useTheme();
  const [menuOpen, setMenuOpen] = useState(false);
  useEffect(() => setMenuOpen(false), [route]);
  useEffect(() => {
    document.title = `${pageTitle(route)} · Milau`;
  }, [route]);

  return (
    <div className={`shell ${menuOpen ? "menu-open" : ""}`}>
      <aside className="sidebar">
        <a className="brand" href="#/">
          <Logo />
          <span>Milau</span>
        </a>
        <Navigation route={route} />
      </aside>
      <div className="main">
        <header className="topbar">
          <button
            type="button"
            className="icon-button menu-button"
            aria-label="Menu"
            aria-expanded={menuOpen}
            onClick={() => setMenuOpen((open) => !open)}
          >
            <MenuIcon />
          </button>
          <LiveIndicator />
          <div className="topbar-end">
            {info.readOnly && (
              <span className="pill" title="Changes are turned off for this dashboard">
                <LockIcon size={14} /> Read-only
              </span>
            )}
            {info.user && <span className="muted user">{info.user}</span>}
            <button
              type="button"
              className="icon-button"
              aria-label={theme === "dark" ? "Use the light theme" : "Use the dark theme"}
              title={theme === "dark" ? "Light theme" : "Dark theme"}
              onClick={toggleTheme}
            >
              {theme === "dark" ? <SunIcon /> : <MoonIcon />}
            </button>
          </div>
        </header>
        <main className="content">
          <Page route={route} />
        </main>
      </div>
      <div className="scrim" onClick={() => setMenuOpen(false)} />
    </div>
  );
}

function Page({ route }: { route: Route }) {
  switch (route.page) {
    case "overview":
      return <OverviewPage />;
    case "jobs":
      return <JobsPage state={route.state} params={route.params} />;
    case "job":
      return <JobDetailPage id={route.id} />;
    case "recurring":
      return <RecurringJobsPage params={route.params} />;
    case "servers":
      return <ServersPage />;
    case "missing":
      return <ErrorNote error={`There is no page at ${route.path}.`} />;
  }
}

function pageTitle(route: Route): string {
  switch (route.page) {
    case "overview":
      return "Overview";
    case "jobs":
      return `${STATE_LABELS[route.state] ?? route.state} jobs`;
    case "job":
      return "Job";
    case "recurring":
      return "Recurring jobs";
    case "servers":
      return "Servers";
    case "missing":
      return "Not found";
  }
}

function Navigation({ route }: { route: Route }) {
  const { overview } = useLive();
  const info = useInfo();
  const current = (page: string, state?: string) =>
    route.page === page && (state === undefined || (route.page === "jobs" && route.state === state)) ? "page" : undefined;
  const count = (value: number | null | undefined) =>
    value === undefined || value === null ? null : <span className="count tabular">{formatCompact(value)}</span>;

  return (
    <nav className="nav" aria-label="Dashboard">
      <a href="#/" aria-current={current("overview")}>
        <OverviewIcon /> Overview
      </a>
      <p className="nav-heading">Jobs</p>
      {STATES.map((state) => {
        const StateIcon = STATE_ICONS[state]!;
        return (
          <a key={state} href={href(`/jobs/${state}`)} aria-current={current("jobs", state)} className={`nav-state state-${state.toLowerCase()}`}>
            <StateIcon /> {STATE_LABELS[state]}
            {count(overview?.jobs[state])}
          </a>
        );
      })}
      <p className="nav-heading">Cluster</p>
      {info.recurringJobs && (
        <a href="#/recurring" aria-current={current("recurring")}>
          <RecurringIcon /> Recurring jobs {count(overview?.recurringJobs)}
        </a>
      )}
      <a href="#/servers" aria-current={current("servers")}>
        <ServerIcon /> Servers {count(overview?.servers)}
      </a>
    </nav>
  );
}

function LiveIndicator() {
  const { connected } = useLive();
  return (
    <span className={`live ${connected ? "on" : "off"}`} title={connected ? "Counts update live" : "Reconnecting…"}>
      <span className="live-dot" aria-hidden="true" />
      {connected ? "Live" : "Reconnecting…"}
    </span>
  );
}

function Logo() {
  // A cable-stayed bridge: two pylons over a deck.
  return (
    <svg width="26" height="26" viewBox="0 0 32 32" aria-hidden="true" className="logo">
      <rect width="32" height="32" rx="8" fill="var(--accent)" />
      <path
        d="M10 7v17M22 7v17M4 21h24M10 9 4 21M10 9l6 12M22 9l-6 12M22 9l6 12"
        stroke="#fff"
        strokeWidth="1.8"
        strokeLinecap="round"
        fill="none"
      />
    </svg>
  );
}
