(ns dtg.fixtures.kondo.negative.bad-focus-window
  (:require [dtg.extension.tab-strip :as tab-strip]))

(defn forbidden-window-focus [strip]
  (tab-strip/create-window strip {:url "https://example.com" :focused true}))
