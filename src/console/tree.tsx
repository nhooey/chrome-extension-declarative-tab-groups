// Live browser tree inspector styled with Bulma v1 components.

import type {
  ProjectedGroup,
  ProjectedTab,
  ProjectedWindow,
  QuerySuccess,
  Request,
} from "../protocol/index.ts";
import { snippetForNode, type TreeNodeSnippetTarget } from "./actions.ts";
import { formatIdleAge, formatRelativeAge } from "./model.ts";

const isHttpUrl = (url: string): boolean =>
  url.startsWith("http://") || url.startsWith("https://");

export type TreeInspectorProps = {
  readonly tree: QuerySuccess | null;
  readonly loading: boolean;
  readonly error: string | null;
  readonly nowMs: number;
  readonly onRefresh: () => void;
  readonly onInsertSnippet: (request: Request) => void;
};

const isProjectedGroup = (
  item: ProjectedGroup | ProjectedTab,
): item is ProjectedGroup =>
  item.kind === "group" || "tabs" in item || "collapsed" in item;

export const TreeInspector = ({
  tree,
  loading,
  error,
  nowMs,
  onRefresh,
  onInsertSnippet,
}: TreeInspectorProps) => {
  const emitSnippet = (target: TreeNodeSnippetTarget): void => {
    const snippet = snippetForNode(target);
    if (snippet !== null) {
      onInsertSnippet(snippet);
    }
  };

  const renderTab = (tab: ProjectedTab, inGroup: boolean, idx: number) => {
    const idleLabel = formatIdleAge(tab.lastAccessed, nowMs);
    const url = tab.url ?? "";
    return (
      <div
        class="panel-block is-justify-content-space-between is-flex-wrap-wrap is-gap-2"
        key={tab.id ?? `tab-${idx}`}
      >
        <div class="is-flex is-align-items-center is-flex-wrap-wrap is-gap-1 is-size-7">
          <span class="tag is-light is-family-monospace">
            tab #{tab.id ?? "?"}
          </span>
          {isHttpUrl(url) ? (
            <a
              class="dtg-truncate"
              href={url}
              target="_blank"
              rel="noopener noreferrer"
              title={url}
            >
              {tab.title !== undefined && tab.title !== "" ? tab.title : url}
            </a>
          ) : (
            <span class="dtg-truncate" title={url}>
              {tab.title !== undefined && tab.title !== "" ? tab.title : url}
            </span>
          )}
          {tab.active === true ? (
            <span class="tag is-success is-light">active</span>
          ) : null}
          {tab.discarded === true ? (
            <span class="tag is-info is-light">discarded</span>
          ) : null}
          {tab.frozen === true ? (
            <span class="tag is-light">frozen</span>
          ) : null}
          {tab.pinned === true ? (
            <span class="tag is-light">pinned</span>
          ) : null}
          {tab.audible === true ? (
            <span class="tag is-warning is-light">audible</span>
          ) : null}
          {tab.muted === true ? <span class="tag is-light">muted</span> : null}
          {idleLabel !== null ? (
            <span class="tag is-light is-family-monospace">{idleLabel}</span>
          ) : null}
        </div>
        <div class="buttons are-small mb-0">
          {tab.active !== true && tab.discarded !== true ? (
            <button
              type="button"
              class="button is-light"
              onClick={() =>
                emitSnippet({ kind: "tab", tab, action: "discard" })
              }
            >
              Discard
            </button>
          ) : null}
          {inGroup ? (
            <button
              type="button"
              class="button is-light"
              onClick={() =>
                emitSnippet({ kind: "tab", tab, action: "ungroup" })
              }
            >
              Ungroup
            </button>
          ) : null}
          <button
            type="button"
            class="button is-light"
            onClick={() => emitSnippet({ kind: "tab", tab, action: "close" })}
          >
            Close
          </button>
          <button
            type="button"
            class="button is-light"
            onClick={() => emitSnippet({ kind: "tab", tab, action: "query" })}
          >
            Query
          </button>
        </div>
      </div>
    );
  };

  const renderGroup = (group: ProjectedGroup, idx: number) => (
    <div class="message is-link mb-3" key={group.id ?? `group-${idx}`}>
      <div class="message-header is-flex-wrap-wrap is-gap-2 py-2">
        <div class="is-flex is-align-items-center is-flex-wrap-wrap is-gap-1">
          <span class="tag is-family-monospace">group #{group.id ?? "?"}</span>
          <span>{group.title ?? "(untitled)"}</span>
          {group.color !== undefined ? (
            <span class="tag is-light">{group.color}</span>
          ) : null}
          {group.collapsed === true ? (
            <span class="tag is-light">collapsed</span>
          ) : null}
          {group.tabCount !== undefined ? (
            <span class="is-size-7">({group.tabCount} tabs)</span>
          ) : null}
        </div>
        <div class="buttons are-small mb-0">
          <button
            type="button"
            class="button is-light"
            onClick={() =>
              emitSnippet({ kind: "group", group, action: "toggle-collapse" })
            }
          >
            {group.collapsed ? "Expand" : "Collapse"}
          </button>
          <button
            type="button"
            class="button is-light"
            onClick={() =>
              emitSnippet({ kind: "group", group, action: "close" })
            }
          >
            Close
          </button>
          <button
            type="button"
            class="button is-light"
            onClick={() =>
              emitSnippet({ kind: "group", group, action: "query" })
            }
          >
            Query
          </button>
        </div>
      </div>
      <div class="message-body p-0">
        {(group.tabs ?? []).map((tab, tIdx) => renderTab(tab, true, tIdx))}
      </div>
    </div>
  );

  const renderWindow = (win: ProjectedWindow, idx: number) => (
    <article class="panel mb-4" key={win.id ?? `win-${idx}`}>
      <div class="panel-heading is-flex is-justify-content-space-between is-align-items-center is-flex-wrap-wrap is-gap-2">
        <div class="is-flex is-align-items-center is-flex-wrap-wrap is-gap-2">
          <span class="is-family-monospace is-size-6">
            window #{win.id ?? "?"}
          </span>
          {win.focused === true ? (
            <span class="tag is-success is-light">focused</span>
          ) : null}
          {win.tabCount !== undefined ? (
            <span class="tag is-light">{win.tabCount} tabs</span>
          ) : null}
        </div>
        <div class="buttons are-small mb-0">
          <button
            type="button"
            class="button is-light"
            onClick={() =>
              emitSnippet({ kind: "window", window: win, action: "open-tab" })
            }
          >
            + Tab
          </button>
          <button
            type="button"
            class="button is-light"
            onClick={() =>
              emitSnippet({ kind: "window", window: win, action: "close" })
            }
          >
            Close
          </button>
          <button
            type="button"
            class="button is-light"
            onClick={() =>
              emitSnippet({ kind: "window", window: win, action: "query" })
            }
          >
            Query
          </button>
        </div>
      </div>
      <div class="p-3">
        {(win.items ?? []).map((item, iIdx) =>
          isProjectedGroup(item)
            ? renderGroup(item, iIdx)
            : renderTab(item, false, iIdx),
        )}
      </div>
    </article>
  );

  return (
    <main class="section py-4" aria-label="Live browser tree">
      <div class="container is-fluid">
        <div class="box">
          <div class="level is-mobile mb-3">
            <div class="level-left">
              <div>
                <h2 class="title is-5 mb-1">Live tree inspector</h2>
                <p class="has-text-grey is-size-7">
                  {tree !== null
                    ? `${tree.browser.name} ${tree.browser.version} · extension ${tree.extension} · captured ${formatRelativeAge(tree.capturedAt, nowMs)}`
                    : "Click any window, group, or tab action to insert a dry-run snippet into the editor."}
                </p>
              </div>
            </div>
            <div class="level-right">
              <button
                type="button"
                class={`button is-primary is-small${loading ? " is-loading" : ""}`}
                disabled={loading}
                onClick={onRefresh}
              >
                Refresh tree
              </button>
            </div>
          </div>

          {error !== null ? (
            <div class="notification is-danger is-light">{error}</div>
          ) : null}

          {loading && tree === null ? (
            <div class="notification is-light has-text-centered">
              Querying live browser tree...
            </div>
          ) : tree === null || (tree.windows ?? []).length === 0 ? (
            <div class="notification is-light has-text-centered">
              No normal browser windows reported.
            </div>
          ) : (
            (tree.windows ?? []).map((win, idx) => renderWindow(win, idx))
          )}
        </div>
      </div>
    </main>
  );
};
