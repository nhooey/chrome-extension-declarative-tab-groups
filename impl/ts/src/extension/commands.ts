// The extension's answer to each protocol `2` command (`query` and `apply`).
// Nothing throws out of `handleRequest`: every fault becomes a failure
// response alongside a human-readable `ExecutionSummary` for command history.

import {
  type ApplyRequest,
  type Failure,
  failure,
  type QueryRequest,
  type Request,
  type Response,
} from "../protocol/index.ts";
import {
  applyFormTargetIds,
  applyNeedsFileAccess,
  compileApply,
} from "./compile-apply.ts";
import {
  type ExecutionSummary,
  summarizeApply,
  summarizeQuery,
} from "./history.ts";
import { evaluateQuery, queryNeedsForms } from "./query.ts";
import { observeBrowser, type Versions } from "./read-state.ts";
import { runSteps } from "./run-steps.ts";
import { type Edge, messageOf, within } from "./tab-strip.ts";

/** How long a request may take before it is answered `internal` and the queue moves on; under the host's 120s limit. */
export const REQUEST_DEADLINE_MS = 90_000;

export type Services = Edge & {
  readonly versions: () => Promise<Versions>;
};

export type HandledRequest = {
  readonly response: Response;
  readonly summary: ExecutionSummary;
};

const answerFault = (error: unknown): Failure =>
  failure("internal", `the extension failed to answer: ${messageOf(error)}`);

const handleQuery = async (
  services: Services,
  request: QueryRequest,
): Promise<HandledRequest> => {
  try {
    const metaOnly = request.depth === "meta";
    const state = await observeBrowser(services, services.versions, {
      metaOnly,
      ...(queryNeedsForms(request) ? { formTargets: "all" as const } : {}),
    });
    const response = evaluateQuery(state, request);
    return { response, summary: summarizeQuery(request, response) };
  } catch (error) {
    const response = answerFault(error);
    return { response, summary: summarizeQuery(request, response) };
  }
};

const handleApply = async (
  services: Services,
  request: ApplyRequest,
): Promise<HandledRequest> => {
  try {
    const needsFile = applyNeedsFileAccess(request);
    const [fileAccessAllowed, state] = await Promise.all([
      needsFile
        ? services.tabStrip.extension.isAllowedFileSchemeAccess()
        : Promise.resolve(true),
      observeBrowser(services, services.versions, {
        formTargets: (initial) => applyFormTargetIds(initial, request),
      }),
    ]);
    const compiled = compileApply(state, request, fileAccessAllowed);
    switch (compiled.kind) {
      case "aborted":
        return {
          response: compiled.failure,
          summary: summarizeApply(
            request,
            compiled.failure,
            compiled.affectedTabs,
          ),
        };
      case "dry-run":
        return {
          response: compiled.response,
          summary: summarizeApply(
            request,
            compiled.response,
            compiled.affectedTabs,
          ),
        };
      case "execute": {
        const result = await runSteps(services, compiled);
        return {
          response: result.response,
          summary: summarizeApply(
            request,
            result.response,
            result.affectedTabs,
          ),
        };
      }
    }
  } catch (error) {
    const response = answerFault(error);
    return { response, summary: summarizeApply(request, response, []) };
  }
};

const answer = (
  services: Services,
  request: Request,
): Promise<HandledRequest> => {
  switch (request.command) {
    case "query":
      return handleQuery(services, request);
    case "apply":
      return handleApply(services, request);
  }
};

/**
 * Answers one `query` or `apply` request, or fails with `internal` once
 * `REQUEST_DEADLINE_MS` passes and aborts the cooperative `AbortSignal`.
 */
export const handleRequest = async (
  services: Services,
  request: Request,
): Promise<HandledRequest> => {
  const deadline = new AbortController();
  const timedOut = failure(
    "internal",
    `the extension did not answer within ${REQUEST_DEADLINE_MS / 1000} seconds`,
  );
  const timedOutHandled: HandledRequest = {
    response: timedOut,
    summary:
      request.command === "query"
        ? summarizeQuery(request, timedOut)
        : summarizeApply(request, timedOut, []),
  };
  try {
    return await within(
      services.clock,
      REQUEST_DEADLINE_MS,
      answer({ ...services, signal: deadline.signal }, request),
      timedOutHandled,
    );
  } finally {
    deadline.abort(
      new Error(
        `the request passed its deadline of ${REQUEST_DEADLINE_MS / 1000} seconds`,
      ),
    );
  }
};
