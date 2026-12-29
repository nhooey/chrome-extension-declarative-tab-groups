// The steps `compileApply` emits: plain data executed in order by
// `runSteps`. No step focuses a window or activates a tab, and
// `discard-tab` steps are always ordered last because Chromium may
// reassign a tab's ID upon discarding.

import type { Color, SymbolicRef } from "../protocol/index.ts";
import type { TabUpdateProperties } from "./tab-strip.ts";

/** Every kind of step; tests pin this list. */
export const STEP_KINDS = [
  "create-window",
  "open-tab",
  "update-tab",
  "move-tab",
  "group-tabs",
  "ungroup-tabs",
  "update-group",
  "close-tabs",
  "wait-for-load",
  "discard-tab",
] as const;
export type StepKind = (typeof STEP_KINDS)[number];

/** How long `waitForLoad` waits for newly opened tabs to complete loading. */
export const LOAD_TIMEOUT_MS = 30_000;

export type WindowHandle =
  | { readonly kind: "id"; readonly id: number }
  | { readonly kind: "ref"; readonly ref: string };

export type GroupHandle =
  | { readonly kind: "id"; readonly id: number }
  | { readonly kind: "ref"; readonly ref: string };

export type TabHandle =
  | { readonly kind: "id"; readonly id: number }
  | { readonly kind: "slot"; readonly slot: string };

export type Step =
  | {
      readonly kind: "create-window";
      readonly changeIndex: number;
      readonly ref?: SymbolicRef;
      readonly slot: string;
      readonly url: string;
    }
  | {
      readonly kind: "open-tab";
      readonly changeIndex: number;
      readonly slot: string;
      readonly window: WindowHandle;
      readonly url: string;
      readonly index?: number;
      readonly pinned?: boolean;
      readonly autoDiscardable?: boolean;
      readonly muted?: boolean;
    }
  | {
      readonly kind: "update-tab";
      readonly changeIndex: number;
      readonly tab: TabHandle;
      readonly properties: TabUpdateProperties;
    }
  | {
      readonly kind: "move-tab";
      readonly changeIndex: number;
      readonly tab: TabHandle;
      readonly window?: WindowHandle;
      readonly index: number;
    }
  | {
      readonly kind: "group-tabs";
      readonly changeIndex: number;
      readonly ref?: SymbolicRef;
      readonly tabs: readonly TabHandle[];
      readonly group?: GroupHandle;
      readonly createInWindow?: WindowHandle;
      readonly title?: string;
      readonly color?: Color;
      readonly collapsed?: boolean;
    }
  | {
      readonly kind: "ungroup-tabs";
      readonly changeIndex: number;
      readonly tabs: readonly TabHandle[];
    }
  | {
      readonly kind: "update-group";
      readonly changeIndex: number;
      readonly group: GroupHandle;
      readonly title?: string;
      readonly color?: Color;
      readonly collapsed?: boolean;
    }
  | {
      readonly kind: "close-tabs";
      readonly changeIndex: number;
      readonly tabIds: readonly number[];
    }
  | {
      readonly kind: "wait-for-load";
      readonly tabs: readonly {
        readonly changeIndex: number;
        readonly tab: TabHandle;
      }[];
      readonly timeoutMs: number;
    }
  | {
      readonly kind: "discard-tab";
      readonly changeIndex: number;
      readonly tab: TabHandle;
    };
