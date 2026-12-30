(ns dtg.fixtures.kondo.positive.valid-tab-strip
  (:require [dtg.extension.tab-strip :as tab-strip]))

(defn run-safe-operations [strip]
  (tab-strip/create-window strip {:url "https://example.com" :focused false})
  (tab-strip/create-tab strip {:window-id 1 :url "https://example.org" :pinned false})
  (tab-strip/update-tab strip 10 {:muted true :auto-discardable false}))
