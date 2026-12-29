// Live activity feed component styled with Bulma v1 components.

import type {
  AffectedTabDiff,
  ExecutionSummary,
  HistoryEntry,
} from "../extension/history.ts";
import type { ApplyRequest, Request } from "../protocol/index.ts";
import { toDryRun } from "./actions.ts";
import {
  countByFilter,
  FEED_FILTER_LABELS,
  FEED_FILTERS,
  type FeedFilter,
  filterEntries,
  formatDuration,
  formatRelativeAge,
} from "./model.ts";

const isHttpUrl = (url: string): boolean =>
  url.startsWith("http://") || url.startsWith("https://");

const STATUS_TAG_CLASS: Readonly<Record<ExecutionSummary["status"], string>> = {
  ok: "is-success",
  "dry-run": "is-info",
  aborted: "is-warning",
  error: "is-danger",
};

export type ActivityFeedProps = {
  readonly entries: readonly HistoryEntry[];
  readonly loading: boolean;
  readonly nowMs: number;
  readonly filter: FeedFilter;
  readonly search: string;
  readonly busy: boolean;
  readonly onFilterChange: (filter: FeedFilter) => void;
  readonly onSearchChange: (search: string) => void;
  readonly onRerun: (request: Request) => void;
  readonly onDryRun: (request: ApplyRequest) => void;
  readonly onEditCopy: (request: Request) => void;
  readonly onCopyJson: (request: Request) => void;
  readonly onCopyCli: (request: Request) => void;
  readonly onReopenTab: (url: string, title?: string) => void;
};

const renderDiffItem = (
  diff: AffectedTabDiff,
  index: number,
  busy: boolean,
  onReopenTab: (url: string, title?: string) => void,
) => (
  <li
    class="is-flex is-align-items-center is-flex-wrap-wrap is-gap-1 mb-1 is-size-7"
    key={`${diff.id ?? diff.newId ?? index}-${diff.action}`}
  >
    <span class="tag is-light is-family-monospace">{diff.action}</span>
    {diff.groupTitle !== undefined ? (
      <span class="tag is-link is-light">{diff.groupTitle}</span>
    ) : null}
    {isHttpUrl(diff.url) ? (
      <a
        class="dtg-truncate"
        href={diff.url}
        target="_blank"
        rel="noopener noreferrer"
        title={diff.url}
      >
        {diff.title !== "" ? diff.title : diff.url}
      </a>
    ) : (
      <span class="dtg-truncate" title={diff.url}>
        {diff.title !== "" ? diff.title : diff.url}
      </span>
    )}
    {diff.transitions !== undefined && diff.transitions.length > 0 ? (
      <code class="is-size-7">{diff.transitions.join(", ")}</code>
    ) : null}
    {diff.reason !== undefined ? (
      <span class="tag is-warning is-light">{diff.reason}</span>
    ) : null}
    {diff.action === "closed" && diff.url !== "" ? (
      <button
        type="button"
        class="button is-small is-light"
        disabled={busy}
        onClick={() => onReopenTab(diff.url, diff.title)}
      >
        Reopen
      </button>
    ) : null}
  </li>
);

