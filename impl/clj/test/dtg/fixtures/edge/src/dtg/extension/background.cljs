(ns dtg.extension.background)

(defn chrome-runtime []
  (.-runtime js/chrome))
