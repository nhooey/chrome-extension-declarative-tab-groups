(ns dtg.steps
  "Plain data step definitions emitted by `compile-apply` and executed in order
  by `run-steps`. No step focuses a window or activates a tab, and `discard-tab`
  steps are always ordered last.")

(def step-kinds
  ["create-window"
   "open-tab"
   "update-tab"
   "move-tab"
   "group-tabs"
   "ungroup-tabs"
   "update-group"
   "close-tabs"
   "wait-for-load"
   "discard-tab"])

(def load-timeout-ms 30000)