export const ActivityFeed = ({
  entries,
  loading,
  nowMs,
  filter,
  search,
  busy,
  onFilterChange,
  onSearchChange,
  onRerun,
  onDryRun,
  onEditCopy,
  onCopyJson,
  onCopyCli,
  onReopenTab,
}: ActivityFeedProps) => {
  const counts = countByFilter(entries);
  const visible = filterEntries(entries, filter, search);

  return (
    <section class="box" aria-label="Activity feed">
      <div class="level is-mobile mb-3">
        <div class="level-left">
          <h2 class="title is-5 mb-0">Activity feed</h2>
        </div>
        <div class="level-right">
          <span class="tag is-light">{entries.length} stored</span>
        </div>
      </div>

      <div class="field is-grouped is-grouped-multiline mb-3">
        <div class="control">
          <div
            class="buttons has-addons"
            role="tablist"
            aria-label="History filter"
          >
            {FEED_FILTERS.map((key) => (
              <button
                key={key}
                type="button"
                role="tab"
                aria-selected={filter === key}
                class={`button is-small${filter === key ? " is-link is-selected" : ""}`}
                onClick={() => onFilterChange(key)}
              >
                {FEED_FILTER_LABELS[key]} ({counts[key]})
              </button>
            ))}
          </div>
        </div>
        <div class="control is-expanded">
          <input
            type="search"
            class="input is-small"
            placeholder="Search caller, reason, URL, title..."
            value={search}
            onInput={(event) => onSearchChange(event.currentTarget.value)}
          />
        </div>
      </div>

      {loading ? (
        <div class="notification is-light has-text-centered">
          Loading command history...
        </div>
      ) : entries.length === 0 ? (
        <div class="notification is-light has-text-centered">
          No commands recorded yet. Run a request from the editor or CLI to see
          live activity here.
        </div>
      ) : visible.length === 0 ? (
        <div class="notification is-light has-text-centered">
          No entries match the current filter and search.
        </div>
      ) : (
        <div>
          {visible.map((entry) => {
            const dryRunCopy = toDryRun(entry.request);
            return (
              <article class="card mb-3" key={entry.id}>
                <div class="card-content p-4">
                  <div class="is-flex is-justify-content-space-between is-align-items-flex-start is-flex-wrap-wrap is-gap-2 mb-2">
                    <div class="is-flex is-align-items-center is-flex-wrap-wrap is-gap-1">
                      <span
                        class={`tag is-family-monospace ${STATUS_TAG_CLASS[entry.summary.status]}`}
                      >
                        {entry.summary.status}
                      </span>
                      <strong class="is-size-6">
                        {entry.summary.headline}
                      </strong>
                    </div>
                    <div class="tags mb-0">
                      <span class="tag is-light is-family-monospace">
                        {entry.source}
                      </span>
                      {entry.request.meta?.caller !== undefined ? (
                        <span class="tag is-link is-light is-family-monospace">
                          {entry.request.meta.caller}
                        </span>
                      ) : null}
                      <span
                        class="tag is-light"
                        title={new Date(entry.at).toLocaleString()}
                      >
                        {formatRelativeAge(entry.at, nowMs)}
                      </span>
                      <span class="tag is-light is-family-monospace">
                        {formatDuration(entry.durationMs)}
                      </span>
                    </div>
                  </div>

                  {entry.request.meta?.reason !== undefined ? (
                    <p class="has-text-grey is-size-7 mb-2">
                      {entry.request.meta.reason}
                    </p>
                  ) : null}

                  {entry.summary.affectedTabs.length > 0 ? (
                    <ul class="mb-3">
                      {entry.summary.affectedTabs.map((diff, idx) =>
                        renderDiffItem(diff, idx, busy, onReopenTab),
                      )}
                    </ul>
                  ) : null}

                  <div class="buttons are-small mb-2">
                    <button
                      type="button"
                      class="button is-light"
                      disabled={busy}
                      onClick={() => onRerun(entry.request)}
                    >
                      Re-run
                    </button>
                    {dryRunCopy !== null ? (
                      <button
                        type="button"
                        class="button is-info is-light"
                        disabled={busy}
                        onClick={() => onDryRun(dryRunCopy)}
                      >
                        Dry-run
                      </button>
                    ) : null}
                    <button
                      type="button"
                      class="button is-light"
                      onClick={() => onEditCopy(entry.request)}
                    >
                      Edit copy
                    </button>
                    <button
                      type="button"
                      class="button is-light"
                      onClick={() => onCopyJson(entry.request)}
                    >
                      Copy JSON
                    </button>
                    <button
                      type="button"
                      class="button is-light"
                      onClick={() => onCopyCli(entry.request)}
                    >
                      Copy CLI
                    </button>
                  </div>

                  <details class="is-size-7">
                    <summary class="has-text-grey is-clickable">
                      Raw request &amp; response
                      {entry.responseTruncated
                        ? " (response preview truncated)"
                        : ""}
                    </summary>
                    <pre class="mt-2 p-2 is-size-7">
                      {JSON.stringify(entry.request, null, 2)}
                    </pre>
                    <pre class="mt-2 p-2 is-size-7">
                      {JSON.stringify(entry.responsePreview, null, 2)}
                    </pre>
                  </details>
                </div>
              </article>
            );
          })}
        </div>
      )}
    </section>
  );
};
