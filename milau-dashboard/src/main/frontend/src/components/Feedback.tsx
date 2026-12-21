import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from "react";

// Confirmation dialogs and toasts, for every page.

interface ConfirmOptions {
  title: string;
  body: ReactNode;
  confirm: string;
  danger?: boolean;
}

type ToastKind = "success" | "error" | "info";

interface Toast {
  id: number;
  kind: ToastKind;
  text: string;
}

interface Feedback {
  confirm: (options: ConfirmOptions) => Promise<boolean>;
  toast: (text: string, kind?: ToastKind) => void;
}

const FeedbackContext = createContext<Feedback>({
  confirm: async () => false,
  toast: () => undefined,
});

export const useFeedback = () => useContext(FeedbackContext);

export function FeedbackProvider({ children }: { children: ReactNode }) {
  const [pending, setPending] = useState<(ConfirmOptions & { resolve: (ok: boolean) => void }) | null>(null);
  const [toasts, setToasts] = useState<Toast[]>([]);
  const dialog = useRef<HTMLDialogElement>(null);
  const nextId = useRef(0);

  const confirm = useCallback(
    (options: ConfirmOptions) => new Promise<boolean>((resolve) => setPending({ ...options, resolve })),
    [],
  );

  const toast = useCallback((text: string, kind: ToastKind = "success") => {
    const id = nextId.current++;
    setToasts((current) => [...current, { id, kind, text }]);
    window.setTimeout(() => setToasts((current) => current.filter((t) => t.id !== id)), kind === "error" ? 8000 : 4000);
  }, []);

  useEffect(() => {
    if (pending && dialog.current && !dialog.current.open) dialog.current.showModal();
  }, [pending]);

  const settle = (ok: boolean) => {
    pending?.resolve(ok);
    dialog.current?.close();
    setPending(null);
  };

  return (
    <FeedbackContext.Provider value={{ confirm, toast }}>
      {children}
      <dialog ref={dialog} className="dialog" onCancel={() => settle(false)} aria-labelledby="dialog-title">
        {pending && (
          <form
            method="dialog"
            onSubmit={(event) => {
              event.preventDefault();
              settle(true);
            }}
          >
            <h2 id="dialog-title">{pending.title}</h2>
            <div className="dialog-body">{pending.body}</div>
            <div className="dialog-actions">
              <button type="button" className="button" onClick={() => settle(false)}>
                Cancel
              </button>
              <button type="submit" className={`button ${pending.danger ? "danger" : "primary"}`} autoFocus>
                {pending.confirm}
              </button>
            </div>
          </form>
        )}
      </dialog>
      <div className="toasts" role="status" aria-live="polite">
        {toasts.map((t) => (
          <div key={t.id} className={`toast toast-${t.kind}`}>
            {t.text}
          </div>
        ))}
      </div>
    </FeedbackContext.Provider>
  );
}
