import type {
  Color,
  ErrorCode,
  ProtocolVersion,
  Refusal,
} from "./constants.ts";
import type { JsonLogicRule } from "./json-logic.ts";
import type {
  ApplyMode,
  Depth,
  FormState,
  GroupField,
  GroupId,
  MismatchPolicy,
  NodeKind,
  SkipReason,
  SymbolicRef,
  TabField,
  TabId,
  TabStatus,
  WindowField,
  WindowId,
} from "./schema.ts";

/** The outcome of a parse or a check: a value, or an error; nothing throws. */
export type Result<T, E = Failure> =
  | { readonly ok: true; readonly value: T }
  | { readonly ok: false; readonly error: E };

/** Optional human-readable provenance attached to any protocol `2` request. */
export type RequestMeta = {
  readonly caller?: string;
  readonly reason?: string;
};

export type FieldProjection<F extends string> =
  { readonly include: readonly F[] } | { readonly exclude: readonly F[] };

export type QueryFields = {
  readonly window?: FieldProjection<WindowField>;
  readonly group?: FieldProjection<GroupField>;
  readonly tab?: FieldProjection<TabField>;
};

export type RuleList = readonly JsonLogicRule[];

export type QueryWhere = {
  readonly window?: RuleList;
  readonly group?: RuleList;
  readonly tab?: RuleList;
};

export type QueryRequest = {
  readonly protocol: ProtocolVersion;
  readonly command: "query";
  readonly meta?: RequestMeta;
  readonly depth?: Depth;
  readonly fields?: QueryFields;
  readonly where?: QueryWhere;
  readonly pruneEmpty?: boolean;
};

/** Reference to a node created earlier in the same `apply` request. */
export type RefTarget = { readonly ref: SymbolicRef };
export type WindowTarget = WindowId | RefTarget;
export type GroupTarget = GroupId | RefTarget;

/** Desired tab inside a group or window creation/replacement list. */
export type TabSpec = {
  readonly url: string;
  readonly pinned?: boolean;
  readonly discarded?: true;
  readonly autoDiscardable?: boolean;
  readonly muted?: boolean;
};

export type TabTo = {
  readonly url?: string;
  readonly windowId?: WindowTarget;
  readonly groupId?: GroupTarget | null;
  readonly index?: number;
  readonly pinned?: boolean;
  readonly discarded?: true;
  readonly autoDiscardable?: boolean;
  readonly muted?: boolean;
};

export type GroupTo = {
  readonly windowId?: WindowTarget;
  readonly createWindow?: boolean;
  readonly title?: string | null;
  readonly color?: Color;
  readonly collapsed?: boolean;
  readonly tabs?: readonly TabSpec[];
};

export type WindowTo = {
  readonly url?: string;
  readonly tabs?: readonly TabSpec[];
};

type ChangeCommon = {
  readonly when?: RuleList;
  readonly mode?: ApplyMode;
  readonly onMismatch?: MismatchPolicy;
  readonly force?: boolean;
};

export type WindowChange = ChangeCommon & {
  readonly kind: "window";
  readonly id?: WindowId;
  readonly ref?: SymbolicRef;
  readonly to?: WindowTo | null;
};

export type GroupChange = ChangeCommon & {
  readonly kind: "group";
  readonly id?: GroupId;
  readonly ref?: SymbolicRef;
  readonly to?: GroupTo | null;
};

export type TabChange = ChangeCommon & {
  readonly kind: "tab";
  readonly id?: TabId;
  readonly ref?: SymbolicRef;
  readonly to?: TabTo | null;
};

export type ApplyChange = WindowChange | GroupChange | TabChange;

export type ApplyRequest = {
  readonly protocol: ProtocolVersion;
  readonly command: "apply";
  readonly meta?: RequestMeta;
  readonly mode?: ApplyMode;
  readonly onMismatch?: MismatchPolicy;
  readonly dryRun?: boolean;
  readonly waitForLoad?: boolean;
  readonly require?: RuleList;
  readonly changes: readonly ApplyChange[];
};

export type Request = QueryRequest | ApplyRequest;

export type BrowserInfo = {
  readonly name: string;
  readonly version: string;
};

