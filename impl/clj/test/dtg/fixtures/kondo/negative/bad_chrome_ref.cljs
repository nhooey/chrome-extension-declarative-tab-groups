(ns dtg.fixtures.kondo.negative.bad-chrome-ref)

(defn forbidden-chrome-access []
  (.-tabs js/chrome))
