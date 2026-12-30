(ns dtg.console.main)

(defn chrome-storage []
  (.-storage js/chrome))