/** Full tab node as observed before projection. */
export type TabNode = {
  readonly kind: "tab";
  readonly id: TabId;
  readonly windowId: WindowId;
  readonly groupId: GroupId | null;
  readonly index: number;
  readonly url: string;
  readonly pendingUrl: string | null;
  readonly title: string;
  readonly active: boolean;
  readonly pinned: boolean;
  readonly discarded: boolean;
  readonly frozen: boolean;
  readonly autoDiscardable: boolean;
  readonly audible: boolean;
  readonly muted: boolean;
  readonly status: TabStatus;
  readonly lastAccessed: number | null;
  readonly form?: FormState;
};

/** Full tab group node as observed before projection. */
export type GroupNode = {
  readonly kind: "group";
  readonly id: GroupId;
  readonly windowId: WindowId;
  readonly title: string;
  readonly color: Color;
  readonly collapsed: boolean;
  readonly tabCount: number;
  readonly tabs: readonly TabNode[];
};

/** Full window node as observed before projection. */
export type WindowNode = {
  readonly kind: "window";
  readonly id: WindowId;
  readonly focused: boolean;
  readonly activeTabId: TabId | null;
  readonly groupCount: number;
  readonly tabCount: number;
  readonly items: readonly (GroupNode | TabNode)[];
};

/** A tab after optional `fields.tab` projection. */
export type ProjectedTab = Partial<TabNode>;

/** A group after optional `depth` truncation and `fields.group` projection. */
export type ProjectedGroup = Omit<Partial<GroupNode>, "tabs"> & {
  readonly tabs?: readonly ProjectedTab[];
};

/** A window after optional `depth` truncation and `fields.window` projection. */
export type ProjectedWindow = Omit<Partial<WindowNode>, "items"> & {
  readonly items?: readonly (ProjectedGroup | ProjectedTab)[];
};

export type QuerySuccess = {
  readonly protocol: ProtocolVersion;
  readonly ok: true;
  readonly command: "query";
  readonly capturedAt: number;
  readonly extension: string;
  readonly browser: BrowserInfo;
  readonly windows?: readonly ProjectedWindow[];
};

export type AppliedOutcome = {
  readonly index: number;
  readonly kind: NodeKind;
  readonly id?: number;
  readonly ref?: SymbolicRef;
  readonly newId?: number;
  readonly detail?: string;
};

export type UnchangedOutcome = {
  readonly index: number;
  readonly kind: NodeKind;
  readonly id?: number;
  readonly ref?: SymbolicRef;
};

export type SkippedOutcome = {
  readonly index: number;
  readonly kind: NodeKind;
  readonly id?: number;
  readonly ref?: SymbolicRef;
  readonly reason: SkipReason;
  readonly message: string;
  readonly failedRuleIndex?: number;
};

export type FailedOutcome = {
  readonly index: number;
  readonly kind: NodeKind;
  readonly id?: number;
  readonly ref?: SymbolicRef;
  readonly code: ErrorCode;
  readonly message: string;
};

export type ApplySuccess = {
  readonly protocol: ProtocolVersion;
  readonly ok: true;
  readonly command: "apply";
  readonly dryRun: boolean;
  readonly applied: readonly AppliedOutcome[];
  readonly unchanged: readonly UnchangedOutcome[];
  readonly skipped: readonly SkippedOutcome[];
  readonly failed: readonly FailedOutcome[];
  readonly loading: number;
};

export type PreconditionMismatch = {
  readonly scope: "require" | "change";
  readonly index: number;
  readonly kind?: NodeKind;
  readonly id?: number;
  readonly reason: SkipReason;
  readonly message: string;
  readonly failedRuleIndex?: number;
};

export type Failure = {
  readonly protocol: ProtocolVersion;
  readonly ok: false;
  readonly error: {
    readonly code: ErrorCode;
    readonly message: string;
    readonly mismatches?: readonly PreconditionMismatch[];
  };
};

export type Success = QuerySuccess | ApplySuccess;
export type Response = Success | Failure;

/** Host to extension on the native-messaging port: one client's request. */
export type RequestEnvelope = {
  readonly id: string;
  readonly request: Request;
};

/** Extension to host on the native-messaging port: the answer to the request with the same `id`. */
export type ResponseEnvelope = {
  readonly id: string;
  readonly response: Response;
};

/** The host's first message on the native-messaging port. */
export type Hello = {
  readonly hello:
    { readonly protocol: ProtocolVersion } | { readonly refused: Refusal };
};

export type HostMessage = Hello | RequestEnvelope;

/**
 * A native message that failed validation: the failure to report, and the
 * envelope's `id` when it had a valid one, so the failure can answer it.
 */
export type EnvelopeFault = {
  readonly id: string | null;
  readonly failure: Failure;
};
