// Entry point for `console.html`: the sole console module that touches the
// `chrome` global (`chrome.storage.local`, `chrome.storage.onChanged`, and
// `chrome.runtime.sendMessage`). Bundles Bulma v1 plus minimal CodeMirror CSS.

import "bulma/css/bulma.min.css";
import "./console.css";

import { render } from "preact";
import { useCallback, useEffect, useState } from "preact/hooks";

import {
  HISTORY_STORAGE_KEY,
  type HistoryEntry,
  parseStoredHistory,
} from "../extension/history.ts";
import type {
  ConsoleMessage,
  ConsoleReply,
} from "../extension/service-worker.ts";
import {
  PROTOCOL_VERSION,
  type QuerySuccess,
  type Request,
} from "../protocol/index.ts";
import {
  reopenTabRequest,
  STARTER_TEMPLATES,
  toCliCommand,
  toJsonl,
} from "./actions.ts";
import { JsonEditor, validateDraftText } from "./editor.tsx";
import { ActivityFeed } from "./feed.tsx";
import type { FeedFilter } from "./model.ts";
import { TreeInspector } from "./tree.tsx";

type ViewTab = "workbench" | "tree";

type Toast = {
  readonly kind: "info" | "error";
  readonly text: string;
};

const sendConsoleMessage = (message: ConsoleMessage): Promise<ConsoleReply> =>
  new Promise((resolve) => {
    chrome.runtime.sendMessage(message, (reply: unknown) => {
      const err = chrome.runtime.lastError;
      if (err !== undefined && err !== null) {
        resolve({ ok: false, error: err.message ?? "runtime error" });
        return;
      }
      if (typeof reply === "object" && reply !== null && "ok" in reply) {
        resolve(reply as ConsoleReply);
        return;
      }
      resolve({ ok: false, error: "empty reply from service worker" });
    });
  });

const initialDraft = JSON.stringify(
  STARTER_TEMPLATES[0]?.request ?? {
    protocol: PROTOCOL_VERSION,
    command: "query",
    depth: "tabs",
  },
  null,
  2,
);

