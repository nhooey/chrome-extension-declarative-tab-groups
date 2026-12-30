(ns dtg.fixtures.kondo.negative.bad-focus-active
  (:require [dtg.extension.tab-strip :as tab-strip]))

(defn forbidden-active [strip]
  (tab-strip/update-tab strip 1 {:active true}))
