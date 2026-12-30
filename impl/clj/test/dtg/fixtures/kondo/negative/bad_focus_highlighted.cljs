(ns dtg.fixtures.kondo.negative.bad-focus-highlighted
  (:require [dtg.extension.tab-strip :as tab-strip]))

(defn forbidden-highlighted [strip]
  (tab-strip/update-tab strip 1 #js {:highlighted true}))