const ConsoleApp = () => {
  const [view, setView] = useState<ViewTab>("workbench");
  const [entries, setEntries] = useState<readonly HistoryEntry[]>([]);
  const [loadingHistory, setLoadingHistory] = useState(true);
  const [draft, setDraft] = useState(initialDraft);
  const [filter, setFilter] = useState<FeedFilter>("all");
  const [search, setSearch] = useState("");
  const [busy, setBusy] = useState(false);
  const [toast, setToast] = useState<Toast | null>(null);
  const [clearArmed, setClearArmed] = useState(false);
  const [nowMs, setNowMs] = useState(() => Date.now());
  const [tree, setTree] = useState<QuerySuccess | null>(null);
  const [treeLoading, setTreeLoading] = useState(false);
  const [treeError, setTreeError] = useState<string | null>(null);

  const flash = useCallback((kind: Toast["kind"], text: string): void => {
    setToast({ kind, text });
  }, []);

  useEffect(() => {
    let active = true;
    chrome.storage.local.get(HISTORY_STORAGE_KEY).then(
      (stored) => {
        if (active) {
          setEntries(parseStoredHistory(stored[HISTORY_STORAGE_KEY]));
          setLoadingHistory(false);
        }
      },
      (error: unknown) => {
        if (active) {
          setLoadingHistory(false);
          flash(
            "error",
            `Failed to read history: ${error instanceof Error ? error.message : String(error)}`,
          );
        }
      },
    );

    const onChanged = (
      changes: { readonly [key: string]: chrome.storage.StorageChange },
      areaName: string,
    ): void => {
      if (areaName !== "local") {
        return;
      }
      const change = changes[HISTORY_STORAGE_KEY];
      if (change !== undefined) {
        setEntries(parseStoredHistory(change.newValue));
        setNowMs(Date.now());
      }
    };
    chrome.storage.onChanged.addListener(onChanged);

    const timer = window.setInterval(() => setNowMs(Date.now()), 15_000);
    return () => {
      active = false;
      chrome.storage.onChanged.removeListener(onChanged);
      window.clearInterval(timer);
    };
  }, [flash]);

  const executeRequest = useCallback(
    async (request: Request): Promise<ConsoleReply> => {
      setBusy(true);
      setClearArmed(false);
      try {
        const reply = await sendConsoleMessage({ type: "execute", request });
        if (!reply.ok) {
          flash("error", reply.error);
        } else if ("response" in reply) {
          if (!reply.response.ok) {
            flash(
              "error",
              `${reply.response.error.code}: ${reply.response.error.message}`,
            );
          } else {
            flash("info", `Executed ${reply.response.command} successfully.`);
          }
        }
        return reply;
      } finally {
        setBusy(false);
      }
    },
    [flash],
  );

  const refreshTree = useCallback(async (): Promise<void> => {
    setTreeLoading(true);
    setTreeError(null);
    const reply = await sendConsoleMessage({
      type: "execute",
      request: {
        protocol: PROTOCOL_VERSION,
        command: "query",
        depth: "tabs",
        meta: { caller: "console", reason: "Refresh live tree inspector" },
      },
    });
    setTreeLoading(false);
    if (!reply.ok) {
      setTreeError(reply.error);
      return;
    }
    if (!("response" in reply)) {
      setTreeError("Unexpected reply from service worker.");
      return;
    }
    if (!reply.response.ok) {
      setTreeError(
        `${reply.response.error.code}: ${reply.response.error.message}`,
      );
      return;
    }
    if (reply.response.command === "query") {
      setTree(reply.response);
      setNowMs(Date.now());
    }
  }, []);

  useEffect(() => {
    if (view === "tree" && tree === null && !treeLoading) {
      void refreshTree();
    }
  }, [view, tree, treeLoading, refreshTree]);

  const validation = validateDraftText(draft);

  const runDraft = useCallback((): void => {
    const checked = validateDraftText(draft);
    if (!checked.ok) {
      flash("error", checked.message);
      return;
    }
    void executeRequest(checked.request);
  }, [draft, executeRequest, flash]);

  const copyToClipboard = useCallback(
    (text: string, label: string): void => {
      navigator.clipboard.writeText(text).then(
        () => flash("info", `Copied ${label} to clipboard.`),
        (error: unknown) =>
          flash(
            "error",
            `Clipboard write failed: ${error instanceof Error ? error.message : String(error)}`,
          ),
      );
    },
    [flash],
  );

  const exportJsonl = useCallback((): void => {
    const content = toJsonl(entries);
    const blob = new Blob([content], { type: "application/x-ndjson" });
    const url = URL.createObjectURL(blob);
    const anchor = document.createElement("a");
    anchor.href = url;
    anchor.download = "declarative-tab-groups-history.jsonl";
    anchor.click();
    URL.revokeObjectURL(url);
    flash("info", `Exported ${entries.length} entries as JSONL.`);
  }, [entries, flash]);

  const clearHistory = useCallback(async (): Promise<void> => {
    if (!clearArmed) {
      setClearArmed(true);
      return;
    }
    setClearArmed(false);
    const reply = await sendConsoleMessage({ type: "clear-history" });
    if (!reply.ok) {
      flash("error", reply.error);
      return;
    }
    setEntries([]);
    flash("info", "Cleared command history.");
  }, [clearArmed, flash]);

  const loadIntoEditor = useCallback(
    (request: Request): void => {
      setDraft(JSON.stringify(request, null, 2));
      setView("workbench");
      flash("info", "Loaded request into editor.");
    },
    [flash],
  );

  return (
    <div>
      <nav class="navbar has-shadow" aria-label="Console navigation">
        <div class="navbar-brand">
          <div class="navbar-item">
            <strong class="is-family-monospace mr-2">
              declarative-tab-groups
            </strong>
            <span class="tag is-light">protocol {PROTOCOL_VERSION}</span>
          </div>
        </div>

        <div class="navbar-menu is-active">
          <div class="navbar-start">
            <div class="navbar-item">
              <div class="buttons has-addons">
                <button
                  type="button"
                  class={`button is-small${view === "workbench" ? " is-link is-selected" : ""}`}
                  onClick={() => setView("workbench")}
                >
                  Workbench &amp; Feed
                </button>
                <button
                  type="button"
                  class={`button is-small${view === "tree" ? " is-link is-selected" : ""}`}
                  onClick={() => setView("tree")}
                >
                  Live Tree
                </button>
              </div>
            </div>
          </div>

          <div class="navbar-end">
            <div class="navbar-item">
              <div class="buttons are-small">
                <button
                  type="button"
                  class="button is-light"
                  disabled={entries.length === 0}
                  onClick={exportJsonl}
                >
                  Export JSONL
                </button>
                <button
                  type="button"
                  class={`button${clearArmed ? " is-danger" : " is-light"}`}
                  disabled={entries.length === 0 || busy}
                  onClick={() => void clearHistory()}
                >
                  {clearArmed ? "Confirm clear history" : "Clear history"}
                </button>
                {clearArmed ? (
                  <button
                    type="button"
                    class="button is-light"
                    onClick={() => setClearArmed(false)}
                  >
                    Cancel
                  </button>
                ) : null}
              </div>
            </div>
          </div>
        </div>
      </nav>

      {toast !== null ? (
        <div class="container is-fluid pt-3">
          <div
            class={`notification is-light py-2 px-4${toast.kind === "error" ? " is-danger" : " is-info"}`}
            role="status"
          >
            <button
              type="button"
              class="delete"
              aria-label="Dismiss"
              onClick={() => setToast(null)}
            />
            {toast.text}
          </div>
        </div>
      ) : null}

      {view === "workbench" ? (
        <main class="section py-4">
          <div class="container is-fluid">
            <div class="columns is-desktop">
              <div class="column is-5-desktop">
                <section class="box" aria-label="Command editor">
                  <div class="level is-mobile mb-3">
                    <div class="level-left">
                      <h2 class="title is-5 mb-0">Command editor</h2>
                    </div>
                    <div class="level-right">
                      <button
                        type="button"
                        class={`button is-primary is-small${busy ? " is-loading" : ""}`}
                        disabled={busy || !validation.ok}
                        onClick={runDraft}
                      >
                        Run request
                      </button>
                    </div>
                  </div>

                  <div class="buttons are-small mb-3">
                    {STARTER_TEMPLATES.map((tpl) => (
                      <button
                        key={tpl.id}
                        type="button"
                        class="button is-light"
                        onClick={() =>
                          setDraft(JSON.stringify(tpl.request, null, 2))
                        }
                      >
                        {tpl.label}
                      </button>
                    ))}
                  </div>

                  <div class="mb-3">
                    <JsonEditor
                      value={draft}
                      onChange={setDraft}
                      onExecute={runDraft}
                    />
                  </div>

                  <div
                    class={`notification is-light py-2 px-3 mb-3 is-family-monospace is-size-7${validation.ok ? " is-success" : " is-danger"}`}
                  >
                    {validation.ok
                      ? `Valid protocol ${PROTOCOL_VERSION} ${validation.request.command} request`
                      : validation.message}
                  </div>

                  <div class="level is-mobile">
                    <div class="level-left">
                      <span class="has-text-grey is-size-7">
                        Press <kbd>Cmd</kbd>+<kbd>Enter</kbd> to execute.
                      </span>
                    </div>
                    <div class="level-right">
                      <div class="buttons are-small">
                        <button
                          type="button"
                          class="button is-light"
                          disabled={!validation.ok}
                          onClick={() => {
                            if (validation.ok) {
                              copyToClipboard(
                                JSON.stringify(validation.request, null, 2),
                                "JSON",
                              );
                            }
                          }}
                        >
                          Copy JSON
                        </button>
                        <button
                          type="button"
                          class="button is-light"
                          disabled={!validation.ok}
                          onClick={() => {
                            if (validation.ok) {
                              copyToClipboard(
                                toCliCommand(validation.request),
                                "CLI",
                              );
                            }
                          }}
                        >
                          Copy CLI
                        </button>
                      </div>
                    </div>
                  </div>
                </section>
              </div>

              <div class="column is-7-desktop">
                <ActivityFeed
                  entries={entries}
                  loading={loadingHistory}
                  nowMs={nowMs}
                  filter={filter}
                  search={search}
                  busy={busy}
                  onFilterChange={setFilter}
                  onSearchChange={setSearch}
                  onRerun={(req) => void executeRequest(req)}
                  onDryRun={(req) => void executeRequest(req)}
                  onEditCopy={loadIntoEditor}
                  onCopyJson={(req) =>
                    copyToClipboard(JSON.stringify(req, null, 2), "JSON")
                  }
                  onCopyCli={(req) => copyToClipboard(toCliCommand(req), "CLI")}
                  onReopenTab={(url, title) =>
                    void executeRequest(reopenTabRequest(url, title))
                  }
                />
              </div>
            </div>
          </div>
        </main>
      ) : (
        <TreeInspector
          tree={tree}
          loading={treeLoading}
          error={treeError}
          nowMs={nowMs}
          onRefresh={() => void refreshTree()}
          onInsertSnippet={loadIntoEditor}
        />
      )}
    </div>
  );
};

const root = document.getElementById("root");
if (root !== null) {
  render(<ConsoleApp />, root);
}
